package com.equipo4.guantetraductor

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private data class OnboardingPage(val emoji: String, val title: String, val body: String)

private val pages = listOf(
    OnboardingPage(
        "🤟", "Bienvenido",
        "Esta app convierte las señas que detecta tu guante en voz y en texto, y también te muestra lo que dicen los demás."
    ),
    OnboardingPage(
        "📡", "Bluetooth y avisos",
        "Para conectarse al guante necesita permiso de Bluetooth (Dispositivos cercanos) y de notificaciones."
    ),
    OnboardingPage(
        "🔋", "Que no se detenga",
        "Permite que la app siga funcionando con la pantalla apagada, para que no tengas que abrirla cada vez que quieras hablar."
    ),
    OnboardingPage(
        "✅", "Todo listo",
        "Enciende el guante, toca «Iniciar guante» y empieza a señar. Todo lo que digas aparecerá en pantalla grande para que verifiques que salió bien."
    )
)

@Composable
fun OnboardingScreen(onFinish: () -> Unit) {
    val ctx = LocalContext.current
    var step by remember { mutableStateOf(0) }
    var permTick by remember { mutableStateOf(0) }

    val permLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { permTick++ }

    // permTick fuerza a recalcular después de responder al cuadro de permisos
    val hasPerms = permTick >= 0 && hasBlePermissions(ctx)
    val page = pages[step]
    val last = step == pages.lastIndex

    Column(
        Modifier
            .fillMaxSize()
            .systemBarsPadding()
            .padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.SpaceBetween
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            if (!last) TextButton(onClick = onFinish) { Text("Saltar") }
        }

        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(page.emoji, fontSize = 80.sp)
            Spacer(Modifier.height(16.dp))
            Text(
                page.title,
                fontSize = 28.sp,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center
            )
            Spacer(Modifier.height(12.dp))
            Text(
                page.body,
                fontSize = 17.sp,
                textAlign = TextAlign.Center,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(24.dp))

            when (step) {
                1 -> {
                    if (hasPerms) {
                        Text("✓ Permisos concedidos", fontWeight = FontWeight.SemiBold)
                    } else {
                        Button(
                            onClick = { permLauncher.launch(neededPermissions()) },
                            modifier = Modifier.heightIn(min = 52.dp),
                            shape = RoundedCornerShape(16.dp)
                        ) { Text("Permitir Bluetooth y avisos") }
                    }
                }
                2 -> {
                    val ok = isIgnoringBattery(ctx)
                    if (ok) {
                        Text("✓ Ya puede funcionar en segundo plano", fontWeight = FontWeight.SemiBold)
                    } else {
                        Button(
                            onClick = { openBatterySettings(ctx) },
                            modifier = Modifier.heightIn(min = 52.dp),
                            shape = RoundedCornerShape(16.dp)
                        ) { Text("Permitir en segundo plano") }
                    }
                }
            }
        }

        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                pages.indices.joinToString("  ") { if (it == step) "●" else "○" },
                fontSize = 16.sp,
                color = MaterialTheme.colorScheme.primary
            )
            Spacer(Modifier.height(16.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (step > 0) {
                    OutlinedButton(
                        onClick = { step-- },
                        modifier = Modifier.weight(1f).heightIn(min = 52.dp),
                        shape = RoundedCornerShape(16.dp)
                    ) { Text("Atrás") }
                }
                Button(
                    onClick = { if (last) onFinish() else step++ },
                    modifier = Modifier.weight(1f).heightIn(min = 52.dp),
                    shape = RoundedCornerShape(16.dp)
                ) { Text(if (last) "Empezar" else "Siguiente") }
            }
        }
    }
}
