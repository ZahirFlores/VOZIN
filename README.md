<div align="center">

<img src="docs/img/banner.svg" alt="VOZIN · guantes que convierten lengua de señas en voz" width="100%"/>

<br/>

![Android](https://img.shields.io/badge/app-Android%20·%20Kotlin%20·%20Compose-3DDC84?style=for-the-badge&logo=android&logoColor=white)
![ESP32](https://img.shields.io/badge/hardware-2%20×%20ESP32-E7352C?style=for-the-badge&logo=espressif&logoColor=white)
![FreeRTOS](https://img.shields.io/badge/firmware-FreeRTOS-6C9FFF?style=for-the-badge)
![BLE](https://img.shields.io/badge/enlace-BLE%20+%20ESP--NOW-3DC2CD?style=for-the-badge&logo=bluetooth&logoColor=white)

**Reporte técnico y evidencia del proyecto** · materia *Sistemas Embebidos Avanzados* · socio formador *Schaeffler*

[Qué es](#-qué-es) · [Demo](#-demo) · [Arquitectura](#-arquitectura) · [Documentación](#-documentación-completa) · [Replicarlo](#-replicarlo-en-5-pasos) · [Resultados](#-resultados-y-límites-honestos) · [Equipo](#-equipo)

</div>

---

## ✋ Qué es

**VOZIN** son dos guantes con sensores que leen la forma y el movimiento de las manos. Un celular Android reconoce la seña, la **dice en voz alta**, la muestra en letras grandes y avisa con vibración. Funciona con la pantalla apagada y tiene botón de emergencia.

Lo que lo hace distinto: **cada persona enseña sus propias señas dentro de la app**, sin computadora y sin reentrenar nada. Se graban unas cuantas repeticiones y la seña queda aprendida al instante.

| | |
|---|---|
| **Lee** | 5 sensores flex + 1 IMU (acelerómetro y giroscopio) por mano, a **50 Hz** |
| **Une** | Las dos manos en un paquete de 54 bytes |
| **Transmite** | ESP-NOW entre guantes y BLE al celular |
| **Procesa** | En el celular: calibración, filtro de Kalman, EKF de orientación y kNN |
| **Responde** | Voz sintética, texto gigante, vibración, burbuja flotante, SMS de emergencia |
| **Escucha** | Transcribe lo que dice la otra persona para poder responder |

## 🎬 Demo

> **COMPLETAR:** enlace al video de funcionamiento y, si se puede, un GIF corto en `docs/img/demo.gif`.
>
> ```markdown
> [![Video del funcionamiento](docs/img/demo.gif)](URL_DEL_VIDEO)
> ```

## 🧩 Arquitectura

```mermaid
flowchart LR
    LE["ESP32<br/>FreeRTOS"]
    RE["ESP32<br/>FreeRTOS"]
    S["GloveService<br/>BLE · voz · micrófono"]
    LE -- "ESP-NOW · 30 B · 50 Hz" --> RE
    RE -. "estado: hablar (2 B)" .-> LE
    RE == "BLE · 54 B · 50 Hz" ==> S
    S -. "ACT:1 · ACT:0 · VIB:ms" .-> RE
    LS["5 flex + IMU<br/>ADS1115 · MPU6050"] --> LE
    RS["5 flex + IMU<br/>ADS1115 · MPU6050"] --> RE
    S --> E["GloveEngine<br/>calibración · Kalman · EKF"]
    E --> T["TinyMl (kNN)<br/>reconoce la seña"]
    T --> O["Voz · pantalla<br/>vibración · burbuja"]
    subgraph L["🧤 Mano izquierda · ESCLAVA"]
        LS
        LE
    end
    subgraph R["🧤 Mano derecha · MAESTRA"]
        RS
        RE
    end
    subgraph P["📱 Celular Android"]
        S
        E
        T
        O
    end
```

**Idea de diseño:** el firmware solo **lee y transmite**. Todo el procesamiento vive en el celular, que tiene más potencia, se actualiza con la app y guarda las señas de cada persona. Entre guantes se usa ESP-NOW (sin router ni emparejamiento) y hacia el celular BLE (bajo consumo, compatible con cualquier teléfono).

### Estados del sistema

```mermaid
stateDiagram-v2
    [*] --> ARRANQUE
    ARRANQUE --> ESPERANDO_CELULAR: sensores listos
    ESPERANDO_CELULAR: ESPERANDO CELULAR<br/>lee a 10 Hz, no envía, anuncia BLE
    ESPERANDO_CELULAR --> REPOSO: el celular se conecta
    REPOSO: CONECTADO · REPOSO<br/>envía a 10 Hz
    REPOSO --> HABLAR: ACT:1
    HABLAR: HABLAR · ACTIVO<br/>envía a 50 Hz
    HABLAR --> REPOSO: ACT:0
    REPOSO --> ESPERANDO_CELULAR: se desconecta
    HABLAR --> ESPERANDO_CELULAR: se desconecta
```

### FreeRTOS en una imagen

<p align="center"><img src="docs/img/prioridades-freertos.png" alt="Prioridades y comunicación entre tareas de FreeRTOS" width="92%"/></p>

Cuatro tareas repartidas en los dos núcleos, dos colas, un grupo de eventos, tres mutex, una notificación de tarea y un temporizador de software. Detalle en [docs/04-freertos.md](docs/04-freertos.md).

## 📚 Documentación completa

El orden sigue la forma natural de entender (y construir) el proyecto.

| # | Documento | De qué trata |
|:-:|---|---|
| 01 | [Visión general](docs/01-vision-general.md) | Problema, objetivos, alcance y flujo de datos |
| 02 | [Hardware](docs/02-hardware.md) | Sensores, divisor de voltaje, ADS1115, IMU, PCB, pines, lista de materiales |
| 03 | [Firmware](docs/03-firmware.md) | Los dos programas, opciones, compilación y carga |
| 04 | [FreeRTOS](docs/04-freertos.md) | Tareas, prioridades, colas, mutex, eventos, jitter |
| 05 | [Protocolos](docs/05-protocolos.md) | Paquetes BLE y ESP-NOW byte por byte, UUID, comandos |
| 06 | [La app](docs/06-app.md) | Estructura del código, pantallas, servicio, permisos |
| 07 | [Procesamiento de señal](docs/07-procesamiento-de-senal.md) | Calibración, filtro de Kalman por dedo y EKF de orientación, con ecuaciones |
| 08 | [Reconocimiento (kNN)](docs/08-reconocimiento-tinyml.md) | Características, normalización, umbral, confirmación |
| 09 | [Calibración y uso](docs/09-calibracion-y-uso.md) | Primer arranque, enseñar señas, hablar |
| 10 | [Replicar paso a paso](docs/10-replicar-paso-a-paso.md) | Guía completa de cero a funcionando, con verificaciones |
| 11 | [Pruebas y resultados](docs/11-pruebas-y-resultados.md) | Qué se midió, cómo, y qué no |
| 12 | [Decisiones de diseño](docs/12-decisiones-de-diseno.md) | Por qué se hizo así y qué se cambiaría |
| 13 | [Problemas y soluciones](docs/13-problemas-y-soluciones.md) | Fallas reales que tuvimos y cómo se resolvieron |

También hay una [presentación interactiva](docs/presentacion/VOZIN_presentacion_interactiva.html) en HTML (se descarga y se abre en el navegador).

## 🗂️ Estructura del repositorio

```text
vozin/
├── README.md
├── docs/                         reporte técnico (13 documentos) + imágenes
│   ├── img/
│   └── presentacion/             presentación interactiva (HTML)
├── firmware/
│   ├── maestro_mano_derecha/     ESP32 maestra: lee su mano, recibe la otra y habla BLE
│   ├── esclavo_mano_izquierda/   ESP32 esclava: lee su mano y la manda por ESP-NOW
│   └── herramientas/             calibración de sensores, prueba de IMU, prueba de BLE
├── app/                          app Android (Kotlin + Jetpack Compose)
├── hardware/
│   ├── BOM.csv                   lista de materiales
│   ├── pinout.md                 tabla completa de pines y conectores
│   └── pcb/                      PCB Rev B (render, y archivos KiCad / Gerbers)
└── tools/                        script de entrenamiento externo (opcional, ya no necesario)
```

## 🛠️ Replicarlo en 5 pasos

1. **Armar el hardware.** 2 PCB, 2 ESP32, 10 sensores flex, 2 IMU, 2 ADS1115 → [docs/02-hardware.md](docs/02-hardware.md)
2. **Cargar el firmware.** Arduino IDE + paquete ESP32; una ESP32 con `maestro_mano_derecha`, otra con `esclavo_mano_izquierda` → [docs/03-firmware.md](docs/03-firmware.md)
3. **Compilar la app.** Android Studio, abrir `app/`, instalar en un celular Android con BLE → [docs/06-app.md](docs/06-app.md)
4. **Calibrar.** Mano abierta y puño en cada mano → [docs/09-calibracion-y-uso.md](docs/09-calibracion-y-uso.md)
5. **Enseñar señas y hablar.** Grabar 4 a 8 tomas por seña en *Mis señas* → [docs/09-calibracion-y-uso.md](docs/09-calibracion-y-uso.md)

La guía con todas las verificaciones intermedias está en [docs/10-replicar-paso-a-paso.md](docs/10-replicar-paso-a-paso.md). **Sin hardware** se puede probar todo el flujo con `SENSORES_SIMULADOS 1` y el simulador de la app.

## 📏 Resultados y límites honestos

Esta es una tabla de lo que **sí se midió** y lo que no. No publicamos cifras que no tenemos.

| Métrica | Valor | Cómo |
|---|---|---|
| Período de muestreo | 20 ms (50 Hz) | `vTaskDelayUntil` |
| **Jitter del muestreo** | **19 999 – 20 001 µs** | Medido en el ESP32 con `esp_timer` y `portMUX` (informe del Monitor Serie) |
| Tamaño de paquetes | 30 B (ESP-NOW) y 54 B (BLE) | Definido en el protocolo |
| Precisión por seña, matriz de confusión | No medida de forma formal | Ver [docs/11-pruebas-y-resultados.md](docs/11-pruebas-y-resultados.md) |
| Latencia de punta a punta | No medida de forma formal | ídem |

**Limitaciones conocidas**

- Los sensores flexibles no ven la posición del pulgar ni la separación entre dedos, por lo que hay señas casi iguales para el sistema (por ejemplo U/V y S/T).
- Sin magnetómetro no hay rumbo (yaw): solo roll y pitch.
- ESP-NOW va por difusión y sin cifrar.
- El aprendizaje es personal: las señas de una persona no se transfieren a otra.
- Los guantes se alimentan por USB (la batería está fuera del alcance de esta versión).

## 👥 Equipo

| | |
|---|---|
| **Bryan Zahir Flores Pérez** | |
| **Alejandro Xie Hu** | |
| **Luis Gaytan Garcia** | |

Materia: **Sistemas Embebidos Avanzados** · Socio formador: **Schaeffler**.

## 📄 Licencia

Ver [LICENSE](LICENSE). Código bajo MIT; documentación y hardware bajo CC BY-SA 4.0.
