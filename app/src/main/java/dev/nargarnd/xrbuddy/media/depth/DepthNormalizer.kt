package dev.nargarnd.xrbuddy.media.depth

import java.nio.ByteBuffer

/**
 * Turns one raw relative-depth frame into stable 0..255 bytes (255 = nearest).
 *
 * Relative-depth models have no fixed scale: every frame comes out with its own range, and using
 * the plain min/max makes the whole picture "breathe" in and out of the screen. So the range is the
 * 2nd..98th percentile (a few outlier pixels can't stretch it) and is smoothed over time with an
 * exponential average, reset on a scene cut so a new shot doesn't inherit the old one's range.
 * Edges are left sharp: StereoView refines them against the picture.
 */
class DepthNormalizer(
    /** How fast the range follows each new frame (0..1); lower is steadier but slower to adapt. */
    private val ema: Float = EMA,
) {
    private val hist = IntArray(BINS)
    private var lo = Float.NaN
    private var hi = Float.NaN
    private var bytes = ByteArray(0)

    fun reset() { lo = Float.NaN; hi = Float.NaN }

    fun process(raw: FloatArray, width: Int, height: Int, out: ByteBuffer, reset: Boolean) {
        val n = width * height
        // The range comes from every STRIDE-th value (42,000 of the video model's 168,000): plenty for
        // the 2nd and 98th percentiles, at a quarter of the cost.
        val stride = if (n >= 4 * MIN_SAMPLES) STRIDE else 1
        var min = Float.POSITIVE_INFINITY
        var max = Float.NEGATIVE_INFINITY
        var i = 0
        while (i < n) { val v = raw[i]; if (v < min) min = v; if (v > max) max = v; i += stride }
        val span = (max - min).coerceAtLeast(1e-6f)

        hist.fill(0)
        val toBin = (BINS - 1) / span
        var samples = 0
        i = 0
        while (i < n) { hist[((raw[i] - min) * toBin).toInt()]++; samples++; i += stride }
        val pLo = min + percentileBin(LOW, samples) * span / (BINS - 1)
        val pHi = min + percentileBin(HIGH, samples) * span / (BINS - 1)

        if (reset || lo.isNaN()) { lo = pLo; hi = pHi } else { lo += ema * (pLo - lo); hi += ema * (pHi - hi) }
        val inv = 1f / (hi - lo).coerceAtLeast(1e-6f)

        if (bytes.size < n) bytes = ByteArray(n)
        // ((v - lo) * scale) clamped to 0..255 and rounded, as one multiply-add per value.
        val scale = inv * 255f
        val offset = 0.5f - lo * scale
        val b = bytes
        for (j in 0 until n) {
            val v = raw[j] * scale + offset
            b[j] = (if (v <= 0.5f) 0 else if (v >= 255.5f) 255 else v.toInt()).toByte()
        }

        out.clear()
        out.put(bytes, 0, n)
        out.rewind()
    }

    private fun percentileBin(p: Float, n: Int): Int {
        val target = (p * n).toInt()
        var acc = 0
        for (b in 0 until BINS) { acc += hist[b]; if (acc > target) return b }
        return BINS - 1
    }

    private companion object {
        const val BINS = 1024
        const val LOW = 0.02f
        const val HIGH = 0.98f
        const val EMA = 0.12f
        /** Range statistics from every STRIDE-th value of maps with at least 4 x MIN_SAMPLES values. */
        const val STRIDE = 4
        const val MIN_SAMPLES = 10_000
    }
}
