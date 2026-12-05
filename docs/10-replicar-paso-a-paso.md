# 10 · Replicar paso a paso

[← 09 · Calibración y uso](09-calibracion-y-uso.md) · Siguiente: [11 · Pruebas y resultados](11-pruebas-y-resultados.md)

Guía para construir VOZIN desde cero. Cada etapa termina con una **verificación**: no pases a la siguiente hasta que se cumpla. Tiempo estimado: un día de soldadura y pruebas si la PCB ya está fabricada.

```mermaid
flowchart LR
    A["0 · Material"] --> B["1 · Hardware"]
    B --> C["2 · Firmware"]
    C --> D["3 · App"]
    D --> E["4 · Calibrar"]
    E --> F["5 · Enseñar señas"]
    F --> G["✅ Funciona"]
    C -.->|"sin sensores"| S["Prueba simulada"]
    S -.-> D
```

## 0 · Qué necesitas

### Material

Ver [`hardware/BOM.csv`](../hardware/BOM.csv). Para los **dos guantes**: 2 ESP32 DevKit de 30 pines, 10 sensores flex, 10 resistencias de 22 kΩ, 2 MPU6050, 2 ADS1115, 2 PCB (Rev B), pines macho y hembra, 2 guantes de tela y 2 cables USB **de datos** (no solo de carga).

### Herramientas

Soldador y estaño, multímetro, pinzas y un celular Android con Bluetooth LE (Android 8 o superior recomendado) con voz en español instalada.

### Software en la computadora

| Software | Versión | Para qué |
|---|---|---|
| Arduino IDE | 2.3.x (se usó 2.3.10) | Cargar el firmware |
| Paquete de placas **esp32** (Espressif) | 3.x (**COMPLETAR:** versión exacta) | Compilar para ESP32 |
| Android Studio | **COMPLETAR:** versión | Compilar la app |
| Driver USB (CP2102 o CH340 según la placa) | — | Que la ESP32 aparezca como puerto |

**Instalar el paquete ESP32:** Arduino IDE → *Archivo → Preferencias* → en *Gestor de URLs adicionales* poner `https://espressif.github.io/arduino-esp32/package_esp32_index.json` → *Herramientas → Placa → Gestor de placas* → buscar `esp32` (Espressif Systems) → Instalar.

---

## 1 · Hardware

Seguir [02 · Hardware](02-hardware.md): soldar, montar la PCB, conectar IMU y ADS1115, fijar los sensores al guante.

**✅ Verificación (con multímetro, sin energía):**

- 3V3 ↔ GND **sin corto**.
- Cada resistencia de divisor mide 22 kΩ.
- Cada sensor flex solo mide 10–25 kΩ y cambia al doblarlo.
- Nodo de señal ↔ GND sin continuidad (sin sensor puesto).

## 2 · Firmware

### 2.1 Probar la ESP32 vacía (opcional pero recomendado)

Abrir [`firmware/herramientas/ESP32_prueba_BLE/`](../firmware/herramientas/ESP32_prueba_BLE/), elegir la placa y el puerto y cargar. En el teléfono, un escáner BLE (por ejemplo *nRF Connect*) debe ver el dispositivo. Esto confirma cable, driver y placa.

> En el selector de placa del Arduino IDE busca **ESP32 Dev Module**. Si no aparece en la lista corta, usa *Select other board and port* y escribe `ESP32 Dev`.

### 2.2 Cargar el esclavo (mano izquierda)

1. Abrir `firmware/esclavo_mano_izquierda/esclavo_mano_izquierda.ino`.
2. Placa **ESP32 Dev Module**, el puerto de **esa** ESP32.
3. Revisar las banderas del inicio (ver [03](03-firmware.md#opciones-al-inicio-de-cada-archivo)): `SENSORES_SIMULADOS 0`, `USAR_ADS1115 1`, `CANAL_ADS` y `POS_DE_DEDO` según tu cableado.
4. Cargar. Abrir el Monitor Serie a **115200**: debe imprimir su MAC y el informe cada 3 s.

### 2.3 Cargar el maestro (mano derecha)

1. Abrir `firmware/maestro_mano_derecha/maestro_mano_derecha.ino`.
2. **Herramientas → Partition Scheme → Huge APP (3MB No OTA/1MB SPIFFS)**. Sin esto no cabe.
3. Revisar banderas: `MAESTRO_ES_DERECHA 1`, `POS_DE_DEDO {4,1,2,3,0}` para la mano derecha reflejada.
4. Cargar. Monitor Serie a 115200.

**✅ Verificación (Monitor Serie del maestro):**

| Debe aparecer | Si no |
|---|---|
| `Anunciando como GuanteSenas` | Revisar partición y reiniciar |
| `IMU 0x68: detectada` y `ADS1115 0x48: detectado` | Teclear `/i2c`: debe listar `0x68` y `0x48`. Si no, revisar SDA 21, SCL 22, 3V3 y GND |
| Cada 3 s: `Mano izquierda (esclava): llegando (…)` | Si dice `SIN DATOS`: esclava apagada o `CANAL_ESPNOW` distinto |
| Mínimo y máximo crudos de cada dedo | Mover cada dedo: el rango debe crecer. Ver [02](02-hardware.md#primeras-lecturas-esperadas) |

### 2.4 Prueba sin sensores (alternativa)

Si todavía no hay hardware: poner `SENSORES_SIMULADOS 1` en **los dos** programas. Las ESP32 mandan datos falsos que se mueven y toda la cadena (ESP-NOW, BLE, app) se puede probar.

## 3 · La app

### Opción A · Si tienes el proyecto Gradle completo

1. Abrir la carpeta `app/` con Android Studio (*File → Open*).
2. Dejar que sincronice Gradle.
3. Conectar el celular con depuración USB y presionar **Run**.

> **COMPLETAR (equipo):** subir a `app/` los archivos del proyecto real (`build.gradle.kts`, `settings.gradle.kts`, `gradle/libs.versions.toml`, `res/values`, íconos). Con eso esta opción queda en un solo paso.

### Opción B · Crear el proyecto desde cero

1. Android Studio → *New Project* → **Empty Activity** (Compose). Nombre: `Guante Traductor`. Paquete: **`com.equipo4.guantetraductor`**.
2. Borrar los `.kt` que genera la plantilla y copiar **todo** el contenido de `app/src/main/java/com/equipo4/guantetraductor/` a la misma ruta.
3. Reemplazar `AndroidManifest.xml` por el de `app/src/main/` y copiar `res/xml/file_paths.xml` y los íconos de `res/drawable/`.
4. El manifest referencia `@xml/data_extraction_rules` y `@xml/backup_rules`: crearlos (los que genera la plantilla sirven) y confirmar que existan `@string/app_name` y `@style/Theme.GuanteTraductor`.
5. Dependencias: solo **Compose** (BOM, `ui`, `foundation`, `material3`, `animation`), `androidx.activity:activity-compose` y `androidx.core:core-ktx`. Las corrutinas y `StateFlow` ya vienen con Kotlin y Compose. No se usan librerías de terceros.
6. Sincronizar y ejecutar.

**✅ Verificación:**

| Qué | Resultado esperado |
|---|---|
| Abre la app | Pantalla de bienvenida con permisos |
| Concede permisos | Pasa a la pantalla principal |
| *Ajustes → modo depuración* y simulador | La app dice una palabra deletreada (voz, vibración y chat funcionan) |
| **▶ Iniciar guante** con el maestro encendido | Se conecta a `GuanteSenas` |
| Calibración (pantalla en vivo) | Los porcentajes de los dedos se mueven al doblarlos |

## 4 · Calibrar

Seguir [09 · Calibración y uso](09-calibracion-y-uso.md#calibrar-los-sensores): mano abierta y puño en **cada** mano.

**✅ Verificación:** en la pantalla de calibración cada dedo marca ≈ 0 % con la mano abierta y ≈ 100 % con el puño, sin avisos de "rango muy pequeño".

## 5 · Enseñar señas y hablar

Seguir [09](09-calibracion-y-uso.md#enseñar-las-señas-mis-señas): al menos **2 señas** con ~8 tomas cada una, y **reposo**.

**✅ Verificación:** en *Mis señas*, el texto de estado dice *"Aprendidas N señas · M tomas"* y la línea de **prueba en vivo** cambia al hacer cada seña. Activa *Hablar*, haz una seña y mantenla: debe vibrar y hablar.

---

## Lista de comprobación final

- [ ] Los dos guantes encienden y el maestro reporta la mano esclava `llegando`.
- [ ] La IMU y el ADS1115 se detectan en las dos ESP32.
- [ ] La app se conecta a `GuanteSenas` y se calibran ambas manos.
- [ ] Al menos dos señas (y reposo) aprendidas con ~8 tomas.
- [ ] Voz en español instalada en el teléfono y optimización de batería desactivada para la app.

## Si algo falla

Revisar [13 · Problemas y soluciones](13-problemas-y-soluciones.md). Los más frecuentes: no cabe el programa (partición), la ESP32 no aparece (cable de solo carga), la mano esclava no llega (canal distinto) y un dedo en 0 (falso contacto).
