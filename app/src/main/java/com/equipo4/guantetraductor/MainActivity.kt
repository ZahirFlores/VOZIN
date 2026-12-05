package com.equipo4.guantetraductor

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Density
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        GloveSettings.init(this)
        AlertKit.init(this)
        GloveEngine.init(this)
        enableEdgeToEdge()
        setContent { AppRoot() }
    }

    // La burbuja flotante solo aparece cuando la app NO está visible
    override fun onStart() {
        super.onStart()
        GloveState.appInForeground.value = true
    }

    override fun onResume() {
        super.onResume()
        // Fuerza a refrescar los estados de permisos al volver de Ajustes del sistema
        GloveState.resumeTick.value = GloveState.resumeTick.value + 1
    }

    override fun onStop() {
        super.onStop()
        GloveState.appInForeground.value = false
    }
}

// =====================================================================
// Utilidades compartidas
// =====================================================================

internal fun neededPermissions(): Array<String> {
    val list = mutableListOf<String>()
    if (Build.VERSION.SDK_INT >= 31) {
        list += Manifest.permission.BLUETOOTH_SCAN
        list += Manifest.permission.BLUETOOTH_CONNECT
    } else {
        list += Manifest.permission.ACCESS_FINE_LOCATION
    }
    if (Build.VERSION.SDK_INT >= 33) list += Manifest.permission.POST_NOTIFICATIONS
    return list.toTypedArray()
}

internal fun hasBlePermissions(ctx: Context): Boolean {
    fun ok(p: String) = ContextCompat.checkSelfPermission(ctx, p) == PackageManager.PERMISSION_GRANTED
    return if (Build.VERSION.SDK_INT >= 31) {
        ok(Manifest.permission.BLUETOOTH_SCAN) && ok(Manifest.permission.BLUETOOTH_CONNECT)
    } else {
        ok(Manifest.permission.ACCESS_FINE_LOCATION)
    }
}

internal fun hasMicPermission(ctx: Context): Boolean =
    ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED

internal fun startGlove(ctx: Context) {
    ContextCompat.startForegroundService(
        ctx, Intent(ctx, GloveService::class.java).setAction(GloveService.ACTION_START)
    )
}

/** Enciende o apaga el micrófono (vive en el servicio, así sigue en segundo plano). */
internal fun setListening(ctx: Context, on: Boolean) {
    val i = Intent(ctx, GloveService::class.java)
        .setAction(GloveService.ACTION_LISTEN)
        .putExtra("on", on)
    if (on) ContextCompat.startForegroundService(ctx, i) else ctx.startService(i)
}

internal fun sendToService(
    ctx: Context,
    action: String,
    text: String? = null,
    emergency: Boolean = false,
    preview: Boolean = false,
    source: String? = null
) {
    val i = Intent(ctx, GloveService::class.java).setAction(action)
    if (text != null) i.putExtra("text", text)
    if (emergency) i.putExtra("emergency", true)
    if (preview) i.putExtra("preview", true)
    if (source != null) i.putExtra("source", source)
    ctx.startService(i)
}

internal fun isIgnoringBattery(ctx: Context): Boolean {
    val pm = ctx.getSystemService(Context.POWER_SERVICE) as PowerManager
    return pm.isIgnoringBatteryOptimizations(ctx.packageName)
}

internal fun openBatterySettings(ctx: Context) {
    try {
        ctx.startActivity(
            Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
                .setData(Uri.parse("package:${ctx.packageName}"))
        )
    } catch (e: Exception) {
        try {
            ctx.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        } catch (e2: Exception) {
            // sin pantalla de batería disponible
        }
    }
}

internal fun canDrawOverlays(ctx: Context): Boolean = Settings.canDrawOverlays(ctx)

internal fun openOverlaySettings(ctx: Context) {
    try {
        ctx.startActivity(
            Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION)
                .setData(Uri.parse("package:${ctx.packageName}"))
        )
    } catch (e: Exception) {
        // sin pantalla de permisos disponible
    }
}

// =====================================================================
// Tema
// =====================================================================

private val LightScheme = lightColorScheme(
    primary = Color(0xFF4338CA), onPrimary = Color.White,
    primaryContainer = Color(0xFFE0E7FF), onPrimaryContainer = Color(0xFF1E1B4B),
    secondary = Color(0xFF0D9488), onSecondary = Color.White,
    secondaryContainer = Color(0xFFCCFBF1), onSecondaryContainer = Color(0xFF042F2E),
    background = Color(0xFFF4F6FB), onBackground = Color(0xFF111827),
    surface = Color.White, onSurface = Color(0xFF111827),
    surfaceVariant = Color(0xFFE8ECF5), onSurfaceVariant = Color(0xFF374151),
    error = Color(0xFFDC2626), onError = Color.White,
    errorContainer = Color(0xFFFEE2E2), onErrorContainer = Color(0xFF7F1D1D),
    outline = Color(0xFF9CA3AF)
)

private val DarkScheme = darkColorScheme(
    primary = Color(0xFFA5B4FC), onPrimary = Color(0xFF1E1B4B),
    primaryContainer = Color(0xFF3730A3), onPrimaryContainer = Color(0xFFE0E7FF),
    secondary = Color(0xFF5EEAD4), onSecondary = Color(0xFF042F2E),
    secondaryContainer = Color(0xFF115E59), onSecondaryContainer = Color(0xFFCCFBF1),
    background = Color(0xFF0B1020), onBackground = Color(0xFFF3F4F6),
    surface = Color(0xFF151B2E), onSurface = Color(0xFFF3F4F6),
    surfaceVariant = Color(0xFF222A44), onSurfaceVariant = Color(0xFFD1D5DB),
    error = Color(0xFFFCA5A5), onError = Color(0xFF450A0A),
    errorContainer = Color(0xFF7F1D1D), onErrorContainer = Color(0xFFFEE2E2),
    outline = Color(0xFF6B7280)
)

private val HighContrastScheme = darkColorScheme(
    primary = Color(0xFFFFEB3B), onPrimary = Color.Black,
    primaryContainer = Color(0xFFFFEB3B), onPrimaryContainer = Color.Black,
    secondary = Color(0xFF00E5FF), onSecondary = Color.Black,
    secondaryContainer = Color(0xFF2B2B2B), onSecondaryContainer = Color.White,
    background = Color.Black, onBackground = Color.White,
    surface = Color(0xFF111111), onSurface = Color.White,
    surfaceVariant = Color(0xFF2B2B2B), onSurfaceVariant = Color.White,
    error = Color(0xFFFF5252), onError = Color.Black,
    errorContainer = Color(0xFFFF5252), onErrorContainer = Color.Black,
    outline = Color.White
)

// =====================================================================
// Raíz: tema, tamaño de letra y navegación
// =====================================================================

enum class Screen { ONBOARDING, MAIN, SETTINGS, SHOW, CALIBRATION }

@Composable
fun AppRoot() {
    val highContrast by GloveSettings.highContrast.collectAsState()
    val fontScale by GloveSettings.fontScale.collectAsState()
    val themeMode by GloveSettings.themeMode.collectAsState()

    val sysDark = isSystemInDarkTheme()
    val dark = when (themeMode) {
        1 -> false
        2 -> true
        else -> sysDark
    }
    val scheme = when {
        highContrast -> HighContrastScheme
        dark -> DarkScheme
        else -> LightScheme
    }
    val barsDark = highContrast || dark

    val view = LocalView.current
    SideEffect {
        val window = (view.context as? ComponentActivity)?.window
        if (window != null) {
            val c = WindowCompat.getInsetsController(window, view)
            c.isAppearanceLightStatusBars = !barsDark
            c.isAppearanceLightNavigationBars = !barsDark
        }
    }

    val d = LocalDensity.current
    CompositionLocalProvider(LocalDensity provides Density(d.density, d.fontScale * fontScale)) {
        MaterialTheme(colorScheme = scheme) {
            var screen by rememberSaveable {
                mutableStateOf(if (GloveSettings.onboarded.value) Screen.MAIN else Screen.ONBOARDING)
            }
            Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                when (screen) {
                    Screen.ONBOARDING -> OnboardingScreen(onFinish = {
                        GloveSettings.setOnboarded(true)
                        screen = Screen.MAIN
                    })
                    Screen.MAIN -> MainScreen(
                        onSettings = { screen = Screen.SETTINGS },
                        onShow = { screen = Screen.SHOW }
                    )
                    Screen.SETTINGS -> {
                        BackHandler { screen = Screen.MAIN }
                        SettingsScreen(
                            onBack = { screen = Screen.MAIN },
                            onCalibrate = { screen = Screen.CALIBRATION }
                        )
                    }
                    Screen.CALIBRATION -> {
                        BackHandler { screen = Screen.SETTINGS }
                        CalibrationScreen(onBack = { screen = Screen.SETTINGS })
                    }
                    Screen.SHOW -> {
                        BackHandler { screen = Screen.MAIN }
                        ShowScreen(onClose = { screen = Screen.MAIN })
                    }
                }
            }
        }
    }
}
