// VOZIN · Guante traductor · MANO IZQUIERDA (ESCLAVA, manda sus datos por ESP-NOW) · FreeRTOS
//
// Organizado en TAREAS de FreeRTOS:
//   1. Lee los sensores de la mano izquierda (5 dedos + 1 IMU).
//   2. Los manda por ESP-NOW a la ESP32 de la mano derecha (maestro_mano_derecha.ino).
// No usa Bluetooth ni se conecta al celular. No necesita direcciones MAC: es por difusión
// (broadcast) en el canal 1. El paquete es el mismo de siempre (30 bytes), así que la derecha
// y la app NO cambian.
//
// ======================= ARQUITECTURA FREERTOS =======================
//
//  Tarea        Prio  Núcleo  Qué hace
//  -----------  ----  ------  -----------------------------------------------------------------
//  Sensores      4      1     Se despierta cada 20 ms EXACTOS (vTaskDelayUntil). Lee ADS1115/ADC
//                             e IMU, arma el paquete y lo mete en la COLA. Mide su propio jitter.
//  Envio         3      0     Saca paquetes de la cola y los manda por ESP-NOW (núcleo 0, junto
//                             a la pila WiFi).
//  Monitor       1      1     Enciende/apaga el LED según el estado que avisa la derecha e
//                             imprime el informe (envíos, jitter y memoria libre de pila).
//
//  Mecanismos: cola (Sensores -> Envio), grupo de eventos (bit HABLAR que pone el callback de
//  ESP-NOW cuando la derecha avisa que "hablar" está activo) y sellos de tiempo para detectar
//  que la derecha dejó de avisar (más de 3 s).
//  El I2C (IMU y ADS1115) lo usa SOLO la tarea Sensores.
//
// PRUEBA SIN SENSORES: pon SENSORES_SIMULADOS en 1 para mandar datos falsos que se mueven.
// PARTICIÓN: aquí no hace falta cambiarla (no usa Bluetooth).
//
// PAQUETE ESP-NOW (30 bytes, little-endian):
//   byte 0 = 0xB1, byte 1 = nº de IMU, bytes 2-3 contador, bytes 4-7 millis(),
//   bytes 8-17 5 dedos (uint16), bytes 18-29 IMU ax ay az gx gy gz (int16)

#include <Wire.h>
#include <WiFi.h>
#include <esp_now.h>
#include <esp_wifi.h>
#include <esp_timer.h>
#include "freertos/FreeRTOS.h"
#include "freertos/task.h"
#include "freertos/queue.h"
#include "freertos/event_groups.h"

// ---------------- AJUSTA ESTO ----------------
#define SENSORES_SIMULADOS 0    // 1 = datos falsos (para probar sin sensores)
#define USAR_ADS1115 1          // 1 = pulgar, índice, medio y meñique por el ADS1115; el anular directo al ESP32

const int NUM_FLEX = 5;
const int PINES_FLEX[NUM_FLEX] = {36, 39, 34, 35, 32};  // pulgar (VP), índice (VN), medio, anular, meñique, según la PCB (todos ADC1)
// Con USAR_ADS1115 = 1 solo se usa PINES_FLEX[3] (el anular). Canales del ADS: A0 pulgar, A1 índice, A2 medio, A3 meñique.
// Con USAR_ADS1115 = 1: para cada POSICIÓN del conector (J3, J4, J5, J6, J7) dice qué canal del ADS lee su señal,
// o -1 si esa posición se lee directo del pin de la ESP32 (PINES_FLEX). Debe coincidir con tus cables:
//   posición:        J3  J4  J5  J6  J7
#define PULGAR_DIRECTO 1        // 1 = el pulgar (J3) se lee directo de GPIO36 y NO por el canal A0 del ADS (prueba: ¿falla el canal A0 o el sensor/conector?)
#if PULGAR_DIRECTO
const int8_t CANAL_ADS[NUM_FLEX] = {-1, 1,  2, -1,  3};   // J3 directo (GPIO36), A1->J4, A2->J5, J6 directo (GPIO35), A3->J7
#else
const int8_t CANAL_ADS[NUM_FLEX] = {0,  1,  2, -1,  3};   // A0->J3, A1->J4, A2->J5, A3->J7, J6 directo (GPIO35)
#endif
// Con PULGAR_DIRECTO = 1 el pulgar lee ~1800-2100 (escala de 12 bits como el anular). Si sigue en 0, el problema NO es el ADS:
// es el sensor, su cable/soldadura o el conector J3. En ese caso, si un dedo tiene que quedarse en 0, que sea el pulgar.
// Si quieres que el directo sea otro conector, cambia el -1 de lugar y mueve el cable del ADS a ese conector.
// Orden de los dedos de ESTE guante: para cada dedo (pulgar, índice, medio, anular, meñique) dice de qué
// POSICIÓN de conector (0=J3, 1=J4, 2=J5, 3=J6, 4=J7) viene su sensor. Normal = {0, 1, 2, 3, 4}.
const uint8_t POS_DE_DEDO[NUM_FLEX] = {0, 1, 2, 3, 4};

const int PIN_LED = 2;          // LED: encendido cuando la mano derecha tiene "hablar" activo
const uint32_t I2C_HZ = 100000;   // 100 kHz: más tolerante a cables largos y contactos flojos (sube a 400000 si todo es estable)
const int SDA_PIN = 21;
const int SCL_PIN = 22;
const int CANAL_ESPNOW = 1;     // debe ser el mismo que en la ESP32 derecha
// ---------------------------------------------

const int MUESTRAS_FLEX = 64;   // lecturas que se promedian por dedo (más = menos ruido)
#define ATENUACION_ADC ADC_11db // con ADS1115 no importa; solo afecta lo que lee el ESP32

const uint32_t PERIODO_MS = 20;       // ciclo base de la tarea de sensores (50 Hz)
const uint32_t DIVISOR_REPOSO = 5;    // en reposo se manda 1 de cada 5 ciclos (10 Hz)

const uint8_t DIR_IMU[2] = {0x68, 0x69};
const uint8_t DIR_ADS = 0x48;
const uint8_t BROADCAST[6] = {0xFF, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF};

struct __attribute__((packed)) PaqueteMano {
  uint8_t magia;        // 0xB1
  uint8_t nImu;
  uint16_t seq;
  uint32_t t;
  uint16_t flex[5];
  int16_t imu[6];
};

// ---------------- Objetos de FreeRTOS ----------------
const EventBits_t EV_HABLAR = BIT0;      // la derecha dice que "hablar" está activo

EventGroupHandle_t eventos = nullptr;
QueueHandle_t colaPaquetes = nullptr;

TaskHandle_t hSensores = nullptr;
TaskHandle_t hEnvio = nullptr;
TaskHandle_t hMonitor = nullptr;

// ---------------- Estado ----------------
bool hayImu = false;                     // se fija en setup(), antes de crear las tareas
uint8_t dirImu = 0x68;


// ---------------- Diagnóstico de dedos e IMU ----------------
const char* NOMBRE_DEDO[NUM_FLEX] = {"pulgar", "indice", "medio", "anular", "menique"};
volatile uint16_t fMin[NUM_FLEX] = {0xFFFF, 0xFFFF, 0xFFFF, 0xFFFF, 0xFFFF};  // mínimo/máximo crudo desde el último informe
volatile uint16_t fMax[NUM_FLEX] = {0, 0, 0, 0, 0};
volatile uint16_t fUltimo[NUM_FLEX] = {0, 0, 0, 0, 0};
volatile int16_t imuUlt[6] = {0, 0, 0, 0, 0, 0};   // última lectura cruda de la IMU (ax ay az gx gy gz)
volatile bool adsFalloCiclo = false;   // true si alguna lectura del ADS falló en este ciclo
volatile bool adsOk = true;
volatile uint8_t imuFallos = 0;          // lecturas seguidas que fallaron
volatile uint32_t imuPerdidas = 0;       // veces que se perdió la IMU
volatile uint32_t imuRecuperadas = 0;    // veces que se volvió a encontrar
volatile bool pedirEscaneo = false;      // la terminal pide un escaneo I2C (lo hace la tarea Sensores)
unsigned long tImuIntento = 0;

volatile unsigned long tEstado = 0;      // última vez que la derecha avisó su estado
volatile uint32_t enviados = 0;
volatile uint32_t fallos = 0;

struct EstJitter {
  int64_t minimo;
  int64_t maximo;
  int64_t suma;
  uint32_t n;
};
EstJitter jit = {INT64_MAX, 0, 0, 0};
portMUX_TYPE muxJit = portMUX_INITIALIZER_UNLOCKED;

void registrarJitter(int64_t dt) {
  portENTER_CRITICAL(&muxJit);
  if (dt < jit.minimo) jit.minimo = dt;
  if (dt > jit.maximo) jit.maximo = dt;
  jit.suma += dt;
  jit.n++;
  portEXIT_CRITICAL(&muxJit);
}

EstJitter tomarJitter() {
  EstJitter c;
  portENTER_CRITICAL(&muxJit);
  c = jit;
  jit.minimo = INT64_MAX;
  jit.maximo = 0;
  jit.suma = 0;
  jit.n = 0;
  portEXIT_CRITICAL(&muxJit);
  return c;
}

// "Hablar" cuenta como activo solo si la derecha avisó hace menos de 3 s
bool estaActivo() {
  return (xEventGroupGetBits(eventos) & EV_HABLAR) && (millis() - tEstado < 3000);
}

// ----------------------------------------------------------------------
// ESP-NOW
// ----------------------------------------------------------------------

// Corre en la tarea de WiFi: solo marca el evento, no se bloquea
void procesarRecibido(const uint8_t* data, int len) {
  if (len == 2 && data[0] == 0xB2) {
    if (data[1] != 0) xEventGroupSetBits(eventos, EV_HABLAR);
    else xEventGroupClearBits(eventos, EV_HABLAR);
    tEstado = millis();
  }
}

#if defined(ESP_ARDUINO_VERSION_MAJOR) && ESP_ARDUINO_VERSION_MAJOR >= 3
void onRecibido(const esp_now_recv_info_t* info, const uint8_t* data, int len) {
  procesarRecibido(data, len);
}
#else
void onRecibido(const uint8_t* mac, const uint8_t* data, int len) {
  procesarRecibido(data, len);
}
#endif

void iniciarEspNow() {
  WiFi.mode(WIFI_STA);
  WiFi.disconnect();
  esp_wifi_set_channel(CANAL_ESPNOW, WIFI_SECOND_CHAN_NONE);
  if (esp_now_init() != ESP_OK) {
    Serial.println("ERROR: no se pudo iniciar ESP-NOW");
    return;
  }
  esp_now_register_recv_cb(onRecibido);
  esp_now_peer_info_t peer;
  memset(&peer, 0, sizeof(peer));
  memcpy(peer.peer_addr, BROADCAST, 6);
  peer.channel = CANAL_ESPNOW;
  peer.encrypt = false;
  peer.ifidx = WIFI_IF_STA;
  if (esp_now_add_peer(&peer) != ESP_OK) Serial.println("ERROR: no se pudo agregar el par ESP-NOW");
}

// ----------------------------------------------------------------------
// Sensores de la mano izquierda (solo los usa la tarea Sensores)
// ----------------------------------------------------------------------

uint16_t leerPromedio(int pin) {
  uint32_t suma = 0;
  for (int i = 0; i < MUESTRAS_FLEX; i++) suma += analogRead(pin);
  return suma / MUESTRAS_FLEX;
}

#if USAR_ADS1115
// Lectura de un canal del ADS1115 (±2.048 V, 860 muestras por segundo, una sola conversión)
uint16_t leerAds(int canal) {
  uint16_t cfg = 0x8000 | ((4 + canal) << 12) | 0x0400 | 0x0100 | 0x00E0 | 0x0003;
  Wire.beginTransmission(DIR_ADS);
  Wire.write(0x01);
  Wire.write((uint8_t)(cfg >> 8));
  Wire.write((uint8_t)(cfg & 0xFF));
  if (Wire.endTransmission() != 0) { adsFalloCiclo = true; return 0; }

  unsigned long t0 = micros();
  while (micros() - t0 < 3000) {            // espera a que termine la conversión (~1.2 ms)
    Wire.beginTransmission(DIR_ADS);
    Wire.write(0x01);
    Wire.endTransmission(false);
    if (Wire.requestFrom(DIR_ADS, (uint8_t)2) == 2) {
      int hi = Wire.read();
      int lo = Wire.read();
      if (((hi << 8) | lo) & 0x8000) break;
    }
  }
  Wire.beginTransmission(DIR_ADS);
  Wire.write(0x00);
  Wire.endTransmission(false);
  if (Wire.requestFrom(DIR_ADS, (uint8_t)2) != 2) { adsFalloCiclo = true; return 0; }
  int hi = Wire.read();
  int lo = Wire.read();
  int16_t v = (int16_t)((hi << 8) | lo);
  return v < 0 ? 0 : (uint16_t)v;
}
#endif

bool leerImu(uint8_t dir, int16_t* out) {
  Wire.beginTransmission(dir);
  Wire.write(0x3B);
  if (Wire.endTransmission(false) != 0) return false;
  if (Wire.requestFrom(dir, (uint8_t)14) != 14) return false;
  int16_t v[7];
  for (int i = 0; i < 7; i++) {
    int16_t alto = Wire.read();
    int16_t bajo = Wire.read();
    v[i] = (alto << 8) | bajo;
  }
  out[0] = v[0];  // acelerómetro x, y, z
  out[1] = v[1];
  out[2] = v[2];
  out[3] = v[4];  // giroscopio x, y, z (v[3] es la temperatura)
  out[4] = v[5];
  out[5] = v[6];
  return true;
}

// Dedo "sano": entre ~100 y ~4000 cuentas del ESP32 (o ~300 y ~32000 con el ADS1115).
// Cerca de 0 = el nodo quedó a GND (se perdió el 3V3 / la resistencia de 22k).  Cerca del máximo = sensor abierto.
bool dedoEsAds(int i) {
#if USAR_ADS1115
  return CANAL_ADS[POS_DE_DEDO[i]] >= 0;   // ¿el dedo i viene de un canal del ADS?
#else
  return false;
#endif
}
uint16_t umbralTierra(int i) { return dedoEsAds(i) ? 300 : 100; }
uint16_t umbralAbierto(int i) { return dedoEsAds(i) ? 32000 : 4000; }

void registrarSalud(const uint16_t* fl) {
  for (int i = 0; i < NUM_FLEX; i++) {
    uint16_t v = fl[i];
    fUltimo[i] = v;
    if (v < fMin[i]) fMin[i] = v;
    if (v > fMax[i]) fMax[i] = v;
  }
}

// Mira SDA y SCL ANTES de iniciar el I2C.  Con pull-up, en reposo ambas deben estar en ALTO.
// Si alguna está en BAJO hay un corto a GND o el módulo está desplazado/invertido en el conector.
void revisarBusI2C() {
  pinMode(SDA_PIN, INPUT_PULLUP);
  pinMode(SCL_PIN, INPUT_PULLUP);
  delay(5);
  bool sda = digitalRead(SDA_PIN), scl = digitalRead(SCL_PIN);
  Serial.printf("Bus I2C en reposo: SDA=%s  SCL=%s\n", sda ? "alto" : "BAJO", scl ? "alto" : "BAJO");
  if (!sda || !scl) Serial.printf("  ATENCION: una linea esta pegada a GND. Apaga y revisa: corto, IMU desplazada o invertida\n");
}

void escanearI2C() {
  Serial.printf("Escaneo I2C (SDA %d, SCL %d):\n", SDA_PIN, SCL_PIN);
  int n = 0;
  for (uint8_t d = 1; d < 127; d++) {
    Wire.beginTransmission(d);
    if (Wire.endTransmission() == 0) {
      Serial.printf("  0x%02X%s\n", d, (d == 0x68 || d == 0x69) ? "  (IMU MPU6050)" : (d == 0x48 ? "  (ADS1115)" : ""));
      n++;
    }
  }
  if (n == 0) Serial.printf("  NADA responde: revisa 3V3, GND, SDA y SCL de J8/J9/J10 (conector flojo o soldadura fria)\n");
}

// Busca y configura la IMU.  Se llama al arrancar y cada ~2 s mientras no haya IMU.
bool buscarImu(bool hablar) {
  for (int k = 0; k < 2; k++) {
    Wire.beginTransmission(DIR_IMU[k]);
    if (Wire.endTransmission() != 0) {
      if (hablar) Serial.printf("IMU 0x%02X: no detectada\n", DIR_IMU[k]);
      continue;
    }
    Wire.beginTransmission(DIR_IMU[k]); Wire.write(0x6B); Wire.write(0x00); Wire.endTransmission();  // despertar
    delay(50);
    Wire.beginTransmission(DIR_IMU[k]); Wire.write(0x1A); Wire.write(0x03); Wire.endTransmission();  // filtro ~44 Hz
    Wire.beginTransmission(DIR_IMU[k]); Wire.write(0x1B); Wire.write(0x00); Wire.endTransmission();  // ±250 °/s
    Wire.beginTransmission(DIR_IMU[k]); Wire.write(0x1C); Wire.write(0x00); Wire.endTransmission();  // ±2 g
    dirImu = DIR_IMU[k];
    if (hablar) Serial.printf("IMU 0x%02X: detectada\n", DIR_IMU[k]);
    return true;
  }
  return false;
}

// Lee la IMU con tolerancia a fallos: si falla ~10 veces seguidas la da por perdida y
// la vuelve a buscar cada 2 s (así un cable flojo ya no obliga a reiniciar la ESP32).
void atenderImu(int16_t* imu) {
  static uint32_t buenas = 0;     // lecturas buenas seguidas (para el aviso de pérdida)
  if (hayImu) {
    if (leerImu(dirImu, imu)) { imuFallos = 0; buenas++; }
    else if (++imuFallos >= 10) {
      hayImu = false;
      imuFallos = 0;
      imuPerdidas = imuPerdidas + 1;
      tImuIntento = millis();
      Serial.printf("[%7.1f s] !! IMU PERDIDA (funcionó %u lecturas; 10 fallos seguidos). La busco de nuevo cada 2 s...\n", millis() / 1000.0, (unsigned)buenas);
      buenas = 0;
    }
  } else if (millis() - tImuIntento > 2000) {
    tImuIntento = millis();
    if (buscarImu(false)) {
      hayImu = true;
      imuRecuperadas = imuRecuperadas + 1;
      Serial.printf("[%7.1f s] >> IMU RECUPERADA (0x%02X)\n", millis() / 1000.0, dirImu);
    }
  }
}

void iniciarSensoresI2C() {
#if SENSORES_SIMULADOS
  hayImu = true;
  Serial.printf("Sensores SIMULADOS (no se lee nada real)\n");
  return;
#endif
  escanearI2C();
  hayImu = buscarImu(true);
#if USAR_ADS1115
  Wire.beginTransmission(DIR_ADS);
  Serial.printf(Wire.endTransmission() == 0 ? "ADS1115 0x48: detectado\n" : "ADS1115 0x48: NO detectado\n");
#endif
}

// Llena un paquete. Si falla la IMU se conserva el último valor (el paquete es persistente).
void leerSensores(PaqueteMano& p) {
  p.magia = 0xB1;
  p.nImu = hayImu ? 1 : 0;
  p.t = millis();
#if SENSORES_SIMULADOS
  float t = millis() / 1000.0;
  for (int i = 0; i < NUM_FLEX; i++) p.flex[i] = 2030 + 100 * sin(t * 1.5 + i * 0.8 + 1.5);
  p.imu[0] = (int16_t)(200 * sin(t + 1.0));
  p.imu[1] = (int16_t)(200 * cos(t + 1.0));
  p.imu[2] = 16384;
  p.imu[3] = p.imu[4] = p.imu[5] = 0;
#else
#if USAR_ADS1115
  for (int k = 0; k < NUM_FLEX; k++)   // por posición de conector: canal del ADS o pin directo (ver CANAL_ADS)
    p.flex[k] = CANAL_ADS[k] >= 0 ? leerAds(CANAL_ADS[k]) : leerPromedio(PINES_FLEX[k]);
#else
  for (int i = 0; i < NUM_FLEX; i++) p.flex[i] = leerPromedio(PINES_FLEX[i]);
#endif
#if USAR_ADS1115
  {
    static uint8_t malos = 0;
    bool fallo = adsFalloCiclo;
    adsFalloCiclo = false;
    if (fallo) {
      if (++malos >= 3 && adsOk) {
        adsOk = false;
        Serial.printf("[%7.1f s] !! ADS1115 NO RESPONDE (los dedos del ADS salen en 0: bus I2C caido, revisa SDA/SCL/VDD/GND)\n", millis() / 1000.0);
      }
    } else {
      malos = 0;
      if (!adsOk) {
        adsOk = true;
        Serial.printf("[%7.1f s] >> ADS1115 RECUPERADO\n", millis() / 1000.0);
      }
    }
  }
#endif
  {   // reordena: el dedo i toma la lectura de la posición de conector POS_DE_DEDO[i]
    uint16_t t[NUM_FLEX];
    for (int i = 0; i < NUM_FLEX; i++) t[i] = p.flex[i];
    for (int i = 0; i < NUM_FLEX; i++) p.flex[i] = t[POS_DE_DEDO[i]];
  }
  registrarSalud(p.flex);
  atenderImu(p.imu);
  for (int k = 0; k < 6; k++) imuUlt[k] = p.imu[k];
  p.nImu = hayImu ? 1 : 0;   // refleja el estado real tras leer
#endif
}

// ======================================================================
// TAREAS
// ======================================================================

// ---- Sensores: período fijo de 20 ms con vTaskDelayUntil ----
void tareaSensores(void* arg) {
  TickType_t despertar = xTaskGetTickCount();
  const TickType_t periodo = pdMS_TO_TICKS(PERIODO_MS);
  uint32_t ciclo = 0;
  uint16_t seq = 0;
  int64_t ultimo = esp_timer_get_time();
  PaqueteMano p;
  memset(&p, 0, sizeof(p));

  for (;;) {
    vTaskDelayUntil(&despertar, periodo);

    int64_t ahora = esp_timer_get_time();
    registrarJitter(ahora - ultimo);
    ultimo = ahora;
    ciclo++;

    // Con "hablar" activo manda cada ciclo (50 Hz); en reposo 1 de cada 5 (10 Hz)
    if (!estaActivo() && (ciclo % DIVISOR_REPOSO) != 0) continue;

    leerSensores(p);
    p.seq = seq++;

    // Si la cola está llena (Envio se atrasó) se descarta el paquete MÁS VIEJO
    if (xQueueSend(colaPaquetes, &p, 0) != pdTRUE) {
      PaqueteMano viejo;
      xQueueReceive(colaPaquetes, &viejo, 0);
      xQueueSend(colaPaquetes, &p, 0);
    }
  }
}

// ---- Envio: cola -> ESP-NOW ----
void tareaEnvio(void* arg) {
  PaqueteMano p;
  for (;;) {
    if (xQueueReceive(colaPaquetes, &p, pdMS_TO_TICKS(500)) != pdTRUE) continue;
    if (esp_now_send(BROADCAST, (uint8_t*)&p, sizeof(p)) == ESP_OK) enviados = enviados + 1;
    else fallos = fallos + 1;
  }
}

// ---- Monitor: LED e informe ----
void tareaMonitor(void* arg) {
  unsigned long tInforme = millis();
  for (;;) {
    bool activo = estaActivo();
    digitalWrite(PIN_LED, activo ? HIGH : LOW);

    unsigned long ahora = millis();
    if (ahora - tInforme >= 3000) {
      tInforme = ahora;
      uint32_t ok = enviados;
      uint32_t mal = fallos;
      enviados = 0;
      fallos = 0;
      EstJitter j = tomarJitter();
      Serial.printf("Paquetes enviados en 3 s: %u (fallidos %u)  |  hablar: %s\n",
                    (unsigned)ok, (unsigned)mal, activo ? "ACTIVO" : "inactivo");
      if (j.n > 0) {
        Serial.printf("Muestreo (objetivo %lu us): medio %lld, min %lld, max %lld us\n",
                      (unsigned long)(PERIODO_MS * 1000), (long long)(j.suma / j.n),
                      (long long)j.minimo, (long long)j.maximo);
      }
      Serial.printf("Dedos (crudo min..max en 3 s):\n");
      for (int i = 0; i < NUM_FLEX; i++) {
        uint16_t mn = fMin[i], mx = fMax[i];
        fMin[i] = 0xFFFF; fMax[i] = 0;
        if (mn > mx) { Serial.printf("  %-8s sin lecturas\n", NOMBRE_DEDO[i]); continue; }
        bool tierra = mn <= umbralTierra(i), abierto = mx >= umbralAbierto(i);
        const char* est = (tierra && abierto) ? "  <-- INTERMITENTE (falso contacto: revisa 3V3 / resistencia 22k / conector)"
                          : tierra ? "  <-- a GND: se perdio el 3V3 o la resistencia"
                          : abierto ? "  <-- ABIERTO: sensor o cable desconectado" : "";
        Serial.printf("  %-8s %5u..%5u%s\n", NOMBRE_DEDO[i], (unsigned)mn, (unsigned)mx, est);
      }
      Serial.printf("IMU: %s  (perdida %u veces, recuperada %u)  acel %d %d %d  giro %d %d %d\n", hayImu ? "OK" : "NO RESPONDE",
             (unsigned)imuPerdidas, (unsigned)imuRecuperadas,
             imuUlt[0], imuUlt[1], imuUlt[2], imuUlt[3], imuUlt[4], imuUlt[5]);
      Serial.printf("Memoria libre de pila (bytes): sensores %u, envio %u, monitor %u\n",
                    (unsigned)uxTaskGetStackHighWaterMark(hSensores),
                    (unsigned)uxTaskGetStackHighWaterMark(hEnvio),
                    (unsigned)uxTaskGetStackHighWaterMark(NULL));
    }
    vTaskDelay(pdMS_TO_TICKS(100));
  }
}

// ======================================================================

void setup() {
  Serial.begin(115200);

  eventos = xEventGroupCreate();
  colaPaquetes = xQueueCreate(4, sizeof(PaqueteMano));

  analogReadResolution(12);
  analogSetAttenuation(ATENUACION_ADC);

  pinMode(PIN_LED, OUTPUT);
  digitalWrite(PIN_LED, LOW);

  revisarBusI2C();
  Wire.begin(SDA_PIN, SCL_PIN);
  Wire.setClock(I2C_HZ);
  Wire.setTimeOut(20);   // si un dispositivo no contesta, no bloquea la tarea
  iniciarSensoresI2C();

  iniciarEspNow();

  Serial.print("MAC de esta ESP32 (izquierda): ");
  Serial.println(WiFi.macAddress());
  Serial.println("Mandando esta mano a la ESP32 maestra por ESP-NOW.");
  Serial.printf("Orden de conectores por dedo: %d %d %d %d %d\n", POS_DE_DEDO[0], POS_DE_DEDO[1], POS_DE_DEDO[2], POS_DE_DEDO[3], POS_DE_DEDO[4]);

  // Núcleo 0: pila WiFi.  Núcleo 1: lectura de sensores, sin interferencias.
  xTaskCreatePinnedToCore(tareaSensores, "sensores", 4096, nullptr, 4, &hSensores, 1);
  xTaskCreatePinnedToCore(tareaEnvio, "envio", 4096, nullptr, 3, &hEnvio, 0);
  xTaskCreatePinnedToCore(tareaMonitor, "monitor", 4096, nullptr, 1, &hMonitor, 1);
}

// loop() ya no hace nada: todo el trabajo está en las tareas
void loop() {
  vTaskDelay(pdMS_TO_TICKS(1000));
}
