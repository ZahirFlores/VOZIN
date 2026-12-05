package com.equipo4.guantetraductor

import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private const val TOMAS_RECOMENDADAS = 8

/** Pantalla/tarjeta "Mis señas": la persona enseña sus propias señas (letras, palabras o frases). */
@Composable
fun MisSenasCard() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val talking by GloveState.talking.collectAsState()
    val counts by TinyMl.counts.collectAsState()
    val status by TinyMl.status.collectAsState()
    val rec by TinyMl.recording.collectAsState()
    val ready by TinyMl.ready.collectAsState()
    val liveLabel by TinyMl.lastLabel.collectAsState()
    val liveConf by TinyMl.lastConf.collectAsState()
    var name by remember { mutableStateOf("") }
    var message by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }

    fun takeOne(label: String) {
        if (busy || label.isBlank()) return
        busy = true
        val turnedOn = !talking
        fun talk(on: Boolean) {
            ctx.startService(
                Intent(ctx, GloveService::class.java)
                    .setAction(GloveService.ACTION_TALK)
                    .putExtra("on", on)
            )
        }
        scope.launch {
            if (turnedOn) talk(true)   // el guante necesita estar en modo rápido para grabar
            for (c in 3 downTo 1) {
                message = "Prepárate… $c"
                AlertKit.vibrate(longArrayOf(0, 30))
                delay(1000)
            }
            AlertKit.haptic(Haptic.LETTER)
            message = "¡Haz la seña ahora!"
            GloveEngine.cancelCapture()   // una captura pendiente de la sección 2 bloquearía esta grabación
            TinyMl.startRecording(label)
            delay(2000)
            val n = TinyMl.stopRecording()
            if (turnedOn) talk(false)
            AlertKit.haptic(Haptic.WORD)
            val done = TinyMl.counts.value[label.trim()] ?: 0
            message = if (n == 0) "No llegaron datos del guante. Revisa que esté conectado y que «Hablar» esté activo."
            else "✓ Toma $done guardada de «${label.trim()}»" +
                if (done < TOMAS_RECOMENDADAS) " · faltan ${TOMAS_RECOMENDADAS - done} más" else " · ¡listo! Puedes grabar más para mejorar"
            busy = false
        }
    }

    Card(
        Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("3. Mis señas (el guante aprende de ti)", fontSize = 18.sp, fontWeight = FontWeight.Bold)
            Text(
                "Enseña letras, palabras o frases con tu propia forma de señar. Para cada una: " +
                    "escribe su nombre, toca «Grabar toma», espera la cuenta de 3 y haz la seña durante 2 segundos. " +
                    "Repite unas $TOMAS_RECOMENDADAS veces, moviendo un poco la mano entre tomas. " +
                    "Graba también «reposo» (mano relajada) para que no confunda un descanso con una seña. " +
                    "Con 2 o más señas, el reconocimiento personal se activa solo.",
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            TalkButton()
            OutlinedTextField(
                name, { name = it },
                label = { Text("Nombre de la seña (ej. A, hola, gracias)") },
                singleLine = true, enabled = !busy,
                modifier = Modifier.fillMaxWidth()
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = { takeOne(name) },
                    enabled = !busy && name.isNotBlank(),
                    modifier = Modifier.weight(1f).heightIn(min = 52.dp)
                ) { Text("Grabar toma") }
                OutlinedButton(
                    onClick = { takeOne(TinyMl.REST_LABEL) },
                    enabled = !busy,
                    modifier = Modifier.weight(1f).heightIn(min = 52.dp)
                ) { Text("Grabar reposo") }
            }
            if (message.isNotEmpty()) {
                Text(message, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
            }

            if (counts.isNotEmpty()) {
                Text("Señas aprendidas", fontWeight = FontWeight.SemiBold)
                counts.forEach { (label, n) ->
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically
                    ) {
                        Text("$label · $n tomas" + if (n < TOMAS_RECOMENDADAS) " ⚠ pocas" else " ✓", fontSize = 16.sp)
                        TextButton(onClick = { TinyMl.deleteLabel(label) }, enabled = !busy) { Text("Borrar") }
                    }
                }
                TextButton(onClick = { TinyMl.clearAll() }, enabled = !busy) { Text("Borrar todo lo aprendido") }
            }

            Text(status, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (ready) {
                Text(
                    "Prueba en vivo (con «Hablar» activo): " +
                        if (liveLabel.isEmpty()) "—" else "$liveLabel (${(liveConf * 100).toInt()} % de claridad)",
                    fontSize = 14.sp
                )
            }
        }
    }
}
