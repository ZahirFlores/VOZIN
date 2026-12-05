package com.equipo4.guantetraductor

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.location.Location
import android.location.LocationManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.telephony.SmsManager
import androidx.core.content.ContextCompat

/** Patrones de vibración. Cada evento se siente distinto para que se aprendan rápido. */
enum class Haptic(val pattern: LongArray) {
    LETTER(longArrayOf(0, 40)),                              // una letra reconocida
    WORD(longArrayOf(0, 60, 60, 60)),                        // palabra dicha
    CONNECTED(longArrayOf(0, 100, 80, 100)),                 // guante conectado
    DISCONNECTED(longArrayOf(0, 700, 150, 700)),             // guante desconectado
    CANCEL(longArrayOf(0, 150, 100, 150)),                   // habla cancelada
    CORRECT(longArrayOf(0, 80, 60, 80, 60, 80)),             // corrección activada
    RECEIVED(longArrayOf(0, 200, 80, 60)),                   // la otra persona dijo algo
    LOW_BATTERY(longArrayOf(0, 300, 150, 300, 150, 300)),    // pila baja
    EMERGENCY(longArrayOf(0, 500, 200, 500, 200, 500)),      // emergencia
    TEST(longArrayOf(0, 250))                                // prueba desde ajustes
}

/** Vibración, flash de la cámara y SMS de emergencia. */
object AlertKit {
    private var vibrator: Vibrator? = null
    private var camera: CameraManager? = null
    private var torchId: String? = null
    private var ready = false
    private val handler = Handler(Looper.getMainLooper())

    @Suppress("DEPRECATION")
    fun init(context: Context) {
        if (ready) return
        ready = true
        val ctx = context.applicationContext
        vibrator = if (Build.VERSION.SDK_INT >= 31) {
            (ctx.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
        } else {
            ctx.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        }
        try {
            val cam = ctx.getSystemService(Context.CAMERA_SERVICE) as? CameraManager
            camera = cam
            if (cam != null) {
                torchId = cam.cameraIdList.firstOrNull { id ->
                    val c = cam.getCameraCharacteristics(id)
                    c.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true &&
                        c.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK
                }
            }
        } catch (e: Exception) {
            torchId = null
        }
    }

    // ---------- Vibración ----------

    /** force = ignora el interruptor de vibración. full = intensidad máxima. */
    fun haptic(h: Haptic, force: Boolean = false, full: Boolean = false) =
        vibrate(h.pattern, force, full)

    @Suppress("DEPRECATION")
    fun vibrate(pattern: LongArray, force: Boolean = false, full: Boolean = false) {
        if (!force && !GloveSettings.vibration.value) return
        val v = vibrator ?: return
        try {
            if (Build.VERSION.SDK_INT >= 26) {
                val strength = if (full) 255
                else (GloveSettings.vibrationStrength.value * 255).toInt().coerceIn(1, 255)
                val effect = if (v.hasAmplitudeControl()) {
                    val amps = IntArray(pattern.size) { i -> if (i % 2 == 1) strength else 0 }
                    VibrationEffect.createWaveform(pattern, amps, -1)
                } else {
                    VibrationEffect.createWaveform(pattern, -1)
                }
                v.vibrate(effect)
            } else {
                v.vibrate(pattern, -1)
            }
        } catch (e: Exception) {
            // sin vibrador o sin permiso: se ignora
        }
    }

    // ---------- Flash de la cámara ----------

    fun flash(times: Int, onMs: Long = 150, offMs: Long = 150, force: Boolean = false) {
        if (!force && !GloveSettings.flashAlerts.value) return
        val id = torchId ?: return
        val cam = camera ?: return
        var t = 0L
        repeat(times) {
            handler.postDelayed({
                try { cam.setTorchMode(id, true) } catch (e: Exception) { }
            }, t)
            t += onMs
            handler.postDelayed({
                try { cam.setTorchMode(id, false) } catch (e: Exception) { }
            }, t)
            t += offMs
        }
    }

    // ---------- SMS de emergencia ----------

    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION")
    fun sendEmergencySms(ctx: Context, number: String, message: String): Boolean {
        if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.SEND_SMS)
            != PackageManager.PERMISSION_GRANTED
        ) return false
        return try {
            var body = message
            val loc = lastKnownLocation(ctx)
            if (loc != null) {
                body += " Mi ubicación: https://maps.google.com/?q=${loc.latitude},${loc.longitude}"
            }
            val sms = if (Build.VERSION.SDK_INT >= 31) ctx.getSystemService(SmsManager::class.java)
            else SmsManager.getDefault()
            val parts = sms.divideMessage(body)
            sms.sendMultipartTextMessage(number, null, parts, null, null)
            true
        } catch (e: Exception) {
            false
        }
    }

    @SuppressLint("MissingPermission")
    private fun lastKnownLocation(ctx: Context): Location? {
        val fine = ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
        val coarse = ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_COARSE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
        if (!fine && !coarse) return null
        return try {
            val lm = ctx.getSystemService(Context.LOCATION_SERVICE) as LocationManager
            listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER, LocationManager.PASSIVE_PROVIDER)
                .mapNotNull { p -> try { lm.getLastKnownLocation(p) } catch (e: Exception) { null } }
                .maxByOrNull { it.time }
        } catch (e: Exception) {
            null
        }
    }
}
