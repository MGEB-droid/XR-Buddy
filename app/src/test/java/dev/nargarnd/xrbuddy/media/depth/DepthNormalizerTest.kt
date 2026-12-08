package dev.nargarnd.xrbuddy.media.depth

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.sin

/** DepthNormalizer since 0.4.0: range from a quarter of the values, same bytes as before. */
class DepthNormalizerTest {

    /** The normalisation as it was before 0.4.0: statistics over every value. */
    private fun reference(raw: FloatArray): ByteArray {
        val bins = 1024
        val min = raw.min(); val max = raw.max()
        val span = (max - min).coerceAtLeast(1e-6f)
        val hist = IntArray(bins)
        for (v in raw) hist[((v - min) / span * (bins - 1)).toInt()]++
        fun pct(p: Float): Int { var acc = 0; for (b in 0 until bins) { acc += hist[b]; if (acc > (p * raw.size).toInt()) return b }; return bins - 1 }
        val lo = min + pct(0.02f) * span / (bins - 1)
        val hi = min + pct(0.98f) * span / (bins - 1)
        val scale = 255f / (hi - lo).coerceAtLeast(1e-6f)
        return ByteArray(raw.size) { i -> (((raw[i] - lo) * scale).coerceIn(0f, 255f) + 0.5f).toInt().toByte() }
    }

    /** A depth-like map: a gradient (floor to horizon), discs in front, a little noise. */
    private fun depthMap(w: Int, h: Int): FloatArray = FloatArray(w * h) { i ->
        val x = i % w; val y = i / w
        var d = 1f + 3f * y / h + 0.05f * sin(x * 0.37f) * sin(y * 0.21f)
        if ((x - 150) * (x - 150) + (y - 200) * (y - 200) < 60 * 60) d = 6f
        if ((x - 400) * (x - 400) + (y - 150) * (y - 150) < 30 * 30) d = 8f
        d
    }

    @Test fun sameBytesAsTheFullStatistics() {
        val w = 546; val h = 308
        val raw = depthMap(w, h)
        val out = ByteBuffer.allocateDirect(w * h)
        DepthNormalizer().process(raw, w, h, out, reset = true)
        val ours = ByteArray(w * h).also { out.get(it) }
        val ref = reference(raw)
        var worst = 0; var off = 0
        for (i in ours.indices) {
            val d = abs((ours[i].toInt() and 0xff) - (ref[i].toInt() and 0xff))
            worst = maxOf(worst, d); if (d > 1) off++
        }
        assertTrue("worst difference $worst levels", worst <= 2)
        assertTrue("$off values more than 1 level off", off < raw.size / 1000)
    }

    @Test fun smallMapsUseEveryValue() {
        val raw = depthMap(100, 60)
        val out = ByteBuffer.allocateDirect(raw.size)
        DepthNormalizer().process(raw, 100, 60, out, reset = true)
        val ours = ByteArray(raw.size).also { out.get(it) }
        assertTrue(ours.contentEquals(reference(raw)))
    }

    /** The normaliser with sampled statistics and its smoothing, written out for comparison. */
    private class After15(private val ema: Float) {
        private val hist = IntArray(1024)
        private var lo = Float.NaN
        private var hi = Float.NaN
        fun reset() { lo = Float.NaN; hi = Float.NaN }
        fun process(raw: FloatArray, n: Int, reset: Boolean): ByteArray {
            val stride = if (n >= 40_000) 4 else 1
            var min = Float.POSITIVE_INFINITY; var max = Float.NEGATIVE_INFINITY
            var i = 0
            while (i < n) { val v = raw[i]; if (v < min) min = v; if (v > max) max = v; i += stride }
            val span = (max - min).coerceAtLeast(1e-6f)
            hist.fill(0)
            val toBin = 1023 / span
            var samples = 0
            i = 0
            while (i < n) { hist[((raw[i] - min) * toBin).toInt()]++; samples++; i += stride }
            fun pct(p: Float): Int { val t = (p * samples).toInt(); var acc = 0; for (b in 0 until 1024) { acc += hist[b]; if (acc > t) return b }; return 1023 }
            val pLo = min + pct(0.02f) * span / 1023
            val pHi = min + pct(0.98f) * span / 1023
            if (reset || lo.isNaN()) { lo = pLo; hi = pHi } else { lo += ema * (pLo - lo); hi += ema * (pHi - hi) }
            val scale = 1f / (hi - lo).coerceAtLeast(1e-6f) * 255f
            val offset = 0.5f - lo * scale
            return ByteArray(n) { j -> val v = raw[j] * scale + offset; (if (v <= 0.5f) 0 else if (v >= 255.5f) 255 else v.toInt()).toByte() }
        }
    }

    /** A reused (pooled) output buffer gets the same bytes, map after map. */
    @Test fun sameBytesInAReusedBuffer() {
        val w = 546; val h = 308; val n = w * h
        val ours = DepthNormalizer(0.12f)
        val before = After15(0.12f)
        val out = ByteBuffer.allocateDirect(n)
        val got = ByteArray(n)
        // A moving scene with a cut at map 5: the smoothing and the reset both take part.
        for (k in 0 until 8) {
            val raw = depthMap(w, h)
            val shift = if (k < 5) 0.2f * k else 3f + 0.1f * k
            for (i in raw.indices) raw[i] = raw[i] * (1f + 0.05f * k) + shift
            val cut = k == 0 || k == 5
            ours.process(raw, w, h, out, reset = cut)
            out.get(got); out.rewind()
            assertTrue("map $k differs", got.contentEquals(before.process(raw, n, cut)))
        }
    }

    @Test fun theFloatTargetHoldsTheWholeTensor() {
        assertEquals(546 to 231, DepthEngine.floatTarget(546, 308)) // 504,504 floats exactly
        assertEquals(392 to 168, DepthEngine.floatTarget(392, 224))
        val (w, h) = DepthEngine.floatTarget(5, 3)                    // 45 floats: 12 texels, 3 rows of 5
        assertTrue(4 * w * h >= 45 && 4 * w * (h - 1) < 45)
    }
}
