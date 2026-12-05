// Guante Traductor - Calibración y prueba de sensores flex
//
// Circuito por dedo: 3.3V -> sensor flex -> pin ADC -> resistencia fija -> GND
// (cambia la posición si tu divisor es al revés; el código funciona igual)
// Pon un capacitor de 100 nF (104) entre cada pin ADC y GND, lo más cerca del ESP32.
//
// Pines ADC1 (los únicos fiables): 32, 33, 34, 35, 36, 39
//
// COMANDOS (escríbelos en el Monitor Serie a 115200 y presiona Enter):
//   a = guardar posición ABIERTA (mano abierta, dedo estirado)
//   c = guardar posición CERRADA (puño, dedo doblado)
//   s = guardar la calibración en la memoria (sobrevive al apagado)
//   m = alternar la salida: valores en cuentas <-> porcentaje de doblez
//   r = medir el ruido con el sensor QUIETO (útil para comparar antes/después de un cambio)
//
// Para ver la gráfica abre Herramientas -> Trazador serie (Serial Plotter).
// Si el IDE no deja tener Monitor y Trazador abiertos a la vez, calibra en el Monitor
// y luego cambia al Trazador.

#include <Preferences.h>

#define USAR_KALMAN 0   // 0 = suavizado exponencial (EMA), 1 = filtro de Kalman 1D

const int NUM = 1;               // pon 5 cuando armes los 5 dedos
const int pines[NUM] = {32};     // ejemplo con 5 dedos: {32, 33, 34, 35, 36}

const int MUESTRAS = 16;         // lecturas que se promedian en cada ciclo
const float ALFA = 0.20;         // EMA: más bajo = más suave pero más lento

int abierto[NUM];
int cerrado[NUM];
float suave[NUM];
bool modoPorcentaje = false;
Preferences prefs;

// Kalman 1D. q = cuánto puede cambiar la señal de verdad, r = cuánto ruido tiene la lectura.
// Si responde lento sube q; si sigue muy ruidoso sube r.
struct Kalman {
  float x = 0;
  float p = 1;
  float q = 2;
  float r = 100;
  bool iniciado = false;
  float actualizar(float z) {
    if (!iniciado) { x = z; iniciado = true; }
    p += q;
    float k = p / (p + r);
    x += k * (z - x);
    p *= (1 - k);
    return x;
  }
};
Kalman kal[NUM];

int leerPromedio(int pin) {
  long suma = 0;
  for (int i = 0; i < MUESTRAS; i++) suma += analogRead(pin);
  return suma / MUESTRAS;
}

float porcentaje(int i) {
  float rango = (float)(cerrado[i] - abierto[i]);
  if (fabs(rango) < 1) return 0;
  float p = (suave[i] - abierto[i]) * 100.0 / rango;
  return constrain(p, 0, 100);
}

void cargarCalibracion() {
  prefs.begin("flex", false);
  for (int i = 0; i < NUM; i++) {
    char k[8];
    snprintf(k, sizeof(k), "a%d", i);
    abierto[i] = prefs.getInt(k, 2550);
    snprintf(k, sizeof(k), "c%d", i);
    cerrado[i] = prefs.getInt(k, 2850);
  }
  prefs.end();
}

void guardarCalibracion() {
  prefs.begin("flex", false);
  for (int i = 0; i < NUM; i++) {
    char k[8];
    snprintf(k, sizeof(k), "a%d", i);
    prefs.putInt(k, abierto[i]);
    snprintf(k, sizeof(k), "c%d", i);
    prefs.putInt(k, cerrado[i]);
  }
  prefs.end();
  Serial.println("Calibración guardada en la memoria.");
}

void mostrarCalibracion() {
  for (int i = 0; i < NUM; i++) {
    Serial.printf("Dedo %d: abierto = %d, cerrado = %d, rango = %d cuentas\n",
                  i, abierto[i], cerrado[i], abs(cerrado[i] - abierto[i]));
  }
}

void capturar(int destino[]) {
  Serial.println("Mantén la posición quieta 2 segundos...");
  double acum[NUM];
  for (int i = 0; i < NUM; i++) acum[i] = 0;
  int n = 0;
  unsigned long t0 = millis();
  while (millis() - t0 < 2000) {
    for (int i = 0; i < NUM; i++) acum[i] += leerPromedio(pines[i]);
    n++;
    delay(10);
  }
  for (int i = 0; i < NUM; i++) destino[i] = (int)(acum[i] / n);
  Serial.println("Listo.");
  mostrarCalibracion();
}

void medirRuido() {
  Serial.println("Midiendo ruido durante 3 s. No muevas el sensor...");
  int mn[NUM];
  int mx[NUM];
  for (int i = 0; i < NUM; i++) { mn[i] = 4095; mx[i] = 0; }
  unsigned long t0 = millis();
  while (millis() - t0 < 3000) {
    for (int i = 0; i < NUM; i++) {
      int v = leerPromedio(pines[i]);
      if (v < mn[i]) mn[i] = v;
      if (v > mx[i]) mx[i] = v;
    }
    delay(10);
  }
  for (int i = 0; i < NUM; i++) {
    int ruido = mx[i] - mn[i];
    int rango = abs(cerrado[i] - abierto[i]);
    Serial.printf("Dedo %d: ruido pico a pico = %d cuentas (min %d, max %d)", i, ruido, mn[i], mx[i]);
    if (rango > 0) Serial.printf(" = %d%% del rango de calibración", ruido * 100 / rango);
    Serial.println();
  }
}

void ayuda() {
  Serial.println();
  Serial.println("Comandos: a=abierta  c=cerrada  s=guardar  m=cuentas/porcentaje  r=medir ruido");
  mostrarCalibracion();
}

void comando(char c) {
  switch (c) {
    case 'a': capturar(abierto); break;
    case 'c': capturar(cerrado); break;
    case 's': guardarCalibracion(); break;
    case 'm': modoPorcentaje = !modoPorcentaje; break;
    case 'r': medirRuido(); break;
    case 'h': ayuda(); break;
    default: break;
  }
}

void setup() {
  Serial.begin(115200);
  analogReadResolution(12);
  analogSetAttenuation(ADC_11db);
  cargarCalibracion();
  for (int i = 0; i < NUM; i++) {
    suave[i] = leerPromedio(pines[i]);
    kal[i].x = suave[i];
    kal[i].iniciado = true;
  }
  ayuda();
}

void loop() {
  while (Serial.available()) comando(Serial.read());

  for (int i = 0; i < NUM; i++) {
    int crudo = leerPromedio(pines[i]);
#if USAR_KALMAN
    suave[i] = kal[i].actualizar(crudo);
#else
    suave[i] = ALFA * crudo + (1.0 - ALFA) * suave[i];
#endif

    // Formato "etiqueta:valor" para el Trazador serie
    Serial.print("Dedo");
    Serial.print(i);
    if (modoPorcentaje) {
      Serial.print("_pct:");
      Serial.print(porcentaje(i), 0);
    } else {
      Serial.print("_crudo:");
      Serial.print(crudo);
      Serial.print(",Dedo");
      Serial.print(i);
      Serial.print("_suave:");
      Serial.print(suave[i], 0);
    }
    Serial.print(i < NUM - 1 ? "," : "\n");
  }
  delay(20);
}
