package com.tonesplat.studio.media

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import com.tonesplat.studio.engine.AudioFeatureFrame
import com.tonesplat.studio.engine.Dsp
import com.tonesplat.studio.engine.EffectKind
import com.tonesplat.studio.engine.ResolvedModulation
import com.tonesplat.studio.engine.StudioProject
import com.tonesplat.studio.engine.TimestampAudit
import com.tonesplat.studio.engine.activeClipsAt
import com.tonesplat.studio.engine.auditFrameTimestamps
import com.tonesplat.studio.engine.ensureTimeline
import com.tonesplat.studio.engine.exportDurationSec
import com.tonesplat.studio.engine.number
import com.tonesplat.studio.engine.sectionEnergyAt
import com.tonesplat.studio.engine.ptsUs
import com.tonesplat.studio.engine.resolveLayerModulation
import com.tonesplat.studio.gl.EglCore
import com.tonesplat.studio.gl.LyricOverlay
import com.tonesplat.studio.gl.StudioRenderer
import com.tonesplat.studio.gl.TimelineOverlayRenderer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToInt

enum class ExportStage { AUDIO_DECODE, ENCODER_INIT, EGL_INIT, RENDER, ENCODE, MUX, AUDIT, FINALIZE }

class ExportException(val stage: ExportStage, message: String, cause: Throwable? = null) : Exception(message, cause)

data class ExportProgress(
    val stage: String,
    val frameIndex: Int,
    val totalFrames: Int,
    val fraction: Float,
    val elapsedMs: Long,
    val etaSec: Double,
)

data class ExportResult(
    val file: File,
    val width: Int,
    val height: Int,
    val fps: Int,
    val outputFrameCount: Int,
    val submittedPtsUs: List<Long>,
    val muxedPtsUs: List<Long>,
    val audit: TimestampAudit,
    val audioTrackSamples: Int,
    val durationMs: Long,
    val message: String,
)

/**
 * Deterministic offline exporter. Decodes full audio -> precomputes AudioFeatureFrame[] ->
 * steps frameIndex 0..N-1 at fixed dt=1/fps -> renders with the exact StudioRenderer shader
 * graph into a MediaCodec H.264 input surface -> encodes AAC -> muxes MP4 -> verifies muxed
 * timestamps and frame count. No MediaProjection and no screen capture exist in this path.
 */
object VideoExporter {
    private data class EncodedSample(val data: ByteArray, val ptsUs: Long, val flags: Int)

    private fun copySample(buffer: ByteBuffer, info: MediaCodec.BufferInfo): EncodedSample {
        val bytes = ByteArray(info.size)
        val dup = buffer.duplicate()
        dup.position(info.offset)
        dup.limit(info.offset + info.size)
        dup.get(bytes)
        val flags = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM.inv()
        return EncodedSample(bytes, info.presentationTimeUs, flags)
    }

    private fun readShaders(context: Context): Pair<String, String> {
        val vert = context.assets.open("shaders/studio.vert.glsl").bufferedReader(Charsets.UTF_8).use { it.readText() }
        val frag = context.assets.open("shaders/studio.frag.glsl").bufferedReader(Charsets.UTF_8).use { it.readText() }
        return vert to frag
    }

    /** Encode the full mono PCM to AAC samples before muxing. Memory use is about bitrate * duration. */
    private fun encodeAudio(project: StudioProject, pcm: FloatArray, onStage: (String) -> Unit): Pair<MediaFormat, List<EncodedSample>> {
        val sampleRate = project.sampleRate
        val bitrate = project.exportSettings.audioBitrate.coerceIn(64_000, 320_000)
        val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, sampleRate, 1).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 64 * 1024)
        }
        val codec = try {
            MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        } catch (e: Exception) {
            throw ExportException(ExportStage.ENCODER_INIT, "This device has no AAC encoder available.", e)
        }
        val samples = ArrayList<EncodedSample>()
        var outFormat: MediaFormat? = null
        try {
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()
            val info = MediaCodec.BufferInfo()
            var offset = 0
            var inputDone = false
            var outputDone = false
            var guard = 0
            onStage("Encoding AAC audio...")
            while (!outputDone) {
                guard++
                if (guard > 5_000_000) throw ExportException(ExportStage.ENCODE, "AAC audio encoder stalled.")
                var fed = false
                if (!inputDone) {
                    val inIdx = codec.dequeueInputBuffer(10_000)
                    if (inIdx >= 0) {
                        val buf = codec.getInputBuffer(inIdx)!!
                        buf.clear()
                        if (offset >= pcm.size) {
                            codec.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            val n = minOf(1024, pcm.size - offset)
                            buf.order(ByteOrder.LITTLE_ENDIAN)
                            for (i in 0 until n) {
                                val s = (pcm[offset + i].coerceIn(-1f, 1f) * 32767f).roundToInt().toShort()
                                buf.putShort(s)
                            }
                            val pts = offset.toLong() * 1_000_000L / sampleRate
                            codec.queueInputBuffer(inIdx, 0, n * 2, pts, 0)
                            offset += n
                            fed = true
                        }
                    }
                }
                val outIdx = codec.dequeueOutputBuffer(info, if (inputDone) 10_000 else 0)
                when {
                    outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> outFormat = codec.outputFormat
                    outIdx >= 0 -> {
                        val buf = codec.getOutputBuffer(outIdx)!!
                        val isConfig = (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0
                        if (info.size > 0 && !isConfig) samples.add(copySample(buf, info))
                        val eos = (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                        codec.releaseOutputBuffer(outIdx, false)
                        if (eos) outputDone = true
                    }
                }
                if (!fed && outIdx == MediaCodec.INFO_TRY_AGAIN_LATER && inputDone && guard > 100 && outFormat == null) {
                    // Keep waiting; the guard catches a genuinely stalled encoder.
                }
            }
        } catch (e: ExportException) {
            throw e
        } catch (e: Exception) {
            throw ExportException(ExportStage.ENCODE, "AAC audio encode failed: ${e.message}", e)
        } finally {
            try { codec.stop() } catch (_: Exception) {}
            try { codec.release() } catch (_: Exception) {}
        }
        val fmt = outFormat ?: throw ExportException(ExportStage.ENCODE, "AAC encoder produced no output format.")
        if (samples.isEmpty()) throw ExportException(ExportStage.ENCODE, "AAC encoder produced no audio samples.")
        return fmt to samples
    }

    private fun verifyMuxed(output: File, submitted: List<Long>): Pair<List<Long>, MediaFormat?> {
        val extractor = MediaExtractor()
        val times = ArrayList<Long>()
        var videoFormat: MediaFormat? = null
        try {
            extractor.setDataSource(output.absolutePath)
            var track = -1
            for (i in 0 until extractor.trackCount) {
                val f = extractor.getTrackFormat(i)
                if (f.getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true) {
                    track = i; videoFormat = f; break
                }
            }
            if (track < 0) return emptyList<Long>() to null
            extractor.selectTrack(track)
            while (true) {
                val t = extractor.sampleTime
                if (t < 0) break
                times.add(t)
                if (!extractor.advance()) break
            }
        } finally {
            try { extractor.release() } catch (_: Exception) {}
        }
        return times to videoFormat
    }

    private fun verifyFirstAudioPts(output: File): Long? {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(output.absolutePath)
            for (i in 0 until extractor.trackCount) {
                val f = extractor.getTrackFormat(i)
                if (f.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true) {
                    extractor.selectTrack(i)
                    extractor.seekTo(0, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
                    return if (extractor.sampleTime >= 0) extractor.sampleTime else null
                }
            }
        } finally {
            try { extractor.release() } catch (_: Exception) {}
        }
        return null
    }

    suspend fun export(
        context: Context,
        project: StudioProject,
        audioFile: File,
        sourceBitmap: Bitmap,
        heightMap: Bitmap,
        normalMap: Bitmap,
        pinMask: Bitmap,
        cameraSnapshot: Bitmap?,
        outputFile: File,
        clipBitmaps: Map<String, Bitmap> = emptyMap(),
        videoSources: Map<String, VideoClipSource> = emptyMap(),
        onProgress: (ExportProgress) -> Unit,
    ): ExportResult = withContext(Dispatchers.Default) {
        val startedAt = System.currentTimeMillis()
        val width = project.exportSettings.width
        val height = project.exportSettings.height
        val fps = project.fps
        if (width < 16 || height < 16 || (width % 2) != 0 || (height % 2) != 0) {
            throw ExportException(ExportStage.ENCODER_INIT, "H.264 needs even export dimensions; got ${width}x${height}.")
        }
        if (project.frameCount <= 0) throw ExportException(ExportStage.ENCODER_INIT, "Project has no frames to export.")
        val timeline = ensureTimeline(project.timeline, project.durationSec)
        val total = minOf(project.frameCount, maxOf(1, (exportDurationSec(timeline.lengthMode, project.durationSec) * fps).roundToInt()))
        val submitted = ArrayList<Long>(total)
        var stage = "Decoding full audio to PCM"
        fun progress(stage: String, frame: Int) {
            val elapsed = System.currentTimeMillis() - startedAt
            val fraction = if (stage.startsWith("Encoding AAC")) 0.02f else (0.05f + 0.95f * (frame.toFloat() / total)).coerceIn(0f, 1f)
            val eta = if (frame > 4) (elapsed / frame.toDouble()) * (total - frame) / 1000.0 else 0.0
            onProgress(ExportProgress(stage, frame, total, fraction, elapsed, eta))
        }
        progress(stage, 0)

        // 1. Full audio decode and deterministic precompute.
        val decoded = try {
            AudioDecoder.decode(audioFile, project.sampleRate)
        } catch (e: Exception) {
            throw ExportException(ExportStage.AUDIO_DECODE, "Audio decode failed before export: ${e.message}", e)
        }
        val analysis = Dsp.extractAudioFeatures(decoded.pcmMono, project.sampleRate, fps, project.lyricsTrack)
        if (analysis.frameCount != project.frameCount) {
            throw ExportException(
                ExportStage.AUDIO_DECODE,
                "Project timeline (${project.frameCount} frames) does not match decoded audio at $fps fps (${analysis.frameCount} frames). Re-analyze the project before export.",
            )
        }
        val frames = analysis.frames

        // 2. AAC audio encode.
        progress("Encoding AAC audio...", 0)
        val (audioFormat, audioSamples) = encodeAudio(project, decoded.pcmMono) { stage = it }
        progress("Preparing H.264 encoder...", 0)

        // 3. MediaCodec H.264 encoder + input surface.
        val videoFormat = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, project.exportSettings.videoBitrate)
            setInteger(MediaFormat.KEY_FRAME_RATE, fps)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, project.exportSettings.keyFrameIntervalSec.toInt().coerceAtLeast(1))
        }
        val videoEncoder = try {
            MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        } catch (e: Exception) {
            throw ExportException(ExportStage.ENCODER_INIT, "This device has no H.264 encoder.", e)
        }
        var inputSurface: android.view.Surface? = null
        var egl: EglCore? = null
        var eglSurface: android.opengl.EGLSurface? = null
        var renderer: StudioRenderer? = null
        var overlay: LyricOverlay? = null
        var timelineOverlay: TimelineOverlayRenderer? = null
        var muxer: MediaMuxer? = null
        var muxerStarted = false
        var videoTrack = -1
        var audioTrack = -1
        val info = MediaCodec.BufferInfo()
        try {
            try {
                videoEncoder.configure(videoFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                inputSurface = videoEncoder.createInputSurface()
                videoEncoder.start()
            } catch (e: Exception) {
                throw ExportException(ExportStage.ENCODER_INIT, "H.264 encoder initialisation failed: ${e.message}", e)
            }

            // 4. EGL + the exact same shader graph as live playback.
            val (vert, frag) = readShaders(context)
            val output = outputFile.absoluteFile
            output.parentFile?.mkdirs()
            if (output.exists()) output.delete()
            val gl = try {
                val core = EglCore(recordable = true)
                val surface = core.createWindowSurface(inputSurface!!)
                core.makeCurrent(surface)
                egl = core
                eglSurface = surface
                val r = StudioRenderer(width, height, sourceBitmap, heightMap, normalMap, pinMask, vert, frag)
                renderer = r
                overlay = LyricOverlay()
                timelineOverlay = TimelineOverlayRenderer()
                r.resetFeedback()
                core
            } catch (e: Exception) {
                throw ExportException(ExportStage.EGL_INIT, "GPU export surface failed: ${e.message}", e)
            }

            muxer = try {
                MediaMuxer(output.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            } catch (e: Exception) {
                throw ExportException(ExportStage.MUX, "Cannot create output MP4: ${e.message}", e)
            }
            val mx = muxer!!
            // Add both tracks when the first video format arrives. Audio samples wait in memory.
            fun ensureMuxerStarted(format: MediaFormat) {
                if (muxerStarted) return
                videoTrack = mx.addTrack(format)
                audioTrack = mx.addTrack(audioFormat)
                mx.start()
                muxerStarted = true
                for (s in audioSamples) writeSample(mx, audioTrack, s)
            }

            // 5. Deterministic frame loop: frameIndex 0..N-1, fixed dt = 1/fps.
            val lyricsLayer = project.layers.firstOrNull { it.kind == EffectKind.lyrics }
            var videoDone = false
            fun drainVideo(finalDrain: Boolean): Boolean {
                while (true) {
                    val outIdx = videoEncoder.dequeueOutputBuffer(info, if (finalDrain) 10_000 else 0)
                    if (outIdx == MediaCodec.INFO_TRY_AGAIN_LATER) return false
                    if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        ensureMuxerStarted(videoEncoder.outputFormat)
                        continue
                    }
                    if (outIdx == MediaCodec.INFO_OUTPUT_BUFFERS_CHANGED) continue
                    if (outIdx >= 0) {
                        val buf = videoEncoder.getOutputBuffer(outIdx)!!
                        val isConfig = (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0
                        val eos = (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                        if (info.size > 0 && !isConfig && muxerStarted) {
                            writeSample(mx, videoTrack, copySample(buf, info))
                        } else if (info.size > 0 && !isConfig && !muxerStarted) {
                            throw ExportException(ExportStage.MUX, "Video sample arrived before the muxer format was known.")
                        }
                        videoEncoder.releaseOutputBuffer(outIdx, false)
                        if (eos) return true
                    }
                }
            }

            for (frameIndex in 0 until total) {
                val frame: AudioFeatureFrame = frames[frameIndex]
                val lyricDrive: ResolvedModulation? = lyricsLayer?.let { resolveLayerModulation(it, frame, exported = true) }
                val lyricsBmp = if (lyricDrive != null && lyricDrive.active && project.lyricsTrack.enabled && project.lyricsTrack.exportVisible) {
                    overlay!!.render(
                        project.lyricsTrack,
                        timeMs = frame.timeSec * 1000.0,
                        drive = lyricDrive.drive,
                        highlight = lyricsLayer.number("highlight", 0.82),
                        width = width,
                        height = height,
                    )
                } else null
                val timelineBmp = timelineOverlay!!.render(timeline.overlays, frame.timeSec, width, height)
                val pair = activeClipsAt(timeline.clips, frame.timeSec)
                val frameClips = HashMap<String, Bitmap>()
                for (clip in listOfNotNull(pair.current, pair.next)) {
                    val bmp = clipBitmaps[clip.assetRef] ?: if (clip.isVideo) {
                        videoSources[clip.assetRef]?.frameAt(
                            (clip.sourceStartSec ?: 0.0) + (frame.timeSec - clip.startSec),
                            maxOf(width, height).coerceAtMost(1280),
                        )
                    } else null
                    if (bmp != null) frameClips[clip.assetRef] = bmp
                }
                try {
                    renderer!!.drawFrame(
                        project, frame, cameraSnapshot, lyricsBmp, exported = true, blitToDefault = true,
                        overlayBitmap = timelineBmp, clipBitmaps = frameClips, bpm = analysis.bpm,
                        energy = sectionEnergyAt(frames, fps, frame.timeSec),
                    )
                } catch (e: Exception) {
                    throw ExportException(ExportStage.RENDER, "GPU render failed at frame $frameIndex: ${e.message}", e)
                }
                val pts = ptsUs(frameIndex, fps)
                submitted.add(pts)
                gl.setPresentationTime(eglSurface!!, pts)
                if (!gl.swapBuffers(eglSurface!!)) {
                    throw ExportException(ExportStage.EGL_INIT, "eglSwapBuffers failed at frame $frameIndex.")
                }
                if (!drainVideo(false)) {
                    // Keep looping; encoder backpressure resolves as frames advance.
                }
                videoDone = false
                if (frameIndex % 2 == 0 || frameIndex == total - 1) progress("Rendering frame ${frameIndex + 1} / $total", frameIndex + 1)
            }
            try {
                videoEncoder.signalEndOfInputStream()
                var guard = 0
                while (!videoDone && guard++ < 100_000) {
                    videoDone = drainVideo(true)
                }
                if (!videoDone) throw ExportException(ExportStage.ENCODE, "Video encoder did not finish after end-of-stream.")
            } catch (e: ExportException) {
                throw e
            } catch (e: Exception) {
                throw ExportException(ExportStage.ENCODE, "H.264 encode failed: ${e.message}", e)
            }
            if (!muxerStarted) throw ExportException(ExportStage.MUX, "No video format was produced by the encoder.")

            // 6. Finalize muxer and release codecs in a deterministic order.
            progress("Finalizing MP4 and checking timestamps...", total)
            try {
                videoEncoder.stop()
            } catch (e: Exception) {
                throw ExportException(ExportStage.ENCODE, "Video encoder stop failed: ${e.message}", e)
            }
            try { videoEncoder.release() } catch (_: Exception) {}
            try { renderer?.release() } catch (_: Exception) {}
            renderer = null
            try { overlay?.release() } catch (_: Exception) {}
            overlay = null
            try { timelineOverlay?.release() } catch (_: Exception) {}
            timelineOverlay = null
            try { gl.makeNothingCurrent(); gl.releaseSurface(eglSurface!!); gl.release() } catch (_: Exception) {}
            eglSurface = null; egl = null
            try { inputSurface?.release() } catch (_: Exception) {}
            inputSurface = null
            try {
                mx.stop()
            } catch (e: Exception) {
                throw ExportException(ExportStage.MUX, "MP4 muxer stop failed: ${e.message}", e)
            }
            try { mx.release() } catch (_: Exception) {}
            muxer = null

            // 7. Verify actual muxed video PTS and frame count using MediaExtractor.
            val (muxedTimes, muxedFormat) = try {
                verifyMuxed(outputFile, submitted)
            } catch (e: Exception) {
                throw ExportException(ExportStage.AUDIT, "Cannot read back the exported MP4 for verification: ${e.message}", e)
            }
            val audit = auditFrameTimestamps(submitted, muxedTimes)
            if (!audit.ok) {
                throw ExportException(ExportStage.AUDIT, audit.message + " First mismatches: " + audit.mismatches.take(3).joinToString { "#${it.frameIndex} ${it.submittedPtsUs}→${it.muxedPtsUs}" })
            }
            val firstAudio = verifyFirstAudioPts(outputFile)
            if (firstAudio == null) {
                throw ExportException(ExportStage.AUDIT, "Muxed MP4 has no readable audio track.")
            }
            if (firstAudio > 1000L) {
                throw ExportException(ExportStage.AUDIT, "A/V sync audit failed: audio track starts at ${firstAudio}µs, expected 0µs.")
            }
            val elapsed = System.currentTimeMillis() - startedAt
            ExportResult(
                file = outputFile,
                width = width,
                height = height,
                fps = fps,
                outputFrameCount = muxedTimes.size,
                submittedPtsUs = submitted,
                muxedPtsUs = muxedTimes,
                audit = audit,
                audioTrackSamples = audioSamples.size,
                durationMs = elapsed,
                message = "Exported ${muxedTimes.size} frames at ${width}x$height ${fps}fps with AAC audio. ${audit.message} Audio starts at 0µs.",
            )
        } catch (e: ExportException) {
            throw e
        } catch (e: Exception) {
            throw ExportException(ExportStage.FINALIZE, "Export failed: ${e.message}", e)
        } finally {
            try { renderer?.release() } catch (_: Exception) {}
            try { overlay?.release() } catch (_: Exception) {}
            try { timelineOverlay?.release() } catch (_: Exception) {}
            try {
                egl?.let { gl ->
                    gl.makeNothingCurrent()
                    eglSurface?.let { gl.releaseSurface(it) }
                    gl.release()
                }
            } catch (_: Exception) {}
            try { inputSurface?.release() } catch (_: Exception) {}
            try { if (muxerStarted) muxer?.stop() } catch (_: Exception) {}
            try { muxer?.release() } catch (_: Exception) {}
            try { videoEncoder.stop() } catch (_: Exception) {}
            try { videoEncoder.release() } catch (_: Exception) {}
            // Do not delete the MP4: it is the user's recovery artifact even when the audit fails.
        }
    }

    private fun writeSample(muxer: MediaMuxer, track: Int, sample: EncodedSample) {
        if (track < 0) throw ExportException(ExportStage.MUX, "Muxer track is not ready.")
        val info = MediaCodec.BufferInfo()
        info.set(0, sample.data.size, sample.ptsUs, sample.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM.inv())
        muxer.writeSampleData(track, ByteBuffer.wrap(sample.data), info)
    }
}
