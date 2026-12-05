package com.equipo4.guantetraductor

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.File
import kotlin.math.sqrt

/**
 * Aprendizaje personal DENTRO de la app (sin computadora, sin Python, sin librerías extra).
 *
 * Cómo funciona:
 *  1. La persona graba una seña varias veces ("tomas"). De cada toma se sacan ventanas de ~1 s.
 *  2. De cada ventana se calculan 88 números: de 22 canales (por mano: 5 dedos + 6 IMU)
 *     el promedio, mínimo, máximo y variación. Eso describe la forma Y el movimiento.
 *  3. Esos ejemplos se guardan en el teléfono (mis_senas.txt).
 *  4. Al reconocer, se compara la ventana actual contra los ejemplos guardados y gana la
 *     seña más parecida (vecino más cercano). Si nada se parece lo suficiente, no dice nada.
 *
 * Agregar una seña nueva = grabar sus tomas. Aprende al instante.
 */
object TinyMl {
    const val WINDOW = 50          // ~1 s a 50 Hz
    const val STEP = 10            // predice cada ~0.2 s
    const val CONFIRM = 3          // predicciones seguidas iguales para aceptar
    const val MIN_MARGIN = 0.25f   // qué tan clara debe ser la ganadora frente a la 2a
    const val REST_LABEL = "reposo"
    private const val NF = 88

    /** true cuando hay al menos 2 señas aprendidas: entonces reemplaza a las plantillas. */
    val ready = MutableStateFlow(false)
    /** seña -> número de tomas */
    val counts = MutableStateFlow<Map<String, Int>>(emptyMap())
    val recording = MutableStateFlow(false)
    val lastLabel = MutableStateFlow("")
    val lastConf = MutableStateFlow(0f)
    val status = MutableStateFlow("Sin señas aprendidas (se usan las plantillas)")

    private class Sample(val label: String, val take: Int, val f: FloatArray) {
        var z: FloatArray = FloatArray(0)
        var g = 0   // grupo: 0 = señas quietas (letras), 1 = señas con movimiento (palabras)
    }

    private val samples = mutableListOf<Sample>()
    // Dos grupos con su propia normalización y umbral: las palabras (mucho movimiento) inflaban la desviación
    // compartida y aplastaban las diferencias entre letras. Si todas las señas se mueven parecido, solo hay un grupo.
    private val mean = Array(2) { FloatArray(NF) }
    private val std = Array(2) { FloatArray(NF) { 1f } }
    private val thr = floatArrayOf(8f, 8f)
    private var split = Float.MAX_VALUE   // energía de giroscopio que separa quieto de movimiento
    private val GYRO = intArrayOf(8, 9, 10, 19, 20, 21)   // canales gx, gy, gz de cada mano

    /** Energía de movimiento de una ventana: desviación media del giroscopio (cuentas). */
    private fun energy(f: FloatArray): Float {
        var s = 0f
        for (c in GYRO) s += f[66 + c]
        return s / GYRO.size
    }
    private var file: File? = null
    private var nextTake = 1

    // ---- grabación ----
    private val recBuf = ArrayList<FloatArray>()
    private var recLabel = ""

    // ---- reconocimiento en vivo ----
    private val buf = ArrayDeque<FloatArray>()
    private var sinceStep = 0
    private var streakLabel = ""
    private var streak = 0
    private var confirmed = ""

    // ------------------------------------------------------------------
    // Guardar / cargar
    // ------------------------------------------------------------------

    fun load(ctx: Context) {
        val f = File(ctx.filesDir, "mis_senas.txt")
        file = f
        samples.clear()
        try {
            if (f.exists()) f.forEachLine { line ->
                val p = line.split('\t')
                if (p.size == 3) {
                    val v = p[2].split(',').mapNotNull { it.toFloatOrNull() }
                    if (v.size == NF) samples.add(Sample(p[0], p[1].toIntOrNull() ?: 0, v.toFloatArray()))
                }
            }
        } catch (e: Exception) {
            samples.clear()
        }
        nextTake = (samples.maxOfOrNull { it.take } ?: 0) + 1
        rebuild()
    }

    private fun save() {
        val f = file ?: return
        try {
            f.bufferedWriter().use { w ->
                for (s in samples) {
                    w.write(s.label + "\t" + s.take + "\t" + s.f.joinToString(","))
                    w.newLine()
                }
            }
        } catch (e: Exception) { }
    }

    /** Recalcula la normalización y el umbral cada vez que cambian los ejemplos. */
    private fun rebuild() {
        val n = samples.size
        val takesPerLabel = samples.groupBy { it.label }.mapValues { e -> e.value.map { it.take }.toSet().size }
        counts.value = takesPerLabel.toSortedMap()
        if (n == 0) {
            ready.value = false
            status.value = "Sin señas aprendidas (se usan las plantillas)"
            return
        }
        // 1) ¿hay señas quietas y señas con movimiento? Se decide por la energía media de cada seña.
        val labEnergy = samples.groupBy { it.label }.mapValues { e -> e.value.map { energy(it.f) }.average().toFloat() }
        val lo = labEnergy.values.minOrNull() ?: 0f
        val hi = labEnergy.values.maxOrNull() ?: 0f
        split = if (hi > 150f && hi > lo * 4f) sqrt(maxOf(lo, 1f) * hi) else Float.MAX_VALUE
        for (x in samples) x.g = if ((labEnergy[x.label] ?: 0f) >= split) 1 else 0

        // 2) normalización y umbral por grupo
        for (g in 0..1) {
            val grp = samples.filter { it.g == g }
            if (grp.isEmpty()) { thr[g] = 8f; continue }
            val gn = grp.size
            for (i in 0 until NF) {
                var s = 0.0
                for (x in grp) s += x.f[i]
                val m = s / gn
                var q = 0.0
                for (x in grp) { val d = x.f[i] - m; q += d * d }
                mean[g][i] = m.toFloat()
                std[g][i] = maxOf(sqrt(q / gn).toFloat(), 1f)   // piso 1: evita ruido de canales casi fijos
            }
            for (x in grp) x.z = FloatArray(NF) { i -> (x.f[i] - mean[g][i]) / std[g][i] }

            // Umbral: qué tan lejos puede estar una toma de OTRA toma de la misma seña
            val loo = ArrayList<Float>()
            for (a in grp) {
                var best = Float.MAX_VALUE
                for (b in grp) {
                    if (b.label == a.label && b.take != a.take) {
                        val d = dist(a.z, b.z)
                        if (d < best) best = d
                    }
                }
                if (best < Float.MAX_VALUE) loo.add(best)
            }
            thr[g] = if (loo.size >= 4) {
                loo.sort()
                maxOf(loo[(loo.size * 0.9f).toInt().coerceAtMost(loo.size - 1)] * 1.8f, 3f)
            } else 8f
        }

        val labels = takesPerLabel.size
        ready.value = labels >= 2
        status.value = if (labels >= 2) "Aprendidas $labels señas · ${takesPerLabel.values.sum()} tomas"
        else "Graba al menos 2 señas para activar el reconocimiento personal"
        reset()
    }

    // ------------------------------------------------------------------
    // Grabar señas nuevas
    // ------------------------------------------------------------------

    fun startRecording(label: String) {
        recBuf.clear()
        recLabel = label.trim()
        recording.value = true
    }

    /** Lo llama el motor con cada paquete mientras se graba. */
    fun record(f: Frame) {
        if (recording.value) recBuf.add(channels(f))
    }

    /** Termina la toma y la guarda. Devuelve cuántas ventanas se guardaron (0 = no llegaron datos). */
    fun stopRecording(): Int {
        recording.value = false
        val rows = ArrayList(recBuf)
        recBuf.clear()
        if (recLabel.isEmpty() || rows.size < 25) return 0
        val wins = ArrayList<FloatArray>()
        if (rows.size <= WINDOW) {
            wins.add(featuresOf(rows))
        } else {
            var s = 0
            while (s + WINDOW <= rows.size) {
                wins.add(featuresOf(rows.subList(s, s + WINDOW)))
                s += STEP
            }
        }
        val take = nextTake++
        for (w in wins) samples.add(Sample(recLabel, take, w))
        rebuild()
        save()
        return wins.size
    }

    fun deleteLabel(label: String) {
        samples.removeAll { it.label == label }
        rebuild(); save()
    }

    fun clearAll() {
        samples.clear()
        rebuild(); save()
    }

    // ------------------------------------------------------------------
    // Características y comparación
    // ------------------------------------------------------------------

    private fun channels(f: Frame): FloatArray {
        val out = FloatArray(22)
        var k = 0
        for (hb in arrayOf(f.left, f.right)) {
            for (i in 0 until 5) out[k++] = (hb?.flex?.getOrNull(i) ?: 0).toFloat()
            val m = hb?.imu
            if (m == null) k += 6 else {
                out[k++] = m.ax.toFloat(); out[k++] = m.ay.toFloat(); out[k++] = m.az.toFloat()
                out[k++] = m.gx.toFloat(); out[k++] = m.gy.toFloat(); out[k++] = m.gz.toFloat()
            }
        }
        return out
    }

    private fun featuresOf(rows: List<FloatArray>): FloatArray {
        val n = rows.size
        val feat = FloatArray(NF)
        for (c in 0 until 22) {
            var sum = 0.0
            var mn = Float.MAX_VALUE
            var mx = -Float.MAX_VALUE
            for (r in rows) { val v = r[c]; sum += v; if (v < mn) mn = v; if (v > mx) mx = v }
            val m = sum / n
            var sq = 0.0
            for (r in rows) { val d = r[c] - m; sq += d * d }
            feat[c] = m.toFloat(); feat[22 + c] = mn; feat[44 + c] = mx
            feat[66 + c] = sqrt(sq / n).toFloat()
        }
        return feat
    }

    private fun dist(a: FloatArray, b: FloatArray): Float {
        var s = 0f
        for (i in 0 until NF) { val d = a[i] - b[i]; s += d * d }
        return sqrt(s) / 3f      // escala para que valores típicos queden en un rango manejable
    }

    /** Devuelve (seña, claridad 0..1) o null si nada se parece lo suficiente. */
    private fun predict(x: FloatArray): Pair<String, Float>? {
        val g = if (energy(x) >= split) 1 else 0
        val z = FloatArray(NF) { i -> (x[i] - mean[g][i]) / std[g][i] }
        val bestPerLabel = HashMap<String, Float>()
        for (s in samples) {
            if (s.g != g) continue
            val d = dist(z, s.z)
            val cur = bestPerLabel[s.label]
            if (cur == null || d < cur) bestPerLabel[s.label] = d
        }
        if (bestPerLabel.isEmpty()) return null
        val sorted = bestPerLabel.entries.sortedBy { it.value }
        val d1 = sorted[0].value
        if (d1 > thr[g]) return null
        val d2 = if (sorted.size > 1) sorted[1].value else Float.MAX_VALUE
        val margin = if (d2 == Float.MAX_VALUE) 1f else 1f - d1 / d2
        return sorted[0].key to margin
    }

    // ------------------------------------------------------------------
    // Reconocer en vivo
    // ------------------------------------------------------------------

    fun reset() {
        buf.clear(); sinceStep = 0; streak = 0; streakLabel = ""; confirmed = ""
    }

    /** Devuelve la seña reconocida (una vez por gesto) o null. */
    fun onFrame(f: Frame): String? {
        if (!ready.value) return null
        if (!f.active) { reset(); return null }
        buf.addLast(channels(f))
        if (buf.size > WINDOW) buf.removeFirst()
        if (++sinceStep < STEP || buf.size < WINDOW / 2) return null
        sinceStep = 0

        val r = predict(featuresOf(buf.toList()))
        if (r == null) {
            lastLabel.value = ""; lastConf.value = 0f
            streak = 0; streakLabel = ""; confirmed = ""
            return null
        }
        val (label, margin) = r
        lastLabel.value = label; lastConf.value = margin
        if (label == REST_LABEL) { streak = 0; streakLabel = ""; confirmed = ""; return null }
        if (margin < MIN_MARGIN) { streak = 0; streakLabel = ""; return null }
        if (label == streakLabel) streak++ else { streakLabel = label; streak = 1 }
        if (streak >= CONFIRM && label != confirmed) {
            confirmed = label
            return label
        }
        return null
    }
}
