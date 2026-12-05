# 11 · Pruebas y resultados

[← 10 · Replicar](10-replicar-paso-a-paso.md) · Siguiente: [12 · Decisiones de diseño](12-decisiones-de-diseno.md)

> **Regla de este documento:** solo se publican cifras que se midieron. Lo que no se midió formalmente se dice tal cual y se explica cómo medirlo, para que se pueda reproducir.

## Resumen

| Métrica | Estado | Resultado |
|---|:-:|---|
| Período de muestreo | ✅ Medido | 20 ms (50 Hz) |
| **Jitter del muestreo** | ✅ **Medido** | **19 999 – 20 001 µs** |
| Memoria libre de pila por tarea | ✅ Se imprime cada 3 s | Ver informe del Monitor Serie |
| Enlace ESP-NOW (paquetes en 3 s) | ✅ Se imprime cada 3 s | ≈ 150 con *hablar*, ≈ 30 en reposo (esperado por diseño: 50 Hz y 10 Hz) |
| Funcionamiento de extremo a extremo | ✅ Demostrado | Video de funcionamiento |
| Precisión por seña / matriz de confusión | ⚠️ No medida de forma formal | — |
| Latencia de punta a punta | ⚠️ No medida de forma formal | — |
| Autonomía | Parcial | Los guantes se alimentan por USB, sin embargo la PCB está hecha para conectar una batería lipo de 3.7v y un elevador a 5v|

> **COMPLETAR (equipo):** si hicieron pruebas con números (aciertos de una sesión, tiempos), agréguenlos aquí con la fecha y las condiciones. Una tabla sencilla con 10 repeticiones por seña ya es evidencia válida.

## 1 · Jitter del muestreo (medido)

**Qué se mide:** la regularidad con que la tarea Sensores se despierta cada 20 ms. Importa porque los filtros del celular suponen un intervalo constante.

**Cómo:** la propia tarea mide el tiempo entre despertares con `esp_timer_get_time()` (resolución de 1 µs) y guarda el mínimo y el máximo del período en una sección crítica (`portMUX`). El Monitor imprime los valores cada 3 s.

**Resultado:** el período observado estuvo entre **19 999 y 20 001 µs**, es decir ±1 µs (≈ 0.005 %) sobre los 20 ms.

**Por qué es tan bueno:** `vTaskDelayUntil` espera hasta un instante fijo y no acumula error, la tarea tiene la prioridad más alta (4) y está en el núcleo 1, separada de la pila de radio (núcleo 0). Ver [04 · FreeRTOS](04-freertos.md).

**Cómo reproducirlo:** cargar el firmware, abrir el Monitor Serie a 115200 y leer la línea de jitter del informe de cada 3 s.

## 2 · Demostración de extremo a extremo

> **COMPLETAR:** enlace al video y qué muestra (dos guantes conectados, señas aprendidas, voz saliendo del teléfono).

## 3 · Cómo medir lo que falta

### Precisión por seña y matriz de confusión

1. Grabar 8 tomas de cada seña (ver [09](09-calibracion-y-uso.md)).
2. **En otra sesión** (otro día, guante vuelto a poner) hacer **20 repeticiones** de cada seña.
3. Para cada repetición, anotar si se dijo la seña correcta, otra seña (¿cuál?) o nada.
4. Precisión = aciertos / repeticiones. La matriz de confusión es la tabla *seña hecha × seña dicha*.

Ya se sabe cuáles pares son difíciles por el hardware: **U/V y S/T** (los flex no ven la separación de dedos ni la posición del pulgar).

### Latencia de punta a punta

1. Grabar un video con la pantalla del teléfono y las manos a la vista, a 60 cuadros por segundo o más.
2. Contar los cuadros entre *"la seña queda formada"* y *"empieza el sonido"*.
3. Repetir 20 veces y reportar **mediana y peor caso**.

**Qué esperar por diseño** (no es una medición): la predicción se calcula cada 0.2 s y se necesitan 3 aciertos iguales, así que la latencia mínima ronda 0.6 s desde que la seña se mantiene estable. Es una cota del algoritmo, no un resultado experimental.

### Paquetes perdidos

El campo `seq` (2 bytes) del paquete BLE cuenta cada paquete. En la app, una diferencia mayor a 1 entre dos `seq` consecutivos es un paquete perdido.

## 4 · Pruebas por fases (las que se usaron al construirlo)

| Fase | Qué se prueba | Cómo | Criterio |
|:-:|---|---|---|
| 1 | Cadena sin hardware | `SENSORES_SIMULADOS 1` + simulador de la app | La app dice la palabra simulada |
| 2 | Enlace ESP-NOW | Informe del Monitor Serie del maestro | `llegando`, ~150 paquetes en 3 s con *hablar* |
| 3 | Sensores reales | Mínimo y máximo crudo en el informe | Rango abierta/puño > 80 cuentas; sin avisos `<-- INTERMITENTE`, `<-- a GND` o `<-- ABIERTO` |
| 3b | Orientación | Inclinar la mano a 0°, 45° y 90° | Roll y pitch cambian de forma coherente |
| 3c | ADS1115 | Voltaje del divisor | < 2.048 V (si no, satura) |
| 4 | Reconocimiento | Prueba en vivo de *Mis señas* | La línea en vivo cambia a la seña correcta con claridad alta |

## 5 · Evidencia que acompaña al repositorio

| Evidencia | Dónde |
|---|---|
| Código completo de firmware y app | [`firmware/`](../firmware/), [`app/`](../app/) |
| PCB Rev B | [`hardware/pcb/`](../hardware/pcb/) |
| Presentación interactiva | [`docs/presentacion/`](presentacion/VOZIN_presentacion_interactiva.html) |
| Video del funcionamiento | **COMPLETAR** |
