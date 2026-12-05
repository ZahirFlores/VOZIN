# 13 · Problemas y soluciones

[← 12 · Decisiones](12-decisiones-de-diseno.md) · [Volver al README](../README.md)

Dos partes: **guía rápida** de síntomas comunes y **bitácora** de los problemas reales que tuvimos durante el desarrollo, con lo que se diagnosticó y se hizo.

## Guía rápida

| Síntoma | Causa probable | Qué hacer |
|---|---|---|
| El maestro "ocupa más del 100 %" al compilar | *Partition Scheme* por defecto | Elegir **Huge APP (3MB No OTA/1MB SPIFFS)** |
| La ESP32 no aparece en el puerto | Cable solo de carga, o falta el driver CP2102/CH340 | Probar otro cable de datos e instalar el driver |
| El Arduino IDE no lista la placa | Está fuera de la lista corta | *Select other board and port* y buscar **ESP32 Dev Module** |
| Error al subir el programa | Velocidad de carga alta o cable flojo | Bajar a 115200 y mantener *BOOT* al iniciar la carga si hace falta |
| La app no encuentra el guante | Permisos, Bluetooth apagado o nombre distinto | Revisar permisos; el nombre debe ser `GuanteSenas` |
| "Mano izquierda (esclava): SIN DATOS" | `CANAL_ESPNOW` distinto o esclava apagada | Mismo canal en las dos; encender la esclava |
| Un dedo lee valores al azar | Sensor sin conectar | Desactivarlo en la calibración o conectarlo |
| Un dedo marca 0 % a ratos | Falso contacto (ver bitácora 2) | Reflujo de soldadura, reasentar la ESP32 |
| "Rango muy pequeño" al calibrar | Divisor mal montado o sensor poco doblado | Revisar resistencia de 22 kΩ y montaje |
| IMU "no detectada" | Dirección o cableado I²C | Teclear `/i2c`; revisar SDA 21, SCL 22, 3V3, GND y AD0 |
| Se desconecta con la pantalla apagada | Optimización de batería | Desactivarla para la app |
| No suena la voz | Sin voz en español instalada | Instalar una en los ajustes del teléfono |
| Dos señas se confunden | Posiciones muy parecidas, o pocas tomas | Más tomas o una variante distinta |
| *Mis señas* no dice nada | Menos de 2 señas distintas guardadas, o `reposo` solamente | Ver bitácora 5 |

---

## Bitácora de problemas reales

### 1 · El pulgar del guante izquierdo no se leía

**Síntoma.** El pulgar marcaba ~0 y solo subía a 200–300 cuentas al presionar la base del sensor.

**Qué significa.** Si al presionar la base aparece algo de voltaje, **llega señal**: el divisor y el conector tienen algo de contacto. Pero un pulgar en 0 en reposo apunta a que el nodo del divisor está pegado a GND (se perdió el lado de 3V3) o a un canal del ADS1115 que no entrega la lectura.

**Cómo se separó la causa.** En la mano izquierda el pulgar entra por el canal **A0** del ADS1115. Con la bandera `PULGAR_DIRECTO 1` el firmware lee ese dedo **directo del GPIO36** (con escala de 12 bits) y no por A0:

```cpp
#define PULGAR_DIRECTO 1
#if PULGAR_DIRECTO
const int8_t CANAL_ADS[5] = {-1, 1, 2, -1, 3};   // J3 directo (GPIO36)
#else
const int8_t CANAL_ADS[5] = {0, 1, 2, -1, 3};    // A0 → J3
#endif
```

| Resultado con `PULGAR_DIRECTO 1` | Conclusión |
|---|---|
| El pulgar lee ~1800–2100 y responde | El canal A0 del ADS (o su cable) era el problema |
| Sigue en 0 | **No** es el ADS: es el sensor, su cable/soldadura o el conector J3 |

**Una trampa conocida:** cambiar los pines en el código (por ejemplo intercambiar pulgar y anular) **no mueve la falla** si el dedo se lee por otra ruta (ADS vs. pin directo): la falla sigue al hardware, no al número de pin.

**Comprobaciones con multímetro** (guante sin energía): sensor solo ~10–25 kΩ y cambiante; resistencia de 22 kΩ; **sin** continuidad entre el nodo de señal y GND; continuidad 3V3 del conector ↔ 3V3 de la ESP32 flexionando el cable.

> **COMPLETAR (equipo):** causa final encontrada y qué se hizo (cambio de sensor, resoldado, valor definitivo de `PULGAR_DIRECTO`).

### 2 · Un dedo marca 0 % a ratos

**Síntoma.** El índice o el anular salían bien sobre la mesa y marcaban 0 % al levantar el guante.

**Interpretación.** El divisor es 3V3 → 22 kΩ → nodo → flex → GND. Si el nodo lee **≈ 0**, el nodo quedó a GND: se perdió el 3V3 (soldadura fría en la resistencia o en el pin 3V3 del conector) y el sensor lo jala a tierra. Si lee **≈ 4056**, el sensor está abierto. Que pase al **mover** el guante apunta a un **falso contacto mecánico**, no al código.

**Cómo se comprueba.** El firmware imprime cada 3 s el mínimo y máximo crudo de cada dedo con diagnóstico:

| Aviso | Significa |
|---|---|
| `<-- INTERMITENTE` | Falso contacto: salta entre tierra y abierto |
| `<-- a GND` | Se perdió el 3V3 o la resistencia |
| `<-- ABIERTO` | Se perdió el sensor o el cable |

Además, `/diag` imprime los valores crudos al instante. **Arreglo:** reflujo de estaño en la resistencia y en los pines del conector y reasentar la ESP32 en J1/J2.

### 3 · El bus I²C se caía

**Síntoma.** La IMU a veces dejaba de contestar, o el ADS1115 devolvía 0.

**Qué se hizo:**

- Bajar el reloj del bus a **100 kHz** (más tolerante a cables largos y contactos flojos).
- Escaneo del bus al arrancar y comando `/i2c`.
- Si la IMU falla **10 lecturas seguidas** se marca ausente y se **vuelve a buscar cada 2 s**; el *flag* del paquete BLE avisa a la app.
- Si el ADS1115 falla, devuelve 0 y se registra como evento, sin quedarse esperando.

**Causa sospechada:** contactos. No se midió con osciloscopio, así que no se confirmó. Ver "Qué cambiaríamos" en [12](12-decisiones-de-diseno.md).

### 4 · Las letras dejaron de detectarse después de grabar palabras

**Síntoma.** Las letras funcionaban bien. Después de grabar palabras, las **palabras** se reconocían, pero las **letras** ya no.

**Causa.** Todas las señas compartían una sola normalización (media y desviación por característica). Las palabras tienen mucho movimiento, y eso **inflaba la desviación** de los canales de giroscopio; al normalizar, las diferencias finas entre letras (casi quietas) quedaban aplastadas y las distancias entre letras se volvían muy pequeñas frente al umbral.

**Arreglo.** Normalización **por grupo** (señas quietas / señas con movimiento) con umbral propio por grupo, decidido por la energía de giroscopio. Explicado en [08](08-reconocimiento-tinyml.md#dos-grupos-quietas-y-con-movimiento). No obliga a regrabar: las señas se recalculan al cargar.

### 5 · "Mis señas" dejó de decir cosas después de borrar todo

**Síntoma.** Se borró lo aprendido por accidente; al grabar de nuevo la grabación funcionaba, pero al hacer las señas no se decía nada, mientras que las letras del modo normal sí funcionaban.

**Por qué ocurre.** Los dos modos de reconocimiento son **excluyentes**: las plantillas solo se usan mientras *Mis señas* **no** está listo. Que las letras normales funcionaran indica que *Mis señas* no se había activado: eso pasa con **menos de 2 señas distintas guardadas** (`ready = labels >= 2`).

**Qué revisar:**

1. El texto de estado: debe decir *"Aprendidas N señas · M tomas"*. Si dice *"Graba al menos 2 señas…"*, falta una seña más.
2. Que cada toma haya guardado: una toma con menos de 25 paquetes se descarta (el contador de tomas no sube).
3. Que sean **2 nombres distintos**; `reposo` cuenta como una seña.
4. Que el guante esté en **Hablar**.
5. La línea de prueba en vivo: `—` (lejos de todo, más tomas), otra seña con claridad baja (confusión), o la seña correcta con claridad alta (basta con mantenerla ~0.6 s).

### 6 · El programa del maestro no cabía en la ESP32

**Síntoma.** El compilador decía que el programa ocupaba más del 100 % del espacio.

**Causa y arreglo.** BLE + Wi-Fi + FreeRTOS + el código del proyecto superan el esquema de particiones por defecto. Cambiar a **Huge APP (3MB No OTA/1MB SPIFFS)**. El costo: no hay actualización inalámbrica (OTA), que no se usa.

### 7 · El rango útil del ADC interno era muy pequeño

**Síntoma.** Con el ADC del ESP32 un dedo recorría unas **210 cuentas** entre mano abierta y puño (≈ 1930 a 2140).

**Arreglo.** ADS1115 (16 bits) para cuatro dedos por mano. Detalle en [02](02-hardware.md) y [12](12-decisiones-de-diseno.md). Al cambiar de escala hay que **recalibrar y regrabar las señas**.

### 8 · ADC2 no funciona con Wi-Fi

**Síntoma/riesgo.** Los pines del ADC2 del ESP32 no se pueden leer mientras el Wi-Fi está activo, y ESP-NOW lo necesita.

**Arreglo.** Todos los pines analógicos usados son de **ADC1**: GPIO 36, 39, 34, 35 y 32.

### 9 · La mano derecha es la imagen espejo de la izquierda

**Síntoma.** Con la misma PCB, en el guante derecho J3 queda en el meñique y J7 en el pulgar: los dedos aparecían cruzados.

**Arreglo.** El arreglo `POS_DE_DEDO` mapea cada dedo a su conector: `{4,1,2,3,0}` en la derecha y `{0,1,2,3,4}` en la izquierda. La app siempre recibe los dedos en orden pulgar → meñique. Ver [02](02-hardware.md#mano-derecha-reflejada).

### 10 · Al cambiar los roles (maestro en la derecha)

**Síntoma.** Con el maestro movido a la mano derecha, los textos y comentarios del firmware decían "izquierda/derecha" al revés.

**Arreglo.** Banderas `MAESTRO_ES_DERECHA` y `NOM_PROPIA`/`NOM_OTRA`; el paquete BLE siempre pone la mano izquierda en el primer bloque y la derecha en el segundo, con sus *flags*. En el código del maestro, las variables llamadas `derecha` por historia significan "la otra mano" (hay una nota en el archivo).
