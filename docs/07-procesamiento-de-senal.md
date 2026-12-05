# 07 · Procesamiento de señal

[← 06 · La app](06-app.md) · Siguiente: [08 · Reconocimiento](08-reconocimiento-tinyml.md)

Todo ocurre en la app (`GloveEngine.kt` y `SignalProcessing.kt`). Por cada mano hay **5 filtros de Kalman** (uno por dedo) y **1 EKF de orientación**. Total: **12 filtros pequeños e independientes**.

```mermaid
flowchart LR
    A["cuenta cruda<br/>de cada dedo"] --> B["calibración<br/>→ % de doblez"]
    B --> C["Kalman del dedo<br/>2 estados"]
    C --> D["% filtrado<br/>(0 a 100)"]
    G["giroscopio<br/>(rad/s)"] --> E["EKF de orientación<br/>cuaternión · 4 estados"]
    H["acelerómetro<br/>(g)"] --> E
    E --> I["roll · pitch"]
```

## 1 · Calibración: de cuentas a porcentaje

Cada dedo, de cada mano, tiene dos valores guardados: la cuenta con la **mano abierta** (`open`) y con el **puño** (`closed`). El porcentaje de doblez es una interpolación lineal:

$$
z_i = 100 \cdot \frac{\text{raw}_i - \text{open}_i}{\text{closed}_i - \text{open}_i}
$$

Si el rango `|closed − open|` es menor que 20 cuentas, el dedo se considera sin información y se devuelve 0. La pantalla de calibración avisa "rango muy pequeño" si el rango es menor a 80 cuentas.

**Por qué por dedo y por mano:** cada sensor flex tiene resistencia distinta y cada dedo recorre un arco distinto. Además el dedo directo al ESP32 (12 bits) y los del ADS1115 (16 bits) tienen escalas diferentes: la calibración las normaliza a 0 a 100 %.

**Procedimiento:** por mano, **mano abierta** (cuenta regresiva de 1 s, se mantiene 2 s) y **puño** (igual). Se promedian las lecturas de esos 2 s.

> Si se cambia el sensor, el ADC o el cableado, hay que **recalibrar y volver a grabar las señas**, porque las cuentas cambian de escala.

## 2 · Filtro de Kalman de un dedo

### Qué problema resuelve

La lectura cruda de un flex es ruidosa. Un promedio móvil la suaviza pero **la retrasa**. El Kalman suaviza **sin tanto retraso** porque además de la posición estima la **velocidad** del dedo y la usa para predecir hacia dónde va.

### Vectores y matrices

**Estado** (2 × 1): posición en % de doblez y velocidad en %/s.

$$
\mathbf{x}_k = \begin{bmatrix} p_k \\ v_k \end{bmatrix}
$$

**Modelo de movimiento** (velocidad constante entre muestras, con $\Delta t$ ≈ 20 ms):

$$
\mathbf{F} = \begin{bmatrix} 1 & \Delta t \\ 0 & 1 \end{bmatrix}, \qquad
\mathbf{H} = \begin{bmatrix} 1 & 0 \end{bmatrix}
$$

**Ruido del proceso**, modelo de aceleración aleatoria con desviación $\sigma_a$:

$$
\mathbf{Q} = \sigma_a^2 \begin{bmatrix} \Delta t^4/4 & \Delta t^3/2 \\ \Delta t^3/2 & \Delta t^2 \end{bmatrix}
$$

**Ruido de la medición:** $R = \sigma_m^2$.

### Ecuaciones (cada paquete)

**Predecir**

$$
\hat{\mathbf{x}}_{k|k-1} = \mathbf{F}\,\hat{\mathbf{x}}_{k-1}, \qquad
\mathbf{P}_{k|k-1} = \mathbf{F}\,\mathbf{P}_{k-1}\,\mathbf{F}^{\top} + \mathbf{Q}
$$

**Corregir** con la lectura $z_k$:

$$
S = \mathbf{H}\mathbf{P}_{k|k-1}\mathbf{H}^{\top} + R, \qquad
\mathbf{K} = \mathbf{P}_{k|k-1}\mathbf{H}^{\top} S^{-1}
$$

$$
\hat{\mathbf{x}}_k = \hat{\mathbf{x}}_{k|k-1} + \mathbf{K}\,(z_k - \mathbf{H}\hat{\mathbf{x}}_{k|k-1}), \qquad
\mathbf{P}_k = (\mathbf{I} - \mathbf{K}\mathbf{H})\,\mathbf{P}_{k|k-1}
$$

### Qué significa cada símbolo

| Símbolo | Significado | Valor |
|---|---|---|
| $p$, $v$ | Posición (% de doblez) y velocidad (%/s) del dedo | estimados |
| $\Delta t$ | Tiempo entre paquetes, tomado de las marcas de tiempo del guante | ≈ 0.02 s (se usa 0.02 si el dato es inválido o > 0.5 s) |
| $\mathbf{F}$ | Cómo evoluciona el estado: la posición avanza velocidad × tiempo | — |
| $\mathbf{H}$ | Qué parte del estado vemos: solo la posición | `[1 0]` |
| $\mathbf{P}$ | **Covarianza**: cuánta incertidumbre tenemos del estado | ver abajo |
| $\mathbf{Q}$ | Cuánto puede cambiar el dedo de forma imprevista entre muestras | $\sigma_a$ = **1000 %/s²** |
| $R$ | Cuánto se equivoca el sensor | $\sigma_m$ = **5 %** → $R$ = 25 |
| $S$ | Incertidumbre total de la innovación (predicción + sensor) | — |
| $\mathbf{K}$ | **Ganancia de Kalman**: cuánto confiar en la lectura nueva | entre 0 y 1 |
| $z_k - \mathbf{H}\hat{\mathbf{x}}$ | **Innovación**: lo que la lectura dice vs. lo que se esperaba | — |

### La covarianza, explicada

$\mathbf{P}$ es una matriz de 2 × 2 que mide cuánto **dudamos** de la estimación:

- $P_{00}$: incertidumbre de la posición (en %²).
- $P_{11}$: incertidumbre de la velocidad (en (%/s)²).
- $P_{01}$: cuánto se relacionan los errores de posición y velocidad.

**Cómo se comporta:**

1. **Al arrancar** $P_{00} = R = 25$ (confiamos tanto en la posición como en la lectura) y $P_{11} = 1000$ (la velocidad es un misterio).
2. **Al predecir, $\mathbf{P}$ crece.** Sumar $\mathbf{Q}$ dice "ha pasado tiempo y el dedo pudo moverse de forma imprevista, ya sabemos menos".
3. **Al corregir, $\mathbf{P}$ baja.** Una lectura nueva es información, así que $(\mathbf{I} - \mathbf{K}\mathbf{H})$ la reduce.
4. **Se llega a un equilibrio**: lo que crece por $\mathbf{Q}$ en cada paso se compensa con lo que baja por la medición. En ese punto $\mathbf{K}$ se estabiliza.

**Ajuste de los dos parámetros:**

| Si subes… | Efecto |
|---|---|
| $\sigma_a$ (más proceso) | $\mathbf{P}$ crece más → $\mathbf{K}$ sube → **más rápido y más ruido** |
| $\sigma_m$ (más ruido de sensor) | $S$ crece → $\mathbf{K}$ baja → **más suave y más lento** |

Los valores por defecto del código son $\sigma_a$ = 1000 %/s² (un dedo puede cerrarse en una fracción de segundo, así que el filtro debe permitir aceleraciones grandes) y $\sigma_m$ = 5 %. Son **parámetros de ajuste elegidos probando**, no valores medidos con un instrumento; se pueden cambiar en el constructor de `FlexKalman`.

## 3 · EKF de orientación (IMU)

### Qué problema resuelve

El **giroscopio** da la velocidad de giro con mucha precisión a corto plazo, pero al integrarlo **se desvía** con el tiempo. El **acelerómetro** da la dirección de la gravedad, estable a largo plazo, pero se contamina cuando la mano acelera. El EKF combina los dos: **predice con el giroscopio y corrige con el acelerómetro**.

Es *extendido* (EKF) porque la relación entre la orientación y lo que mide el acelerómetro **no es lineal**, y hay que linealizarla con un jacobiano.

### Vectores

**Estado** (4 × 1): cuaternión unitario de orientación.

$$
\mathbf{q} = \begin{bmatrix} w & x & y & z \end{bmatrix}^{\top}
$$

**Entradas:** giroscopio $\boldsymbol{\omega} = [\omega_x, \omega_y, \omega_z]$ en rad/s (con el sesgo ya restado) y acelerómetro normalizado $\mathbf{a}$ en g.

**Por qué cuaternión y no ángulos de Euler:** evita el bloqueo de cardán (*gimbal lock*), la matemática de la predicción es lineal en $\mathbf{q}$ y no tiene singularidades.

### Predecir (con el giroscopio)

$$
\mathbf{F} = \mathbf{I} + \tfrac{1}{2}\Delta t\,\boldsymbol{\Omega}(\boldsymbol{\omega}), \qquad
\boldsymbol{\Omega}(\boldsymbol{\omega}) = \begin{bmatrix}
0 & -\omega_x & -\omega_y & -\omega_z \\
\omega_x & 0 & \omega_z & -\omega_y \\
\omega_y & -\omega_z & 0 & \omega_x \\
\omega_z & \omega_y & -\omega_x & 0
\end{bmatrix}
$$

$$
\mathbf{q}_{k|k-1} = \frac{\mathbf{F}\mathbf{q}_{k-1}}{\|\mathbf{F}\mathbf{q}_{k-1}\|}, \qquad
\mathbf{P}_{k|k-1} = \mathbf{F}\mathbf{P}_{k-1}\mathbf{F}^{\top} + \mathbf{Q}, \quad \mathbf{Q} = 10^{-6}\,\Delta t\;\mathbf{I}
$$

(El cuaternión se **renormaliza** después de cada paso para que siga siendo unitario.)

### Corregir (con el acelerómetro)

**Modelo de medición:** con la orientación actual, ¿hacia dónde debería apuntar la gravedad en el marco del sensor?

$$
h(\mathbf{q}) = \begin{bmatrix}
2(xz - wy) \\
2(wx + yz) \\
w^2 - x^2 - y^2 + z^2
\end{bmatrix}
$$

**Jacobiano** (3 × 4), la derivada de $h$ respecto a $\mathbf{q}$:

$$
\mathbf{H} = \begin{bmatrix}
-2y & 2z & -2w & 2x \\
2x & 2w & 2z & 2y \\
2w & -2x & -2y & 2z
\end{bmatrix}
$$

**Ecuaciones de actualización:**

$$
\mathbf{S} = \mathbf{H}\mathbf{P}\mathbf{H}^{\top} + \mathbf{R}\;(3\times3), \qquad
\mathbf{K} = \mathbf{P}\mathbf{H}^{\top}\mathbf{S}^{-1}\;(4\times3)
$$

$$
\mathbf{q} \leftarrow \mathbf{q} + \mathbf{K}\,(\mathbf{a} - h(\mathbf{q})), \qquad
\mathbf{P} \leftarrow (\mathbf{I} - \mathbf{K}\mathbf{H})\,\mathbf{P}
$$

### Parámetros

| Símbolo | Significado | Valor |
|---|---|---|
| $\mathbf{R}$ | Ruido del acelerómetro | $0.03^2\,\mathbf{I}$ |
| $\mathbf{Q}$ | Ruido del proceso (cuánto se desvía el giroscopio) | $10^{-6}\,\Delta t\;\mathbf{I}$ |
| $\mathbf{P}_0$ | Covarianza inicial | $0.1\,\mathbf{I}$ |
| Condición | Solo se corrige si la mano **no está acelerando fuerte**: la norma del acelerómetro debe estar a menos de 0.25 g de 1 g, es decir $\lvert\,\lVert\mathbf{a}\rVert - 1\,\rvert < 0.25$ | — |

**Por qué la condición:** el acelerómetro mide gravedad **más** la aceleración propia de la mano. Si $\|\mathbf{a}\|$ se aleja de 1 g, la lectura ya no es solo gravedad y corregir con ella **empeoraría** la estimación. En esos instantes el filtro confía solo en el giroscopio.

### De cuaternión a ángulos

$$
\text{roll} = \operatorname{atan2}(h_y, h_z), \qquad
\text{pitch} = \operatorname{atan2}\!\big(-h_x,\ \sqrt{h_y^2 + h_z^2}\big)
$$

### Sesgo del giroscopio

Un giroscopio quieto debería leer 0, pero lee un pequeño **sesgo**. La app lo estima aparte (`HandProcessor`), con un promedio móvil exponencial que solo se actualiza cuando la mano está casi quieta (magnitud < 6 °/s) y lo resta antes de entrar al EKF. **No forma parte del estado del filtro**.

### Qué no hace

**No estima el rumbo (yaw).** El MPU6050 no tiene magnetómetro, y la gravedad no dice nada del giro alrededor del eje vertical. Por eso solo se usan **roll y pitch**.

## Por qué 12 filtros chicos y no uno grande

Un solo filtro con todos los estados (10 dedos × 2 + 2 cuaterniones × 4 = **28 estados**) sería posible, pero:

| | 12 filtros chicos | 1 filtro grande |
|---|---|---|
| Cálculo por paquete | Matrices de 2×2, 4×4 y 3×3 | Inversión de una matriz mucho mayor |
| Modelo | Cada filtro es lineal o casi | Habría que modelar correlaciones dedo-dedo que no tenemos |
| Fallas | Si una IMU o un dedo falla, solo ese filtro se ve afectado | Un dato malo contamina todo |
| Ajuste | Dos parámetros comprensibles por tipo | Una matriz de covarianza enorme sin datos para ajustarla |

Los dedos no comparten un modelo físico conocido entre sí, y las dos manos son independientes. Un filtro grande **no aportaría información** y sí costaría cálculo y complejidad.
