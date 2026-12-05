# PCB Rev B

<p align="center"><img src="pcb_revB_render.jpg" alt="Render de la PCB Rev B" width="40%"/></p>

Placa de cada guante: sockets para la ESP32, cinco conectores de sensores flex con su resistencia de 22 kΩ, conectores para la IMU y el ADS1115, y USB. La explicación de cada referencia está en [docs/02-hardware.md](../../docs/02-hardware.md#la-pcb).

## Contenido de esta carpeta

| Archivo | Qué es |
|---|---|
| `pcb_revB_render.jpg` | Render de la placa desde KiCad |
| `kicad/` | **COMPLETAR:** proyecto de KiCad (`.kicad_pro`, `.kicad_sch`, `.kicad_pcb`) |
| `gerbers/` | **COMPLETAR:** archivos Gerber y de taladrado para fabricar |
| `esquematico.pdf` | **COMPLETAR:** PDF del esquemático |

Para fabricarla basta con subir la carpeta `gerbers/` comprimida a cualquier fabricante de PCB (grosor estándar de 1.6 mm).
