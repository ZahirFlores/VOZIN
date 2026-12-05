// VOZIN · Guante traductor · MANO DERECHA (MAESTRA, habla con el celular por BLE) · FreeRTOS
//
// Organizado en TAREAS de FreeRTOS:
//   1. Lee los sensores de la mano derecha (5 dedos + 1 IMU).
//   2. Recibe por ESP-NOW los datos de la mano izquierda (esclavo_mano_izquierda.ino).
//   3. Junta las dos manos en un solo paquete y lo manda al celular por BLE.
// Todo el procesamiento (Kalman, orientación, señas) lo hace la app. El paquete BLE es el mismo
// de siempre (versión 2, 54 bytes), así que la app NO cambia.
//
// ======================= ARQUITECTURA FREERTOS =======================
//
//  Tarea        Prio  Núcleo  Qué hace
//  -----------  ----  ------  -----------------------------------------------------------------
//  Sensores      4      1     Se despierta cada 20 ms EXACTOS (vTaskDelayUntil). Lee ADS1115/ADC
//                             e IMU y mete la lectura en la COLA de lecturas. Mide su propio jitter.
//  Envio         3      0     Saca lecturas de la cola, las junta con la mano izquierda y las manda
//                             por BLE. Corre junto a la pila Bluetooth/WiFi (núcleo 0).
//  Comandos      2      1     Atiende la COLA de comandos (ACT:1, ACT:0, VIB:ms que llegan por BLE)
//                             y la terminal serial (/on, /off, texto a la app).
//  Monitor       1      1     Avisa el estado a la mano izquierda, mide batería e imprime el informe
//                             (enlace, jitter y memoria libre de cada tarea). Se despierta con una
//                             NOTIFICACIÓN DE TAREA cuando cambia el estado, o cada 1 s.
//
//  Mecanismos usados y por qué:
//   - Cola (xQueue) de lecturas: Sensores -> Envio. Si el BLE se atrasa, la lectura no se retrasa.
//   - Cola de comandos: BLE -> Comandos. Conserva el ORDEN de las órdenes (ACT:1 y luego ACT:0).
//   - Grupo de eventos (xEventGroup): bits HABLAR y CONECTADO, leídos por todas las tareas.
//   - Mutex (xSemaphore): protegen recursos compartidos: el dato de la mano izquierda (lo escribe
//     el callback de ESP-NOW), la característica BLE (la usan dos tareas) y el puerto serial.
//   - Notificación de tarea: despierta a Monitor al instante cuando cambia "hablar".
//   - Temporizador de software (xTimer): apaga el vibrador sin bloquear a ninguna tarea.
//
//  El I2C (IMU y ADS1115) lo usa SOLO la tarea Sensores. Si algún día otra tarea lo usa, hay que
//  protegerlo con un mutex.
//
// ======================= USO =======================
// PRUEBA SIN SENSORES: pon SENSORES_SIMULADOS en 1 (las dos ESP32 mandan datos falsos).
// SIN BOTÓN FÍSICO: "hablar" se activa desde la app o con /on y /off en el Monitor Serie.
// TERMINAL (Monitor Serie 115200, "Nueva línea"): /on /off /ayuda, o texto para mandarlo a la app
// (solo con "hablar" activo): HOLA MUNDO / H O L A SPACE / CANCEL / CORRECT / BAT:85
//
// PARTICIÓN: en Herramientas > Partition Scheme elige "Huge APP (3MB No OTA/1MB SPIFFS)".
//
// PAQUETE BLE (versión 2, 54 bytes, little-endian):
//   byte 0 = 0xA6, byte 1 = flags (bit0 hablar, bit1 izquierda presente, bit2 derecha presente),
//   bytes 2-3 contador, bytes 4-7 millis(), bytes 8-30 bloque izquierdo, 31-53 bloque derecho.
//   Cada bloque: nImu (1 byte) + 5 dedos (uint16) + IMU ax ay az gx gy gz (int16).

#include <BLEDevice.h>
#include <BLEServer.h>
#include <BLEUtils.h>
#include <BLE2902.h>
#include <Wire.h>
#include <WiFi.h>
#include <esp_now.h>
#include <esp_wifi.h>
#include <esp_timer.h>
#include <stdarg.h>
#include <math.h>
#include "freertos/FreeRTOS.h"
#include "freertos/task.h"
#include "freertos/queue.h"
#include "freertos/semphr.h"
#include "freertos/event_groups.h"
#include "freertos/timers.h"

#define DEVICE_NAME    "GuanteSenas"
#define SERVICE_UUID   "4fafc201-1fb5-459e-8fcc-c5c9c331914b"
#define CHAR_SIGN_UUID "beb5483e-36e1-4688-b7f5-ea07361b26a8"
#define CHAR_DATA_UUID "1c95d5e3-d8f7-413a-bf3d-7a2e5d7be87e"
#define CHAR_CMD_UUID  "d2f1b6c4-7a3e-4f0b-9e41-6b8a2c5d9f13"

// ---------------- AJUSTA ESTO ----------------
#define SENSORES_SIMULADOS 0    // 1 = datos falsos (para probar sin sensores)
#define USAR_ADS1115 1          // 1 = pulgar, índice, medio y meñique por el ADS1115; el anular directo al ESP32
#define MAESTRO_ES_DERECHA 1    // 1 = esta ESP32 (la que habla con el celular) va en la mano DERECHA; la esclava va en la izquierda

const int NUM_FLEX = 5;
const int PINES_FLEX[NUM_FLEX] = {36, 39, 34, 35, 32};  // pulgar (VP), índice (VN), medio, anular, meñique, según la PCB (todos ADC1)
// Con USAR_ADS1115 = 1 solo se usa PINES_FLEX[3] (el anular). Canales del ADS: A0 pulgar, A1 índice, A2 medio, A3 meñique.
// Con USAR_ADS1115 = 1: para cada POSICIÓN del conector (J3, J4, J5, J6, J7) dice qué canal del ADS lee su señal,
// o -1 si esa posición se lee directo del pin de la ESP32 (PINES_FLEX). Debe coincidir con tus cables:
//   posición:        J3  J4  J5  J6  J7
const int8_t CANAL_ADS[NUM_FLEX] = {0,  1,  2, -1,  3};   // A0->J3, A1->J4, A2->J5, A3->J7, J6 directo (GPIO35)
// Si quieres que el directo sea otro conector, cambia el -1 de lugar y mueve el cable del ADS a ese conector.
// Orden de los dedos de ESTE guante: para cada dedo (pulgar, índice, medio, anular, meñique) dice de qué
// POSICIÓN de conector (0=J3, 1=J4, 2=J5, 3=J6, 4=J7) viene su sensor.  Debe coincidir con dónde enchufaste cada sensor.
//   Normal (sin reflejar):                    {0, 1, 2, 3, 4}
//   Reflejado completo (J3=meñique ... J7=pulgar): {4, 3, 2, 1, 0}
//   Reflejado, con índice en J4 y anular en J6 (el anular queda en el pin directo, J6): {4, 1, 2, 3, 0}
const uint8_t POS_DE_DEDO[NUM_FLEX] = {4, 1, 2, 3, 0};

const int PIN_LED = 2;          // LED que indica "hablar" activo (el LED azul de la placa)
const uint32_t I2C_HZ = 100000;   // 100 kHz: más tolerante a cables largos y contactos flojos (sube a 400000 si todo es estable)
const int SDA_PIN = 21;
const int SCL_PIN = 22;
const int CANAL_ESPNOW = 1;     // las dos ESP32 deben usar el mismo canal

#define TIENE_VIBRADOR 0        // pon 1 si ya conectaste un motor de vibración con su transistor
const int PIN_VIBRADOR = 25;

#define TIENE_DIVISOR_BATERIA 0 // pon 1 si conectaste el divisor 100k + 100k de la batería
const int PIN_BATERIA = 33;     // ADC1 (libre en la PCB; el 39 es el índice)
// ---------------------------------------------

const int MUESTRAS_FLEX = 64;   // lecturas que se promedian por dedo (más = menos ruido)
#define ATENUACION_ADC ADC_11db // con ADS1115 no importa; solo afecta lo que lee el ESP32

const uint32_t PERIODO_MS = 20;       // ciclo base de la tarea de sensores (50 Hz)
const uint32_t DIVISOR_REPOSO = 5;    // en reposo se manda 1 de cada 5 ciclos (10 Hz)

const uint8_t DIR_IMU[2] = {0x68, 0x69};
const uint8_t DIR_ADS = 0x48;
const uint8_t BROADCAST[6] = {0xFF, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF};

// Lo que manda la mano derecha por ESP-NOW (30 bytes)
struct __attribute__((packed)) PaqueteMano {
  uint8_t magia;        // 0xB1
  uint8_t nImu;
  uint16_t seq;
  uint32_t t;
  uint16_t flex[5];
  int16_t imu[6];
};

// Lo que esta ESP32 le manda a la derecha (2 bytes)
struct __attribute__((packed)) PaqueteEstado {
  uint8_t magia;        // 0xB2
  uint8_t activo;
};

// Una lectura de la mano izquierda (viaja por la cola de lecturas)
struct Lectura {
  uint32_t t;
  uint16_t flex[5];
  uint8_t nImu;
  int16_t imu[6];
};

// Una orden que llegó por BLE (viaja por la cola de comandos)
enum TipoComando : uint8_t { CMD_ACT_ON, CMD_ACT_OFF, CMD_VIBRAR };
struct Comando {
  uint8_t tipo;
  int valor;
};

// ---------------- Objetos de FreeRTOS ----------------
const EventBits_t EV_HABLAR = BIT0;      // el modo "hablar" está activo
const EventBits_t EV_CONECTADO = BIT1;   // hay un celular conectado por BLE

EventGroupHandle_t eventos = nullptr;
QueueHandle_t colaLecturas = nullptr;
QueueHandle_t colaComandos = nullptr;
SemaphoreHandle_t mutexSerial = nullptr;
SemaphoreHandle_t mutexDerecha = nullptr;
SemaphoreHandle_t mutexBLE = nullptr;
TimerHandle_t timerVibrador = nullptr;

TaskHandle_t hSensores = nullptr;
TaskHandle_t hEnvio = nullptr;
TaskHandle_t hComandos = nullptr;
TaskHandle_t hMonitor = nullptr;

// ---------------- Estado compartido ----------------
BLEServer* pServer = nullptr;
BLECharacteristic* pSign = nullptr;
BLECharacteristic* pData = nullptr;
BLECharacteristic* pCmd = nullptr;

const char* NOM_PROPIA = MAESTRO_ES_DERECHA ? "DER" : "IZQ";   // etiqueta de esta mano en los avisos
const char* NOM_OTRA = MAESTRO_ES_DERECHA ? "IZQ" : "DER";    // etiqueta de la mano que llega por ESP-NOW

bool hayImu = false;                     // se fija en setup(), antes de crear las tareas
uint8_t dirImu = 0x68;

// NOTA DE NOMBRES: por historia del proyecto, en este archivo "derecha"/"Derecha" (variables derecha, hayDerecha,
// mutexDerecha, tDerecha...) significa "la OTRA mano, la que llega por ESP-NOW" (la esclava, hoy la izquierda).
// Las banderas MAESTRO_ES_DERECHA y POS_DE_DEDO resuelven cuál es cuál al armar el paquete BLE.
PaqueteMano derecha;                     // la mano esclava; protegido por mutexDerecha
bool hayDerecha = false;
unsigned long tDerecha = 0;
volatile uint32_t contDerecha = 0;
volatile bool reiniciarSeq = false;
volatile bool bateriaPronto = false;     // al conectar, manda la batería unos 3 s después

// Estadística del período real de la tarea de sensores (jitter), en microsegundos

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
volatile uint8_t modoVivo = 0;         // 0 = apagado, 1 = texto (/imu), 2 = Serial Plotter (/plot)
volatile bool pedirEscaneo = false;      // la terminal pide un escaneo I2C (lo hace la tarea Sensores)
unsigned long tImuIntento = 0;

struct EstJitter {
  int64_t minimo;
  int64_t maximo;
  int64_t suma;
  uint32_t n;
};
EstJitter jit = {INT64_MAX, 0, 0, 0};
portMUX_TYPE muxJit = portMUX_INITIALIZER_UNLOCKED;

// ----------------------------------------------------------------------
// Utilidades
// ----------------------------------------------------------------------

// Imprime por serial protegido con mutex (lo usan varias tareas y los callbacks)
void imprimir(const char* fmt, ...) {
  char buf[220];
  va_list ap;
  va_start(ap, fmt);
  vsnprintf(buf, sizeof(buf), fmt, ap);
  va_end(ap);
  if (mutexSerial && xSemaphoreTake(mutexSerial, pdMS_TO_TICKS(100)) == pdTRUE) {
    Serial.print(buf);
    xSemaphoreGive(mutexSerial);
  }
}

bool estaActivo() { return (xEventGroupGetBits(eventos) & EV_HABLAR) != 0; }
bool estaConectado() { return (xEventGroupGetBits(eventos) & EV_CONECTADO) != 0; }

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

// ----------------------------------------------------------------------
// ESP-NOW (recibe la mano derecha)
// ----------------------------------------------------------------------

void procesarRecibido(const uint8_t* data, int len) {
  if (len == (int)sizeof(PaqueteMano) && data[0] == 0xB1) {
    // Este callback corre en la tarea de WiFi: nunca debe bloquearse (timeout 0)
    if (xSemaphoreTake(mutexDerecha, 0) == pdTRUE) {
      memcpy(&derecha, data, sizeof(PaqueteMano));
      tDerecha = millis();
      hayDerecha = true;
      contDerecha = contDerecha + 1;
      xSemaphoreGive(mutexDerecha);
    }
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
    imprimir("ERROR: no se pudo iniciar ESP-NOW\n");
    return;
  }
  esp_now_register_recv_cb(onRecibido);
  esp_now_peer_info_t peer;
  memset(&peer, 0, sizeof(peer));
  memcpy(peer.peer_addr, BROADCAST, 6);
  peer.channel = CANAL_ESPNOW;
  peer.encrypt = false;
  peer.ifidx = WIFI_IF_STA;
  if (esp_now_add_peer(&peer) != ESP_OK) imprimir("ERROR: no se pudo agregar el par ESP-NOW\n");
}

void enviarEstadoDerecha() {
  PaqueteEstado e;
  e.magia = 0xB2;
  e.activo = estaActivo() ? 1 : 0;
  esp_now_send(BROADCAST, (uint8_t*)&e, sizeof(e));
}

// ----------------------------------------------------------------------
// BLE
// ----------------------------------------------------------------------

class ServerCallbacks : public BLEServerCallbacks {
  void onConnect(BLEServer* s) {
    reiniciarSeq = true;
    bateriaPronto = true;
    xEventGroupSetBits(eventos, EV_CONECTADO);
    imprimir("Celular conectado\n");
  }
  void onDisconnect(BLEServer* s) {
    xEventGroupClearBits(eventos, EV_CONECTADO | EV_HABLAR);
    digitalWrite(PIN_LED, LOW);
    if (hMonitor) xTaskNotifyGive(hMonitor);   // avisa a la derecha que "hablar" se apagó
    imprimir("Celular desconectado, anunciando de nuevo...\n");
    BLEDevice::startAdvertising();
  }
};

// Las órdenes de la app NO se ejecutan aquí: se encolan y las atiende la tarea Comandos
class CmdCallbacks : public BLECharacteristicCallbacks {
  void onWrite(BLECharacteristic* c) {
    uint8_t* d = c->getData();
    size_t n = c->getLength();
    String s = "";
    for (size_t i = 0; i < n; i++) s += (char)d[i];
    s.trim();
    Comando cm;
    cm.valor = 0;
    if (s == "ACT:1") cm.tipo = CMD_ACT_ON;
    else if (s == "ACT:0") cm.tipo = CMD_ACT_OFF;
    else if (s.startsWith("VIB:")) { cm.tipo = CMD_VIBRAR; cm.valor = s.substring(4).toInt(); }
    else return;
    xQueueSend(colaComandos, &cm, 0);
  }
};

void enviarTexto(const char* txt) {
  if (!estaConectado()) return;
  if (xSemaphoreTake(mutexBLE, pdMS_TO_TICKS(50)) == pdTRUE) {
    pSign->setValue((uint8_t*)txt, strlen(txt));
    pSign->notify();
    xSemaphoreGive(mutexBLE);
  }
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
  imprimir("Bus I2C en reposo: SDA=%s  SCL=%s\n", sda ? "alto" : "BAJO", scl ? "alto" : "BAJO");
  if (!sda || !scl) imprimir("  ATENCION: una linea esta pegada a GND. Apaga y revisa: corto, IMU desplazada o invertida\n");
}

void escanearI2C() {
  imprimir("Escaneo I2C (SDA %d, SCL %d):\n", SDA_PIN, SCL_PIN);
  int n = 0;
  for (uint8_t d = 1; d < 127; d++) {
    Wire.beginTransmission(d);
    if (Wire.endTransmission() == 0) {
      imprimir("  0x%02X%s\n", d, (d == 0x68 || d == 0x69) ? "  (IMU MPU6050)" : (d == 0x48 ? "  (ADS1115)" : ""));
      n++;
    }
  }
  if (n == 0) imprimir("  NADA responde: revisa 3V3, GND, SDA y SCL de J8/J9/J10 (conector flojo o soldadura fria)\n");
}

// Busca y configura la IMU.  Se llama al arrancar y cada ~2 s mientras no haya IMU.
bool buscarImu(bool hablar) {
  for (int k = 0; k < 2; k++) {
    Wire.beginTransmission(DIR_IMU[k]);
    if (Wire.endTransmission() != 0) {
      if (hablar) imprimir("IMU 0x%02X: no detectada\n", DIR_IMU[k]);
      continue;
    }
    Wire.beginTransmission(DIR_IMU[k]); Wire.write(0x6B); Wire.write(0x00); Wire.endTransmission();  // despertar
    delay(50);
    Wire.beginTransmission(DIR_IMU[k]); Wire.write(0x1A); Wire.write(0x03); Wire.endTransmission();  // filtro ~44 Hz
    Wire.beginTransmission(DIR_IMU[k]); Wire.write(0x1B); Wire.write(0x00); Wire.endTransmission();  // ±250 °/s
    Wire.beginTransmission(DIR_IMU[k]); Wire.write(0x1C); Wire.write(0x00); Wire.endTransmission();  // ±2 g
    dirImu = DIR_IMU[k];
    if (hablar) imprimir("IMU 0x%02X: detectada\n", DIR_IMU[k]);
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
      imprimir("[%7.1f s] !! IMU PERDIDA (funcionó %u lecturas; 10 fallos seguidos). La busco de nuevo cada 2 s...\n", millis() / 1000.0, (unsigned)buenas);
      buenas = 0;
    }
  } else if (millis() - tImuIntento > 2000) {
    tImuIntento = millis();
    if (buscarImu(false)) {
      hayImu = true;
      imuRecuperadas = imuRecuperadas + 1;
      imprimir("[%7.1f s] >> IMU RECUPERADA (0x%02X)\n", millis() / 1000.0, dirImu);
    }
  }
}

void iniciarSensoresI2C() {
#if SENSORES_SIMULADOS
  hayImu = true;
  imprimir("Sensores SIMULADOS (no se lee nada real)\n");
  return;
#endif
  escanearI2C();
  hayImu = buscarImu(true);
#if USAR_ADS1115
  Wire.beginTransmission(DIR_ADS);
  imprimir(Wire.endTransmission() == 0 ? "ADS1115 0x48: detectado\n" : "ADS1115 0x48: NO detectado\n");
#endif
}

// Llena una lectura. Si falla la IMU se conserva el último valor (por eso es estática en la tarea).
void leerSensores(Lectura& l) {
  l.t = millis();
  l.nImu = hayImu ? 1 : 0;
#if SENSORES_SIMULADOS
  float t = millis() / 1000.0;
  for (int i = 0; i < NUM_FLEX; i++) l.flex[i] = 2030 + 100 * sin(t * 1.5 + i * 0.8);
  l.imu[0] = (int16_t)(200 * sin(t));
  l.imu[1] = (int16_t)(200 * cos(t));
  l.imu[2] = 16384;
  l.imu[3] = l.imu[4] = l.imu[5] = 0;
#else
#if USAR_ADS1115
  for (int k = 0; k < NUM_FLEX; k++)   // por posición de conector: canal del ADS o pin directo (ver CANAL_ADS)
    l.flex[k] = CANAL_ADS[k] >= 0 ? leerAds(CANAL_ADS[k]) : leerPromedio(PINES_FLEX[k]);
#else
  for (int i = 0; i < NUM_FLEX; i++) l.flex[i] = leerPromedio(PINES_FLEX[i]);
#endif
#if USAR_ADS1115
  {
    static uint8_t malos = 0;
    bool fallo = adsFalloCiclo;
    adsFalloCiclo = false;
    if (fallo) {
      if (++malos >= 3 && adsOk) {
        adsOk = false;
        imprimir("[%7.1f s] !! ADS1115 NO RESPONDE (los dedos del ADS salen en 0: bus I2C caido, revisa SDA/SCL/VDD/GND)\n", millis() / 1000.0);
      }
    } else {
      malos = 0;
      if (!adsOk) {
        adsOk = true;
        imprimir("[%7.1f s] >> ADS1115 RECUPERADO\n", millis() / 1000.0);
      }
    }
  }
#endif
  {   // reordena: el dedo i toma la lectura de la posición de conector POS_DE_DEDO[i]
    uint16_t t[NUM_FLEX];
    for (int i = 0; i < NUM_FLEX; i++) t[i] = l.flex[i];
    for (int i = 0; i < NUM_FLEX; i++) l.flex[i] = t[POS_DE_DEDO[i]];
  }
  registrarSalud(l.flex);
  atenderImu(l.imu);
  for (int k = 0; k < 6; k++) imuUlt[k] = l.imu[k];
  l.nImu = hayImu ? 1 : 0;   // refleja el estado real tras leer
#endif
}

// ----------------------------------------------------------------------
// Paquete BLE de dos manos
// ----------------------------------------------------------------------

void put16(uint8_t* b, int& i, uint16_t v) {
  b[i++] = v & 0xFF;
  b[i++] = (v >> 8) & 0xFF;
}

void put32(uint8_t* b, int& i, uint32_t v) {
  put16(b, i, v & 0xFFFF);
  put16(b, i, (v >> 16) & 0xFFFF);
}

void escribirBloque(uint8_t* b, int& i, uint8_t nImu, const uint16_t* fl, const int16_t* im) {
  b[i++] = nImu;
  for (int f = 0; f < 5; f++) put16(b, i, fl[f]);
  for (int j = 0; j < 6; j++) put16(b, i, nImu ? (uint16_t)im[j] : 0);
}

// Solo la llama la tarea Envio
void enviarPaquete(const Lectura& l) {
  static uint16_t seq = 0;
  static PaqueteMano d;          // última copia buena de la mano derecha
  static bool hay = false;
  static unsigned long td = 0;

  if (reiniciarSeq) { seq = 0; reiniciarSeq = false; }

  // Toma una copia de la mano derecha. Si el mutex está ocupado se queda con la anterior.
  if (xSemaphoreTake(mutexDerecha, pdMS_TO_TICKS(2)) == pdTRUE) {
    memcpy(&d, &derecha, sizeof(PaqueteMano));
    hay = hayDerecha;
    td = tDerecha;
    xSemaphoreGive(mutexDerecha);
  }
  bool derechaFresca = hay && (millis() - td < 150);

  uint16_t fl[5];
  int16_t im[6];

  uint8_t b[54];
  int i = 0;
  b[i++] = 0xA6;
#if MAESTRO_ES_DERECHA
  b[i++] = (estaActivo() ? 1 : 0) | (derechaFresca ? 2 : 0) | 4;   // izquierda = la esclava, derecha = esta
#else
  b[i++] = (estaActivo() ? 1 : 0) | 2 | (derechaFresca ? 4 : 0);   // izquierda = esta, derecha = la esclava
#endif
  put16(b, i, seq++);
  put32(b, i, l.t);

  // Bloque de la OTRA mano (la que llega por ESP-NOW); ceros si no está fresca
  auto bloqueOtra = [&]() {
    if (derechaFresca) {
      for (int f = 0; f < 5; f++) fl[f] = d.flex[f];
      for (int j = 0; j < 6; j++) im[j] = d.imu[j];
      escribirBloque(b, i, d.nImu ? 1 : 0, fl, im);
    } else {
      for (int f = 0; f < 5; f++) fl[f] = 0;
      for (int j = 0; j < 6; j++) im[j] = 0;
      escribirBloque(b, i, 0, fl, im);
    }
  };
#if MAESTRO_ES_DERECHA
  bloqueOtra();                                        // primer bloque = mano izquierda (esclava)
  escribirBloque(b, i, l.nImu, l.flex, l.imu);         // segundo bloque = mano derecha (esta)
#else
  escribirBloque(b, i, l.nImu, l.flex, l.imu);
  bloqueOtra();
#endif

  if (xSemaphoreTake(mutexBLE, pdMS_TO_TICKS(20)) == pdTRUE) {
    pData->setValue(b, i);
    pData->notify();
    xSemaphoreGive(mutexBLE);
  }
}

// ----------------------------------------------------------------------
// Vibración (con temporizador de software) y estado "hablar"
// ----------------------------------------------------------------------

#if TIENE_VIBRADOR
// Corre en la tarea de temporizadores de FreeRTOS: apaga el motor sin bloquear a nadie
void apagarVibrador(TimerHandle_t t) {
  digitalWrite(PIN_VIBRADOR, LOW);
}
#endif

void vibrar(int ms) {
#if TIENE_VIBRADOR
  if (ms <= 0) return;
  digitalWrite(PIN_VIBRADOR, HIGH);
  xTimerChangePeriod(timerVibrador, pdMS_TO_TICKS(ms), 0);   // arranca el temporizador
#endif
}

// Solo la llama la tarea Comandos
void ponerActivo(bool nuevo) {
  if (nuevo == estaActivo()) return;
  if (nuevo) xEventGroupSetBits(eventos, EV_HABLAR);
  else xEventGroupClearBits(eventos, EV_HABLAR);
  digitalWrite(PIN_LED, nuevo ? HIGH : LOW);
  vibrar(nuevo ? 80 : 160);
  imprimir(nuevo ? "Hablar: ACTIVO\n" : "Hablar: inactivo\n");
  if (hMonitor) xTaskNotifyGive(hMonitor);   // despierta a Monitor: avisa a la mano derecha ya
}

// ----------------------------------------------------------------------
// Terminal
// ----------------------------------------------------------------------

// Barra de movimiento: 0..20 símbolos según la velocidad angular (°/s)
static void barra(char* out, const int16_t* im, bool ok) {
  float g = sqrtf((float)im[3] * im[3] + (float)im[4] * im[4] + (float)im[5] * im[5]) / 131.0f;
  int n = ok ? (int)(g / 10.0f) : 0;
  if (n > 20) n = 20;
  for (int i = 0; i < 20; i++) out[i] = i < n ? '#' : '.';
  out[20] = 0;
}

// Estado de la IMU derecha (llega por ESP-NOW). Devuelve true si está presente y fresca.
static bool leerDerecha(int16_t* ri) {
  bool der = false;
  memset(ri, 0, 6 * sizeof(int16_t));
  if (xSemaphoreTake(mutexDerecha, pdMS_TO_TICKS(2)) == pdTRUE) {
    if (hayDerecha && millis() - tDerecha < 500 && derecha.nImu) { der = true; for (int k = 0; k < 6; k++) ri[k] = derecha.imu[k]; }
    xSemaphoreGive(mutexDerecha);
  }
  return der;
}

// Avisa SOLO cuando la IMU derecha aparece o desaparece (siempre activo)
void vigilarDerecha() {
  static int estado = -1;          // -1 = aún no sé, 0 = no, 1 = sí
  static unsigned long tCambio = 0;
  int16_t ri[6];
  int ahora = leerDerecha(ri) ? 1 : 0;
  if (ahora != estado) {
    if (estado == -1 && ahora == 0) { estado = 0; tCambio = millis(); return; }   // al arrancar no avisa "perdida"
    if (millis() - tCambio < 1500 && estado != -1) return;                         // filtra parpadeos de 1 paquete
    estado = ahora;
    tCambio = millis();
    imprimir(ahora ? "[%7.1f s] >> %s: IMU llegando\n" : "[%7.1f s] !! %s: IMU NO llega (sin paquetes o IMU perdida)\n", millis() / 1000.0, NOM_OTRA);
  }
}

// /imu: muestra las dos IMU y solo imprime cuando algo CAMBIA (estado o movimiento).
// /plot: formato del Serial Plotter (aceleración en g).
void mostrarVivo() {
  int16_t li[6], ri[6];
  for (int k = 0; k < 6; k++) li[k] = imuUlt[k];
  bool der = leerDerecha(ri);
  if (modoVivo == 2) {
    imprimir("%s_ax:%.2f,%s_ay:%.2f,%s_az:%.2f,%s_ax:%.2f,%s_ay:%.2f,%s_az:%.2f\n",
             NOM_PROPIA, li[0] / 16384.0, NOM_PROPIA, li[1] / 16384.0, NOM_PROPIA, li[2] / 16384.0,
             NOM_OTRA, ri[0] / 16384.0, NOM_OTRA, ri[1] / 16384.0, NOM_OTRA, ri[2] / 16384.0);
    return;
  }
  static char ultimo[120] = "";
  char bi[21], bd[21], linea[120];
  barra(bi, li, hayImu);
  barra(bd, ri, der);
  snprintf(linea, sizeof(linea), "%s %s [%s] | %s %s [%s]", NOM_PROPIA, hayImu ? "OK" : "--", bi, NOM_OTRA, der ? "OK" : "--", bd);
  if (strcmp(linea, ultimo) != 0) {
    strcpy(ultimo, linea);
    imprimir("[%7.1f s] %s\n", millis() / 1000.0, linea);
  }
}

void imprimirAyuda() {
  imprimir("\n=== Escribir desde la terminal ===\n");
  imprimir("Lo que escribas (con Enter) se manda a la app como si lo dijera el guante.\n");
  imprimir("  HOLA MUNDO        se muestra y se dice en voz alta\n");
  imprimir("  H  O  L  A  SPACE letras sueltas; SPACE junta y dice la palabra\n");
  imprimir("  CANCEL            corta la voz\n");
  imprimir("  CORRECT           la siguiente palabra ira con 'quise decir'\n");
  imprimir("  BAT:85            muestra 85%% de bateria\n");
  imprimir("Comandos locales: /on  /off (modo hablar)   /ayuda\n");
  imprimir("Prueba:           /test (manda HOLA a la app sin necesitar el modo hablar)\n");
  imprimir("En vivo:          /imu (solo muestra cambios de ambas IMU)  /plot (Serial Plotter)  /stop (apaga el modo en vivo)\n");
  imprimir("Diagnostico:      /diag (valores crudos de los dedos ahora)   /i2c (escanea el bus I2C)\n");
  imprimir("El texto solo se manda con el modo hablar activo.\n");
  imprimir("Usa el Monitor Serie a 115200 con 'Nueva linea' seleccionado.\n");
}

void procesarLinea(String s) {
  s.trim();
  if (s.length() == 0) return;
  if (s == "/on") { ponerActivo(true); return; }
  if (s == "/off") { ponerActivo(false); return; }
  if (s == "/ayuda") { imprimirAyuda(); return; }
  if (s == "/imu") { modoVivo = 1; return; }
  if (s == "/plot") { modoVivo = 2; return; }
  if (s == "/stop") { modoVivo = 0; imprimir("Modo en vivo apagado\n"); return; }
  if (s == "/i2c") { pedirEscaneo = true; return; }   // lo ejecuta la tarea Sensores (dueña del bus I2C)
  if (s == "/diag") {
    imprimir("Dedos (ultimo valor crudo):\n");
    for (int i = 0; i < NUM_FLEX; i++) {
      uint16_t v = fUltimo[i];
      imprimir("  %-8s %5u%s\n", NOMBRE_DEDO[i], (unsigned)v,
               v <= umbralTierra(i) ? "  <-- a GND" : (v >= umbralAbierto(i) ? "  <-- ABIERTO" : ""));
    }
    imprimir("IMU: %s  acel %d %d %d  giro %d %d %d\n", hayImu ? "OK" : "NO RESPONDE (usa /i2c)",
             imuUlt[0], imuUlt[1], imuUlt[2], imuUlt[3], imuUlt[4], imuUlt[5]);
    return;
  }
  if (s == "/test") {      // prueba de comunicacion: manda "HOLA" a la app sin exigir el modo hablar
    if (!estaConectado()) { imprimir("No hay celular conectado: abre la app y toca Iniciar guante.\n"); return; }
    enviarTexto("HOLA\n");
    imprimir("Enviado a la app: HOLA\n");
    return;
  }
  if (!estaConectado()) {
    imprimir("No hay celular conectado: abre la app y toca Iniciar guante.\n");
    return;
  }
  if (!estaActivo()) {
    imprimir("El modo 'hablar' esta apagado. Activalo desde la app o con /on para mandar texto.\n");
    return;
  }
  s += "\n";
  enviarTexto(s.c_str());
  imprimir("Enviado a la app: %s", s.c_str());
}

void atenderSerial(String& linea) {
  while (Serial.available()) {
    char c = Serial.read();
    if (c == '\n' || c == '\r') {
      procesarLinea(linea);
      linea = "";
    } else if (linea.length() < 100) {
      linea += c;
    }
  }
}

// ======================================================================
// TAREAS
// ======================================================================

// ---- Sensores: período fijo de 20 ms con vTaskDelayUntil ----
void tareaSensores(void* arg) {
  TickType_t despertar = xTaskGetTickCount();
  const TickType_t periodo = pdMS_TO_TICKS(PERIODO_MS);
  uint32_t ciclo = 0;
  int64_t ultimo = esp_timer_get_time();
  Lectura l;
  memset(&l, 0, sizeof(l));

  for (;;) {
    vTaskDelayUntil(&despertar, periodo);

    int64_t ahora = esp_timer_get_time();
    registrarJitter(ahora - ultimo);
    ultimo = ahora;
    ciclo++;

    if (pedirEscaneo) { pedirEscaneo = false; escanearI2C(); }
    EventBits_t b = xEventGroupGetBits(eventos);
    if (!(b & EV_CONECTADO)) {                                  // sin celular no se manda nada,
      if ((ciclo % DIVISOR_REPOSO) == 0) leerSensores(l);       // pero se sigue leyendo para el diagnostico
      continue;
    }
    if (!(b & EV_HABLAR) && (ciclo % DIVISOR_REPOSO) != 0) continue;   // reposo: 10 Hz

    leerSensores(l);

    // Si la cola está llena (Envio se atrasó) se descarta la lectura MÁS VIEJA
    if (xQueueSend(colaLecturas, &l, 0) != pdTRUE) {
      Lectura vieja;
      xQueueReceive(colaLecturas, &vieja, 0);
      xQueueSend(colaLecturas, &l, 0);
    }
  }
}

// ---- Envio: cola de lecturas -> paquete BLE ----
void tareaEnvio(void* arg) {
  Lectura l;
  for (;;) {
    if (xQueueReceive(colaLecturas, &l, pdMS_TO_TICKS(500)) != pdTRUE) continue;
    if (!estaConectado()) continue;
    enviarPaquete(l);
  }
}

// ---- Comandos: cola de comandos BLE + terminal serial ----
void tareaComandos(void* arg) {
  String linea = "";
  Comando c;
  for (;;) {
    // Espera hasta 20 ms un comando; después revisa el serial (así la terminal responde rápido)
    if (xQueueReceive(colaComandos, &c, pdMS_TO_TICKS(20)) == pdTRUE) {
      switch (c.tipo) {
        case CMD_ACT_ON:  ponerActivo(true); break;
        case CMD_ACT_OFF: ponerActivo(false); break;
        case CMD_VIBRAR:  vibrar(c.valor); break;
      }
    }
    atenderSerial(linea);
    static unsigned long tVivo = 0;
    if (modoVivo && millis() - tVivo >= 100) { tVivo = millis(); mostrarVivo(); }
    static unsigned long tVig = 0;
    if (millis() - tVig >= 200) { tVig = millis(); vigilarDerecha(); }
  }
}

// ---- Monitor: estado a la derecha, batería e informe ----
void tareaMonitor(void* arg) {
  unsigned long tInforme = millis();
#if TIENE_DIVISOR_BATERIA
  unsigned long tBateria = millis() - 17000;   // la primera lectura sale unos 3 s después
#endif

  for (;;) {
    // Se despierta con una notificación (cambió "hablar") o, como máximo, cada 1 s
    ulTaskNotifyTake(pdTRUE, pdMS_TO_TICKS(1000));
    enviarEstadoDerecha();

    unsigned long ahora = millis();

    if (ahora - tInforme >= 3000) {
      tInforme = ahora;
      if (!modoVivo) {     // con /imu o /plot activos se omite el informe para no ensuciar la gráfica
      uint32_t n = contDerecha;
      contDerecha = 0;
      EstJitter j = tomarJitter();
      imprimir("Mano %s (esclava): %s (%u paquetes en 3 s)\n", NOM_OTRA, n > 0 ? "llegando" : "SIN DATOS", (unsigned)n);
      if (j.n > 0) {
        imprimir("Muestreo (objetivo %lu us): medio %lld, min %lld, max %lld us\n",
                 (unsigned long)(PERIODO_MS * 1000), (long long)(j.suma / j.n),
                 (long long)j.minimo, (long long)j.maximo);
      }
      imprimir("Dedos (crudo min..max en 3 s):\n");
      for (int i = 0; i < NUM_FLEX; i++) {
        uint16_t mn = fMin[i], mx = fMax[i];
        fMin[i] = 0xFFFF; fMax[i] = 0;
        if (mn > mx) { imprimir("  %-8s sin lecturas\n", NOMBRE_DEDO[i]); continue; }
        bool tierra = mn <= umbralTierra(i), abierto = mx >= umbralAbierto(i);
        const char* est = (tierra && abierto) ? "  <-- INTERMITENTE (falso contacto: revisa 3V3 / resistencia 22k / conector)"
                          : tierra ? "  <-- a GND: se perdio el 3V3 o la resistencia"
                          : abierto ? "  <-- ABIERTO: sensor o cable desconectado" : "";
        imprimir("  %-8s %5u..%5u%s\n", NOMBRE_DEDO[i], (unsigned)mn, (unsigned)mx, est);
      }
      imprimir("IMU: %s  (perdida %u veces, recuperada %u)  acel %d %d %d  giro %d %d %d\n", hayImu ? "OK" : "NO RESPONDE",
             (unsigned)imuPerdidas, (unsigned)imuRecuperadas,
             imuUlt[0], imuUlt[1], imuUlt[2], imuUlt[3], imuUlt[4], imuUlt[5]);
      imprimir("Memoria libre de pila (bytes): sensores %u, envio %u, comandos %u, monitor %u\n",
               (unsigned)uxTaskGetStackHighWaterMark(hSensores), (unsigned)uxTaskGetStackHighWaterMark(hEnvio),
               (unsigned)uxTaskGetStackHighWaterMark(hComandos), (unsigned)uxTaskGetStackHighWaterMark(NULL));
      }
    }

#if TIENE_DIVISOR_BATERIA
    if (bateriaPronto) { bateriaPronto = false; tBateria = ahora - 17000; }
    if (estaConectado() && ahora - tBateria > 20000) {
      tBateria = ahora;
      int mv = analogReadMilliVolts(PIN_BATERIA) * 2;  // el divisor 100k + 100k la reduce a la mitad
      int pct = constrain(map(mv, 3300, 4200, 0, 100), 0, 100);
      char txt[16];
      snprintf(txt, sizeof(txt), "BAT:%d\n", pct);
      enviarTexto(txt);
    }
#endif
  }
}

// ======================================================================

void setup() {
  Serial.begin(115200);

  // Primero los objetos de FreeRTOS: imprimir() y los callbacks los necesitan
  mutexSerial = xSemaphoreCreateMutex();
  mutexDerecha = xSemaphoreCreateMutex();
  mutexBLE = xSemaphoreCreateMutex();
  eventos = xEventGroupCreate();
  colaLecturas = xQueueCreate(4, sizeof(Lectura));
  colaComandos = xQueueCreate(8, sizeof(Comando));
#if TIENE_VIBRADOR
  timerVibrador = xTimerCreate("vibrador", pdMS_TO_TICKS(100), pdFALSE, nullptr, apagarVibrador);
#endif

  analogReadResolution(12);
  analogSetAttenuation(ATENUACION_ADC);

  pinMode(PIN_LED, OUTPUT);
  digitalWrite(PIN_LED, LOW);
#if TIENE_VIBRADOR
  pinMode(PIN_VIBRADOR, OUTPUT);
  digitalWrite(PIN_VIBRADOR, LOW);
#endif

  revisarBusI2C();
  Wire.begin(SDA_PIN, SCL_PIN);
  Wire.setClock(I2C_HZ);
  Wire.setTimeOut(20);   // si un dispositivo no contesta, no bloquea la tarea
  iniciarSensoresI2C();

  iniciarEspNow();

  BLEDevice::init(DEVICE_NAME);
  BLEDevice::setMTU(185);  // para que quepa el paquete de 54 bytes
  pServer = BLEDevice::createServer();
  pServer->setCallbacks(new ServerCallbacks());

  BLEService* service = pServer->createService(SERVICE_UUID);

  pSign = service->createCharacteristic(
    CHAR_SIGN_UUID, BLECharacteristic::PROPERTY_READ | BLECharacteristic::PROPERTY_NOTIFY);
  pSign->addDescriptor(new BLE2902());

  pData = service->createCharacteristic(CHAR_DATA_UUID, BLECharacteristic::PROPERTY_NOTIFY);
  pData->addDescriptor(new BLE2902());

  pCmd = service->createCharacteristic(
    CHAR_CMD_UUID, BLECharacteristic::PROPERTY_WRITE | BLECharacteristic::PROPERTY_WRITE_NR);
  pCmd->setCallbacks(new CmdCallbacks());

  service->start();

  BLEAdvertising* adv = BLEDevice::getAdvertising();
  adv->addServiceUUID(SERVICE_UUID);
  adv->setScanResponse(true);
  BLEDevice::startAdvertising();

  imprimir("MAC de esta ESP32 (maestra): %s\n", WiFi.macAddress().c_str());
  imprimir("Esta ESP32 va en la mano %s (la esclava en la %s). Orden de conectores por dedo: %d %d %d %d %d\n", NOM_PROPIA, NOM_OTRA,
           POS_DE_DEDO[0], POS_DE_DEDO[1], POS_DE_DEDO[2], POS_DE_DEDO[3], POS_DE_DEDO[4]);
  imprimir("Anunciando como GuanteSenas. Abre la app y toca Iniciar guante.\n");
  imprimirAyuda();

  // Núcleo 0: pila WiFi/Bluetooth.  Núcleo 1: lectura de sensores, sin interferencias.
  xTaskCreatePinnedToCore(tareaSensores, "sensores", 4096, nullptr, 4, &hSensores, 1);
  xTaskCreatePinnedToCore(tareaEnvio, "envio", 4096, nullptr, 3, &hEnvio, 0);
  xTaskCreatePinnedToCore(tareaComandos, "comandos", 4096, nullptr, 2, &hComandos, 1);
  xTaskCreatePinnedToCore(tareaMonitor, "monitor", 4096, nullptr, 1, &hMonitor, 1);
}

// loop() ya no hace nada: todo el trabajo está en las tareas
void loop() {
  vTaskDelay(pdMS_TO_TICKS(1000));
}
