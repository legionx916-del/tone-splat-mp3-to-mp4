package com.tonesplat.studio.media

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import java.util.concurrent.atomic.AtomicBoolean

/** Streams the decoded PCM through AudioTrack for live play-along. Export never uses this class. */
class PcmPlayer {
    private var track: AudioTrack? = null
    private var thread: Thread? = null
    private val stopped = AtomicBoolean(true)

    fun start(
        pcm: FloatArray,
        sampleRate: Int,
        startSample: Int,
        onPosition: (Int) -> Unit,
        onFinished: () -> Unit,
    ) {
        stop()
        stopped.set(false)
        val minBuffer = AudioTrack.getMinBufferSize(sampleRate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val bufferBytes = maxOf(minBuffer, sampleRate / 4 * 2)
        val at = AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
            .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(sampleRate).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
            .setBufferSizeInBytes(bufferBytes)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
        track = at
        val start = startSample.coerceIn(0, maxOf(0, pcm.size - 1))
        thread = Thread({
            try {
                at.play()
                var cursor = start
                val chunk = 2048
                val shorts = ShortArray(chunk)
                while (!stopped.get() && cursor < pcm.size) {
                    val n = minOf(chunk, pcm.size - cursor)
                    for (i in 0 until n) shorts[i] = (pcm[cursor + i].coerceIn(-1f, 1f) * 32767f).toInt().toShort()
                    val written = at.write(shorts, 0, n, AudioTrack.WRITE_BLOCKING)
                    if (written < 0) break
                    cursor += written
                    val pos = start + maxOf(0, at.playbackHeadPosition)
                    onPosition(pos.coerceAtMost(pcm.size))
                }
                if (!stopped.get() && cursor >= pcm.size) {
                    // Let the buffer drain before reporting completion.
                    Thread.sleep(120)
                    if (!stopped.get()) onFinished()
                }
            } catch (_: InterruptedException) {
            } catch (_: Exception) {
            } finally {
                try { at.stop() } catch (_: Exception) {}
            }
        }, "tonesplat-pcm-player").also { it.start() }
    }

    fun stop() {
        stopped.set(true)
        track?.let { at ->
            try { at.pause(); at.flush(); at.stop() } catch (_: Exception) {}
            try { at.release() } catch (_: Exception) {}
        }
        track = null
        thread?.interrupt()
        thread = null
    }
}
