"""
VOZIN - entrenamiento del modelo (corre en tu computadora, no en el celular).

Uso:
    pip install numpy pandas scikit-learn tensorflow
    python entrenar_vozin.py vozin_datos.csv

Qué hace:
  1. Lee el CSV que exportaste de la app (una fila por paquete, varias "tomas" por seña).
  2. Convierte cada toma en un vector de características (promedio, mínimo, máximo y
     variación de cada sensor). Así sirve tanto para letras fijas como para movimiento.
  3. Entrena una red pequeña y muestra la precisión sobre tomas que NO vio (validación).
  4. Guarda vozin_modelo.tflite y vozin_etiquetas.txt para meterlos en la app.
"""
import sys
import numpy as np
import pandas as pd

def features(g):
    cols = [c for c in g.columns if c not in ("etiqueta", "toma", "t_ms")]
    x = g[cols].to_numpy(dtype=float)          # vacíos (mano que no llegó) = NaN
    x = np.nan_to_num(x, nan=0.0)
    return np.concatenate([x.mean(0), x.min(0), x.max(0), x.std(0)])

def main(path):
    df = pd.read_csv(path)
    X, y, groups = [], [], []
    for (lab, tk), g in df.groupby(["etiqueta", "toma"]):
        if len(g) < 5:
            continue
        X.append(features(g)); y.append(lab); groups.append(tk)
    X = np.array(X, dtype=np.float32)
    labels = sorted(set(y))
    yi = np.array([labels.index(v) for v in y])
    print(f"{len(X)} tomas, {len(labels)} señas: {labels}")
    for l in labels:
        n = int((yi == labels.index(l)).sum())
        if n < 10:
            print(f"  ⚠ '{l}' tiene solo {n} tomas; graba al menos 15.")

    mu, sd = X.mean(0), X.std(0) + 1e-6
    Xn = (X - mu) / sd

    rng = np.random.default_rng(0)
    idx = rng.permutation(len(Xn))
    cut = int(len(idx) * 0.8)
    tr, va = idx[:cut], idx[cut:]

    import tensorflow as tf
    model = tf.keras.Sequential([
        tf.keras.layers.Input(shape=(Xn.shape[1],)),
        tf.keras.layers.Dense(32, activation="relu"),
        tf.keras.layers.Dropout(0.2),
        tf.keras.layers.Dense(16, activation="relu"),
        tf.keras.layers.Dense(len(labels), activation="softmax"),
    ])
    model.compile("adam", "sparse_categorical_crossentropy", metrics=["accuracy"])
    model.fit(Xn[tr], yi[tr], epochs=200, batch_size=16, verbose=0,
              validation_data=(Xn[va], yi[va]))
    loss, acc = model.evaluate(Xn[va], yi[va], verbose=0)
    print(f"Precisión en tomas no vistas: {acc*100:.1f}%")

    pred = model.predict(Xn[va], verbose=0).argmax(1)
    print("Confusiones (real -> predicho):")
    for r, p in zip(yi[va], pred):
        if r != p:
            print(f"  {labels[r]} -> {labels[p]}")

    # Reentrenar con todo y exportar (normalización incluida dentro del modelo)
    model.fit(Xn, yi, epochs=50, batch_size=16, verbose=0)
    full = tf.keras.Sequential([
        tf.keras.layers.Input(shape=(X.shape[1],)),
        tf.keras.layers.Normalization(mean=mu, variance=sd ** 2),
        *model.layers,
    ])
    conv = tf.lite.TFLiteConverter.from_keras_model(full)
    open("vozin_modelo.tflite", "wb").write(conv.convert())
    open("vozin_etiquetas.txt", "w", encoding="utf-8").write("\n".join(labels))
    print("Listo: vozin_modelo.tflite y vozin_etiquetas.txt")

if __name__ == "__main__":
    main(sys.argv[1] if len(sys.argv) > 1 else "vozin_datos.csv")
