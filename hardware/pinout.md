# Pines y conectores

Referencia rápida. Explicación completa en [docs/02-hardware.md](../docs/02-hardware.md).

## ESP32

| Función | GPIO | Notas |
|---|:-:|---|
| I²C SDA | 21 | IMU y ADS1115, 100 kHz |
| I²C SCL | 22 | |
| Dedo directo (conector J6, anular) | 35 | ADC1, 12 bits |
| Pines analógicos de la PCB (todos ADC1) | 36 (VP), 39 (VN), 34, 35, 32 | ADC2 no se usa: no funciona con Wi-Fi |
| LED de estado | 2 | LED azul de la placa |
| UART | 1 (TX), 3 (RX) | Monitor Serie a 115200 |
| Vibrador (opcional, no usado) | 25 | Con transistor |
| Divisor de batería (opcional, no usado) | 33 | 100 kΩ + 100 kΩ |

## Dirección I²C

| Dispositivo | Dirección |
|---|:-:|
| MPU6050 (J8) | `0x68` (AD0 a GND) |
| MPU6050 (J9, alternativa) | `0x69` (AD0 a 3V3) |
| ADS1115 | `0x48` (ADDR a GND) |

Interrupciones de la IMU en la PCB: INT IMU1 → GPIO 27, INT IMU2 → GPIO 26 (el firmware no las usa).

## Conectores de la PCB Rev B

| Ref. | Función |
|---|---|
| J1, J2 | Sockets de la ESP32 |
| J3 a J7 | Cinco sensores flex (3V3, señal, GND) |
| J8, J9 | IMU `0x68` y `0x69` |
| J10 | I²C auxiliar (ADS1115) |
| J11 | UART (GND, TX, RX) |
| J12 a J17 | Batería y alimentación (no se usan) |
| J18 | USB |

## Dedos y conectores

| Conector | Mano izquierda | Mano derecha (reflejada) | Entrada |
|:-:|---|---|---|
| J3 | Pulgar | Meñique | ADS1115 A0 |
| J4 | Índice | Índice | ADS1115 A1 |
| J5 | Medio | Medio | ADS1115 A2 |
| J6 | Anular | Anular | GPIO 35 (directo) |
| J7 | Meñique | Pulgar | ADS1115 A3 |

Firmware:

```cpp
const int8_t  CANAL_ADS[5]   = {0, 1, 2, -1, 3};   // por conector: canal del ADS o -1 = directo
const uint8_t POS_DE_DEDO[5] = {0, 1, 2, 3, 4};    // izquierda  (derecha: {4, 1, 2, 3, 0})
```

> En la mano izquierda, con la bandera de prueba `PULGAR_DIRECTO 1`, el pulgar (J3) se lee directo del GPIO 36 en lugar de A0. Ver [docs/13](../docs/13-problemas-y-soluciones.md#1--el-pulgar-del-guante-izquierdo-no-se-leía).
