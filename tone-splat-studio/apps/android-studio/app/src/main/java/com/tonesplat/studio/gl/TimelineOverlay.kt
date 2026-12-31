package com.tonesplat.studio.gl

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import com.tonesplat.studio.engine.OverlayKind
import com.tonesplat.studio.engine.TimelineOverlay
import com.tonesplat.studio.engine.activeOverlaysAt
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Text and sticker overlays drawn into an ARGB bitmap, uploaded as the shader's uOverlay
 * texture. Mirrors apps/web-studio/src/renderer/overlay.ts. A new bitmap is allocated
 * only when the active set or its content changes, so preview copies stay race-free.
 */
class TimelineOverlayRenderer {
    private var bitmap: Bitmap? = null
    private var cacheKey: String = ""
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()

    fun render(overlays: List<TimelineOverlay>, timeSec: Double, width: Int, height: Int): Bitmap? {
        val active = activeOverlaysAt(overlays, timeSec)
        if (active.isEmpty()) {
            cacheKey = ""
            return null
        }
        val key = active.joinToString("|") { "${it.id}:${it.kind}:${it.text}:${it.x}:${it.y}:${it.size}:${it.color}" } + "@${width}x$height"
        if (key == cacheKey && bitmap != null) return bitmap
        bitmap?.recycle()
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        bitmap = bmp
        cacheKey = key
        val c = Canvas(bmp)
        val minDim = min(width, height).toFloat()
        for (o in active) {
            val x = (o.x * width).toFloat()
            val y = (o.y * height).toFloat()
            val size = max(14f, (o.size * minDim).toFloat())
            val color = try { Color.parseColor(o.color) } catch (_: Exception) { Color.WHITE }
            fill.color = color
            stroke.color = color
            when (o.kind) {
                OverlayKind.text -> {
                    fill.typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
                    fill.textSize = size
                    fill.textAlign = Paint.Align.CENTER
                    val fm = fill.fontMetrics
                    val baseline = y - (fm.ascent + fm.descent) / 2f
                    stroke.style = Paint.Style.STROKE
                    stroke.strokeWidth = max(2f, size * 0.08f)
                    stroke.color = 0xA6000000.toInt()
                    stroke.typeface = fill.typeface
                    stroke.textSize = size
                    stroke.textAlign = Paint.Align.CENTER
                    c.drawText(o.text, x, baseline, stroke)
                    c.drawText(o.text, x, baseline, fill)
                }
                OverlayKind.star -> {
                    path.reset()
                    for (i in 0 until 10) {
                        val r = if (i % 2 == 0) size * 0.55f else size * 0.24f
                        val a = (i / 10.0) * PI * 2.0 - PI / 2.0
                        val px = x + (cos(a) * r).toFloat()
                        val py = y + (sin(a) * r).toFloat()
                        if (i == 0) path.moveTo(px, py) else path.lineTo(px, py)
                    }
                    path.close()
                    c.drawPath(path, fill)
                }
                OverlayKind.bolt -> {
                    val pts = arrayOf(
                        doubleArrayOf(0.12, -0.55), doubleArrayOf(-0.28, 0.08), doubleArrayOf(-0.02, 0.08),
                        doubleArrayOf(-0.14, 0.55), doubleArrayOf(0.3, -0.1), doubleArrayOf(0.02, -0.1),
                    )
                    path.reset()
                    pts.forEachIndexed { i, p ->
                        val px = x + (p[0] * size).toFloat()
                        val py = y + (p[1] * size).toFloat()
                        if (i == 0) path.moveTo(px, py) else path.lineTo(px, py)
                    }
                    path.close()
                    c.drawPath(path, fill)
                }
                OverlayKind.ring -> {
                    stroke.style = Paint.Style.STROKE
                    stroke.strokeWidth = max(3f, size * 0.1f)
                    c.drawCircle(x, y, size * 0.42f, stroke)
                }
                OverlayKind.splat -> {
                    c.drawCircle(x, y, size * 0.34f, fill)
                    for (i in 0 until 7) {
                        val a = (i / 7.0) * PI * 2.0 + 0.4
                        val d = size * (0.48f + (i % 3) * 0.1f)
                        c.drawCircle(x + (cos(a) * d).toFloat(), y + (sin(a) * d).toFloat(), size * 0.09f, fill)
                    }
                }
            }
        }
        return bmp
    }

    fun release() {
        bitmap?.recycle()
        bitmap = null
        cacheKey = ""
    }
}
