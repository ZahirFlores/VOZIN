# 04 · FreeRTOS

[← 03 · Firmware](03-firmware.md) · Siguiente: [05 · Protocolos](05-protocolos.md)

## Por qué un sistema operativo de tiempo real

El guante debe hacer cuatro cosas a la vez: **medir cada 20 ms sin fallar**, mandar los datos por radio, atender órdenes del celular y vigilar su propio estado. Si todo estuviera en un `loop()`, una orden lenta o un reintento de radio retrasaría la siguiente medición y se perderían pedazos del movimiento. Con FreeRTOS cada trabajo es una **tarea** con su prioridad, y la más urgente siempre gana.

<p align="center"><img src="img/prioridades-freertos.png" alt="Prioridades y comunicación entre tareas" width="95%"/></p>

## Las tareas (maestro)

*Un número mayor significa más prioridad.*

| Tarea | Prioridad | Núcleo | Qué hace | Cómo espera |
|---|:-:|:-:|---|---|
| **Sensores** | 4 | 1 | Lee los flex (ADS1115 o ADC) y la IMU, arma la lectura y la mete en la cola | `vTaskDelayUntil` cada 20 ms |
| **Envío** | 3 | 0 | Saca lecturas de la cola, las junta con la mano esclava y notifica por BLE | Bloqueada en la cola |
| **Comandos** | 2 | 1 | Atiende `ACT:1`, `ACT:0`, `VIB:ms` y la terminal serial | Bloqueada en la cola de comandos |
| **Monitor** | 1 | 1 | Avisa el estado a la esclava, imprime el informe cada 3 s | Notificación de tarea o 1 s |

Cada tarea se crea con `xTaskCreatePinnedToCore` y **4096 bytes de pila**. El esclavo tiene tres tareas (**Sensores** 4, **Envío** 3, **Monitor** 1): no usa BLE ni comandos.

### Por qué esas prioridades

- **Sensores = 4.** Es la única con una exigencia de tiempo estricta. Si llega tarde, el muestreo deja de ser uniforme y los filtros del celular (que suponen `dt` constante) empeoran.
- **Envío = 3.** Va en el **núcleo 0**, junto a la pila Bluetooth y Wi-Fi, que ya vive ahí. Si se retrasa unos milisegundos no se pierde información: la cola guarda las lecturas.
- **Comandos = 2.** Una orden de la app puede esperar unos milisegundos.
- **Monitor = 1.** Es diagnóstico. Solo corre cuando nadie más necesita el procesador.

### `vTaskDelayUntil` y no `vTaskDelay`

`vTaskDelay(20)` espera **20 ms después de terminar** el trabajo: el período real sería 20 ms más lo que dure leer los sensores, y se acumularía el error. `vTaskDelayUntil` espera hasta **un instante fijo** (el anterior + 20 ms), así que el período no se desvía aunque el trabajo dure distinto cada vez.

## Mecanismos de comunicación y sincronización

| Mecanismo | Objeto | Para qué | Por qué ese y no otro |
|---|---|---|---|
| **Cola** | `colaLecturas` (4 lugares) | Sensores → Envío | Desacopla: si el BLE se atrasa, la medición no se retrasa. Si se llena **se descarta la lectura más vieja**, porque en tiempo real importa lo último |
| **Cola** | `colaComandos` (8 lugares) | BLE → Comandos | Conserva el **orden** (`ACT:1` y luego `ACT:0`). El callback de BLE solo encola y regresa rápido |
| **Grupo de eventos** | `EV_HABLAR`, `EV_CONECTADO` | Estado compartido | Varias tareas consultan las mismas banderas sin variables globales sueltas |
| **Mutex ×3** | serial · mano esclava · BLE | Proteger recursos compartidos | Con **herencia de prioridad**, que evita que una tarea de baja prioridad bloquee a una alta |
| **Notificación de tarea** | Monitor | Despertar al instante | Más ligera que un semáforo; Monitor avisa al cambiar "hablar" y no espera el siguiente ciclo |
| **Temporizador de software** | Vibrador (opcional) | Apagar el motor | Apaga el vibrador sin bloquear ninguna tarea |

### Qué protege cada mutex

| Mutex | Recurso | Quién lo toca |
|---|---|---|
| `mutexSerial` | El puerto serial (`imprimir()`) | Todas las tareas |
| `mutexDerecha` | El último paquete de la mano esclava | El callback de ESP-NOW (escribe) y Envío (lee) |
| `mutexBLE` | La característica BLE de datos | Envío y Comandos |

El **callback de ESP-NOW** corre dentro de la tarea de Wi-Fi del sistema, no en una tarea nuestra, así que **no puede bloquearse**: toma el mutex con *timeout 0* y, si está ocupado, descarta ese paquete (llega otro 20 ms después). Del lado de lectura, Envío también toma el mutex sin esperar y, si no lo logra, usa la copia anterior.

### El I²C no tiene mutex, a propósito

Solo la tarea Sensores usa el bus I²C (IMU y ADS1115). Un recurso con **un solo dueño** no necesita protección. El código lo documenta: si algún día otra tarea lo usa, hay que añadir un mutex.

## Jitter: la única métrica de tiempo que medimos

La tarea Sensores mide su propio período con `esp_timer` y acumula el mínimo y el máximo dentro de una sección crítica (`portMUX`). El informe del Monitor Serie cada 3 s dice:

| Métrica | Valor medido |
|---|---|
| Período objetivo | 20 000 µs |
| Período observado | **19 999 a 20 001 µs** |

Eso es un jitter de ±1 µs sobre 20 ms (≈ 0.005 %). Se puede reproducir: abrir el Monitor Serie del maestro y leer la línea de jitter del informe.

## Memoria: *stack high-water mark*

Cada tarea reserva su pila al crearse. Para no desperdiciar RAM ni arriesgar un desbordamiento, el informe imprime el **mínimo de pila libre** de cada tarea (`uxTaskGetStackHighWaterMark`). Si una tarea se acerca a 0 hay que darle más pila; si le sobra mucho se puede reducir.

## Qué se puede romper y cómo está cubierto

| Riesgo | Cobertura |
|---|---|
| El celular se desconecta a medias | Se limpian `EV_CONECTADO` y `EV_HABLAR`, se reinicia el anuncio BLE |
| La IMU deja de contestar | Tras 10 fallos se marca ausente y se reintenta cada 2 s. El flag del paquete avisa a la app |
| El ADS1115 falla en I²C | Devuelve 0 y se reporta como evento (no se queda esperando) |
| La esclava se apaga | La mano esclava solo cuenta como presente si su último dato tiene < 150 ms |
| El maestro se apaga | La esclava solo cree que "hablar" está activo si el aviso tiene < 3 s |
| La cola de lecturas se llena | Se descarta la más vieja, no se bloquea Sensores |
| Dos tareas escriben al serial a la vez | Mutex del serial |

Los códigos se pueden revisar en [`firmware/maestro_mano_derecha/`](../firmware/maestro_mano_derecha/maestro_mano_derecha.ino) (la cabecera del archivo resume toda la arquitectura).
