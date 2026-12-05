package com.equipo4.guantetraductor

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt

/** Lo que muestra la pantalla de calibración en vivo, de una mano. */
class LiveHand(
    val present: Boolean = false,
    val raw: IntArray = IntArray(GloveEngine.NUM_FLEX),
    val pct: DoubleArray = DoubleArray(GloveEngine.NUM_FLEX),
    val roll: Double = 0.0,
    val pitch: Double = 0.0,
    val motion: Double = 0.0,
    val hasImu: Boolean = false
)

class LiveData(
    val left: LiveHand = LiveHand(),
    val right: LiveHand = LiveHand(),
    val packets: Long = 0
) {
    fun hand(h: Int): LiveHand = if (h == 0) left else right
}

/** Calibración visible de una mano. */
class HandInfo(val ranges: IntArray, val enabled: List<Boolean>)

/** Una seña grabada: qué manos usa (bit0 = izquierda, bit1 = derecha) y 10 valores (5 dedos por mano). */
class SignTemplate(val mask: Int, val values: DoubleArray)

/** Procesa una mano: calibración de cada dedo, filtro de Kalman y orientación de la IMU. */
class HandProcessor {
    private val n = GloveEngine.NUM_FLEX
    val open = IntArray(n) { GloveEngine.DEFAULT_OPEN }
    val closed = IntArray(n) { GloveEngine.DEFAULT_CLOSED }
    val enabled = BooleanArray(n) { true }

    val raw = IntArray(n)
    val pct = DoubleArray(n)
    var roll = 0.0
    var pitch = 0.0
    var motion = 0.0
    var hasImu = false

    private val filters = Array(n) { FlexKalman() }
    private val ekf = OrientationEkf()
    private val bias = DoubleArray(3)
    private var motionAvg = 0.0

    fun reset() {
        for (f in filters) f.reset()
        ekf.reset()
    }

    fun toPct(i: Int, rawValue: Double): Double {
        val range = (closed[i] - open[i]).toDouble()
        return if (abs(range) < 20.0) 0.0 else (rawValue - open[i]) * 100.0 / range
    }

    fun update(b: HandBlock, dt: Double) {
        for (i in 0 until n) {
            raw[i] = b.flex[i]
            val z = toPct(i, b.flex[i].toDouble())
            pct[i] = filters[i].update(z, dt).coerceIn(0.0, 100.0)
        }
        val m = b.imu
        hasImu = m != null
        if (m != null) {
            val gx = m.gx / 131.0
            val gy = m.gy / 131.0
            val gz = m.gz / 131.0
            val mag = sqrt(
                (gx - bias[0]) * (gx - bias[0]) +
                    (gy - bias[1]) * (gy - bias[1]) +
                    (gz - bias[2]) * (gz - bias[2])
            )
            // Si está casi quieta, el giroscopio debería leer 0: lo que sobre es el sesgo
            if (mag < 6.0) {
                bias[0] += 0.003 * (gx - bias[0])
                bias[1] += 0.003 * (gy - bias[1])
                bias[2] += 0.003 * (gz - bias[2])
            }
            val toRad = PI / 180.0
            ekf.update(
                (gx - bias[0]) * toRad, (gy - bias[1]) * toRad, (gz - bias[2]) * toRad,
                m.ax / 16384.0, m.ay / 16384.0, m.az / 16384.0, dt
            )
            motionAvg = 0.3 * mag + 0.7 * motionAvg
            val rp = ekf.rollPitch()
            roll = rp.first
            pitch = rp.second
            motion = motionAvg
        }
    }
}

/**
 * Recibe los paquetes del guante (una o dos manos) y hace todo el procesamiento:
 *   1. Convierte las cuentas del ADC a % de doblez con la calibración de cada dedo de cada mano.
 *   2. Filtra cada dedo (Kalman) y la orientación de cada IMU (EKF).
 *   3. Mientras el modo "hablar" está activo, compara las manos contra las señas guardadas
 *      y avisa cada letra confirmada.
 * Todo corre en el hilo principal.
 */
object GloveEngine {
    const val NUM_FLEX = 5
    const val HAND_LEFT = 0
    const val HAND_RIGHT = 1
    val NAMES = listOf("Pulgar", "Índice", "Medio", "Anular", "Meñique")
    val HAND_NAMES = listOf("Izquierda", "Derecha")

    // Todo el abecedario: solo se reconocen las letras que grabes (más las de ejemplo A E I O U C)
    val LETTERS = "ABCDEFGHIJKLMNÑOPQRSTUVWXYZ".toList()

    // Valores por defecto con resistencias de 22 kΩ, antes de calibrar
    const val DEFAULT_OPEN = 1930
    const val DEFAULT_CLOSED = 2140
    const val MIN_RANGE_WARN = 80          // por debajo de este rango (en cuentas) se avisa que es muy pequeño

    // Ajustes del clasificador
    private const val DIST_MAX = 18.0          // error promedio máximo (en %) para aceptar una seña
    private const val MARGIN_MIN = 4.0         // diferencia mínima contra la segunda mejor
    private const val STABLE_MS = 350L         // tiempo que debe mantenerse la seña
    private const val RELEASE_MS = 300L        // tiempo sin seña para poder repetir la misma letra
    private const val MOTION_MAX = 80.0        // °/s: si la mano se mueve más rápido, no se confirma nada
    private const val CONFUSABLE_DIST = 15.0   // dos señas más cerca que esto pueden confundirse

    private const val HOLD_MS = 2000L
    private const val COUNTDOWN_CAL_MS = 1000L
    private const val COUNTDOWN_SIGN_MS = 3000L

    private const val KIND_OPEN = 0
    private const val KIND_CLOSED = 1
    private const val KIND_SIGN = 2

    private const val N = NUM_FLEX

    // Señas de ejemplo (% de doblez: pulgar, índice, medio, anular, meñique), solo mano izquierda.
    // Se usan hasta que grabes las tuyas. Son aproximadas.
    private val DEFAULT_TEMPLATES: Map<Char, SignTemplate> = mapOf(
        'A' to leftOnly(30.0, 100.0, 100.0, 100.0, 100.0),
        'E' to leftOnly(75.0, 80.0, 80.0, 80.0, 80.0),
        'I' to leftOnly(90.0, 100.0, 100.0, 100.0, 0.0),
        'O' to leftOnly(60.0, 65.0, 65.0, 65.0, 65.0),
        'U' to leftOnly(90.0, 0.0, 0.0, 100.0, 100.0),
        'C' to leftOnly(30.0, 40.0, 40.0, 40.0, 40.0)
    )

    private fun leftOnly(a: Double, b: Double, c: Double, d: Double, e: Double): SignTemplate {
        val v = DoubleArray(2 * N)
        v[0] = a; v[1] = b; v[2] = c; v[3] = d; v[4] = e
        return SignTemplate(1, v)
    }

    // Los asigna el servicio
    var onLetter: ((String) -> Unit)? = null
    var onTalkStart: (() -> Unit)? = null
    var onTalkEnd: (() -> Unit)? = null

    // Estado para la interfaz
    val live = MutableStateFlow(LiveData())
    val message = MutableStateFlow("")
    val info = MutableStateFlow(
        listOf(
            HandInfo(IntArray(N), List(N) { true }),
            HandInfo(IntArray(N), List(N) { true })
        )
    )
    val recorded = MutableStateFlow<Set<Char>>(emptySet())

    private var prefs: SharedPreferences? = null
    private val hands = arrayOf(HandProcessor(), HandProcessor())
    private val templates = mutableMapOf<Char, SignTemplate>()

    private var lastT = -1L
    private var packetCount = 0L
    private var lastActive = false

    // Estado del clasificador
    private var candidate: Char? = null
    private var confirmed: Char? = null
    private var candidateSince = 0L
    private var lastSeen = 0L

    private class Capture(val kind: Int, val hand: Int, val letter: Char?, val mask: Int) {
        var startT = -1L
        val accRaw = DoubleArray(N)
        val accPct = DoubleArray(2 * N)
        var n = 0
    }

    private var capture: Capture? = null

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var simJob: Job? = null
    private var simSeq = 0

    // ------------------------------------------------------------------
    // Memoria
    // ------------------------------------------------------------------

    fun init(context: Context) {
        if (prefs != null) return
        val p = context.applicationContext.getSharedPreferences("glove_engine", Context.MODE_PRIVATE)
        prefs = p
        TinyMl.load(context.applicationContext)
        for (h in 0..1) {
            for (i in 0 until N) {
                // La mano izquierda recupera la calibración de la versión de una sola mano
                val oldOpen = if (h == 0) p.getInt("open$i", DEFAULT_OPEN) else DEFAULT_OPEN
                val oldClosed = if (h == 0) p.getInt("closed$i", DEFAULT_CLOSED) else DEFAULT_CLOSED
                val oldOn = if (h == 0) p.getBoolean("on$i", true) else true
                hands[h].open[i] = p.getInt("open${h}_$i", oldOpen)
                hands[h].closed[i] = p.getInt("closed${h}_$i", oldClosed)
                hands[h].enabled[i] = p.getBoolean("on${h}_$i", oldOn)
            }
        }
        for (ch in LETTERS) {
            val s2 = p.getString("tpl2_$ch", null)
            if (s2 != null) {
                val parts = s2.split("|")
                val mask = parts.getOrNull(0)?.toIntOrNull()
                val vals = parts.getOrNull(1)?.split(",")
                if (mask != null && vals != null && vals.size == 2 * N) {
                    templates[ch] = SignTemplate(mask, DoubleArray(2 * N) { vals[it].toDoubleOrNull() ?: 0.0 })
                }
                continue
            }
            // Seña grabada con la versión de una sola mano: pasa a ser de la mano izquierda
            val s1 = p.getString("tpl_$ch", null) ?: continue
            val v1 = s1.split(",")
            if (v1.size == N) {
                val v = DoubleArray(2 * N)
                for (i in 0 until N) v[i] = v1[i].toDoubleOrNull() ?: 0.0
                templates[ch] = SignTemplate(1, v)
            }
        }
        publishCalibration()
    }

    private fun save() {
        val e = prefs?.edit() ?: return
        for (h in 0..1) {
            for (i in 0 until N) {
                e.putInt("open${h}_$i", hands[h].open[i])
                e.putInt("closed${h}_$i", hands[h].closed[i])
                e.putBoolean("on${h}_$i", hands[h].enabled[i])
            }
        }
        for (ch in LETTERS) {
            val t = templates[ch]
            if (t != null) e.putString("tpl2_$ch", "${t.mask}|" + t.values.joinToString(","))
            else e.remove("tpl2_$ch")
        }
        e.apply()
    }

    private fun publishCalibration() {
        info.value = listOf(0, 1).map { h ->
            HandInfo(
                IntArray(N) { abs(hands[h].closed[it] - hands[h].open[it]) },
                hands[h].enabled.toList()
            )
        }
        recorded.value = templates.keys.toSet()
    }

    private fun templateFor(ch: Char): SignTemplate? = templates[ch] ?: DEFAULT_TEMPLATES[ch]

    // ------------------------------------------------------------------
    // Órdenes desde la interfaz
    // ------------------------------------------------------------------

    fun captureOpen(hand: Int) = startCapture(KIND_OPEN, hand, null, 0)
    fun captureClosed(hand: Int) = startCapture(KIND_CLOSED, hand, null, 0)

    /** mask: 1 = mano izquierda, 2 = derecha, 3 = ambas. */
    fun recordSign(letter: Char, mask: Int) = startCapture(KIND_SIGN, 0, letter, mask)

    private fun startCapture(kind: Int, hand: Int, letter: Char?, mask: Int) {
        capture = Capture(kind, hand, letter, mask)
        message.value = "Esperando datos del guante…"
    }

    /**
     * Cancela una captura pendiente (calibración o seña de la sección 2 que sigue esperando una mano).
     * Mientras hay una captura pendiente, "Mis señas" no puede grabar, así que se llama antes de grabar.
     */
    fun cancelCapture() {
        capture = null
    }

    /** Borra solo la seña grabada de una letra; vuelve a usarse la de ejemplo (si existe). */
    fun deleteSign(ch: Char) {
        templates.remove(ch)
        save()
        publishCalibration()
        message.value = "Seña $ch borrada. Se usa la de ejemplo."
    }

    fun clearSigns() {
        templates.clear()
        save()
        publishCalibration()
        message.value = "Señas borradas. Se usan las de ejemplo."
    }

    /**
     * Activa o desactiva un dedo. Un dedo sin sensor conectado lee valores al azar,
     * así que se ignora al grabar y reconocer señas.
     */
    fun setFingerEnabled(hand: Int, i: Int, on: Boolean) {
        if (hand !in 0..1 || i !in 0 until N) return
        hands[hand].enabled[i] = on
        resetClassifier()
        save()
        publishCalibration()
    }

    // ------------------------------------------------------------------
    // Modo "hablar"
    // ------------------------------------------------------------------

    /** Activa o desactiva el modo hablar. Al desactivarlo se dice lo acumulado. */
    fun setActive(on: Boolean) {
        if (on == lastActive) return
        lastActive = on
        GloveState.talking.value = on
        resetClassifier()
        if (on) onTalkStart?.invoke() else onTalkEnd?.invoke()
    }

    /** El guante se desconectó: se descarta lo pendiente sin decir nada. */
    fun onDisconnected() {
        lastActive = false
        GloveState.talking.value = false
        resetClassifier()
        resetFilters()
    }

    private fun resetClassifier() {
        candidate = null
        confirmed = null
    }

    private fun resetFilters() {
        for (h in hands) h.reset()
        lastT = -1L
    }

    // ------------------------------------------------------------------
    // Proceso principal: se llama con cada paquete
    // ------------------------------------------------------------------

    fun process(f: Frame) {
        packetCount++
        setActive(f.active)

        var dt = 0.02
        if (lastT >= 0) {
            var d = f.tMs - lastT
            if (d < 0) d += 4294967296L
            dt = d / 1000.0
            if (dt <= 0.0 || dt > 0.5) {
                resetFilters()
                dt = 0.02
            }
        }
        lastT = f.tMs

        val blocks = arrayOf(f.left, f.right)
        var presentMask = 0
        for (h in 0..1) {
            val b = blocks[h]
            if (b != null) {
                hands[h].update(b, dt)
                presentMask = presentMask or (1 shl h)
            }
        }

        live.value = LiveData(liveHand(0, presentMask), liveHand(1, presentMask), packetCount)

        val cur = DoubleArray(2 * N)
        for (h in 0..1) for (i in 0 until N) cur[h * N + i] = hands[h].pct[i]

        val c = capture
        if (c != null) {
            handleCapture(c, f.tMs, presentMask, cur)
        } else if (TinyMl.recording.value) {
            TinyMl.record(f)
        } else if (f.active) {
            if (TinyMl.ready.value) {
                TinyMl.onFrame(f)?.let { onLetter?.invoke(it) }
            } else {
                classify(f.tMs, cur, presentMask)
            }
        } else if (TinyMl.ready.value) {
            TinyMl.reset()
        }
    }

    private fun liveHand(h: Int, presentMask: Int): LiveHand {
        val p = hands[h]
        return LiveHand(
            present = ((presentMask shr h) and 1) == 1,
            raw = p.raw.copyOf(),
            pct = p.pct.copyOf(),
            roll = p.roll,
            pitch = p.pitch,
            motion = p.motion,
            hasImu = p.hasImu
        )
    }

    // ------------------------------------------------------------------
    // Calibración y grabación de señas
    // ------------------------------------------------------------------

    private fun handleCapture(c: Capture, now: Long, presentMask: Int, cur: DoubleArray) {
        val needed = if (c.kind == KIND_SIGN) c.mask else (1 shl c.hand)
        if ((presentMask and needed) != needed) {
            val missing = (0..1).filter { ((needed shr it) and 1) == 1 && ((presentMask shr it) and 1) == 0 }
            message.value = "Esperando datos de la mano " +
                missing.joinToString(" y ") { HAND_NAMES[it].lowercase(Locale.ROOT) } + "…"
            return
        }

        if (c.startT < 0) c.startT = now
        val elapsed = now - c.startT
        val countdown = if (c.kind == KIND_SIGN) COUNTDOWN_SIGN_MS else COUNTDOWN_CAL_MS
        when {
            elapsed < countdown -> {
                val left = (countdown - elapsed) / 1000.0
                message.value = "Prepárate… " + String.format(Locale.US, "%.1f", left) + " s"
            }
            elapsed < countdown + HOLD_MS -> {
                if (c.kind == KIND_SIGN) {
                    for (h in 0..1) {
                        if (((c.mask shr h) and 1) == 0) continue
                        for (i in 0 until N) c.accPct[h * N + i] += cur[h * N + i]
                    }
                } else {
                    for (i in 0 until N) c.accRaw[i] += hands[c.hand].raw[i].toDouble()
                }
                c.n++
                val left = (countdown + HOLD_MS - elapsed) / 1000.0
                message.value = "Mantén la posición… " + String.format(Locale.US, "%.1f", left) + " s"
            }
            else -> finishCapture(c)
        }
    }

    private fun finishCapture(c: Capture) {
        capture = null
        if (c.n == 0) {
            message.value = "No llegaron datos del guante. Revisa la conexión."
            return
        }
        when (c.kind) {
            KIND_OPEN, KIND_CLOSED -> {
                val hp = hands[c.hand]
                val target = if (c.kind == KIND_OPEN) hp.open else hp.closed
                for (i in 0 until N) target[i] = (c.accRaw[i] / c.n).toInt()
                save()
                publishCalibration()
                resetFilters()
                val label = if (c.kind == KIND_OPEN) "Mano abierta" else "Puño"
                val handName = HAND_NAMES[c.hand].lowercase(Locale.ROOT)
                var text = "✓ $label guardado (mano $handName)."
                if (c.kind == KIND_CLOSED) {
                    val small = (0 until N).filter {
                        hp.enabled[it] && abs(hp.closed[it] - hp.open[it]) < MIN_RANGE_WARN
                    }
                    if (small.isNotEmpty()) {
                        text += " ⚠ Rango muy pequeño en: " + small.joinToString { NAMES[it] } +
                            ". Revisa cómo está montado ese sensor."
                    }
                }
                message.value = text
            }
            else -> {
                val letter = c.letter ?: return
                templates[letter] = SignTemplate(c.mask, DoubleArray(2 * N) { c.accPct[it] / c.n })
                save()
                publishCalibration()
                message.value = "✓ Seña $letter grabada."
            }
        }
    }

    // ------------------------------------------------------------------
    // Clasificador
    // ------------------------------------------------------------------

    // Error promedio (en %) solo entre las manos que usa la seña y los dedos que tienen sensor
    private fun distance(tpl: SignTemplate, cur: DoubleArray, presentMask: Int): Double {
        var s = 0.0
        var n = 0
        for (h in 0..1) {
            if (((tpl.mask shr h) and 1) == 0) continue
            if (((presentMask shr h) and 1) == 0) return 1e9   // falta una mano que la seña necesita
            for (i in 0 until N) {
                if (!hands[h].enabled[i]) continue
                val d = cur[h * N + i] - tpl.values[h * N + i]
                s += d * d
                n++
            }
        }
        return if (n == 0) 1e9 else sqrt(s / n)
    }

    private fun motionFor(mask: Int): Double {
        var m = 0.0
        for (h in 0..1) if (((mask shr h) and 1) == 1) m = max(m, hands[h].motion)
        return m
    }

    private fun classify(now: Long, cur: DoubleArray, presentMask: Int) {
        var best: Char? = null
        var bestMask = 0
        var dBest = 1e9
        var dSecond = 1e9
        for (ch in LETTERS) {
            val tpl = templateFor(ch) ?: continue
            val d = distance(tpl, cur, presentMask)
            if (d < dBest) {
                dSecond = dBest
                dBest = d
                best = ch
                bestMask = tpl.mask
            } else if (d < dSecond) {
                dSecond = d
            }
        }

        val moving = motionFor(bestMask) > MOTION_MAX
        val cand: Char? =
            if (best != null && !moving && dBest <= DIST_MAX && (dSecond - dBest) >= MARGIN_MIN) best else null

        if (cand != null) {
            if (cand != candidate) {
                candidate = cand
                candidateSince = now
            }
            lastSeen = now
            if (now - candidateSince >= STABLE_MS && cand != confirmed) {
                confirmed = cand
                onLetter?.invoke(cand.toString())
            }
        } else {
            candidate = null
            if (confirmed != null && now - lastSeen > RELEASE_MS) confirmed = null
        }
    }

    /**
     * Parejas de señas (grabadas o de ejemplo) que se parecen demasiado y pueden confundirse.
     * Solo se comparan las manos que usan las dos señas.
     */
    fun confusablePairs(limit: Int = 8): List<Triple<Char, Char, Double>> {
        val letters = LETTERS.filter { templateFor(it) != null }
        val list = mutableListOf<Triple<Char, Char, Double>>()
        for (i in letters.indices) {
            for (j in i + 1 until letters.size) {
                val a = templateFor(letters[i]) ?: continue
                val b = templateFor(letters[j]) ?: continue
                val common = a.mask and b.mask
                if (common == 0) continue
                var s = 0.0
                var n = 0
                for (h in 0..1) {
                    if (((common shr h) and 1) == 0) continue
                    for (k in 0 until N) {
                        if (!hands[h].enabled[k]) continue
                        val d = a.values[h * N + k] - b.values[h * N + k]
                        s += d * d
                        n++
                    }
                }
                if (n == 0) continue
                val dist = sqrt(s / n)
                if (dist < CONFUSABLE_DIST) list.add(Triple(letters[i], letters[j], dist))
            }
        }
        return list.sortedBy { it.third }.take(limit)
    }

    // ------------------------------------------------------------------
    // Simulador: genera paquetes falsos para probar sin guante
    // ------------------------------------------------------------------

    /** Simula que alguien activa "hablar", deletrea la palabra (solo letras con seña) y termina. */
    fun simulateWord(word: String) {
        simJob?.cancel()
        simJob = scope.launch {
            val rnd = java.util.Random()
            var t = System.currentTimeMillis() and 0x3FFFFFFFL
            val open = DoubleArray(2 * N)

            suspend fun emit(vec: DoubleArray, active: Boolean, ms: Int) {
                repeat(ms / 20) {
                    t += 20
                    process(buildSimFrame(vec, active, t, rnd))
                    delay(20)
                }
            }

            emit(open, true, 600)
            for (ch in word.uppercase()) {
                val tpl = templateFor(ch) ?: continue
                emit(tpl.values, true, 1000)
                emit(open, true, 450)
            }
            emit(open, false, 200)
        }
    }

    private fun buildSimFrame(vec: DoubleArray, active: Boolean, t: Long, rnd: java.util.Random): Frame {
        fun block(h: Int): HandBlock {
            val p = hands[h]
            val flex = IntArray(N) { i ->
                val base = p.open[i] + vec[h * N + i] / 100.0 * (p.closed[i] - p.open[i])
                (base + rnd.nextGaussian() * 3.0).toInt().coerceIn(0, 65535)
            }
            val imu = ImuRaw(
                (rnd.nextGaussian() * 60).toInt(),
                (rnd.nextGaussian() * 60).toInt(),
                16384 + (rnd.nextGaussian() * 60).toInt(),
                (rnd.nextGaussian() * 15).toInt(),
                (rnd.nextGaussian() * 15).toInt(),
                (rnd.nextGaussian() * 15).toInt()
            )
            return HandBlock(flex, imu)
        }
        return Frame(active, simSeq++, t, block(0), block(1))
    }
}
