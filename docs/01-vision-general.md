# 01 · Visión general

[← Volver al README](../README.md) · Siguiente: [02 · Hardware](02-hardware.md)

## El problema

Una persona sorda que usa lengua de señas necesita que otra persona la entienda. Los intérpretes no siempre están disponibles y las soluciones con cámara dependen de la luz, del encuadre y de que alguien apunte un lente hacia la persona. **VOZIN** propone otra ruta: sensores en las manos que miden directamente cuánto se dobla cada dedo y cómo se mueve y gira la mano, y un celular que convierte esa información en **voz**.

## Objetivos

| Objetivo | Cómo se atiende |
|---|---|
| Convertir señas a voz en tiempo real | Muestreo a 50 Hz, reconocimiento cada 0.2 s y voz sintética del teléfono |
| Que cada persona pueda tener su vocabulario | Aprendizaje **dentro de la app** (*Mis señas*), sin computadora |
| Que funcione en la vida diaria | Servicio en segundo plano, burbuja flotante, pantalla apagada, arranque con el teléfono |
| Que sea seguro | Botón de emergencia: volumen máximo, flash y SMS con ubicación |
| Que sea una conversación, no un monólogo | La app transcribe lo que dice la otra persona |
| Que se pueda replicar | Todo el código, el firmware, la PCB y la guía están en este repositorio |

## Alcance de esta versión

**Incluye:** dos guantes cableados por USB para alimentación, app Android, reconocimiento personal por kNN, voz, texto grande, vibración, burbuja, emergencia, transcripción.

**No incluye:** batería (los guantes se alimentan por USB), reconocimiento independiente de la persona, lengua de señas con gramática facial, rumbo (yaw) de la mano.

## Cómo viaja un dato

```mermaid
flowchart TD
    A["Dedo se dobla<br/>(sensor flex)"] --> B["Divisor de voltaje<br/>22 kΩ + flex"]
    B --> C["ADS1115 (16 bits)<br/>o ADC del ESP32 (12 bits)"]
    C --> D["Tarea Sensores · 50 Hz<br/>+ lectura de la IMU"]
    D --> E["Cola de lecturas"]
    E --> F["Tarea Envío<br/>arma el paquete"]
    F --> G["BLE · 54 bytes"]
    G --> H["App: % de doblez<br/>con la calibración"]
    H --> I["Kalman por dedo<br/>EKF de orientación"]
    I --> J["Ventana de 50 muestras<br/>88 características"]
    J --> K["kNN: ¿qué seña es?"]
    K --> L["3 aciertos seguidos"]
    L --> M["Voz · pantalla · vibración"]
```

Cada paso tiene su documento:

| Paso | Documento |
|---|---|
| Sensor, divisor, ADC, IMU | [02 · Hardware](02-hardware.md) |
| Tareas y colas del ESP32 | [04 · FreeRTOS](04-freertos.md) |
| Paquete BLE y ESP-NOW | [05 · Protocolos](05-protocolos.md) |
| Calibración, Kalman, EKF | [07 · Procesamiento de señal](07-procesamiento-de-senal.md) |
| Ventana, características, kNN | [08 · Reconocimiento](08-reconocimiento-tinyml.md) |
| Voz, pantalla, alertas | [06 · La app](06-app.md) |

## Reparto de trabajo entre firmware y app

| | Firmware (ESP32) | App (Android) |
|---|---|---|
| Lee sensores | ✅ | |
| Une las dos manos | ✅ | |
| Convierte cuentas a % de doblez | | ✅ (con la calibración de cada dedo) |
| Filtra | | ✅ Kalman + EKF |
| Reconoce | | ✅ kNN |
| Habla, vibra, muestra | | ✅ |
| Guarda las señas | | ✅ (`mis_senas.txt`) |

Esta separación es deliberada: el firmware no cambia cuando se agrega una seña o se mejora un filtro. Los motivos y las alternativas que se descartaron están en [12 · Decisiones de diseño](12-decisiones-de-diseno.md).
