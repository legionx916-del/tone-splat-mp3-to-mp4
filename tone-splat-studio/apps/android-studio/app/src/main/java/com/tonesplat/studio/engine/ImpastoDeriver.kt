package com.tonesplat.studio.engine

import android.graphics.Bitmap
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/** Pure output buffers. The source pixels are never touched. */
data class DerivedPixels(
    val width: Int,
    val height: Int,
    val heightMap: IntArray,
    val normalMap: IntArray,
    val pinMask: IntArray,
)

data class DerivedBitmaps(
    val width: Int,
    val height: Int,
    val heightMap: Bitmap,
    val normalMap: Bitmap,
    val pinMask: Bitmap,
)

/**
 * Additive impasto analysis. Mirrors impasto.ts: luminance + signed ridge high-pass -> height,
 * Sobel height -> tangent normal, Sobel luminance + focal centre + border -> RGBA pin mask.
 */
object ImpastoDeriver {
    private fun clamp01(v: Double): Double = if (v < 0.0) 0.0 else if (v > 1.0) 1.0 else v
    private fun smoothstep(edge0: Double, edge1: Double, x: Double): Double {
        val t = clamp01((x - edge0) / (edge1 - edge0))
        return t * t * (3.0 - 2.0 * t)
    }
    private fun argb(r: Int, g: Int, b: Int, a: Int): Int = (a shl 24) or (r shl 16) or (g shl 8) or b
    private fun red(c: Int) = (c ushr 16) and 0xFF
    private fun green(c: Int) = (c ushr 8) and 0xFF
    private fun blue(c: Int) = c and 0xFF
    private fun roundByte(v: Double): Int = v.roundToInt().coerceIn(0, 255)

    private fun gaussianBlur(src: DoubleArray, width: Int, height: Int, radius: Int): DoubleArray {
        val sigma = max(0.5, radius / 2.0)
        val kernel = DoubleArray(radius * 2 + 1)
        var sum = 0.0
        for (i in -radius..radius) {
            val v = exp(-(i * i) / (2.0 * sigma * sigma))
            kernel[i + radius] = v
            sum += v
        }
        for (i in kernel.indices) kernel[i] /= sum
        val temp = DoubleArray(width * height)
        val out = DoubleArray(width * height)
        for (y in 0 until height) {
            for (x in 0 until width) {
                var acc = 0.0
                for (k in -radius..radius) {
                    val xx = min(width - 1, max(0, x + k))
                    acc += src[y * width + xx] * kernel[k + radius]
                }
                temp[y * width + x] = acc
            }
        }
        for (y in 0 until height) {
            for (x in 0 until width) {
                var acc = 0.0
                for (k in -radius..radius) {
                    val yy = min(height - 1, max(0, y + k))
                    acc += temp[yy * width + x] * kernel[k + radius]
                }
                out[y * width + x] = acc
            }
        }
        return out
    }

    /** Source must be non-premultiplied opaque ARGB pixels. */
    fun derivePixels(source: IntArray, width: Int, height: Int): DerivedPixels {
        require(width > 0 && height > 0) { "Artwork has no pixels" }
        require(source.size == width * height) { "ARGB buffer size does not match artwork dimensions" }
        val count = width * height
        val lum = DoubleArray(count)
        for (i in 0 until count) {
            val p = source[i]
            lum[i] = (0.2126 * red(p) + 0.7152 * green(p) + 0.0722 * blue(p)) / 255.0
        }
        val radius = max(1, Math.round(min(width, height) / 128.0).toInt())
        val blurred = gaussianBlur(lum, width, height, radius)

        val h = DoubleArray(count)
        for (i in 0 until count) {
            val ridge = lum[i] - blurred[i]
            val detail = abs(ridge) * 1.35 + ridge * 1.15
            h[i] = clamp01(0.5 + (lum[i] - 0.5) * 0.42 + detail * 1.5)
        }

        val heightMap = IntArray(count)
        val normalMap = IntArray(count)
        val pinMask = IntArray(count)
        val cx = (width - 1) / 2.0
        val cy = (height - 1) / 2.0
        val focalRx = width * 0.3
        val focalRy = height * 0.3
        val borderW = max(2.0, min(width, height) * 0.045)
        val edgeMag = DoubleArray(count)

        fun lumAt(x: Int, y: Int) = lum[y * width + x]
        for (y in 0 until height) {
            for (x in 0 until width) {
                val xm = max(0, x - 1); val xp = min(width - 1, x + 1)
                val ym = max(0, y - 1); val yp = min(height - 1, y + 1)
                val gx = -lumAt(xm, ym) + lumAt(xp, ym) - 2 * lumAt(xm, y) + 2 * lumAt(xp, y) - lumAt(xm, yp) + lumAt(xp, yp)
                val gy = -lumAt(xm, ym) - 2 * lumAt(x, ym) - lumAt(xp, ym) + lumAt(xm, yp) + 2 * lumAt(x, yp) + lumAt(xp, yp)
                edgeMag[y * width + x] = sqrt(gx * gx + gy * gy)
            }
        }

        for (y in 0 until height) {
            for (x in 0 until width) {
                val i = y * width + x
                val hv = h[i]
                val hb = roundByte(hv * 255.0)
                heightMap[i] = argb(hb, hb, hb, 255)

                val xm = max(0, x - 1); val xp = min(width - 1, x + 1)
                val ym = max(0, y - 1); val yp = min(height - 1, y + 1)
                fun hAt(xx: Int, yy: Int) = h[yy * width + xx]
                val dx = -hAt(xm, ym) - 2 * hAt(xm, y) - hAt(xm, yp) + hAt(xp, ym) + 2 * hAt(xp, y) + hAt(xp, yp)
                val dy = -hAt(xm, ym) - 2 * hAt(x, ym) - hAt(xp, ym) + hAt(xm, yp) + 2 * hAt(x, yp) + hAt(xp, yp)
                val nx = -dx * 2.2
                val ny = -dy * 2.2
                val nz = 1.0
                val inv = 1.0 / sqrt(nx * nx + ny * ny + nz * nz)
                normalMap[i] = argb(
                    roundByte((nx * inv * 0.5 + 0.5) * 255.0),
                    roundByte((ny * inv * 0.5 + 0.5) * 255.0),
                    roundByte((nz * inv * 0.5 + 0.5) * 255.0),
                    255,
                )

                val edge = clamp01(smoothstep(0.08, 0.5, edgeMag[i]))
                val ndx = (x - cx) / focalRx
                val ndy = (y - cy) / focalRy
                val focal = clamp01(exp(-(ndx * ndx + ndy * ndy) * 1.7))
                val edgePx = minOf(x, y, width - 1 - x, height - 1 - y).toDouble()
                val border = 1.0 - smoothstep(0.0, borderW, edgePx)
                val combined = clamp01(maxOf(edge, focal * 0.82, border))
                pinMask[i] = argb(roundByte(edge * 255.0), roundByte(focal * 255.0), roundByte(border * 255.0), roundByte(combined * 255.0))
            }
        }
        return DerivedPixels(width, height, heightMap, normalMap, pinMask)
    }

    /** Reads the source Bitmap but never mutates it. Derived maps are new, separate bitmaps. */
    fun derive(source: Bitmap): DerivedBitmaps {
        require(!source.isRecycled) { "Source artwork bitmap is recycled" }
        val w = source.width
        val h = source.height
        val pixels = IntArray(w * h)
        source.getPixels(pixels, 0, w, 0, 0, w, h)
        val d = derivePixels(pixels, w, h)
        return DerivedBitmaps(
            w, h,
            Bitmap.createBitmap(d.heightMap, w, h, Bitmap.Config.ARGB_8888),
            Bitmap.createBitmap(d.normalMap, w, h, Bitmap.Config.ARGB_8888),
            Bitmap.createBitmap(d.pinMask, w, h, Bitmap.Config.ARGB_8888),
        )
    }

    /** Rotate/flip for testing determinism; produces a new bitmap. */
    fun sampleDeterminismMarker(source: Bitmap): String {
        val pixels = IntArray(source.width * source.height)
        source.getPixels(pixels, 0, source.width, 0, 0, source.width, source.height)
        return sha256Hex(pixels.joinToString(",") { it.toString() }.toByteArray())
    }
}
