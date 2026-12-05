# 08 · Reconocimiento personal (kNN, "TinyML")

[← 07 · Procesamiento de señal](07-procesamiento-de-senal.md) · Siguiente: [09 · Calibración y uso](09-calibracion-y-uso.md)

Archivo: [`TinyMl.kt`](../app/src/main/java/com/equipo4/guantetraductor/TinyMl.kt). Aprende **dentro del teléfono**, sin computadora, sin Python y sin librerías: agregar una seña nueva es grabar sus tomas y queda aprendida al instante.

## Por qué kNN y no una red neuronal

| | kNN con las tomas del usuario | Red neuronal entrenada fuera |
|---|---|---|
| Agregar una seña | Grabar 4 a 8 tomas. **Al instante** | Recolectar datos, entrenar en una PC, convertir, reinstalar |
| Pocos datos | Funciona con unas cuantas tomas | Necesita cientos de ejemplos por clase |
| Se adapta a cada persona | Sí, es **personal por diseño** | El modelo promedia a todos |
| Explicable | Se puede decir *"se parece a la toma 3 de HOLA"* | Caja negra |
| Cómputo en el teléfono | Una distancia contra unas decenas de vectores | Inferencia de red |
| Desventaja | No generaliza entre personas; la calidad depende de las tomas | — |

El repositorio conserva el script de la primera idea, entrenar fuera de la app ([`tools/entrenar_vozin.py`](../tools/entrenar_vozin.py)). Ya no se usa: ahora el aprendizaje ocurre dentro de la app y no hace falta ese ciclo de exportar datos, entrenar en una PC y reinstalar.

## Cómo funciona, paso a paso

```mermaid
flowchart TD
    A["Paquete a 50 Hz<br/>22 canales"] --> B["Ventana deslizante<br/>de 50 muestras (~1 s)"]
    B --> C["Cada 10 muestras (0.2 s)<br/>calcular características"]
    C --> D["88 características<br/>22 canales × (media, mín, máx, desv.)"]
    D --> E["Normalizar<br/>(puntaje z)"]
    E --> F["Distancia al ejemplo más<br/>cercano de cada seña"]
    F --> G{"d1 ≤ umbral<br/>y margen ≥ 25 %"}
    G -- no --> H["SIN SEÑA / DUDA"]
    G -- sí --> I["candidata"]
    I --> J{"3 iguales<br/>seguidas"}
    J -- sí --> K["CONFIRMADA → habla"]
    J -- no --> C
```

### 1 · Los 22 canales

Por mano: **5 dedos** (en % de doblez) + **6 de IMU** (`ax ay az gx gy gz` crudos) = 11. Con dos manos: **22 canales**. Si una mano no llega, sus canales valen 0.

### 2 · Las 88 características de una ventana

Para cada canal $c$ y una ventana de $n = 50$ muestras:

| Característica | Qué describe |
|---|---|
| media | La **forma** promedio de la mano |
| mínimo | El extremo inferior del movimiento |
| máximo | El extremo superior del movimiento |
| desviación estándar | **Cuánto se movió** durante la ventana |

$22 \times 4 = 88$. Las medias capturan *cómo está la mano*; las desviaciones y extremos capturan *cómo se mueve*. Con esto el mismo vector distingue una letra estática (desviación ≈ 0) de una palabra con movimiento.

### 3 · Ejemplos de entrenamiento

Cada **toma** de ~2 s se corta en ventanas de 50 con paso de 10, así que genera **varias ventanas** (un ejemplo cada una). Una toma necesita al menos **25 paquetes** (0.5 s); si no, se descarta. Todo se guarda en `mis_senas.txt` (almacenamiento privado de la app), una línea por ventana:

```text
nombre ⇥ toma ⇥ 88 números separados por coma
```

Las señas se recalculan al cargar el archivo, así que cambiar la normalización **no obliga a volver a grabar**.

### 4 · Normalización (puntaje z)

Los canales tienen escalas muy distintas (porcentajes de 0 a 100, giroscopio de miles de cuentas). Sin normalizar, el giroscopio dominaría la distancia. Para cada característica $i$:

$$
z_i = \frac{x_i - \mu_i}{\max(\sigma_i,\ 1)}
$$

con $\mu_i$ y $\sigma_i$ calculados sobre todos los ejemplos guardados. El **piso de 1** en la desviación evita que un canal casi constante (por ejemplo un dedo que no se mueve nunca) se amplifique hasta volverse ruido.

#### Dos grupos: quietas y con movimiento

Al grabar palabras (mucho movimiento) junto a letras (casi quietas), la desviación compartida se inflaba y **aplastaba las diferencias entre letras**: dejaban de detectarse tras grabar palabras. La solución:

1. Se calcula la **energía de movimiento** de cada seña: promedio de la desviación del giroscopio (6 canales de giro, dos manos).
2. Si hay señas muy quietas y muy movidas (`hi > 150` y `hi > 4 × lo`), se define un umbral geométrico $\sqrt{lo \cdot hi}$ y se forman **dos grupos**.
3. Cada grupo tiene **su propia media, desviación y umbral**.
4. Al reconocer, se decide el grupo por la energía de la ventana actual y **solo se compara contra ejemplos de ese grupo**.

Si todas las señas se mueven parecido, hay un solo grupo y todo funciona como antes.

### 5 · Distancia

Distancia euclidiana entre el vector normalizado y cada ejemplo, escalada:

$$
d(\mathbf{a}, \mathbf{b}) = \frac{1}{3}\sqrt{\sum_{i=1}^{88} (a_i - b_i)^2}
$$

El factor $1/3$ es solo de escala para que los valores típicos queden en un rango manejable. Por cada seña se toma la **mejor distancia** (el ejemplo más cercano de esa seña): $d_1$ la menor de todas y $d_2$ la siguiente.

### 6 · Umbral automático: ¿se parece lo suficiente?

Si la ventana actual está **lejos de todo** lo que se grabó, no es una seña y no debe decir nada. El umbral se calcula solo, con los datos del usuario, por **validación dejando una toma fuera**:

1. Para cada ejemplo $a$, se busca la distancia al ejemplo más cercano **de la misma seña pero de otra toma**.
2. Se toma el **percentil 90** de esas distancias.
3. Umbral $= \max(1.8 \times P_{90},\ 3)$.
4. Si hay menos de 4 distancias disponibles (muy pocos datos), se usa **8** fijo.

Así el umbral refleja qué tan **consistente es esa persona** repitiendo sus señas: una persona muy constante tiene un umbral estricto, una más variable uno más holgado.

### 7 · Margen: ¿es claramente esa seña y no otra?

$$
\text{margen} = 1 - \frac{d_1}{d_2} \ge 0.25
$$

Si la mejor y la segunda mejor están casi empatadas ($d_1 \approx d_2$, margen ≈ 0), el sistema **duda** y no dice nada. Es mejor callar que decir mal.

### 8 · Confirmación: tres seguidas

Para evitar falsos positivos por un instante de ruido, la misma predicción debe repetirse **3 veces seguidas** (`CONFIRM = 3`, ≈ 0.6 s de la seña mantenida). Una vez confirmada se dice **una sola vez** por gesto; para repetir la misma letra hay que pasar por *sin seña* o por *reposo* entre una y otra.

## Estados del reconocedor

```mermaid
stateDiagram-v2
    [*] --> LLENANDO: ventana < 25 muestras
    LLENANDO --> EVALUANDO: ≥ 25 muestras
    EVALUANDO --> SIN_SENA: d1 > umbral
    EVALUANDO --> REPOSO: la mejor es "reposo"
    EVALUANDO --> DUDA: margen < 25 %
    EVALUANDO --> CANDIDATA_1: seña clara
    CANDIDATA_1 --> CANDIDATA_2: misma seña
    CANDIDATA_2 --> CONFIRMADA: misma seña (3/3)
    CANDIDATA_1 --> EVALUANDO: otra seña
    CANDIDATA_2 --> EVALUANDO: otra seña
    CONFIRMADA --> EVALUANDO: sigue la ventana
    SIN_SENA --> EVALUANDO
    REPOSO --> EVALUANDO
    DUDA --> EVALUANDO
```

| Estado | En pantalla (línea "en vivo" de *Mis señas*) |
|---|---|
| Sin seña | `—` |
| Reposo | `reposo` |
| Duda | La seña con **claridad baja** |
| Candidata | La seña con su % de claridad |
| Confirmada | La app habla |

## La seña "reposo"

`reposo` es una seña especial: **significa "silencio"**. Se graba con la mano relajada. Cuando la mejor coincidencia es `reposo`, no se dice nada y se reinicia el conteo. Sirve para que la mano relajada no se confunda con una letra y para permitir **repetir letras** (pasar por reposo entre una y otra).

## Cuándo está activo

| Condición | Resultado |
|---|---|
| Menos de 2 señas distintas guardadas | **No activo**; se usan las plantillas de letras |
| 2 o más señas distintas | **Activo**; reemplaza a las plantillas |
| El guante no está en modo hablar | No evalúa |

## Parámetros (en `TinyMl.kt`)

| Constante | Valor | Qué controla |
|---|:-:|---|
| `WINDOW` | 50 | Tamaño de la ventana (≈ 1 s a 50 Hz) |
| `STEP` | 10 | Cada cuántas muestras se predice (0.2 s) |
| `CONFIRM` | 3 | Predicciones iguales seguidas para aceptar |
| `MIN_MARGIN` | 0.25 | Claridad mínima de la ganadora frente a la segunda |
| `REST_LABEL` | `"reposo"` | Nombre de la seña de silencio |
| Umbral | $\max(1.8 P_{90}, 3)$ | Qué tan lejos puede estar una ventana de lo grabado |

## Recomendaciones para grabar bien

| Recomendación | Por qué |
|---|---|
| **4 a 8 tomas** por seña | Más tomas = umbral más fiel a la variación real |
| Mover un poco la mano entre toma y toma | Que el modelo vea la variación natural |
| Grabar **reposo** | Para que la mano relajada no se confunda con una letra |
| Palabras con movimiento claro | La desviación del giroscopio las separa de las letras |
| Dos señas que se confunden → más tomas o una variante distinta | Los flex no ven la posición del pulgar ni la separación de dedos |
| Tras recalibrar o cambiar de sensor, **volver a grabar** | Cambian las escalas |

## Limitaciones

- **Personal:** las señas de una persona no sirven para otra.
- **Hardware:** los flex no ven la posición del pulgar ni la separación entre dedos (U/V, S/T parecen iguales).
- **Sin memoria de contexto:** cada ventana se evalúa sola; no hay modelo de lenguaje.
- **Sin medición formal de precisión** (ver [11](11-pruebas-y-resultados.md)).
