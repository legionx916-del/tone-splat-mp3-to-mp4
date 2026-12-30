package com.tonesplat.studio.engine

import kotlin.math.abs

/** Cross-platform frame histogram. Input is RGBA bytes read from the framebuffer. */
data class FrameHistogram(
    val bins: Int,
    val r: DoubleArray,
    val g: DoubleArray,
    val b: DoubleArray,
    val luma: DoubleArray,
    val meanRgb: DoubleArray,
    val meanLuma: Double,
    val pixels: Int,
)

data class HistogramComparison(
    val ok: Boolean,
    val l1: Double,
    val maxBinDelta: Double,
    val meanRgbDelta: Double,
    val tolerance: Double,
    val message: String,
)

object Histogram {
    fun fromRgba(rgba: ByteArray, bins: Int = 32): FrameHistogram {
        require(bins in 2..256) { "bins must be 2..256" }
        require(rgba.size % 4 == 0) { "RGBA buffer length must be a multiple of 4" }
        val r = DoubleArray(bins); val g = DoubleArray(bins); val b = DoubleArray(bins); val luma = DoubleArray(bins)
        val pixels = rgba.size / 4
        var sr = 0.0; var sg = 0.0; var sb = 0.0; var sl = 0.0
        val scale = bins / 256.0
        var p = 0
        while (p < rgba.size) {
            val rr = rgba[p].toInt() and 0xFF
            val gg = rgba[p + 1].toInt() and 0xFF
            val bb = rgba[p + 2].toInt() and 0xFF
            val yy = 0.2126 * rr + 0.7152 * gg + 0.0722 * bb
            r[minOf(bins - 1, (rr * scale).toInt())] += 1.0
            g[minOf(bins - 1, (gg * scale).toInt())] += 1.0
            b[minOf(bins - 1, (bb * scale).toInt())] += 1.0
            luma[minOf(bins - 1, (yy * scale).toInt())] += 1.0
            sr += rr; sg += gg; sb += bb; sl += yy
            p += 4
        }
        val denom = maxOf(1, pixels).toDouble()
        return FrameHistogram(
            bins, r.map { it / denom }.toDoubleArray(), g.map { it / denom }.toDoubleArray(),
            b.map { it / denom }.toDoubleArray(), luma.map { it / denom }.toDoubleArray(),
            doubleArrayOf(sr / denom, sg / denom, sb / denom), sl / denom, pixels,
        )
    }

    fun compare(a: FrameHistogram, b: FrameHistogram, tolerance: Double = 0.055): HistogramComparison {
        if (a.bins != b.bins) {
            return HistogramComparison(false, 1.0, 1.0, 255.0, tolerance, "Histogram bin mismatch: ${a.bins} vs ${b.bins}")
        }
        var l1 = 0.0
        var maxBinDelta = 0.0
        for (channel in listOf(a.r, a.g, a.b, a.luma).zip(listOf(b.r, b.g, b.b, b.luma))) {
            for (i in 0 until a.bins) {
                val d = abs(channel.first[i] - channel.second[i])
                l1 += d
                if (d > maxBinDelta) maxBinDelta = d
            }
        }
        l1 /= 4.0
        val meanRgbDelta = (abs(a.meanRgb[0] - b.meanRgb[0]) + abs(a.meanRgb[1] - b.meanRgb[1]) + abs(a.meanRgb[2] - b.meanRgb[2])) / 3.0
        val ok = l1 <= tolerance && meanRgbDelta <= 8.0
        val message = if (ok) {
            "Histogram parity passed (L1 %.4f, mean RGB delta %.2f).".format(l1, meanRgbDelta)
        } else {
            "Histogram parity failed (L1 %.4f > %.3f, mean RGB delta %.2f).".format(l1, tolerance, meanRgbDelta)
        }
        return HistogramComparison(ok, l1, maxBinDelta, meanRgbDelta, tolerance, message)
    }
}
