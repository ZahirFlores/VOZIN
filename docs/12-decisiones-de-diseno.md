# 12 · Decisiones de diseño

[← 11 · Pruebas](11-pruebas-y-resultados.md) · Siguiente: [13 · Problemas y soluciones](13-problemas-y-soluciones.md)

Cada decisión con **qué se eligió, por qué y qué alternativa existía**. Al final, qué cambiaríamos con más tiempo.

## Resumen

| Decisión | Elegido | Alternativa |
|---|---|---|
| Dónde se procesa | En el **celular** | En el ESP32 |
| Enlace entre guantes | **ESP-NOW** (broadcast) | BLE entre las dos ESP32, cable, una sola ESP32 |
| Enlace al celular | **BLE** | Wi-Fi, Bluetooth clásico |
| Sensado del doblez | **Flex + divisor + ADS1115** | Solo ADC del ESP32, sensores de efecto Hall |
| Estructura del firmware | **FreeRTOS** con 4 tareas | `loop()` único |
| Filtro de dedos | **Kalman de 2 estados** | Promedio móvil |
| Orientación | **EKF con cuaternión** | Filtro complementario, ángulos de Euler |
| Reconocimiento | **kNN con ventanas de 88 características** | Red neuronal, DTW, plantillas fijas |
| Aprendizaje | **Dentro de la app**, por persona | Modelo global entrenado en PC |
| Alimentación | **USB** | Batería LiPo |

## 1 · Procesar en el celular

**Por qué:** el teléfono tiene potencia de sobra, se actualiza con la app (sin reflashear los guantes), guarda las señas de cada persona y ya tiene voz, pantalla, vibración y micrófono. El ESP32 solo lee y transmite.

**Costo:** el guante sin la app no sirve, y hay que mover 54 bytes a 50 Hz por BLE (≈ 2.7 kB/s, muy por debajo de la capacidad del enlace).

## 2 · ESP-NOW entre manos

**Por qué:** no necesita router, ni emparejamiento, ni direcciones MAC configuradas; la latencia es baja (un salto directo) y usa el mismo radio que el BLE del maestro.

**Costo:** va por difusión y **sin cifrar**: cualquier ESP32 en el canal 1 puede escuchar o inyectar paquetes. Para un prototipo es aceptable, para un producto habría que cifrar con claves ESP-NOW y direcciones MAC fijas.

**Alternativa:** que las dos ESP32 hablen BLE con el celular (dos conexiones, doble consumo de radio y sincronizar dos flujos en la app); o una sola ESP32 en el cuerpo con cables a las dos manos (incómodo).

## 3 · Maestro y esclavo, y por qué los roles son intercambiables

Solo **una** ESP32 habla BLE: la maestra. La esclava manda por ESP-NOW. El paquete BLE lleva *flags* que dicen qué mano es cuál, de modo que la app no depende de qué ESP32 sea la maestra. Por eso el firmware tiene `MAESTRO_ES_DERECHA`: en el proyecto el maestro terminó en la mano derecha, pero el mismo código funciona al revés.

## 4 · ADS1115 en vez del ADC interno

**Por qué:** el ADC del ESP32 es de 12 bits, no lineal y ruidoso; un dedo recorría unas 210 cuentas entre abierto y cerrado, insuficiente para distinguir señas parecidas. El ADS1115 es de 16 bits.

**Costo y trampas:** un módulo más por mano y un bus I²C que puede fallar por contactos. Con ±2.048 V y divisor de 22 kΩ satura si el flex pasa de ≈ 36 kΩ. Y solo tiene **4 canales para 5 dedos**, de modo que un dedo se lee directo (con escala distinta, resuelto en la calibración por dedo).

## 5 · FreeRTOS y no un `loop()`

**Por qué:** el muestreo a 50 Hz debe ser regular mientras el radio reintenta, llegan comandos y se imprime diagnóstico. Con tareas y prioridades, el muestreo siempre gana. La medición de jitter (±1 µs) valida la decisión. Detalle y justificación de cada mecanismo en [04](04-freertos.md).

**Costo:** más complejidad (condiciones de carrera, mutex) y algo más de RAM por las pilas.

## 6 · Kalman por dedo y EKF de orientación, separados

**Por qué por dedo:** el flex es ruidoso y un promedio retrasa; el Kalman estima también la **velocidad** y suaviza con menos retraso. **Por qué EKF con cuaternión:** fusiona giroscopio (preciso, pero deriva) y acelerómetro (estable, pero ruidoso en movimiento), sin singularidades de Euler.

**Por qué 12 filtros pequeños y no uno de 28 estados:** no hay un modelo físico que relacione un dedo con otro, un fallo local no contamina el resto y las matrices chicas son baratas. Ver [07](07-procesamiento-de-senal.md#por-qué-12-filtros-chicos-y-no-uno-grande).

## 7 · kNN y aprendizaje personal

**Por qué:** agregar una seña es grabar 4 a 8 tomas, sin PC ni reentrenamiento. Es explicable y se adapta a **esa** persona. El umbral se calcula solo con las tomas del usuario. Detalle en [08](08-reconocimiento-tinyml.md).

**Costo:** no generaliza entre personas y la calidad depende de las tomas.

**Alternativa:** red neuronal (necesita cientos de ejemplos y un ciclo largo de entrenamiento), *DTW* (más costoso y no necesario con características de ventana) y plantillas fijas por letra (solo sirven para señas quietas; se conservan como modo inicial).

## 8 · Parámetros: elegidos probando

Los valores `σ_a = 1000 %/s²`, `σ_m = 5 %`, `CONFIRM = 3`, `MIN_MARGIN = 0.25`, ventana 50 y paso 10, y el factor 1.8 del umbral son **parámetros de ajuste elegidos probando con el sistema**, no resultados de un estudio formal.

## 9 · USB y no batería

Los guantes se alimentan por USB. La PCB tiene conectores de batería (J12 a J17) y el firmware tiene soporte opcional (`TIENE_DIVISOR_BATERIA`, `BAT:85`), pero **no se usan** en esta versión.

---

## Qué cambiaríamos

| Mejora | Qué resolvería |
|---|---|
| **Sensor para el pulgar y la separación de dedos** (otro flex, un sensor de contacto o una IMU en el pulgar) | Los pares U/V y S/T, hoy casi indistinguibles |
| **Magnetómetro** (MPU9250 o similar) | Rumbo (yaw) y más información de la orientación de la mano |
| **Cifrar ESP-NOW** y direcciones MAC fijas | Seguridad del enlace entre manos |
| **Batería y gestión de energía** | Uso sin cable |
| **Un solo bus I²C robusto** (soldar en vez de conectores, pull-ups revisados, o ADC en la propia PCB) | Los falsos contactos que causaron lecturas intermitentes |
| **Evaluar de forma formal** (precisión, matriz de confusión, latencia) | Cifras reproducibles en vez de impresión de uso |
| **Modelo compartido + ajuste fino por persona** | Reducir el número de tomas que cada usuario debe grabar |
| **Pruebas automáticas** del procesamiento de señal (Kalman y EKF con señales sintéticas) | Detectar regresiones al cambiar parámetros |
| **Modelo de lenguaje o corrector** sobre las letras | Corregir errores de deletreo |
