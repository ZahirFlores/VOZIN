package com.equipo4.guantetraductor

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.File

/**
 * Graba datos crudos etiquetados (una fila por paquete) para entrenar el modelo en la computadora.
 * Cada "toma" = una repetición de una seña. Se acumulan en vozin_datos.csv.
 * Columnas: etiqueta,toma,t_ms, y por mano (L/R): f0..f4, ax,ay,az,gx,gy,gz (vacío si no llega).
 */
object DataRecorder {
    val recording = MutableStateFlow(false)
    val label = MutableStateFlow("")
    val rows = MutableStateFlow(0)
    val takes = MutableStateFlow(0)

    private var writer: java.io.BufferedWriter? = null
    private var take = 0
    private var t0 = 0L
    private var file: File? = null

    private fun fileOf(ctx: Context) = File(ctx.getExternalFilesDir(null) ?: ctx.filesDir, "vozin_datos.csv")

    private fun header(): String {
        val h = StringBuilder("etiqueta,toma,t_ms")
        for (p in listOf("L", "R")) {
            for (i in 0 until 5) h.append(",${p}f$i")
            for (n in listOf("ax", "ay", "az", "gx", "gy", "gz")) h.append(",$p$n")
        }
        return h.toString()
    }

    /** Empieza una toma nueva con la etiqueta dada (ej. "A", "hola"). */
    fun start(ctx: Context, name: String) {
        if (recording.value || name.isBlank()) return
        val f = fileOf(ctx)
        val isNew = !f.exists() || f.length() == 0L
        writer = java.io.BufferedWriter(java.io.FileWriter(f, true))
        if (isNew) writer?.apply { write(header()); newLine() }
        file = f
        take = (takes.value) + 1
        t0 = 0L
        label.value = name.trim()
        recording.value = true
    }

    fun stop() {
        if (!recording.value) return
        try { writer?.flush(); writer?.close() } catch (e: Exception) { }
        writer = null
        recording.value = false
        takes.value = take
    }

    /** Llamar con cada paquete recibido. */
    fun onFrame(fr: Frame) {
        val w = writer ?: return
        if (!recording.value) return
        if (t0 == 0L) t0 = fr.tMs
        val sb = StringBuilder()
        sb.append(label.value.replace(",", " ")).append(',').append(take).append(',').append(fr.tMs - t0)
        for (hb in listOf(fr.left, fr.right)) {
            for (i in 0 until 5) sb.append(',').append(hb?.flex?.getOrNull(i) ?: "")
            val m = hb?.imu
            if (m == null) sb.append(",,,,,,") else
                sb.append(',').append(m.ax).append(',').append(m.ay).append(',').append(m.az)
                    .append(',').append(m.gx).append(',').append(m.gy).append(',').append(m.gz)
        }
        try { w.write(sb.toString()); w.newLine(); rows.value = rows.value + 1 } catch (e: Exception) { }
    }

    fun clear(ctx: Context) {
        stop()
        fileOf(ctx).delete()
        rows.value = 0; takes.value = 0
    }

    /** Abre el menú de compartir (correo, Drive, WhatsApp…) con el CSV. */
    fun share(ctx: Context) {
        stop()
        val f = fileOf(ctx)
        if (!f.exists()) return
        val uri = FileProvider.getUriForFile(ctx, ctx.packageName + ".fileprovider", f)
        val i = Intent(Intent.ACTION_SEND).apply {
            type = "text/csv"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        ctx.startActivity(Intent.createChooser(i, "Enviar datos").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}

/** Tarjeta para ponerla en CalibrationScreen (o donde quieras): grabar tomas y exportarlas. */
@Composable
fun RecorderCard() {
    val ctx = LocalContext.current
    val rec by DataRecorder.recording.collectAsState()
    val rows by DataRecorder.rows.collectAsState()
    val takes by DataRecorder.takes.collectAsState()
    val curLabel by DataRecorder.label.collectAsState()
    var name by remember { mutableStateOf("") }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Grabar datos para entrenar el modelo")
            Text("Escribe la seña (letra, palabra o frase), toca Grabar, haz la seña y toca Parar. " +
                "Repite 15–20 veces por seña, moviendo un poco la mano entre tomas.")
            OutlinedTextField(name, { name = it }, label = { Text("Seña") },
                singleLine = true, enabled = !rec, modifier = Modifier.fillMaxWidth())
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!rec) Button({ DataRecorder.start(ctx, name) }, enabled = name.isNotBlank()) { Text("Grabar toma") }
                else Button({ DataRecorder.stop() }) { Text("Parar") }
                OutlinedButton({ DataRecorder.share(ctx) }) { Text("Exportar CSV") }
            }
            Text("Tomas: $takes · Filas: $rows" + if (rec) " · ● grabando «$curLabel»" else "")
            OutlinedButton({ DataRecorder.clear(ctx) }) { Text("Borrar todo") }
        }
    }
}
