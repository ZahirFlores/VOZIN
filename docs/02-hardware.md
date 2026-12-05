# 02 · Hardware

[← 01 · Visión general](01-vision-general.md) · Siguiente: [03 · Firmware](03-firmware.md)

Los dos guantes llevan el mismo hardware. Esta guía describe **una mano**; se repite para la otra. La lista de materiales completa está en [`../hardware/BOM.csv`](../hardware/BOM.csv) y la tabla de pines en [`../hardware/pinout.md`](../hardware/pinout.md).

## Componentes por mano

| Pieza | Cantidad | Para qué |
|---|:-:|---|
| ESP32 DevKit de 30 pines (ESP-WROOM-32) | 1 | Cerebro del guante |
| Sensor flex | 5 | Un sensor por dedo |
| Resistencia de 22 kΩ | 5 | Divisor de voltaje de cada dedo |
| IMU MPU6050 (módulo GY-521) | 1 | Acelerómetro y giroscopio de la mano |
| ADS1115 (módulo) | 1 | ADC externo de 16 bits para cuatro dedos |
| PCB propia (KiCad, Rev B) | 1 | Une todo |
| Guante de tela | 1 | Base mecánica |

## Cómo se lee un dedo

El sensor flex es una resistencia que **cambia de valor al doblarse**. Con una resistencia fija de 22 kΩ forma un divisor de voltaje:

```text
3V3 ──[ 22 kΩ ]──●──[ sensor flex ]── GND
                 │
                 └── señal → ADS1115 (A0..A3) o pin del ESP32
```

El voltaje de la señal cambia con el doblez y un ADC lo convierte en un número.

<p align="center"><img src="img/divisor_protoboard.png" alt="Divisor de voltaje de un sensor flex armado en protoboard con una resistencia" width="55%"/><br/><sub>Prueba del divisor en protoboard antes de pasar a la PCB: sensor flex + resistencia de 22 kΩ.</sub></p>

### Por qué un ADS1115 además del ADC del ESP32

| | ADC del ESP32 | ADS1115 |
|---|---|---|
| Resolución | 12 bits (0 a 4095) | 16 bits (0 a 32767 en modo de un solo extremo) |
| Rango útil medido | ≈ 210 cuentas entre mano abierta y puño | Varios miles de cuentas |
| Linealidad y ruido | Mala, con ruido notorio | Buena |
| Costo | Ya viene | Un módulo extra |

Con el ADC interno el rango útil de un dedo fue de unas 210 cuentas, demasiado poco para distinguir señas parecidas. Con el ADS1115 mejoró bastante.

**Detalle importante de configuración del ADS1115:** se usa en ±2.048 V, de un solo extremo. Con el divisor de 22 kΩ la señal queda hacia 1.6 V (≈ 25 000 a 27 000 cuentas en reposo). Si el sensor flex llegara a pasar de ≈ 36 kΩ, el voltaje superaría 2.048 V y el ADC **saturaría**. Con los sensores usados no ocurrió.

### Por qué esos pines del ESP32

El ESP32 tiene dos ADC. **ADC2 no se puede usar mientras el Wi-Fi está activo**, y ESP-NOW necesita el Wi-Fi. Por eso todos los pines analógicos usados son de **ADC1**: GPIO 36 (VP), 39 (VN), 34, 35 y 32.

## Mapa de conexiones

```mermaid
flowchart LR
    subgraph ESP["ESP32 DevKit"]
        SDA["GPIO21 · SDA"]
        SCL["GPIO22 · SCL"]
        G35["GPIO35 · ADC1<br/>(anular directo)"]
        LED["GPIO2 · LED"]
    end
    subgraph I2C["Bus I²C · 100 kHz"]
        IMU["MPU6050<br/>0x68"]
        ADS["ADS1115<br/>0x48"]
    end
    SDA --- IMU & ADS
    SCL --- IMU & ADS
    F1["J3 · dedo"] -->|A0| ADS
    F2["J4 · dedo"] -->|A1| ADS
    F3["J5 · dedo"] -->|A2| ADS
    F5["J7 · dedo"] -->|A3| ADS
    F4["J6 · dedo"] --> G35
```

| Qué | Pin o dirección | Notas |
|---|---|---|
| I²C SDA | GPIO 21 | IMU y ADS1115 comparten el bus |
| I²C SCL | GPIO 22 | Reloj a **100 kHz** (más tolerante a cables largos y contactos flojos) |
| IMU MPU6050 | `0x68` | AD0 a GND. La PCB permite también `0x69` |
| ADS1115 | `0x48` | ADDR a GND |
| Dedo en J6 | GPIO 35 | Directo al ESP32, escala de 12 bits |
| Dedos en J3, J4, J5, J7 | ADS1115 A0, A1, A2, A3 | Escala de 16 bits |
| LED de estado | GPIO 2 | LED azul de la placa |
| Vibrador (opcional) | GPIO 25 | Con transistor. Desactivado por defecto |
| UART | GPIO 1 y 3 | Terminal serial, 115200 |

> **Un dedo directo y cuatro por el ADS.** El ADS1115 tiene cuatro canales y cada mano tiene cinco dedos, así que **un dedo se lee directo del ESP32** (el conector J6, GPIO 35). Dedos con escalas distintas (12 y 16 bits) conviven sin problema porque la app calibra cada dedo por separado.

## La PCB

<p align="center"><img src="img/pcb_revB.jpg" alt="Render de la PCB Rev B en KiCad" width="45%"/></p>

| Referencia | Qué es |
|---|---|
| **J1, J2** | Sockets hembra de 30 pines para la ESP32 |
| **J3 a J7** | Conectores de los cinco sensores flex (3V3, señal, GND) |
| **R1 a R5** | Resistencias de 22 kΩ del divisor, una por dedo |
| **J8 / J9** | IMU en `0x68` / `0x69` (se usa una por mano) |
| **J10** | I²C auxiliar, para el ADS1115 |
| **J11** | UART (GND, TX, RX) |
| **J18** | USB |
| **J12 a J17** | Conectores de alimentación y batería. **No se usan** en esta versión |

> **COMPLETAR (esquemático):** función exacta de R6 a R10, C1 a C5 y R11/R12. Se muestran en el esquemático de KiCad (`hardware/pcb/`). Los R11 y R12 cerca del bus I²C parecen ser pull-ups.

Los archivos fuente de KiCad y los Gerbers van en [`../hardware/pcb/`](../hardware/pcb/).

### Mano derecha reflejada

La PCB es la misma para las dos manos, pero **en el guante derecho los sensores quedan en orden inverso**: J3 es el meñique y J7 el pulgar. En el guante izquierdo, J3 es el pulgar y J7 el meñique. El firmware lo resuelve con un arreglo:

```cpp
// Para cada dedo (pulgar, índice, medio, anular, meñique): ¿de qué conector (0=J3 … 4=J7) viene su sensor?
const uint8_t POS_DE_DEDO[5] = {4, 1, 2, 3, 0};   // mano derecha (maestro)
const uint8_t POS_DE_DEDO[5] = {0, 1, 2, 3, 4};   // mano izquierda (esclavo)
```

Y otro arreglo decide qué conectores van al ADS y cuál va directo:

```cpp
// Para cada conector: canal del ADS (0..3) o -1 si se lee directo del ESP32
const int8_t CANAL_ADS[5] = {0, 1, 2, -1, 3};     // A0→J3, A1→J4, A2→J5, J6 directo, A3→J7
```

## Ensamblado

1. Soldar pines macho a la ESP32 (hacia abajo) y los sockets hembra J1 y J2 a la PCB.
2. Soldar las resistencias de 22 kΩ y los componentes de montaje superficial. Revisar **cortos** con el multímetro antes de energizar.
3. Colocar la IMU (J8) y el ADS1115 (J10).
4. Conectar los cuatro dedos que van al ADS a sus entradas A0 a A3 y el quinto al pin directo.
5. Fijar los sensores flex a los dedos del guante y la placa en la muñeca. Dejar holgura al cable para que el doblez no lo jale.
6. Asentar la ESP32 en J1 y J2. Verificar que el conector USB no choque con J8.

## Verificación antes de energizar (multímetro)

| Prueba | Esperado |
|---|---|
| Sensor flex solo, extendido | Alrededor de 10 a 25 kΩ, y cambia al doblarlo |
| Resistencia de cada divisor | 22 kΩ |
| Continuidad nodo de señal ↔ GND (sin sensor) | **Ninguna** |
| Continuidad 3V3 del conector ↔ 3V3 del ESP32 | Sí. Flexiona el cable mientras mides |
| 3V3 ↔ GND | Sin corto |

## Primeras lecturas esperadas

Con el firmware cargado, el Monitor Serie (115200) imprime el mínimo y máximo crudo de cada dedo cada 3 s.

| Lectura cruda de un dedo | Significa |
|---|---|
| ≈ 1800 a 2100 (12 bits) o ≈ 25 000 a 27 000 (ADS) en reposo | Normal |
| ≈ 4056 constante | Sensor abierto o desconectado |
| ≈ 0 constante | Nodo pegado a GND: se perdió el 3V3 del divisor |
| Salta entre valores | Falso contacto (cable, soldadura, conector) |

Si algo no cuadra, ver [13 · Problemas y soluciones](13-problemas-y-soluciones.md).
