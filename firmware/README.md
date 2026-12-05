# Firmware

| Carpeta | ESP32 de la mano… | Descripción |
|---|---|---|
| [`maestro_mano_derecha/`](maestro_mano_derecha/) | Derecha | Lee su mano, recibe la otra por ESP-NOW, habla BLE con el celular |
| [`esclavo_mano_izquierda/`](esclavo_mano_izquierda/) | Izquierda | Lee su mano y la manda por ESP-NOW |
| [`herramientas/`](herramientas/) | — | Calibración de sensores, prueba de IMU, prueba de BLE |

Cada sketch está en su propia carpeta con el mismo nombre que el `.ino`, como exige el Arduino IDE.

**Placa:** ESP32 Dev Module · **Maestro:** Partition Scheme *Huge APP (3MB No OTA/1MB SPIFFS)* · **Sin librerías externas.**

Guía completa: [docs/03-firmware.md](../docs/03-firmware.md) · FreeRTOS: [docs/04-freertos.md](../docs/04-freertos.md)
