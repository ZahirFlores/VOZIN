package com.equipo4.guantetraductor

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat

/** Inicia el servicio del guante al encender el teléfono (si el usuario lo activó en Ajustes). */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        GloveSettings.init(context)
        if (!GloveSettings.bootStart.value) return

        if (Build.VERSION.SDK_INT >= 31 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT)
            != PackageManager.PERMISSION_GRANTED
        ) return

        try {
            ContextCompat.startForegroundService(
                context,
                Intent(context, GloveService::class.java).setAction(GloveService.ACTION_START)
            )
        } catch (e: Exception) {
            // el sistema puede bloquearlo en algunos teléfonos
        }
    }
}
