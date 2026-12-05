package com.equipo4.guantetraductor

import java.util.UUID

object GloveConfig {
    // Los mismos UUID deben estar en el firmware de la ESP32 (Guante_firmware.ino)
    val SERVICE_UUID: UUID = UUID.fromString("4fafc201-1fb5-459e-8fcc-c5c9c331914b")

    // Texto: letras, comandos y eventos (CANCEL, SPACE, BAT:85, BTN:ON ...)
    val CHAR_SIGN_UUID: UUID = UUID.fromString("beb5483e-36e1-4688-b7f5-ea07361b26a8")

    // Datos crudos en binario (5 dedos + IMU), a 50 Hz
    val CHAR_DATA_UUID: UUID = UUID.fromString("1c95d5e3-d8f7-413a-bf3d-7a2e5d7be87e")

    // La app escribe aquí órdenes para el guante (ACT:1, ACT:0, VIB:200)
    val CHAR_CMD_UUID: UUID = UUID.fromString("d2f1b6c4-7a3e-4f0b-9e41-6b8a2c5d9f13")

    // Descriptor estándar para activar notificaciones
    val CCCD_UUID: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

    // Nombre con el que la ESP32 se anuncia (debe coincidir con el firmware)
    const val DEVICE_NAME = "GuanteSenas"

    // Comandos especiales de texto que manda la ESP32
    const val CMD_CANCEL = "CANCEL"
    const val CMD_SPACE = "SPACE"
}
