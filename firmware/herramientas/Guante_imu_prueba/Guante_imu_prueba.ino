// Guante Traductor - Prueba de 2 IMU (MPU6050 / GY-521) por I2C
// No necesita librerías externas.
//
// Conexión de cada módulo GY-521:
//   VCC -> 3V3     GND -> GND     SCL -> GPIO 22     SDA -> GPIO 21
//   AD0 -> GND en la IMU1 (dirección 0x68)
//   AD0 -> 3V3 en la IMU2 (dirección 0x69)
//   (XDA, XCL e INT se dejan sin conectar)
//
// Qué calcula por cada IMU:
//   Roll y Pitch (grados): inclinación de la mano. Sirve para saber si la palma
//                          apunta arriba, abajo o de lado.
//   Mov: qué tan rápido se mueve (magnitud del giroscopio, grados/segundo).
//        Sirve para saber si la mano está quieta o en movimiento.
//
// Nota: el MPU6050 no tiene magnetómetro, así que NO mide hacia dónde apunta
// (yaw/rumbo): se desvía con el tiempo. Por eso solo se usan roll, pitch y movimiento.
//
// Comandos (Monitor Serie, 115200): z = recalibrar giroscopio (deja el guante quieto)
// Abre el Trazador serie para ver las gráficas.

#include <Wire.h>

const int SDA_PIN = 21;
const int SCL_PIN = 22;
const uint32_t I2C_HZ = 400000;      // si hay errores con cables largos, baja a 100000

const int NUM_IMU = 2;
const uint8_t DIRECCION[NUM_IMU] = {0x68, 0x69};

bool presente[NUM_IMU];
float roll[NUM_IMU];
float pitch[NUM_IMU];
float movimiento[NUM_IMU];
float sesgoGx[NUM_IMU];
float sesgoGy[NUM_IMU];
float sesgoGz[NUM_IMU];

const float ALFA_COMPLEMENTARIO = 0.96;   // cuánto se confía en el giroscopio vs el acelerómetro
const float RAD_A_GRADOS = 57.2957795f;

unsigned long tAnterior = 0;

bool escribirRegistro(uint8_t dir, uint8_t reg, uint8_t valor) {
  Wire.beginTransmission(dir);
  Wire.write(reg);
  Wire.write(valor);
  return Wire.endTransmission() == 0;
}

int leerRegistro(uint8_t dir, uint8_t reg) {
  Wire.beginTransmission(dir);
  Wire.write(reg);
  if (Wire.endTransmission(false) != 0) return -1;
  if (Wire.requestFrom(dir, (uint8_t)1) != 1) return -1;
  return Wire.read();
}

// Lee acelerómetro (en g) y giroscopio (en grados/segundo)
bool leerIMU(uint8_t dir, float &ax, float &ay, float &az, float &gx, float &gy, float &gz) {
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
  ax = v[0] / 16384.0f;   // rango ±2 g
  ay = v[1] / 16384.0f;
  az = v[2] / 16384.0f;
  // v[3] es la temperatura, no se usa
  gx = v[4] / 131.0f;     // rango ±250 °/s
  gy = v[5] / 131.0f;
  gz = v[6] / 131.0f;
  return true;
}

void calibrarGiroscopio() {
  Serial.println("Calibrando giroscopio: deja el guante QUIETO 2 segundos...");
  for (int k = 0; k < NUM_IMU; k++) {
    if (!presente[k]) continue;
    double sx = 0, sy = 0, sz = 0;
    int n = 0;
    unsigned long t0 = millis();
    while (millis() - t0 < 2000) {
      float ax, ay, az, gx, gy, gz;
      if (leerIMU(DIRECCION[k], ax, ay, az, gx, gy, gz)) {
        sx += gx;
        sy += gy;
        sz += gz;
        n++;
      }
      delay(5);
    }
    if (n > 0) {
      sesgoGx[k] = sx / n;
      sesgoGy[k] = sy / n;
      sesgoGz[k] = sz / n;
    }
  }
  Serial.println("Listo.");
}

void iniciarIMU(int k) {
  uint8_t dir = DIRECCION[k];
  Wire.beginTransmission(dir);
  presente[k] = (Wire.endTransmission() == 0);
  if (!presente[k]) {
    Serial.printf("IMU%d (0x%02X): NO detectada. Revisa cables, 3V3, GND y el pin AD0.\n", k + 1, dir);
    return;
  }
  escribirRegistro(dir, 0x6B, 0x00);   // despertar (sale del modo de bajo consumo)
  delay(50);
  escribirRegistro(dir, 0x1A, 0x03);   // filtro interno ~44 Hz (reduce ruido)
  escribirRegistro(dir, 0x1B, 0x00);   // giroscopio ±250 °/s
  escribirRegistro(dir, 0x1C, 0x00);   // acelerómetro ±2 g
  int quien = leerRegistro(dir, 0x75);
  Serial.printf("IMU%d (0x%02X): detectada, WHO_AM_I = 0x%02X\n", k + 1, dir, quien);
  // 0x68 = MPU6050. Si sale 0x70 o 0x72 es un clon MPU6500/9250: funciona igual.
}

void setup() {
  Serial.begin(115200);
  Wire.begin(SDA_PIN, SCL_PIN);
  Wire.setClock(I2C_HZ);
  delay(100);

  for (int k = 0; k < NUM_IMU; k++) iniciarIMU(k);
  calibrarGiroscopio();

  // Valor inicial de roll y pitch con el acelerómetro
  for (int k = 0; k < NUM_IMU; k++) {
    if (!presente[k]) continue;
    float ax, ay, az, gx, gy, gz;
    if (leerIMU(DIRECCION[k], ax, ay, az, gx, gy, gz)) {
      roll[k] = atan2f(ay, az) * RAD_A_GRADOS;
      pitch[k] = atan2f(-ax, sqrtf(ay * ay + az * az)) * RAD_A_GRADOS;
    }
  }
  tAnterior = millis();
}

void loop() {
  while (Serial.available()) {
    char c = Serial.read();
    if (c == 'z' || c == 'Z') calibrarGiroscopio();
  }

  unsigned long ahora = millis();
  float dt = (ahora - tAnterior) / 1000.0f;
  tAnterior = ahora;
  if (dt <= 0 || dt > 0.5f) dt = 0.01f;

  bool primero = true;
  for (int k = 0; k < NUM_IMU; k++) {
    if (!presente[k]) continue;
    float ax, ay, az, gx, gy, gz;
    if (!leerIMU(DIRECCION[k], ax, ay, az, gx, gy, gz)) continue;

    gx -= sesgoGx[k];
    gy -= sesgoGy[k];
    gz -= sesgoGz[k];

    // Ángulos según el acelerómetro (confiables en reposo, ruidosos en movimiento)
    float rollAcc = atan2f(ay, az) * RAD_A_GRADOS;
    float pitchAcc = atan2f(-ax, sqrtf(ay * ay + az * az)) * RAD_A_GRADOS;

    // Filtro complementario: giroscopio para lo rápido, acelerómetro para corregir la deriva
    roll[k] = ALFA_COMPLEMENTARIO * (roll[k] + gx * dt) + (1.0f - ALFA_COMPLEMENTARIO) * rollAcc;
    pitch[k] = ALFA_COMPLEMENTARIO * (pitch[k] + gy * dt) + (1.0f - ALFA_COMPLEMENTARIO) * pitchAcc;

    float mov = sqrtf(gx * gx + gy * gy + gz * gz);
    movimiento[k] = 0.3f * mov + 0.7f * movimiento[k];

    if (!primero) Serial.print(",");
    Serial.printf("Roll%d:%.0f,Pitch%d:%.0f,Mov%d:%.0f", k + 1, roll[k], k + 1, pitch[k], k + 1, movimiento[k]);
    primero = false;
  }
  if (!primero) Serial.println();

  delay(10);
}
