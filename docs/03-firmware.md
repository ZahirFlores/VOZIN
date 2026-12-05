# 03 · Firmware

[← 02 · Hardware](02-hardware.md) · Siguiente: [04 · FreeRTOS](04-freertos.md)

## Los dos programas

| Carpeta | Va en la ESP32 de la mano… | Qué hace |
|---|---|---|
| [`firmware/maestro_mano_derecha/`](../firmware/maestro_mano_derecha/) | **Derecha** (la que habla con el celular) | Lee su mano, recibe la otra por ESP-NOW, junta las dos, manda por BLE, atiende comandos |
| [`firmware/esclavo_mano_izquierda/`](../firmware/esclavo_mano_izquierda/) | **Izquierda** | Lee su mano y la manda por ESP-NOW. No usa Bluetooth |

Otras carpetas:

| Carpeta | Contenido |
|---|---|
| [`firmware/herramientas/`](../firmware/herramientas/) | `Guante_calibracion` (valores crudos de los dedos), `Guante_imu_prueba` (prueba de la IMU), `ESP32_prueba_BLE` (prueba de BLE sin sensores) |

> **Los roles se pueden intercambiar.** El maestro tiene `MAESTRO_ES_DERECHA 1`. Con `0` la ESP32 maestra se comporta como mano izquierda y la esclava como derecha (hay que ajustar `POS_DE_DEDO` de cada una). La app ve siempre las dos manos con su etiqueta correcta gracias a los *flags* del paquete.

## Qué librerías necesita

**Ninguna externa.** Todo viene en el paquete de placas ESP32 de Espressif: `BLEDevice`, `Wire`, `WiFi`, `esp_now`, `esp_wifi`, `esp_timer` y FreeRTOS. El ADS1115 y el MPU6050 se manejan **directo por I²C** (`Wire`), sin librerías de terceros.

## Preparar el Arduino IDE

| Ajuste | Valor |
|---|---|
| Arduino IDE | 2.3.x (se usó **2.3.10**) |
| Paquete de placas | **esp32 de Espressif, versión 3.x** (el código usa la firma `esp_now_recv_info_t` de esa versión) |
| Placa | **ESP32 Dev Module** (módulo ESP32-WROOM-32) |
| *Partition Scheme* | **Solo para el maestro:** `Huge APP (3MB No OTA/1MB SPIFFS)` |
| Velocidad de carga | La predeterminada (baja a 115200 si falla al subir) |
| Monitor Serie | 115200, "Nueva línea" |

> **COMPLETAR:** versión exacta del paquete esp32 (Herramientas → Placa → Gestor de placas).

El maestro **no cabe** con el esquema de particiones por defecto (el compilador avisa que ocupa más del 100 %). Con *Huge APP* sí.

## Opciones al inicio de cada archivo

| Bandera | Maestro | Esclavo | Qué hace |
|---|:-:|:-:|---|
| `SENSORES_SIMULADOS` | ✅ | ✅ | `1` = datos falsos que se mueven, para probar sin sensores |
| `USAR_ADS1115` | ✅ | ✅ | `1` = cuatro dedos por el ADS1115 y uno directo |
| `MAESTRO_ES_DERECHA` | ✅ | | Cuál mano es la maestra |
| `CANAL_ADS[]` | ✅ | ✅ | Qué conector va a qué canal del ADS (o `-1` = directo) |
| `POS_DE_DEDO[]` | ✅ | ✅ | De qué conector viene cada dedo (por si la mano está reflejada) |
| `PULGAR_DIRECTO` | | ✅ | Prueba de diagnóstico: lee el pulgar directo y no por el canal A0 (ver [13](13-problemas-y-soluciones.md)) |
| `CANAL_ESPNOW` | ✅ | ✅ | **Debe ser el mismo** en las dos (por defecto 1) |
| `TIENE_VIBRADOR` | ✅ | | `1` si hay motor de vibración con transistor |
| `TIENE_DIVISOR_BATERIA` | ✅ | | `1` si se mide una batería (no se usa en esta versión) |

> **COMPLETAR:** el valor final de `PULGAR_DIRECTO` con el que quedó el guante izquierdo.

## Primera prueba sin sensores

1. En los dos archivos pon `SENSORES_SIMULADOS 1`. Carga el maestro en una ESP32 y el esclavo en la otra.
2. Abre el Monitor Serie del maestro (115200). Debe aparecer `Anunciando como GuanteSenas`.
3. Cada 3 s debe imprimir `Mano izquierda (esclava): llegando (… paquetes en 3 s)`. En reposo son ≈ 30 paquetes, con "hablar" activo ≈ 150.
4. Con la app conectada, escribe `/on` en el Monitor y luego `HOLA MUNDO`: la app debe decirlo.

## Terminal serial del maestro

| Comando | Qué hace |
|---|---|
| `/on` · `/off` | Activa o desactiva "hablar" (sin botón físico) |
| `/ayuda` | Lista de comandos |
| `/diag` | Valores crudos de los dedos ahora |
| `/i2c` | Escanea el bus I²C y dice qué dispositivos contestan |
| Texto libre | Se manda a la app como si lo hubiera deletreado el guante (solo con "hablar" activo): `HOLA MUNDO`, `H O L A SPACE`, `CANCEL`, `CORRECT`, `BAT:85` |

## Informe del Monitor Serie (cada 3 s)

El firmware imprime diagnóstico útil para evidencia y depuración:

- Si la otra mano llega o no, y cuántos paquetes en 3 s.
- Jitter del muestreo (mínimo y máximo del período en µs).
- Memoria libre de pila de cada tarea (*stack high-water mark*).
- Mínimo y máximo crudo de cada dedo, con avisos: `<-- INTERMITENTE`, `<-- a GND`, `<-- ABIERTO`.
- Estado de la IMU. Si falla 10 veces seguidas, se vuelve a buscar cada 2 s.

## Comportamiento en cada estado

| Estado | Lectura | Envío | Radio |
|---|:-:|:-:|---|
| Arranque | — | — | Inicia BLE y ESP-NOW |
| Esperando celular | 10 Hz | **Nada** | Anuncia BLE |
| Conectado · reposo | 10 Hz | 10 Hz | Notifica |
| Hablar · activo | 50 Hz | 50 Hz | Notifica |

Al desconectarse el celular se limpian los bits `EV_CONECTADO` y `EV_HABLAR` y se reinicia el anuncio BLE para poder reconectar sin reiniciar la placa.

El ESP32 reduce a 10 Hz fuera del modo "hablar" porque no tiene caso gastar radio a 50 Hz cuando nadie está deletreando, y la app solo necesita saber que el guante sigue ahí.
