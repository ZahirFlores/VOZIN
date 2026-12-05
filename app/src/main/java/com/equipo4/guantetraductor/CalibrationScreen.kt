package com.equipo4.guantetraductor

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
fun CalibrationScreen(onBack: () -> Unit) {
    val live by GloveEngine.live.collectAsState()
    val message by GloveEngine.message.collectAsState()
    val info by GloveEngine.info.collectAsState()
    val recorded by GloveEngine.recorded.collectAsState()
    val connected by GloveState.connected.collectAsState()
    val talking by GloveState.talking.collectAsState()

    // Mano que se está calibrando (0 izquierda, 1 derecha) y manos que usa la seña a grabar (1, 2 o 3)
    var selHand by remember { mutableStateOf(0) }
    var signHands by remember { mutableStateOf(1) }
    var menuLetter by remember { mutableStateOf<Char?>(null) }

    val h = live.hand(selHand)
    val hi = info[selHand]
    val handName = GloveEngine.HAND_NAMES[selHand]

    Column(
        Modifier
            .fillMaxSize()
            .systemBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack) { Text("← Volver") }
            Text("Calibrar guante", fontSize = 24.sp, fontWeight = FontWeight.Bold)
        }

        // ---- Estado de los datos ----
        Text(
            when {
                live.packets == 0L -> "Sin datos todavía. Conecta el guante o usa el simulador en modo debug."
                connected -> "✓ Guante conectado · paquetes recibidos: ${live.packets}"
                else -> "Datos recibidos: ${live.packets}"
            } + if (talking) "  ·  🎙 hablar activo" else "",
            fontSize = 14.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            "Mano izquierda: " + (if (live.left.present) "✓ llegan datos" else "✗ sin datos") +
                "    ·    Mano derecha: " + (if (live.right.present) "✓ llegan datos" else "✗ sin datos"),
            fontSize = 13.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        // ---- Mano a calibrar ----
        CalCard("Mano a calibrar") {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ToggleChip("Izquierda", selHand == 0) { selHand = 0 }
                ToggleChip("Derecha", selHand == 1) { selHand = 1 }
            }
            Text(
                "Cada mano tiene su propia calibración de dedos.",
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        // ---- Sensores en vivo ----
        CalCard("Sensores en vivo · mano ${handName.lowercase()}") {
            if (!h.present) {
                Text(
                    "No llegan datos de esta mano. Revisa que su ESP32 esté encendida.",
                    fontSize = 14.sp,
                    color = MaterialTheme.colorScheme.error
                )
            }
            for (i in 0 until GloveEngine.NUM_FLEX) {
                FlexBar(
                    name = GloveEngine.NAMES[i],
                    pct = h.pct[i],
                    raw = h.raw[i],
                    range = hi.ranges[i],
                    enabled = hi.enabled[i]
                )
            }
        }

        // ---- Dedos conectados ----
        CalCard("Dedos conectados · mano ${handName.lowercase()}") {
            Text(
                "Desactiva los dedos que no tengan sensor conectado: un pin sin sensor lee valores al azar y arruina el reconocimiento.",
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            GloveEngine.NAMES.indices.toList().chunked(3).forEach { group ->
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    group.forEach { i ->
                        val on = hi.enabled[i]
                        ToggleChip(GloveEngine.NAMES[i], on) { GloveEngine.setFingerEnabled(selHand, i, !on) }
                    }
                }
            }
        }

        // ---- Orientación ----
        CalCard("Orientación (IMU) · mano ${handName.lowercase()}") {
            if (!h.hasImu) {
                Text("Sin IMU detectada en esta mano.", fontSize = 14.sp)
            } else {
                Text(
                    "Roll: ${h.roll.toInt()}°    Pitch: ${h.pitch.toInt()}°    Movimiento: ${h.motion.toInt()} °/s",
                    fontSize = 15.sp
                )
                Text(
                    "Si el movimiento supera 80 °/s no se confirma ninguna letra.",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        // ---- Calibrar dedos ----
        CalCard("1. Calibrar los dedos de la mano ${handName.lowercase()}") {
            Text(
                "Con el guante puesto. Hazlo cada vez que te lo pongas, porque la lectura cambia un poco según cómo quede.",
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Button(
                onClick = { GloveEngine.captureOpen(selHand) },
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
            ) { Text("Mano abierta (dedos estirados)") }
            Button(
                onClick = { GloveEngine.captureClosed(selHand) },
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
            ) { Text("Puño apretado") }
        }

        // ---- Grabar señas ----
        CalCard("2. Grabar señas") {
            Text(
                "Elige con qué mano(s) se hace la seña. Toca una letra, tienes 3 segundos para formarla y se graba 2 segundos. Mientras no grabes la tuya, se usa una de ejemplo (aproximada, de la mano izquierda).",
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ToggleChip("Izquierda", signHands == 1) { signHands = 1 }
                ToggleChip("Derecha", signHands == 2) { signHands = 2 }
                ToggleChip("Ambas", signHands == 3) { signHands = 3 }
            }
            GloveEngine.LETTERS.chunked(4).forEach { rowLetters ->
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    rowLetters.forEach { ch ->
                        OutlinedButton(
                            onClick = {
                                if (ch in recorded) menuLetter = ch
                                else GloveEngine.recordSign(ch, signHands)
                            },
                            modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                        ) { Text(if (ch in recorded) "$ch ✓" else "$ch", fontSize = 18.sp) }
                    }
                }
            }
            TextButton(onClick = { GloveEngine.clearSigns() }) { Text("Borrar señas grabadas") }
            Text(
                "Toca una letra con ✓ para borrarla o volver a grabarla.",
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        // ---- Menú de una letra ya grabada ----
        menuLetter?.let { ch ->
            AlertDialog(
                onDismissRequest = { menuLetter = null },
                title = { Text("Letra $ch") },
                text = { Text("¿Qué quieres hacer con tu seña grabada?") },
                confirmButton = {
                    TextButton(onClick = {
                        menuLetter = null
                        GloveEngine.recordSign(ch, signHands)
                    }) { Text("Actualizar") }
                },
                dismissButton = {
                    Row {
                        TextButton(onClick = {
                            menuLetter = null
                            GloveEngine.deleteSign(ch)
                        }) { Text("Borrar") }
                        TextButton(onClick = { menuLetter = null }) { Text("Cancelar") }
                    }
                }
            )
        }

        // ---- Señas propias (aprendizaje en la app) ----
        MisSenasCard()

        // ---- Parejas de señas que se pueden confundir ----
        val confusable = remember(recorded, info) { GloveEngine.confusablePairs() }
        if (recorded.size >= 2) {
            CalCard("Letras que se pueden confundir") {
                if (confusable.isEmpty()) {
                    Text("✓ Ninguna pareja de señas se parece demasiado.", fontSize = 14.sp)
                } else {
                    confusable.forEach { (a, b, d) ->
                        Text("$a ↔ $b    (distancia ${d.toInt()})", fontSize = 15.sp)
                    }
                    Text(
                        "Mientras menor la distancia, más fácil se confunden. Si salen muchas, el rango de los sensores es muy pequeño o las señas se parecen mucho con solo el doblez de los dedos.",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        // ---- Mensaje de progreso ----
        if (message.isNotEmpty()) {
            Surface(
                color = MaterialTheme.colorScheme.primaryContainer,
                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    message,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(16.dp)
                )
            }
        }

        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun CalCard(title: String, content: @Composable () -> Unit) {
    Card(
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                title,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.Bold
            )
            content()
        }
    }
}

@Composable
private fun FlexBar(name: String, pct: Double, raw: Int, range: Int, enabled: Boolean) {
    val fraction = (pct / 100.0).coerceIn(0.0, 1.0).toFloat()
    Column {
        Row(Modifier.fillMaxWidth()) {
            Text(
                name + if (enabled) "" else "  (desactivado)",
                modifier = Modifier.weight(1f),
                fontWeight = FontWeight.SemiBold,
                color = if (enabled) MaterialTheme.colorScheme.onSurface
                else MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text("${pct.toInt()}%  ·  $raw", fontSize = 13.sp)
        }
        Box(
            Modifier
                .fillMaxWidth()
                .height(14.dp)
                .clip(RoundedCornerShape(7.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant)
        ) {
            Box(
                Modifier
                    .fillMaxWidth(fraction)
                    .fillMaxHeight()
                    .background(
                        if (enabled) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.outline
                    )
            )
        }
        if (enabled && range < GloveEngine.MIN_RANGE_WARN) {
            Text(
                "⚠ Rango de calibración pequeño ($range cuentas)",
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.error
            )
        }
    }
}
