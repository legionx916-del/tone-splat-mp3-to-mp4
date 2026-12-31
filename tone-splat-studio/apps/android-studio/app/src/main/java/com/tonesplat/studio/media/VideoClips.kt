package com.tonesplat.studio.media

import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.util.LruCache
import java.io.File
import kotlin.math.roundToInt

/** Reads the video duration in seconds from the platform decoder, or null if the file is not decodable. */
fun probeVideo(file: File): Double? {
    val retriever = MediaMetadataRetriever()
    return try {
        retriever.setDataSource(file.absolutePath)
        val ms = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: return null
        if (ms <= 0L) null else ms / 1000.0
    } catch (_: Exception) {
        null
    } finally {
        try { retriever.release() } catch (_: Exception) {}
    }
}

/**
 * One imported video clip asset. Frames are read on demand at an exact song time with
 * MediaMetadataRetriever so preview and offline export show the same moment for every
 * frame. Recent frames are cached by 33 ms bucket; evicted bitmaps are left to the GC
 * because the GL thread may still be uploading them.
 */
class VideoClipSource(val ref: String, val file: File, val durationSec: Double) {
    private var retriever: MediaMetadataRetriever? = null
    private val frames = LruCache<Long, Bitmap>(6)

    @Synchronized
    fun frameAt(timeSec: Double, maxDim: Int = 1280): Bitmap? {
        if (!file.exists()) return null
        val clamped = timeSec.coerceIn(0.0, maxOf(0.0, durationSec - 0.02))
        val bucketMs = (clamped * 1000.0).toLong() / 33L
        val key = bucketMs * 4096L + maxDim
        frames.get(key)?.let { return it }
        return try {
            var r = retriever
            if (r == null) {
                r = MediaMetadataRetriever()
                r.setDataSource(file.absolutePath)
                retriever = r
            }
            val raw = r.getFrameAtTime((clamped * 1_000_000.0).toLong(), MediaMetadataRetriever.OPTION_CLOSEST) ?: return null
            val scaled = scale(raw, maxDim)
            frames.put(key, scaled)
            scaled
        } catch (_: Exception) {
            null
        }
    }

    private fun scale(src: Bitmap, maxDim: Int): Bitmap {
        val m = maxOf(src.width, src.height)
        if (m <= maxDim) return src
        val s = maxDim.toFloat() / m
        val w = (src.width * s).roundToInt().coerceAtLeast(1)
        val h = (src.height * s).roundToInt().coerceAtLeast(1)
        val out = Bitmap.createScaledBitmap(src, w, h, true)
        if (out !== src) src.recycle()
        return out
    }

    @Synchronized
    fun release() {
        try { retriever?.release() } catch (_: Exception) {}
        retriever = null
        frames.evictAll()
    }
}
