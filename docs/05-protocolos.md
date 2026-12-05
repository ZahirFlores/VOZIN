# 05 · Protocolos

[← 04 · FreeRTOS](04-freertos.md) · Siguiente: [06 · La app](06-app.md)

Todo es **little-endian**. Los dedos van siempre en el orden **pulgar, índice, medio, anular, meñique**: el firmware ya resolvió el cableado (`POS_DE_DEDO`), así que la app no necesita saber en qué conector está cada sensor.

```mermaid
sequenceDiagram
    participant L as ESP32 izquierda (esclava)
    participant R as ESP32 derecha (maestra)
    participant A as App Android
    A->>R: conecta por BLE y activa notificaciones
    loop cada 20 ms (hablar) o 100 ms (reposo)
        L->>R: ESP-NOW 0xB1 · 30 B · mano izquierda
        R->>A: BLE notify · 54 B · dos manos
    end
    A->>R: escribe "ACT:1"
    R->>L: ESP-NOW 0xB2 · 2 B · activo = 1
    Note over L,R: las dos pasan a 50 Hz
    A->>R: escribe "ACT:0"
    R->>L: ESP-NOW 0xB2 · 2 B · activo = 0
```

## BLE: celular ↔ ESP32 maestra

Nombre anunciado: **`GuanteSenas`**. MTU solicitado: **185 bytes** (para que quepa el paquete de 54).

| Elemento | UUID | Propiedades | Para qué |
|---|---|---|---|
| Servicio | `4fafc201-1fb5-459e-8fcc-c5c9c331914b` | | Agrupa todo |
| Texto | `beb5483e-36e1-4688-b7f5-ea07361b26a8` | lectura, notificación | Eventos de texto del guante |
| Datos | `1c95d5e3-d8f7-413a-bf3d-7a2e5d7be87e` | notificación | Paquete binario de 54 bytes |
| Comandos | `d2f1b6c4-7a3e-4f0b-9e41-6b8a2c5d9f13` | escritura | La app manda órdenes |

### Paquete de datos (versión 2, 54 bytes)

| Bytes | Campo | Detalle |
|:-:|---|---|
| 0 | `magia` | `0xA6` |
| 1 | `flags` | bit 0: **hablar** activo · bit 1: mano **izquierda** presente · bit 2: mano **derecha** presente |
| 2–3 | `seq` | contador `uint16` (detectar paquetes perdidos) |
| 4–7 | `t` | `millis()` del maestro, `uint32` |
| 8–30 | bloque mano izquierda | 23 bytes |
| 31–53 | bloque mano derecha | 23 bytes |

**Bloque de una mano (23 bytes):**

| Offset | Tamaño | Campo |
|:-:|:-:|---|
| 0 | 1 | `nImu` (0 o 1: si la IMU contestó) |
| 1–10 | 10 | 5 dedos, `uint16` cada uno (cuentas crudas) |
| 11–22 | 12 | IMU: `ax ay az gx gy gz`, `int16` cada uno |

**Escalas de la IMU:** acelerómetro **16384 = 1 g** (±2 g) · giroscopio **131 = 1 °/s** (±250 °/s).

Si una mano no llega, su *flag* va en 0 y la app la ignora (`block == null`). La app todavía acepta el paquete antiguo de **una mano** (`0xA5`) por compatibilidad.

### Eventos de texto (característica *Texto*)

Cada mensaje termina en `\n`.

| Mensaje | Significado |
|---|---|
| **Una letra** (1 carácter) | Se acumula en la palabra actual y vibra |
| **Texto de varios caracteres** (una palabra o frase aprendida) | Se dice al instante |
| `SPACE` | Cierra la palabra acumulada y la dice |
| `CANCEL` | Corta la voz que esté sonando |
| `CORRECT` | La siguiente palabra se dirá con "quise decir…" |
| `BAT:85` | Nivel de batería en % (no se usa en esta versión) |

Un mismo texto repetido dentro de `repeatGuardMs` (500 ms por defecto) se ignora, para no duplicar letras por rebotes.

### Comandos (app → guante, característica *Comandos*)

| Comando | Efecto |
|---|---|
| `ACT:1` | Activa **hablar** (50 Hz). Equivale a un botón físico |
| `ACT:0` | Desactiva **hablar** (vuelve a 10 Hz) |
| `VIB:ms` | Vibra el motor durante `ms` milisegundos (si hay vibrador) |

## ESP-NOW: entre las dos manos

**Difusión (*broadcast*) en el canal 1, sin cifrar.** No hay direcciones MAC que configurar ni emparejamiento: cualquier ESP32 con el mismo canal escucha. Es práctico para el proyecto, pero no es seguro; ver [12 · Decisiones](12-decisiones-de-diseno.md).

| Dirección | Tamaño | Contenido |
|---|:-:|---|
| izquierda → derecha | **30 B** | `0xB1`, `nImu`, `seq` (2), `t` (4), 5 dedos (10), IMU (12) |
| derecha → izquierda | **2 B** | `0xB2`, `activo` (0 o 1) |

Reglas de frescura:

| Regla | Valor |
|---|---|
| La maestra marca a la esclava como presente si su último dato tiene menos de | **150 ms** |
| La esclava cree que "hablar" está activo solo si el último aviso tiene menos de | **3 s** |

La segunda regla evita que la esclava se quede "hablando" en vano si el maestro se apaga o sale del alcance.

## Ejemplo: descomponer un paquete

```text
A6 07 2C 01 …        ← 0xA6 · flags=0b111 (hablar, izq, der) · seq=0x012C=300
```

```kotlin
// SignalProcessing.kt
val flags    = b[1].toInt() and 0xFF
val active   = (flags and 0x01) != 0       // hablar
val leftOn   = (flags and 0x02) != 0       // mano izquierda presente
val rightOn  = (flags and 0x04) != 0       // mano derecha presente
val seq      = u16(b, 2)
val t        = u16(b, 4).toLong() or (u16(b, 6).toLong() shl 16)
```

El analizador completo está en [`PacketParser`](../app/src/main/java/com/equipo4/guantetraductor/SignalProcessing.kt).
