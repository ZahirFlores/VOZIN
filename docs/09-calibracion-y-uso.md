# 09 · Calibración y uso

[← 08 · Reconocimiento](08-reconocimiento-tinyml.md) · Siguiente: [10 · Replicar paso a paso](10-replicar-paso-a-paso.md)

## Primer arranque

1. Abrir la app. La pantalla de **bienvenida** pide los permisos (Bluetooth, ubicación, notificaciones, micrófono, SMS, mostrar sobre otras apps).
2. Con los guantes conectados por USB (alimentados), tocar **▶ Iniciar guante**.
3. Esperar a que diga que el guante está conectado.
4. Desactivar la optimización de batería para la app cuando lo pida (si no, el sistema puede cerrar el servicio con la pantalla apagada).

> Si el celular se desconecta, el guante maestro vuelve a anunciarse solo y la app se puede reconectar sin reiniciar la placa.

## Calibrar los sensores

Ruta: **Ajustes → 🎯 Calibrar sensores y señas**.

La calibración enseña a la app cuál es la cuenta de cada dedo con la **mano abierta** y con el **puño**, para convertirla a porcentaje de doblez (ver [07](07-procesamiento-de-senal.md)).

**Para cada mano:**

1. Elegir la mano.
2. **Mano abierta** → cuenta regresiva de 1 s → mantener la mano abierta **2 s**.
3. **Puño** → cuenta regresiva de 1 s → mantener el puño **2 s**.
4. La pantalla muestra en vivo la cuenta cruda y el % de cada dedo.

| Aviso | Qué significa | Qué hacer |
|---|---|---|
| "Rango muy pequeño" | La diferencia abierta/puño es menor de 80 cuentas | Revisar cómo está montado ese sensor y que la resistencia sea de 22 kΩ |
| "Esperando datos de la mano …" | No llegan paquetes de esa mano | Revisar que su guante esté encendido y el canal ESP-NOW |
| Un dedo sin sensor | Lee ruido | Desactivarlo en la calibración |

> **Recalibrar siempre que se cambie un sensor, el cableado, el ADC (12 ↔ 16 bits) o se cambie de guante.** Después hay que **volver a grabar las señas**, porque las cuentas cambian de escala.

## Enseñar las señas ("Mis señas")

La tarjeta **3. Mis señas** está al final de la pantalla de calibración.

1. Escribir el **nombre** de la seña. Una sola letra (`A`) se suma a una palabra. Un nombre con varias letras (`hola`, `gracias`) se dice completo y al instante.
2. Tocar **Grabar toma**. La app activa el modo hablar sola, vibra con una cuenta **3-2-1** y dice *"¡Haz la seña ahora!"*.
3. Hacer la seña durante **2 segundos**.
4. Repetir **8 tomas** (la app lo recomienda y avisa con ⚠ "pocas" hasta llegar), **moviendo un poco la mano** entre una y otra.
5. Tocar **Grabar reposo** y grabar también la mano relajada. Así un descanso no se confunde con una seña.
6. Con **2 o más señas distintas** el reconocimiento personal se activa solo. Abajo aparece la **prueba en vivo**: con *Hablar* activo muestra la seña que ve y su claridad.

| Botón | Qué hace |
|---|---|
| **Grabar toma** | Graba una toma de la seña escrita |
| **Grabar reposo** | Graba una toma de silencio |
| **Borrar** (por seña) | Quita todas las tomas de esa seña |
| **Borrar todo lo aprendido** | Vacía todo (después hay que volver a grabar) |

### Palabras, frases y letras juntas

- Las **letras** son señas casi quietas.
- Las **palabras o frases** pueden llevar movimiento (la IMU lo captura).
- Se pueden tener ambas a la vez: la app separa automáticamente las señas quietas de las movidas para que no se interfieran (ver [08](08-reconocimiento-tinyml.md#dos-grupos-quietas-y-con-movimiento)).

## Hablar

| Acción | Resultado |
|---|---|
| Activar **Hablar** (botón en pantalla) | El guante pasa a 50 Hz y la app reconoce |
| Hacer una seña y **mantenerla ~0.6 s** | Se confirma (3 aciertos seguidos) y vibra |
| Letras sueltas | Se acumulan en la palabra actual |
| Desactivar **Hablar** (o el evento `SPACE`) | Se dice la palabra acumulada |
| Palabra o frase aprendida | Se dice al instante |
| Pasar por **reposo** entre dos letras iguales | Permite repetir la misma letra (`LL`, `RR`) |

## Otras funciones

| Función | Dónde |
|---|---|
| Transcribir a la otra persona | Botón 🎤 **Escuchar** en la pantalla principal |
| Frases rápidas | Pantalla principal (se editan en Ajustes) |
| Mostrar pantalla gigante | Tocar un mensaje de la pantalla principal ("Mostrar en pantalla completa") |
| Burbuja flotante | Ajustes (pide el permiso de mostrar sobre otras apps) |
| Emergencia | Botón 🚨 **Emergencia**; pide confirmación. Dice el mensaje fuerte, flashes y SMS con ubicación al contacto configurado |
| Voz (voz, velocidad, tono, volumen) | Ajustes |
| Tamaño de letra y alto contraste | Ajustes |

## Consejos para que funcione mejor

- Calibrar con el guante **puesto**, en la posición normal de uso.
- Grabar las señas **con el mismo guante y calibración** que se va a usar.
- Si dos señas se confunden, grabar más tomas de cada una o cambiar una por otra que los sensores distingan mejor.
- Si de repente "no dice nada", mirar la línea en vivo de *Mis señas*: si sale `—`, la seña no se parece a lo grabado (más tomas); si sale otra seña con claridad baja, se está confundiendo con una vecina. Ver [13](13-problemas-y-soluciones.md).
