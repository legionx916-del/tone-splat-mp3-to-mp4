package com.tonesplat.studio.media

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import com.tonesplat.studio.engine.Dsp
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sqrt

data class DecodedAudio(
    val pcmMono: FloatArray,
    val sampleRate: Int,
    val durationSec: Double,
    val sourceDurationSec: Double,
    val channelCount: Int,
    val mime: String,
)

class AudioDecodeException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** Decodes the full audio file to mono PCM. Uses platform decoders for MP3/AAC/M4A/OGG and a RIFF fallback for WAV. */
object AudioDecoder {
    fun decode(file: File, targetSampleRate: Int = 48000): DecodedAudio {
        val head = ByteArray(12)
        file.inputStream().use { it.read(head) }
        val isWav = head.size >= 12 && String(head, 0, 4, Charsets.US_ASCII) == "RIFF" && String(head, 8, 4, Charsets.US_ASCII) == "WAVE"
        if (isWav) {
            try {
                return parseWav(file, targetSampleRate)
            } catch (e: Exception) {
                // Fall through to MediaExtractor in case of a compressed WAV container.
            }
        }
        return decodeWithMediaCodec(file, targetSampleRate)
    }

    private fun resampleAndMono(interleaved: FloatArray, channels: Int, sourceRate: Int, targetRate: Int): FloatArray {
        val mono = Dsp.downmixInterleaved(interleaved, channels)
        return if (sourceRate == targetRate) mono else Dsp.resampleLinear(mono, sourceRate, targetRate)
    }

    private fun decodeWithMediaCodec(file: File, targetRate: Int): DecodedAudio {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            extractor.setDataSource(file.absolutePath)
            var trackIndex = -1
            var format: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val f = extractor.getTrackFormat(i)
                if (f.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true) {
                    trackIndex = i; format = f; break
                }
            }
            if (trackIndex < 0 || format == null) throw AudioDecodeException("The selected file has no decodable audio track.")
            extractor.selectTrack(trackIndex)
            val mime = format.getString(MediaFormat.KEY_MIME) ?: "audio/unknown"
            val sourceRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            val sourceChannels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
            val sourceDurationUs = if (format.containsKey(MediaFormat.KEY_DURATION)) format.getLong(MediaFormat.KEY_DURATION) else 0L
            format.setInteger(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
            val dec = MediaCodec.createDecoderByType(mime)
            codec = dec
            dec.configure(format, null, null, 0)
            dec.start()
            val info = MediaCodec.BufferInfo()
            val pcmOut = ArrayList<Short>()
            var inputDone = false
            var outputDone = false
            var outChannels = sourceChannels
            var outRate = sourceRate
            var guard = 0
            while (!outputDone) {
                guard++
                if (guard > 2_000_000) throw AudioDecodeException("Audio decoder stalled while reading $mime.")
                if (!inputDone) {
                    val inIdx = dec.dequeueInputBuffer(20_000)
                    if (inIdx >= 0) {
                        val buf = dec.getInputBuffer(inIdx)!!
                        val size = extractor.readSampleData(buf, 0)
                        if (size < 0) {
                            dec.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            dec.queueInputBuffer(inIdx, 0, size, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }
                val outIdx = dec.dequeueOutputBuffer(info, 20_000)
                when {
                    outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val outFormat = dec.outputFormat
                        outChannels = outFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
                        outRate = outFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    }
                    outIdx >= 0 -> {
                        if (info.size > 0) {
                            val buf = dec.getOutputBuffer(outIdx)!!
                            buf.position(info.offset)
                            buf.limit(info.offset + info.size)
                            val shorts = ByteBuffer.allocate(info.size).order(ByteOrder.nativeOrder())
                            shorts.put(buf)
                            shorts.flip()
                            val sb = shorts.asShortBuffer()
                            while (sb.hasRemaining()) {
                                val s = sb.get().toInt()
                                if (outChannels == 1) {
                                    pcmOut.add(s.toShort())
                                } else {
                                    // Expand to stereo interleaved so the existing downmix handles average.
                                    pcmOut.add(s.toShort())
                                }
                            }
                        }
                        dec.releaseOutputBuffer(outIdx, false)
                        if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) outputDone = true
                    }
                }
            }
            if (pcmOut.isEmpty()) throw AudioDecodeException("The audio decoder produced no samples.")
            val samples: FloatArray
            val channels: Int
            if (outChannels == 1) {
                samples = FloatArray(pcmOut.size) { pcmOut[it] / 32768f }
                channels = 1
            } else {
                // Decoded PCM may have planar or interleaved layout; Android decoders output interleaved 16-bit.
                val totalSamples = pcmOut.size
                val frameCount = totalSamples / outChannels
                samples = FloatArray(totalSamples)
                for (i in 0 until totalSamples) samples[i] = pcmOut[i] / 32768f
                channels = outChannels
                @Suppress("UNUSED_VARIABLE") val fc = frameCount
            }
            val mono = resampleAndMono(samples, channels, outRate, targetRate)
            val sourceDuration = if (sourceDurationUs > 0) sourceDurationUs / 1_000_000.0 else pcmOut.size.toDouble() / outChannels / outRate
            return DecodedAudio(mono, targetRate, mono.size.toDouble() / targetRate, sourceDuration, sourceChannels, mime)
        } catch (e: AudioDecodeException) {
            throw e
        } catch (e: Exception) {
            throw AudioDecodeException("Could not decode audio (${e.javaClass.simpleName}: ${e.message}). Try MP3, WAV, M4A, AAC, or OGG.", e)
        } finally {
            try { codec?.stop() } catch (_: Exception) {}
            try { codec?.release() } catch (_: Exception) {}
            try { extractor.release() } catch (_: Exception) {}
        }
    }

    /** Minimal RIFF/WAVE PCM16/PCM24/PCM32/float parser for deterministic WAV decoding. */
    private fun parseWav(file: File, targetRate: Int): DecodedAudio {
        val bytes = file.readBytes()
        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        require(bytes.size > 44 && bb.int == 0x46464952 && bb.int == 0x45564157) { "Not RIFF/WAVE" }
        var channels = 0; var rate = 0; var bits = 0; var formatTag = 1
        var dataOffset = -1; var dataSize = 0
        var pos = 12
        while (pos + 8 <= bytes.size) {
            bb.position(pos)
            val id = bb.int
            val size = bb.getInt(pos + 4)
            if (id == 0x20746d66) { // "fmt "
                formatTag = bb.getShort(pos + 8).toInt() and 0xFFFF
                channels = bb.getShort(pos + 10).toInt() and 0xFFFF
                rate = bb.getInt(pos + 12)
                bits = bb.getShort(pos + 22).toInt() and 0xFFFF
            } else if (id == 0x61746164) { // "data"
                dataOffset = pos + 8
                dataSize = minOf(size, bytes.size - dataOffset)
                break
            }
            pos += 8 + size + (size and 1)
        }
        require(channels > 0 && rate > 0 && dataOffset >= 0 && bits in listOf(16, 24, 32)) { "Unsupported WAV encoding" }
        val bytesPerSample = bits / 8
        val frames = dataSize / (bytesPerSample * channels)
        val interleaved = FloatArray(frames * channels)
        bb.position(dataOffset)
        for (i in interleaved.indices) {
            val v: Float = when {
                formatTag == 3 && bits == 32 -> bb.float
                bits == 16 -> bb.short / 32768f
                bits == 24 -> {
                    val b0 = bb.get().toInt() and 0xFF; val b1 = bb.get().toInt() and 0xFF; val b2 = bb.get().toInt()
                    val s = (b2 shl 16) or (b1 shl 8) or b0
                    s / 8388608f
                }
                bits == 32 -> {
                    val s = bb.int
                    if (formatTag == 3) java.lang.Float.intBitsToFloat(s) else s / 2147483648f
                }
                else -> 0f
            }
            interleaved[i] = v
        }
        val mono = resampleAndMono(interleaved, channels, rate, targetRate)
        return DecodedAudio(mono, targetRate, mono.size.toDouble() / targetRate, frames.toDouble() / rate, channels, "audio/wav")
    }

    @Suppress("unused")
    private fun rms(pcm: FloatArray): Double {
        var s = 0.0
        for (v in pcm) s += v * v.toDouble()
        return sqrt(s / maxOf(1, pcm.size))
    }
}
