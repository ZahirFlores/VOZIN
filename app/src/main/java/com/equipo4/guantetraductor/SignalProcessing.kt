package com.equipo4.guantetraductor

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

// =====================================================================
// Paquetes que manda la ESP32 maestra (característica CHAR_DATA_UUID). Todo en little-endian.
//
// VERSIÓN 2, dos manos (54 bytes):
//   byte 0       0xA6
//   byte 1       flags: bit0 = "hablar" activo, bit1 = mano izquierda presente, bit2 = mano derecha presente
//   bytes 2-3    contador (uint16)
//   bytes 4-7    tiempo de la ESP32 maestra en ms (uint32)
//   bytes 8-30   bloque de la mano izquierda (23 bytes)
//   bytes 31-53  bloque de la mano derecha (23 bytes)
//   Cada bloque: nImu (1 byte, 0 o 1) + 5 dedos (uint16 cada uno) + IMU: ax ay az gx gy gz (int16 crudos)
//
// VERSIÓN 1, una mano (se sigue aceptando):
//   byte 0 = 0xA5, byte 1 = flags (bit0 hablar, bits1-2 nº de IMU, bit3 mano 0 izq / 1 der),
//   bytes 2-3 contador, bytes 4-7 tiempo, bytes 8-17 5 dedos, luego 12 bytes por IMU.
// =====================================================================

class ImuRaw(val ax: Int, val ay: Int, val az: Int, val gx: Int, val gy: Int, val gz: Int)

/** Lo que mide una mano en un instante. */
class HandBlock(val flex: IntArray, val imu: ImuRaw?)

/** Un instante de datos de las dos manos. Una mano es null si no está llegando. */
class Frame(
    val active: Boolean,
    val seq: Int,
    val tMs: Long,
    val left: HandBlock?,
    val right: HandBlock?
)

object PacketParser {
    const val MAGIC_V1 = 0xA5
    const val MAGIC_V2 = 0xA6
    const val NUM_FLEX = 5
    private const val BLOCK_SIZE = 23

    fun parse(b: ByteArray): Frame? {
        if (b.isEmpty()) return null
        return when (b[0].toInt() and 0xFF) {
            MAGIC_V2 -> parseV2(b)
            MAGIC_V1 -> parseV1(b)
            else -> null
        }
    }

    private fun parseV2(b: ByteArray): Frame? {
        if (b.size < 8 + 2 * BLOCK_SIZE) return null
        val flags = b[1].toInt() and 0xFF
        val active = (flags and 0x01) != 0
        val leftOn = (flags and 0x02) != 0
        val rightOn = (flags and 0x04) != 0
        val seq = u16(b, 2)
        val t = u16(b, 4).toLong() or (u16(b, 6).toLong() shl 16)
        val left = if (leftOn) block(b, 8) else null
        val right = if (rightOn) block(b, 8 + BLOCK_SIZE) else null
        return Frame(active, seq, t, left, right)
    }

    private fun block(b: ByteArray, o: Int): HandBlock {
        val nImu = b[o].toInt() and 0xFF
        val flex = IntArray(NUM_FLEX) { u16(b, o + 1 + 2 * it) }
        val imu = if (nImu >= 1) {
            val p = o + 11
            ImuRaw(s16(b, p), s16(b, p + 2), s16(b, p + 4), s16(b, p + 6), s16(b, p + 8), s16(b, p + 10))
        } else null
        return HandBlock(flex, imu)
    }

    private fun parseV1(b: ByteArray): Frame? {
        if (b.size < 18) return null
        val flags = b[1].toInt() and 0xFF
        val active = (flags and 0x01) != 0
        val nImu = (flags shr 1) and 0x03
        val hand = (flags shr 3) and 0x01
        if (nImu > 2 || b.size < 18 + 12 * nImu) return null
        val seq = u16(b, 2)
        val t = u16(b, 4).toLong() or (u16(b, 6).toLong() shl 16)
        val flex = IntArray(NUM_FLEX) { u16(b, 8 + 2 * it) }
        val imu = if (nImu >= 1) {
            val p = 18
            ImuRaw(s16(b, p), s16(b, p + 2), s16(b, p + 4), s16(b, p + 6), s16(b, p + 8), s16(b, p + 10))
        } else null
        val blk = HandBlock(flex, imu)
        return if (hand == 0) Frame(active, seq, t, blk, null) else Frame(active, seq, t, null, blk)
    }

    private fun u16(b: ByteArray, o: Int): Int =
        (b[o].toInt() and 0xFF) or ((b[o + 1].toInt() and 0xFF) shl 8)

    private fun s16(b: ByteArray, o: Int): Int = u16(b, o).toShort().toInt()
}

// =====================================================================
// Kalman de un dedo: 2 estados (posición en % de doblez y velocidad en %/s).
// Predice con velocidad constante y corrige con cada lectura.
// Más rápido que un promedio simple para el mismo nivel de ruido.
//
//   sigmaAccel: qué tan bruscamente puede acelerar un dedo (%/s²). Más alto = más rápido y más ruido.
//   sigmaMeas : ruido de la lectura en % de doblez. Más alto = más suave y más lento.
// =====================================================================
class FlexKalman(sigmaAccel: Double = 1000.0, sigmaMeas: Double = 5.0) {
    private val qa = sigmaAccel * sigmaAccel
    private val r = sigmaMeas * sigmaMeas
    private var x0 = 0.0
    private var x1 = 0.0
    private var p00 = 0.0
    private var p01 = 0.0
    private var p10 = 0.0
    private var p11 = 0.0
    private var started = false

    fun reset() { started = false }

    fun update(z: Double, dt: Double): Double {
        if (!started) {
            x0 = z
            x1 = 0.0
            p00 = r
            p01 = 0.0
            p10 = 0.0
            p11 = 1000.0
            started = true
            return x0
        }
        val dt2 = dt * dt

        // Predecir: x = F x, P = F P F' + Q con F = [[1, dt], [0, 1]]
        val n0 = x0 + dt * x1
        val n1 = x1
        val a00 = p00 + dt * (p10 + p01) + dt2 * p11
        val a01 = p01 + dt * p11
        val a10 = p10 + dt * p11
        val a11 = p11
        val b00 = a00 + qa * dt2 * dt2 / 4.0
        val b01 = a01 + qa * dt2 * dt / 2.0
        val b10 = a10 + qa * dt2 * dt / 2.0
        val b11 = a11 + qa * dt2

        // Corregir con la lectura z (H = [1, 0])
        val s = b00 + r
        val k0 = b00 / s
        val k1 = b10 / s
        val y = z - n0
        x0 = n0 + k0 * y
        x1 = n1 + k1 * y
        p00 = (1 - k0) * b00
        p01 = (1 - k0) * b01
        p10 = b10 - k1 * b00
        p11 = b11 - k1 * b01
        return x0
    }
}

// =====================================================================
// EKF de orientación de una IMU. El estado es un cuaternión q = [w, x, y, z].
//   Predicción: integra el giroscopio.
//   Corrección: el acelerómetro mide hacia dónde está la gravedad.
// Se ignora la corrección cuando la mano acelera fuerte (la lectura ya no es solo gravedad).
// Sin magnetómetro el rumbo (yaw) no se puede corregir, por eso solo se usan roll y pitch.
// =====================================================================
class OrientationEkf(
    private val processNoise: Double = 1e-6,
    accelStd: Double = 0.03
) {
    private val r = accelStd * accelStd
    val q = doubleArrayOf(1.0, 0.0, 0.0, 0.0)
    private var p = DoubleArray(16)
    private var started = false

    fun reset() { started = false }

    /** Giroscopio en rad/s, acelerómetro en g, dt en segundos. */
    fun update(wx: Double, wy: Double, wz: Double, ax: Double, ay: Double, az: Double, dt: Double) {
        val an = sqrt(ax * ax + ay * ay + az * az)
        if (!started) {
            if (an < 0.5) return
            initFromAccel(ax / an, ay / an, az / an)
            return
        }
        predict(wx, wy, wz, dt)
        if (abs(an - 1.0) < 0.25) correct(ax / an, ay / an, az / an)
    }

    /** Roll y pitch en grados. */
    fun rollPitch(): Pair<Double, Double> {
        val w = q[0]
        val x = q[1]
        val y = q[2]
        val z = q[3]
        val hx = 2 * (x * z - w * y)
        val hy = 2 * (w * x + y * z)
        val hz = w * w - x * x - y * y + z * z
        val roll = Math.toDegrees(atan2(hy, hz))
        val pitch = Math.toDegrees(atan2(-hx, sqrt(hy * hy + hz * hz)))
        return Pair(roll, pitch)
    }

    private fun initFromAccel(ax: Double, ay: Double, az: Double) {
        val roll = atan2(ay, az)
        val pitch = atan2(-ax, sqrt(ay * ay + az * az))
        val cr = cos(roll / 2)
        val sr = sin(roll / 2)
        val cp = cos(pitch / 2)
        val sp = sin(pitch / 2)
        q[0] = cr * cp
        q[1] = sr * cp
        q[2] = cr * sp
        q[3] = -sr * sp
        p = DoubleArray(16)
        for (i in 0 until 4) p[i * 5] = 0.1
        started = true
    }

    private fun predict(wx: Double, wy: Double, wz: Double, dt: Double) {
        val h = 0.5 * dt
        val f = doubleArrayOf(
            1.0, -h * wx, -h * wy, -h * wz,
            h * wx, 1.0, h * wz, -h * wy,
            h * wy, -h * wz, 1.0, h * wx,
            h * wz, h * wy, -h * wx, 1.0
        )
        val nq = DoubleArray(4)
        for (i in 0 until 4) {
            var s = 0.0
            for (j in 0 until 4) s += f[i * 4 + j] * q[j]
            nq[i] = s
        }
        val n = sqrt(nq[0] * nq[0] + nq[1] * nq[1] + nq[2] * nq[2] + nq[3] * nq[3])
        for (i in 0 until 4) q[i] = nq[i] / n

        val np = mul4(mul4(f, p), transpose4(f))
        for (i in 0 until 4) np[i * 5] += processNoise * dt
        p = np
    }

    private fun correct(zx: Double, zy: Double, zz: Double) {
        val w = q[0]
        val x = q[1]
        val y = q[2]
        val z = q[3]

        // Gravedad que debería medir el acelerómetro con la orientación actual
        val hx = 2 * (x * z - w * y)
        val hy = 2 * (w * x + y * z)
        val hz = w * w - x * x - y * y + z * z

        // Jacobiano de la medición respecto al cuaternión (3x4)
        val hm = doubleArrayOf(
            -2 * y, 2 * z, -2 * w, 2 * x,
            2 * x, 2 * w, 2 * z, 2 * y,
            2 * w, -2 * x, -2 * y, 2 * z
        )

        // P H'  (4x3)
        val pht = DoubleArray(12)
        for (i in 0 until 4) for (j in 0 until 3) {
            var s = 0.0
            for (k in 0 until 4) s += p[i * 4 + k] * hm[j * 4 + k]
            pht[i * 3 + j] = s
        }
        // S = H P H' + R  (3x3)
        val sm = DoubleArray(9)
        for (i in 0 until 3) for (j in 0 until 3) {
            var v = 0.0
            for (k in 0 until 4) v += hm[i * 4 + k] * pht[k * 3 + j]
            sm[i * 3 + j] = v + (if (i == j) r else 0.0)
        }
        val si = inv3(sm) ?: return

        // Ganancia de Kalman K = P H' S^-1  (4x3)
        val k = DoubleArray(12)
        for (i in 0 until 4) for (j in 0 until 3) {
            var v = 0.0
            for (m in 0 until 3) v += pht[i * 3 + m] * si[m * 3 + j]
            k[i * 3 + j] = v
        }

        val innov = doubleArrayOf(zx - hx, zy - hy, zz - hz)
        for (i in 0 until 4) {
            var v = 0.0
            for (j in 0 until 3) v += k[i * 3 + j] * innov[j]
            q[i] += v
        }
        val n = sqrt(q[0] * q[0] + q[1] * q[1] + q[2] * q[2] + q[3] * q[3])
        for (i in 0 until 4) q[i] /= n

        // P = (I - K H) P
        val kh = DoubleArray(16)
        for (i in 0 until 4) for (j in 0 until 4) {
            var v = 0.0
            for (m in 0 until 3) v += k[i * 3 + m] * hm[m * 4 + j]
            kh[i * 4 + j] = v
        }
        val ikh = DoubleArray(16)
        for (idx in 0 until 16) ikh[idx] = (if (idx / 4 == idx % 4) 1.0 else 0.0) - kh[idx]
        val np = mul4(ikh, p)
        for (i in 0 until 4) for (j in i + 1 until 4) {
            val avg = (np[i * 4 + j] + np[j * 4 + i]) / 2
            np[i * 4 + j] = avg
            np[j * 4 + i] = avg
        }
        p = np
    }

    private fun mul4(a: DoubleArray, b: DoubleArray): DoubleArray {
        val c = DoubleArray(16)
        for (i in 0 until 4) for (j in 0 until 4) {
            var s = 0.0
            for (k in 0 until 4) s += a[i * 4 + k] * b[k * 4 + j]
            c[i * 4 + j] = s
        }
        return c
    }

    private fun transpose4(a: DoubleArray): DoubleArray {
        val t = DoubleArray(16)
        for (i in 0 until 4) for (j in 0 until 4) t[j * 4 + i] = a[i * 4 + j]
        return t
    }

    private fun inv3(s: DoubleArray): DoubleArray? {
        val a = s[0]
        val b = s[1]
        val c = s[2]
        val d = s[3]
        val e = s[4]
        val f = s[5]
        val g = s[6]
        val h = s[7]
        val i = s[8]
        val det = a * (e * i - f * h) - b * (d * i - f * g) + c * (d * h - e * g)
        if (abs(det) < 1e-18) return null
        return doubleArrayOf(
            (e * i - f * h) / det, (c * h - b * i) / det, (b * f - c * e) / det,
            (f * g - d * i) / det, (a * i - c * g) / det, (c * d - a * f) / det,
            (d * h - e * g) / det, (b * g - a * h) / det, (a * e - b * d) / det
        )
    }
}
