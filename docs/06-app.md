# 06 · La app Android

[← 05 · Protocolos](05-protocolos.md) · Siguiente: [07 · Procesamiento de señal](07-procesamiento-de-senal.md)

App escrita en **Kotlin** con **Jetpack Compose**. Son 19 archivos y unas 5 300 líneas, sin librerías de terceros: solo AndroidX y el SDK de Android (BLE, `TextToSpeech`, `SpeechRecognizer`, `Vibrator`, cámara para el flash, `SmsManager`).

## Cómo se organiza

```mermaid
flowchart TD
    subgraph UI["Interfaz (Compose)"]
        MA["MainActivity<br/>tema · navegación"] --> MS["MainScreen<br/>chat · hablar · emergencia"]
        MA --> SS["SettingsScreen"]
        MA --> CS["CalibrationScreen<br/>+ Mis señas"]
        MA --> SH["ShowScreen<br/>texto gigante"]
        MA --> OB["OnboardingScreen<br/>permisos"]
    end
    subgraph SVC["Servicio en primer plano"]
        GS["GloveService<br/>BLE · TTS · micrófono"]
        OV["OverlayBubble<br/>burbuja flotante"]
        AK["AlertKit<br/>vibración · flash · SMS"]
    end
    subgraph CORE["Núcleo de procesamiento"]
        SP["PacketParser<br/>(SignalProcessing.kt)"]
        GE["GloveEngine<br/>calibración · Kalman · EKF"]
        TM["TinyMl<br/>kNN personal"]
    end
    GS -- "bytes BLE" --> SP --> GE
    GE -- "ventanas de 88 car." --> TM
    TM -- "letra o palabra" --> GS
    GS --> OV & AK
    UI <-- "StateFlow" --> GS
```

## Archivos

| Archivo | Líneas | Responsabilidad |
|---|:-:|---|
| `GloveService.kt` | 1003 | Servicio en primer plano: escaneo y conexión BLE, notificaciones, texto a voz, micrófono, acumula letras en palabras, estado compartido (`GloveState`) |
| `GloveEngine.kt` | 649 | Convierte cuentas a % con la calibración, filtros por mano, plantillas de letras, grabación de calibración, simulador |
| `SignalProcessing.kt` | 348 | `PacketParser`, `FlexKalman`, `OrientationEkf` |
| `TinyMl.kt` | 308 | Aprendizaje y reconocimiento personal (kNN) |
| `MainScreen.kt` | 653 | Pantalla principal: chat, botón hablar, frases rápidas, emergencia |
| `SettingsScreen.kt` | 522 | Voz, tamaño de letra, contraste, tema, burbuja, vibración, contacto de emergencia |
| `CalibrationScreen.kt` | 331 | Calibración mano abierta / puño, valores en vivo por dedo, señas |
| `MainActivity.kt` | 271 | Tema, navegación entre pantallas, permisos |
| `GloveSettings.kt` | 175 | Ajustes persistentes (`SharedPreferences`) e historial del chat |
| `AlertKit.kt` | 155 | Patrones de vibración, flash de la cámara, SMS de emergencia |
| `OverlayBubble.kt` | 172 | Burbuja cuadrada flotante sobre otras apps |
| `OnboardingScreen.kt` | 150 | Bienvenida y petición de permisos |
| `MisSenas.kt` | 148 | Tarjeta "Mis señas": grabar, borrar y probar señas |
| `DataRecorder.kt` | 140 | Exporta datos crudos etiquetados a CSV (para análisis externo) |
| `VoiceInput.kt` | 96 | Micrófono: transcribe a la otra persona |
| `TalkControls.kt` | 85 | Botón hablar y simulador de depuración |
| `ShowScreen.kt` | 77 | Texto gigante para enseñar el teléfono |
| `BootReceiver.kt` | 32 | Arranca el servicio al encender el teléfono (si se activó) |
| `GloveConfig.kt` | 27 | UUID y constantes que deben coincidir con el firmware |

## Funciones para el usuario

| Función | Cómo funciona |
|---|---|
| **Hablar** | El botón manda `ACT:1`; el guante pasa a 50 Hz y la app reconoce. Al terminar manda `ACT:0` y se dice la palabra acumulada |
| **Voz** | `TextToSpeech` con selector de voz (como cambiar de canción), velocidad, tono y volumen |
| **Letras acumuladas** | Cada letra confirmada vibra y se suma a la palabra; `SPACE` la dice completa |
| **Frases rápidas** | Botones configurables para decir frases de un toque |
| **Transcribir** | `SpeechRecognizer` escucha a la otra persona y lo pone en el chat; vive en el servicio, así sigue en segundo plano |
| **Mostrar pantalla** | Texto gigante para enseñar el teléfono |
| **Burbuja** | Ventana flotante sobre otras apps, se arrastra y abre la app al tocarla |
| **Emergencia** | Dice el mensaje con volumen al máximo, hace flashes y manda SMS con la ubicación al contacto configurado |
| **Vibración** | Cada evento (letra, cancelar, corregir, emergencia) tiene un patrón distinto |
| **Accesibilidad** | Tamaño de letra, alto contraste, tema claro u oscuro |
| **Historial** | El chat se guarda (se puede desactivar) |
| **Arranque con el teléfono** | Opcional |

## Flujo de una seña confirmada

```mermaid
sequenceDiagram
    participant G as Guante (BLE)
    participant S as GloveService
    participant E as GloveEngine
    participant T as TinyMl
    participant V as Voz / UI
    G->>S: notificación 54 B
    S->>E: Frame (PacketParser)
    E->>E: % de doblez, Kalman, EKF
    E->>T: Frame (si hay señas aprendidas)
    T->>T: ventana de 50 · 88 características · kNN
    T-->>E: letra / palabra (tras 3 aciertos seguidos)
    E->>S: onLetter("H")
    S->>V: vibra · suma a la palabra
    G->>S: "SPACE"
    S->>V: dice "Hola"
```

## Dos modos de reconocimiento

| | Plantillas (modo inicial) | Mis señas (kNN) |
|---|---|---|
| Cuándo se usa | Si **no** hay al menos 2 señas aprendidas | En cuanto hay **2 o más** señas aprendidas |
| Qué compara | El % de doblez actual de cada dedo contra una plantilla por letra | Una ventana de 50 muestras (88 características) contra las tomas guardadas |
| Movimiento | Rechaza si la mano se mueve a más de 80 °/s | Lo usa como información (la IMU entra al vector) |
| Cómo se crean | Calibración de letras en `CalibrationScreen` | *Mis señas*, grabando tomas |
| Para qué sirve | Letras quietas, arranque rápido | Letras **y palabras o frases con movimiento** |

> **Son excluyentes.** Cuando *Mis señas* está listo, el modo de plantillas deja de usarse (ver `GloveEngine.kt`, función que atiende cada paquete). Si no se reconoce nada después de borrar todo, lo más probable es que haya menos de 2 señas distintas guardadas.

## Permisos

| Permiso | Para qué |
|---|---|
| `BLUETOOTH_SCAN`, `BLUETOOTH_CONNECT` (Android 12+) · `BLUETOOTH`, `BLUETOOTH_ADMIN` (≤ 11) | Encontrar y conectar el guante |
| `ACCESS_FINE_LOCATION`, `ACCESS_COARSE_LOCATION` | BLE en Android 11 o menor y ubicación en el SMS de emergencia |
| `FOREGROUND_SERVICE` (+ `CONNECTED_DEVICE`, `MICROPHONE`) | Mantener el servicio con la pantalla apagada |
| `POST_NOTIFICATIONS` | Notificación del servicio |
| `RECORD_AUDIO` | Transcribir a la otra persona |
| `SEND_SMS` | Mensaje de emergencia |
| `SYSTEM_ALERT_WINDOW` | Burbuja flotante |
| `VIBRATE`, flash de cámara | Alertas |
| `RECEIVE_BOOT_COMPLETED`, `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` | Arranque con el teléfono y evitar que el sistema cierre el servicio |

La pantalla de bienvenida los pide la primera vez.

## Compilar

Pasos completos en [10 · Replicar paso a paso](10-replicar-paso-a-paso.md#3--la-app). Requisitos:

- Android Studio (**COMPLETAR:** versión usada).
- Celular Android con Bluetooth LE (**COMPLETAR:** `minSdk` y `targetSdk` del proyecto).
- Un motor de voz en español instalado en el teléfono.

## Importante en el teléfono

Desactivar la optimización de batería para la app. Si no, algunos fabricantes cierran el servicio con la pantalla apagada.

## Probar sin guantes

En *Ajustes* activar el **modo depuración**. Aparece un simulador que genera paquetes falsos y deletrea una palabra, para comprobar voz, vibración y chat sin hardware.
