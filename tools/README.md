# Herramientas

`entrenar_vozin.py`: primera idea de reconocimiento, entrenar una red pequeña **fuera de la app** con el CSV que exporta `DataRecorder`. **Ya no es necesaria**: el aprendizaje ahora ocurre dentro de la app (kNN, ver [docs/08](../docs/08-reconocimiento-tinyml.md)). Se conserva por referencia.

```bash
pip install numpy pandas scikit-learn tensorflow
python entrenar_vozin.py vozin_datos.csv
```
