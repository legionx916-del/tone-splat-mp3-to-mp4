package com.tonesplat.studio.gl

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import com.tonesplat.studio.engine.LyricEvent
import com.tonesplat.studio.engine.Lyrics
import com.tonesplat.studio.engine.LyricsTrack

/**
 * Word-level karaoke overlay rendered into an ARGB bitmap, uploaded as the shader's uLyrics texture.
 * This is an optional/removable layer: disabling the lyrics layer or exportVisible removes it from output.
 * It is composited inside the GPU graph, never captured from the screen.
 */
class LyricOverlay {
    private var bitmap: Bitmap? = null
    private var canvas: Canvas? = null
    private var cacheKey: String = ""
    private var cachedBitmap: Bitmap? = null
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val pill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val underline = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()

    private fun ensure(width: Int, height: Int) {
        if (bitmap == null || bitmap!!.width != width || bitmap!!.height != height) {
            bitmap?.recycle()
            bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            canvas = Canvas(bitmap!!)
            cacheKey = ""
        }
    }

    /**
     * Returns an overlay bitmap for the active line, or null when no line is active.
     * The returned bitmap is reused by this renderer; upload it before the next call.
     */
    fun render(
        track: LyricsTrack,
        timeMs: Double,
        drive: Double,
        highlight: Double,
        width: Int,
        height: Int,
    ): Bitmap? {
        if (!track.enabled || track.events.isEmpty()) return null
        val active = Lyrics.activeLyricAt(track, timeMs)
        val event = active.event ?: return null
        val pulseBucket = (drive.coerceIn(0.0, 1.0) * 20).toInt()
        val key = "${event.id}|${event.text}|${active.word?.index}|${track.styleId}|${track.offsetMs}|${highlight}|$pulseBucket|$width|$height"
        if (key == cacheKey && cachedBitmap != null) return cachedBitmap
        ensure(width, height)
        val bmp = bitmap ?: return null
        val c = canvas ?: return null
        c.drawColor(Color.TRANSPARENT, android.graphics.PorterDuff.Mode.CLEAR)

        // Readability shade behind the lower third.
        val shadeTop = height * 0.58f
        fill.shader = LinearGradient(0f, shadeTop, 0f, height.toFloat(), intArrayOf(0x00000000, 0x66000000, 0x99000000.toInt()), floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP)
        c.drawRect(0f, shadeTop, width.toFloat(), height.toFloat(), fill)
        fill.shader = null

        val style = track.styleId.lowercase()
        val scaleBase = when (style) {
            "bold" -> 0.050f
            "minimal" -> 0.041f
            "neon" -> 0.050f
            else -> 0.054f
        }
        val typeface = when (style) {
            "bold" -> Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            "minimal" -> Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
            "neon" -> Typeface.create(Typeface.SERIF, Typeface.BOLD)
            else -> Typeface.create(Typeface.SERIF, Typeface.NORMAL)
        }
        val displayed = if (style == "bold" || style == "neon") event.text.uppercase() else event.text
        var textSize = width * scaleBase
        val maxWidth = width * 0.86f
        fill.typeface = typeface
        fill.textSize = textSize
        fill.letterSpacing = if (style == "bold" || style == "neon") 0.035f else 0.0f
        val words = event.words.ifEmpty { listOf(com.tonesplat.studio.engine.LyricWord(0, displayed, event.startMs, event.endMs, 1.0)) }
        val texts = if (words.size == 1 && displayed != words[0].text) listOf(displayed) else words.map { if (style == "bold" || style == "neon") it.text.uppercase() else it.text }
        val spaceW = fill.measureText(" ")
        fun totalWidth(): Float = texts.sumOf { fill.measureText(it).toDouble() }.toFloat() + spaceW * (texts.size - 1)
        var guard = 0
        while (totalWidth() > maxWidth && guard++ < 12) {
            textSize *= 0.9f
            fill.textSize = textSize
        }
        val total = totalWidth()
        var x = (width - total) / 2f
        val baseline = height * 0.815f
        val activeGlobal = active.word?.index ?: -1
        val pulse = 0.35f + 0.65f * drive.coerceIn(0.0, 1.0).toFloat()

        // Next-line preview for play-along reading.
        val nextIndex = track.events.indexOf(event) + 1
        if (nextIndex in track.events.indices) {
            val next = track.events[nextIndex]
            fill.typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
            fill.textSize = width * 0.021f
            fill.letterSpacing = 0f
            fill.color = 0x80F4EAD8.toInt()
            fill.textAlign = Paint.Align.CENTER
            fill.setShadowLayer(0f, 0f, 0f, Color.TRANSPARENT)
            c.drawText(next.text.take(64), width / 2f, baseline + width * 0.045f, fill)
            fill.textAlign = Paint.Align.LEFT
        }

        // Active line.
        fill.typeface = typeface
        fill.textSize = textSize
        fill.letterSpacing = if (style == "bold" || style == "neon") 0.035f else 0.0f
        fill.textAlign = Paint.Align.LEFT
        val accent = if (style == "neon") 0xFF7DF5FF.toInt() else 0xFFFF6A3D.toInt()
        val cream = 0xFFF4EAD8.toInt()
        for (i in texts.indices) {
            val word = words.getOrNull(i)
            val isActive = word != null && word.index == activeGlobal
            val isPast = word != null && active.word != null && word.endMs <= active.word!!.endMs && !isActive && word.startMs < active.word!!.startMs
            val w = fill.measureText(texts[i])
            if (isActive) {
                pill.color = accent
                rect.set(x - textSize * 0.14f, baseline - textSize * 0.82f, x + w + textSize * 0.14f, baseline + textSize * 0.24f)
                c.drawRoundRect(rect, textSize * 0.22f, textSize * 0.22f, pill)
                fill.color = if (style == "neon") 0xFF0A0B12.toInt() else 0xFF160D0B.toInt()
                fill.clearShadowLayer()
                underline.color = accent
                underline.strokeWidth = textSize * (0.07f + 0.05f * highlight.toFloat())
                c.drawLine(x + textSize * 0.05f, baseline + textSize * 0.35f, x + w * pulse + textSize * 0.05f, baseline + textSize * 0.35f, underline)
            } else {
                fill.color = when {
                    isPast -> (cream and 0x00FFFFFF) or 0x9E000000.toInt()
                    else -> cream
                }
                fill.setShadowLayer(textSize * 0.08f, 0f, textSize * 0.035f, 0xB0000000.toInt())
            }
            c.drawText(texts[i], x, baseline, fill)
            x += w + spaceW
        }
        cachedBitmap = bmp
        cacheKey = key
        return bmp
    }

    fun release() {
        bitmap?.recycle()
        bitmap = null
        canvas = null
        cachedBitmap = null
    }
}
