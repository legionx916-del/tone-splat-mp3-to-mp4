package com.tonesplat.studio.ui

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.viewModelScope
import com.tonesplat.studio.camera.CameraController
import com.tonesplat.studio.engine.AudioAnalysis
import com.tonesplat.studio.engine.BeatMarker
import com.tonesplat.studio.engine.BlendMode
import com.tonesplat.studio.engine.EFFECT_LIBRARY
import com.tonesplat.studio.engine.OverlayKind
import com.tonesplat.studio.engine.SongSection
import com.tonesplat.studio.engine.activeClipsAt
import com.tonesplat.studio.engine.arrangeClipsToSections
import com.tonesplat.studio.engine.bringClipToFront
import com.tonesplat.studio.engine.detectSections
import com.tonesplat.studio.engine.moveClip
import com.tonesplat.studio.engine.sendClipToBack
import com.tonesplat.studio.engine.splitClip
import com.tonesplat.studio.engine.trimClipStart
import com.tonesplat.studio.engine.TIMELINE_EXPORT_PRESETS
import com.tonesplat.studio.engine.TimelineClip
import com.tonesplat.studio.engine.TimelineEffect
import com.tonesplat.studio.engine.TimelineEffectKind
import com.tonesplat.studio.engine.TimelineLengthMode
import com.tonesplat.studio.engine.TimelineOverlay
import com.tonesplat.studio.engine.TimelineState
import com.tonesplat.studio.engine.TransitionKind
import com.tonesplat.studio.engine.arrangeClipsToBeats
import com.tonesplat.studio.engine.createTimelineEffect
import com.tonesplat.studio.engine.detectBeats
import com.tonesplat.studio.engine.ensureTimeline
import com.tonesplat.studio.engine.placeClipAt
import com.tonesplat.studio.engine.sectionEnergyAt
import com.tonesplat.studio.engine.timelineId
import com.tonesplat.studio.engine.DerivedAssetRefs
import com.tonesplat.studio.engine.DerivedBitmaps
import com.tonesplat.studio.engine.Dsp
import com.tonesplat.studio.engine.EffectKind
import com.tonesplat.studio.engine.ExportSettings
import com.tonesplat.studio.engine.ImpastoDeriver
import com.tonesplat.studio.engine.LayerDefinition
import com.tonesplat.studio.engine.LayerIds
import com.tonesplat.studio.engine.Lyrics
import com.tonesplat.studio.engine.LyricsTrack
import com.tonesplat.studio.engine.NewProjectInput
import com.tonesplat.studio.engine.ProjectBundle
import com.tonesplat.studio.engine.Resolution
import com.tonesplat.studio.engine.StudioProject
import com.tonesplat.studio.engine.applyPreset
import com.tonesplat.studio.engine.createStudioProject
import com.tonesplat.studio.engine.layerById
import com.tonesplat.studio.engine.nowIso
import com.tonesplat.studio.engine.number
import com.tonesplat.studio.engine.ptsUs
import com.tonesplat.studio.engine.resolveLayerModulation
import com.tonesplat.studio.engine.savePreset
import com.tonesplat.studio.engine.sha256Hex
import com.tonesplat.studio.engine.totalFrames
import com.tonesplat.studio.engine.updateLayer
import com.tonesplat.studio.engine.withPlayhead
import com.tonesplat.studio.gl.LyricOverlay
import com.tonesplat.studio.gl.PreviewArtwork
import com.tonesplat.studio.gl.PreviewHolder
import com.tonesplat.studio.gl.PreviewState
import com.tonesplat.studio.gl.TimelineOverlayRenderer
import com.tonesplat.studio.lyrics.LocalModelStatus
import com.tonesplat.studio.lyrics.ModelKind
import com.tonesplat.studio.lyrics.SherpaLyricsEngine
import com.tonesplat.studio.media.AudioDecoder
import com.tonesplat.studio.media.ExportException
import com.tonesplat.studio.media.ExportProgress
import com.tonesplat.studio.media.ExportResult
import com.tonesplat.studio.media.PcmPlayer
import com.tonesplat.studio.media.VideoClipSource
import com.tonesplat.studio.media.VideoExporter
import com.tonesplat.studio.media.probeVideo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import kotlin.math.max
import kotlin.math.roundToInt

const val DEFAULT_FPS = 30
const val TARGET_SAMPLE_RATE = 48000

data class ExportUiState(
    val running: Boolean = false,
    val progress: ExportProgress? = null,
    val result: ExportResult? = null,
    val error: String? = null,
    val errorStage: String? = null,
)

data class StudioUiState(
    val project: StudioProject? = null,
    val audioName: String? = null,
    val artworkName: String? = null,
    val hasAudio: Boolean = false,
    val hasArtwork: Boolean = false,
    val bpm: Double? = null,
    val sections: List<SongSection> = emptyList(),
    val waveform: FloatArray = FloatArray(0),
    val currentFrame: Int = 0,
    val isPlaying: Boolean = false,
    val busyMessage: String? = null,
    val error: String? = null,
    val notice: String? = null,
    val cameraActive: Boolean = false,
    val cameraError: String? = null,
    val modelAsr: LocalModelStatus? = null,
    val modelAligner: LocalModelStatus? = null,
    val lyricsBusy: Boolean = false,
    val lyricsMessage: String? = null,
    val lyricsError: String? = null,
    val export: ExportUiState = ExportUiState(),
)

class StudioViewModel(app: Application) : AndroidViewModel(app) {
    private val lyricsEngine = SherpaLyricsEngine(app)
    val previewHolder = PreviewHolder()
    private val cameraController = CameraController(app)
    private val player = PcmPlayer()
    private val previewOverlay = LyricOverlay()
    private val previewTimelineOverlay = TimelineOverlayRenderer()

    private val _ui = MutableStateFlow(
        StudioUiState(modelAsr = lyricsEngine.status(ModelKind.ASR), modelAligner = lyricsEngine.status(ModelKind.ALIGNER))
    )
    val ui: StateFlow<StudioUiState> = _ui.asStateFlow()

    private var pcm: FloatArray? = null
    private var audioAnalysis: AudioAnalysis? = null
    private var audioDurationSec = 0.0
    private var audioInputFile: File? = null
    private var audioRef: String? = null
    private var audioSha: String? = null
    private var audioMime: String = "audio/mpeg"

    private var artworkRef: String? = null
    private var artworkSha: String? = null
    private var artworkMime: String = "image/png"
    private var derivedRefs: DerivedAssetRefs? = null
    private var artworkSource: Bitmap? = null
    private var derivedBitmaps: DerivedBitmaps? = null
    private var cameraSnapshotBitmap: Bitmap? = null
    private var liveCameraBitmap: Bitmap? = null

    private val assetBytes = LinkedHashMap<String, ByteArray>()
    private var artworkVersion = 0L
    private var resetEpoch = 0L
    private var lastPreviewOverlaySource: Bitmap? = null
    private var lastPreviewOverlayCopy: Bitmap? = null
    private var lastTimelineOverlaySource: Bitmap? = null
    private var lastTimelineOverlayCopy: Bitmap? = null
    private val clipBitmaps = LinkedHashMap<String, Bitmap>()
    private val videoSources = LinkedHashMap<String, VideoClipSource>()
    private var lyricsJob: Job? = null
    private var exportJob: Job? = null

    companion object {
        const val MAX_ARTWORK_DIM = 2048
        const val MAX_DERIVE_DIM = 1024
    }

    // ---------- Media import ----------

    fun importAudio(uri: Uri) {
        if (_ui.value.export.running) { _ui.update { it.copy(error = "Stop or finish the export before changing media.") }; return }
        viewModelScope.launch {
            stopPlaybackInternal()
            _ui.update { it.copy(busyMessage = "Reading and decoding full audio...", error = null, notice = null) }
            try {
                val app = getApplication<Application>()
                val bytes = app.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: error("Cannot open the selected audio file.")
                if (bytes.isEmpty()) error("The selected audio file is empty.")
                val name = displayName(uri) ?: "Audio track"
                val sha = sha256Hex(bytes)
                val file = File(app.cacheDir, "tonesplat_audio_${sha.take(16)}.bin").apply { writeBytes(bytes) }
                val decoded = withContext(Dispatchers.Default) { AudioDecoder.decode(file, TARGET_SAMPLE_RATE) }
                if (decoded.durationSec < 0.5) error("Audio is too short to build a music video (${"%.2f".format(decoded.durationSec)} s).")
                val mime = app.contentResolver.getType(uri) ?: decoded.mime
                val ext = extensionFor(mime, name, "mp3")
                val ref = "audio/$sha.$ext"
                assetBytes[ref] = bytes
                pcm = decoded.pcmMono
                audioDurationSec = decoded.durationSec
                audioInputFile = file
                audioRef = ref
                audioSha = sha
                audioMime = mime
                _ui.update { it.copy(audioName = name, hasAudio = true) }
                rebuildProjectForMedia()
            } catch (e: Exception) {
                _ui.update { it.copy(busyMessage = null, error = "Audio import failed: ${e.message ?: e.javaClass.simpleName}") }
            }
        }
    }

    fun importArtwork(uri: Uri) {
        if (_ui.value.export.running) { _ui.update { it.copy(error = "Stop or finish the export before changing media.") }; return }
        viewModelScope.launch {
            _ui.update { it.copy(busyMessage = "Reading artwork and deriving height, normal and pin maps...", error = null, notice = null) }
            try {
                val app = getApplication<Application>()
                val bytes = app.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: error("Cannot open the selected artwork file.")
                if (bytes.isEmpty()) error("The selected artwork file is empty.")
                val name = displayName(uri) ?: "Artwork"
                val mime = app.contentResolver.getType(uri) ?: "image/png"
                val sha = sha256Hex(bytes)
                val install = withContext(Dispatchers.Default) {
                    val source = decodeArtwork(bytes, MAX_ARTWORK_DIM)
                    val toDerive = scaleToMax(source, MAX_DERIVE_DIM)
                    val maps = ImpastoDeriver.derive(toDerive)
                    if (toDerive !== source) toDerive.recycle()
                    InstallArtwork(source, maps)
                }
                val ext = extensionFor(mime, name, "png")
                val ref = "artwork/$sha.$ext"
                val dRefs = DerivedAssetRefs(
                    heightMapRef = "derived/$sha.height.png",
                    normalMapRef = "derived/$sha.normal.png",
                    pinMaskRef = "derived/$sha.pin.png",
                )
                assetBytes[ref] = bytes
                assetBytes[dRefs.heightMapRef] = bitmapToPng(install.maps.heightMap)
                assetBytes[dRefs.normalMapRef] = bitmapToPng(install.maps.normalMap)
                assetBytes[dRefs.pinMaskRef] = bitmapToPng(install.maps.pinMask)
                artworkRef = ref; artworkSha = sha; artworkMime = mime; derivedRefs = dRefs
                artworkSource = install.source
                derivedBitmaps = install.maps
                // A replaced artwork keeps current timing/lyrics/presets but gets fresh immutable refs.
                val existing = _ui.value.project
                if (existing != null) {
                    val updated = existing.copy(
                        sourceArtworkRef = ref, sourceArtworkSha256 = sha, derivedAssets = dRefs, artworkMime = mime, updatedAt = nowIso(),
                    )
                    _ui.update { it.copy(project = updated, artworkName = name, hasArtwork = true, busyMessage = null) }
                    publishArtwork()
                    resetEpoch++
                    pushPreview(updated, _ui.value.currentFrame, reset = true, cameraOverride = liveCameraForPreview(updated))
                } else {
                    _ui.update { it.copy(artworkName = name, hasArtwork = true, busyMessage = null) }
                    rebuildProjectForMedia()
                }
            } catch (e: Exception) {
                _ui.update { it.copy(busyMessage = null, error = "Artwork import failed: ${e.message ?: e.javaClass.simpleName}") }
            }
        }
    }

    private data class InstallArtwork(val source: Bitmap, val maps: DerivedBitmaps)

    private fun decodeArtwork(bytes: ByteArray, maxDim: Int): Bitmap {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) error("The file is not a readable image (PNG, JPG, or WebP).")
        var sample = 1
        while (max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxDim) sample *= 2
        val opts = BitmapFactory.Options().apply { inSampleSize = sample; inPreferredConfig = Bitmap.Config.ARGB_8888 }
        val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts) ?: error("The image could not be decoded.")
        val bmp = if (decoded.config != Bitmap.Config.ARGB_8888) decoded.copy(Bitmap.Config.ARGB_8888, false) else decoded
        val scaled = scaleToMax(bmp, maxDim)
        if (scaled !== bmp) bmp.recycle()
        return scaled
    }

    private fun scaleToMax(source: Bitmap, maxDim: Int): Bitmap {
        val m = max(source.width, source.height)
        if (m <= maxDim) return source
        val scale = maxDim.toFloat() / m
        val w = (source.width * scale).roundToInt().coerceAtLeast(1)
        val h = (source.height * scale).roundToInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(source, w, h, true)
    }

    private fun bitmapToPng(bitmap: Bitmap): ByteArray {
        val out = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
        return out.toByteArray()
    }

    /** Build the project only when both audio and artwork exist; otherwise keep the decoded half ready. */
    private suspend fun rebuildProjectForMedia() {
        val aRef = audioRef; val aSha = audioSha; val artRef = artworkRef; val artSha = artworkSha; val dRefs = derivedRefs
        if (aRef == null || aSha == null || artRef == null || artSha == null || dRefs == null) {
            _ui.update { it.copy(busyMessage = null, notice = "Add both an audio track and artwork to start the project.") }
            return
        }
        val existing = _ui.value.project
        val fps = existing?.fps ?: DEFAULT_FPS
        val settings = existing?.exportSettings ?: ExportSettings(1920, 1080, 12_000_000, 192_000, 2.0)
        val base = existing?.copy(
            sampleRate = TARGET_SAMPLE_RATE, fps = fps, resolution = Resolution(settings.width, settings.height),
            audioSidecarRef = aRef, audioSha256 = aSha, audioMime = audioMime,
            sourceArtworkRef = artRef, sourceArtworkSha256 = artSha, derivedAssets = dRefs, artworkMime = artworkMime,
        ) ?: createStudioProject(
            NewProjectInput(
                title = "Tone-Splat Session", fps = fps, sampleRate = TARGET_SAMPLE_RATE, audioDurationSec = audioDurationSec,
                resolution = Resolution(settings.width, settings.height),
                sourceArtworkRef = artRef, sourceArtworkSha256 = artSha, derivedAssets = dRefs,
                audioSidecarRef = aRef, audioSha256 = aSha, audioMime = audioMime, artworkMime = artworkMime,
            )
        )
        publishArtwork()
        _ui.update { it.copy(project = base, busyMessage = "Analyzing audio spectrum, onsets and tempo...") }
        analyze(base)
    }

    private fun publishArtwork() {
        val src = artworkSource ?: return
        val maps = derivedBitmaps ?: return
        artworkVersion++
        previewHolder.artwork = PreviewArtwork(src, maps.heightMap, maps.normalMap, maps.pinMask, artworkVersion)
    }

    private suspend fun analyze(base: StudioProject) {
        val samples = pcm ?: return
        try {
            val analysis = withContext(Dispatchers.Default) {
                Dsp.extractAudioFeatures(samples, base.sampleRate, base.fps, base.lyricsTrack)
            }
            audioAnalysis = analysis
            val clamped = base.frameIndex.coerceIn(0, analysis.frameCount - 1)
            val synced = base.copy(
                frameCount = analysis.frameCount, durationSec = analysis.frameCount.toDouble() / base.fps,
                frameIndex = clamped, ptsUs = ptsUs(clamped, base.fps),
                timeline = ensureTimeline(base.timeline, analysis.frameCount.toDouble() / base.fps),
            )
            val bars = 240
            val waveform = FloatArray(bars) { b ->
                val from = b * analysis.frameCount / bars
                val to = maxOf(from + 1, (b + 1) * analysis.frameCount / bars)
                var peak = 0.0
                for (i in from until minOf(to, analysis.frameCount)) peak = maxOf(peak, analysis.frames[i].rms)
                peak.toFloat()
            }
            val sections = withContext(Dispatchers.Default) { detectSections(analysis.frames, base.fps, synced.durationSec) }
            _ui.update {
                it.copy(project = synced, currentFrame = clamped, busyMessage = null, error = null, bpm = analysis.bpm, sections = sections, waveform = waveform,
                    notice = "Analyzed ${analysis.frameCount} frames at ${base.fps} fps · ${"%.1f".format(analysis.bpm)} BPM.")
            }
            resetEpoch++
            pushPreview(synced, clamped, reset = true, cameraOverride = liveCameraForPreview(synced))
        } catch (e: Exception) {
            _ui.update { it.copy(busyMessage = null, error = "Audio analysis failed: ${e.message}") }
        }
    }

    // ---------- Playback ----------

    fun togglePlayback() {
        val p = _ui.value.project ?: return
        val samples = pcm ?: return
        if (audioAnalysis == null) return
        if (_ui.value.export.running) return
        if (_ui.value.isPlaying) {
            stopPlaybackInternal()
            _ui.update { it.copy(isPlaying = false) }
            return
        }
        var startFrame = _ui.value.currentFrame
        if (startFrame >= p.frameCount - 1) startFrame = 0
        val startSample = (startFrame.toLong() * p.sampleRate / p.fps).toInt()
        resetEpoch++
        pushPreview(p, startFrame, reset = true, cameraOverride = liveCameraForPreview(p))
        _ui.update { it.copy(isPlaying = true, currentFrame = startFrame) }
        player.start(
            samples, p.sampleRate, startSample,
            onPosition = { sample -> viewModelScope.launch(Dispatchers.Main.immediate) { onPlaybackPosition(sample) } },
            onFinished = {
                viewModelScope.launch(Dispatchers.Main.immediate) {
                    if (_ui.value.isPlaying) {
                        player.stop()
                        _ui.update { it.copy(isPlaying = false) }
                    }
                }
            },
        )
    }

    private fun onPlaybackPosition(sampleOffset: Int) {
        if (!_ui.value.isPlaying) return
        val p = _ui.value.project ?: return
        val target = ((sampleOffset.toLong() * p.fps) / p.sampleRate).toInt().coerceIn(0, p.frameCount - 1)
        if (target == _ui.value.currentFrame) return
        val updated = p.withPlayhead(target)
        _ui.update { it.copy(project = updated, currentFrame = target) }
        pushPreview(updated, target, reset = false, cameraOverride = liveCameraForPreview(updated))
    }

    private fun stopPlaybackInternal() {
        player.stop()
    }

    fun seekToFrame(frame: Int) {
        if (_ui.value.export.running) return
        val p = _ui.value.project ?: return
        if (_ui.value.isPlaying) {
            stopPlaybackInternal()
            _ui.update { it.copy(isPlaying = false) }
        }
        val updated = p.withPlayhead(frame.coerceIn(0, p.frameCount - 1))
        resetEpoch++
        _ui.update { it.copy(project = updated, currentFrame = updated.frameIndex) }
        pushPreview(updated, updated.frameIndex, reset = true, cameraOverride = liveCameraForPreview(updated))
    }

    private fun previewOverlaySize(project: StudioProject): Pair<Int, Int> {
        val rw = project.exportSettings.width
        val rh = project.exportSettings.height
        return if (rw >= rh) {
            val w = 640
            val h = (640.0 * rh / rw).roundToInt().coerceAtLeast(2)
            w to h
        } else {
            val h = 640
            val w = (640.0 * rw / rh).roundToInt().coerceAtLeast(2)
            w to h
        }
    }

    private fun liveCameraForPreview(project: StudioProject): Bitmap? {
        val layer = project.layers.firstOrNull { it.kind == EffectKind.cameraWarp } ?: return null
        if (!layer.enabled) return null
        return liveCameraBitmap
    }

    private fun pushPreview(project: StudioProject, frameIndex: Int, reset: Boolean, cameraOverride: Bitmap? = null) {
        val frames = audioAnalysis?.frames ?: return
        val frame = frames.getOrNull(frameIndex.coerceIn(0, frames.lastIndex)) ?: return
        val lyricsLayer = project.layers.firstOrNull { it.kind == EffectKind.lyrics }
        val (w, h) = previewOverlaySize(project)
        var overlay: Bitmap? = null
        if (lyricsLayer != null && lyricsLayer.enabled && project.lyricsTrack.enabled) {
            val resolved = resolveLayerModulation(lyricsLayer, frame, exported = false)
            val source = previewOverlay.render(
                project.lyricsTrack, timeMs = frame.timeSec * 1000.0, drive = resolved.drive,
                highlight = lyricsLayer.number("highlight", 0.82), width = w, height = h,
            )
            // GLSurfaceView uploads on its own thread; hand it an immutable snapshot rather than the reused Canvas bitmap.
            if (source != null) {
                if (source !== lastPreviewOverlaySource || lastPreviewOverlayCopy == null) {
                    lastPreviewOverlaySource = source
                    lastPreviewOverlayCopy = source.copy(Bitmap.Config.ARGB_8888, false)
                }
                overlay = lastPreviewOverlayCopy
            } else {
                lastPreviewOverlaySource = null
                lastPreviewOverlayCopy = null
                overlay = null
            }
        }
        val timeline = ensureTimeline(project.timeline, project.durationSec)
        val timelineSource = previewTimelineOverlay.render(timeline.overlays, frame.timeSec, w, h)
        var timelineOverlay: Bitmap? = null
        if (timelineSource != null) {
            if (timelineSource !== lastTimelineOverlaySource || lastTimelineOverlayCopy == null) {
                lastTimelineOverlaySource = timelineSource
                lastTimelineOverlayCopy = timelineSource.copy(Bitmap.Config.ARGB_8888, false)
            }
            timelineOverlay = lastTimelineOverlayCopy
        } else {
            lastTimelineOverlaySource = null
            lastTimelineOverlayCopy = null
        }
        if (reset) resetEpoch++
        previewHolder.state = PreviewState(
            project = project, frame = frame, camera = cameraOverride, lyrics = overlay, resetEpoch = resetEpoch,
            overlay = timelineOverlay, clipBitmaps = clipBitmapsAt(project, frame.timeSec, 640),
            bpm = audioAnalysis?.bpm ?: 120.0, energy = sectionEnergyAt(frames, project.fps, frame.timeSec),
        )
    }

    // ---------- Layers, presets, export settings ----------

    fun choosePreset(presetId: String) {
        val p = _ui.value.project ?: return
        if (_ui.value.export.running) return
        try {
            val updated = p.applyPreset(presetId)
            syncCameraFeather(updated)
            _ui.update { it.copy(project = updated, notice = "Preset switched: ${updated.presets.first { x -> x.id == presetId }.name}") }
            pushPreview(updated, _ui.value.currentFrame, reset = false, cameraOverride = liveCameraForPreview(updated))
        } catch (e: Exception) {
            _ui.update { it.copy(error = e.message) }
        }
    }

    fun saveCurrentPreset(name: String) {
        val p = _ui.value.project ?: return
        val clean = name.trim().ifEmpty { "My Look" }
        val id = "custom-${System.currentTimeMillis()}"
        val saved = p.savePreset(id, clean)
        _ui.update { it.copy(project = saved, notice = "Saved preset: $clean") }
    }

    fun updateLayer(layerId: String, transform: (LayerDefinition) -> LayerDefinition) {
        val p = _ui.value.project ?: return
        if (_ui.value.export.running) return
        val updated = p.updateLayer(layerId, transform)
        syncCameraFeather(updated)
        _ui.update { it.copy(project = updated) }
        pushPreview(updated, _ui.value.currentFrame, reset = false, cameraOverride = liveCameraForPreview(updated))
    }

    fun setExportSettings(width: Int, height: Int, fps: Int, videoBitrate: Int) {
        val p = _ui.value.project ?: return
        if (_ui.value.export.running) return
        viewModelScope.launch {
            val settings = p.exportSettings.copy(width = width, height = height, videoBitrate = videoBitrate)
            val resChanged = width != p.exportSettings.width || height != p.exportSettings.height
            val draft = p.copy(
                exportSettings = settings, resolution = Resolution(width, height),
                aspectRatio = com.tonesplat.studio.engine.aspectFromResolution(width, height), updatedAt = nowIso(),
            )
            if (fps != p.fps) {
                val samples = pcm
                if (samples == null) {
                    _ui.update { it.copy(project = draft.copy(fps = fps), error = "Import audio before changing frame rate.") }
                    return@launch
                }
                val newCount = totalFrames(audioDurationSec, fps)
                val clamped = _ui.value.currentFrame.coerceIn(0, newCount - 1)
                val pre = draft.copy(fps = fps, frameCount = newCount, durationSec = newCount.toDouble() / fps, frameIndex = clamped, ptsUs = ptsUs(clamped, fps))
                _ui.update { it.copy(project = pre, currentFrame = clamped, busyMessage = "Re-analyzing audio at $fps fps...") }
                analyze(pre)
            } else {
                val updated = draft
                _ui.update { it.copy(project = updated) }
                if (resChanged) pushPreview(updated, _ui.value.currentFrame, reset = true, cameraOverride = liveCameraForPreview(updated))
            }
        }
    }

    // ---------- Lyrics ----------

    fun importLyrics(uri: Uri) {
        if (_ui.value.export.running) return
        viewModelScope.launch {
            try {
                val app = getApplication<Application>()
                val text = app.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: error("Cannot read the lyrics file.")
                val p = _ui.value.project ?: error("Import audio and artwork first.")
                val existing = p.lyricsTrack
                val track = if (text.trimStart().startsWith("{")) {
                    Lyrics.importLyricsJson(text).copy(styleId = existing.styleId)
                } else {
                    val (offset, events) = Lyrics.parseLrc(text)
                    LyricsTrack(true, offset, existing.styleId, true, events)
                }
                if (track.events.isEmpty()) error("The file contains no timed lyric lines.")
                applyLyricsTrack(track, "Imported ${track.events.size} lines / ${track.events.sumOf { it.words.size }} words.")
            } catch (e: Exception) {
                _ui.update { it.copy(lyricsError = "Lyrics import failed: ${e.message}", lyricsMessage = null) }
            }
        }
    }

    fun clearLyrics() {
        val p = _ui.value.project ?: return
        applyLyricsTrack(p.lyricsTrack.copy(events = emptyList()), "Lyrics removed.")
    }

    fun setLyricsEnabled(enabled: Boolean) {
        val p = _ui.value.project ?: return
        val track = p.lyricsTrack.copy(enabled = enabled)
        val updated = p.copy(lyricsTrack = track, updatedAt = nowIso())
        _ui.update { it.copy(project = updated) }
        pushPreview(updated, _ui.value.currentFrame, reset = false, cameraOverride = liveCameraForPreview(updated))
    }

    fun setLyricsExportVisible(visible: Boolean) {
        val p = _ui.value.project ?: return
        val updated = p.copy(lyricsTrack = p.lyricsTrack.copy(exportVisible = visible), updatedAt = nowIso())
        _ui.update { it.copy(project = updated) }
    }

    fun setLyricsStyle(styleId: String) {
        val p = _ui.value.project ?: return
        val updated = p.copy(lyricsTrack = p.lyricsTrack.copy(styleId = styleId), updatedAt = nowIso())
            .updateLayer(LayerIds.LYRICS) { it.copy(params = it.params + com.tonesplat.studio.engine.jsonParams("style" to styleId)) }
        _ui.update { it.copy(project = updated) }
        pushPreview(updated, _ui.value.currentFrame, reset = false, cameraOverride = liveCameraForPreview(updated))
    }

    fun setLyricsOffset(offsetMs: Double) {
        val p = _ui.value.project ?: return
        val track = p.lyricsTrack.copy(offsetMs = offsetMs)
        val frames = audioAnalysis?.frames ?: return
        val active = Dsp.activeWordsPerFrame(frames.size, p.fps, track)
        val newFrames = frames.mapIndexed { i, f -> f.copy(activeWordIndex = active[i]) }
        audioAnalysis = audioAnalysis?.copy(frames = newFrames)
        val updated = p.copy(lyricsTrack = track, updatedAt = nowIso())
        _ui.update { it.copy(project = updated) }
        pushPreview(updated, _ui.value.currentFrame, reset = false, cameraOverride = liveCameraForPreview(updated))
    }

    private fun applyLyricsTrack(track: LyricsTrack, message: String?) {
        val p = _ui.value.project ?: return
        val frames = audioAnalysis?.frames
        if (frames != null) {
            val active = Dsp.activeWordsPerFrame(frames.size, p.fps, track)
            audioAnalysis = audioAnalysis?.copy(frames = frames.mapIndexed { i, f -> f.copy(activeWordIndex = active[i]) })
        }
        val updated = p.copy(lyricsTrack = track, updatedAt = nowIso())
        _ui.update { it.copy(project = updated, lyricsMessage = message, lyricsError = null, error = null) }
        pushPreview(updated, _ui.value.currentFrame, reset = false, cameraOverride = liveCameraForPreview(updated))
    }

    fun transcribeLyrics() {
        val p = _ui.value.project ?: return
        val samples = pcm ?: return
        if (_ui.value.lyricsBusy) return
        lyricsJob = viewModelScope.launch {
            _ui.update { it.copy(lyricsBusy = true, lyricsError = null, lyricsMessage = "Starting local speech engine...") }
            try {
                val outcome = lyricsEngine.transcribeAndAlign(samples, p.sampleRate, p.lyricsTrack.offsetMs) { message ->
                    viewModelScope.launch(Dispatchers.Main.immediate) { _ui.update { s -> s.copy(lyricsMessage = message) } }
                }
                val current = _ui.value.project ?: p
                val style = current.lyricsTrack.styleId
                val track = outcome.result.track.copy(enabled = true, exportVisible = true, styleId = style)
                if (track.events.isEmpty()) error("The speech engine returned no timed words.")
                val method = if (outcome.alignerUsed) "forced aligner" else "recognizer word timestamps"
                val msg = "Recognized ${outcome.transcript.length} characters, ${track.events.sumOf { it.words.size }} words via $method. ${outcome.note}".trim()
                applyLyricsTrack(track, msg)
            } catch (e: Exception) {
                _ui.update { it.copy(lyricsError = "Local transcription failed: ${e.message ?: e.javaClass.simpleName}", lyricsMessage = null) }
            } finally {
                _ui.update { it.copy(lyricsBusy = false) }
            }
        }
    }

    fun importModel(uri: Uri, kind: ModelKind) {
        viewModelScope.launch {
            _ui.update {
                if (kind == ModelKind.ASR) it.copy(lyricsBusy = true, lyricsError = null, lyricsMessage = "Importing speech model folder...")
                else it.copy(lyricsBusy = true, lyricsError = null, lyricsMessage = "Importing forced aligner folder...")
            }
            try {
                val status = lyricsEngine.importModel(uri, kind)
                _ui.update {
                    it.copy(
                        modelAsr = if (kind == ModelKind.ASR) status else it.modelAsr,
                        modelAligner = if (kind == ModelKind.ALIGNER) status else it.modelAligner,
                        lyricsBusy = false,
                        lyricsMessage = "${kind.label} installed: ${status.summary} (${status.files} files).",
                        lyricsError = null,
                    )
                }
            } catch (e: Exception) {
                _ui.update { it.copy(lyricsBusy = false, lyricsError = e.message, lyricsMessage = null) }
            }
        }
    }

    // ---------- Camera ----------

    fun startCamera(owner: LifecycleOwner) {
        if (_ui.value.cameraActive) return
        cameraController.onFrame = { bmp ->
            liveCameraBitmap = bmp
            if (_ui.value.cameraActive) {
                viewModelScope.launch(Dispatchers.Main.immediate) {
                    val p = _ui.value.project
                    if (p != null) pushPreview(p, _ui.value.currentFrame, reset = false, cameraOverride = bmp)
                }
            }
        }
        cameraController.onError = { msg ->
            viewModelScope.launch(Dispatchers.Main.immediate) {
                _ui.update { it.copy(cameraError = msg, cameraActive = false) }
            }
        }
        _ui.value.project?.let { syncCameraFeather(it) }
        _ui.update { it.copy(cameraActive = true, cameraError = null) }
        cameraController.start(owner)
    }

    fun stopCamera() {
        cameraController.stop()
        liveCameraBitmap = null
        _ui.update { it.copy(cameraActive = false, cameraError = null) }
        val p = _ui.value.project
        if (p != null) pushPreview(p, _ui.value.currentFrame, reset = false, cameraOverride = null)
    }

    private fun syncCameraFeather(project: StudioProject) {
        val layer = project.layers.firstOrNull { it.kind == EffectKind.cameraWarp } ?: return
        cameraController.setFeatherLive(layer.blendMode == BlendMode.MASKED)
    }

    /** Capture the live camera with real alpha for MASKED, or opaque for NORMAL/ADD/SCREEN, for offline export. */
    fun captureCameraSnapshot() {
        val p = _ui.value.project ?: run { _ui.update { it.copy(cameraError = "Create a project before capturing camera.") }; return }
        val frame = liveCameraBitmap ?: run { _ui.update { it.copy(cameraError = "No live camera frame yet. Start the camera and wait a moment.") }; return }
        try {
            val layer = p.layers.firstOrNull { it.kind == EffectKind.cameraWarp }
            val masked = layer?.blendMode == BlendMode.MASKED
            val scale = minOf(1.0, 1280.0 / max(p.exportSettings.width, p.exportSettings.height))
            val tw = ((p.exportSettings.width * scale).roundToInt()).coerceAtLeast(320)
            val th = ((p.exportSettings.height * scale).roundToInt()).coerceAtLeast(320)
            val snap = CameraController.snapshotBitmap(frame, tw, th, masked)
            val bytes = bitmapToPng(snap)
            val ref = "camera/${UUID.randomUUID()}.png"
            assetBytes[ref] = bytes
            cameraSnapshotBitmap?.recycle()
            cameraSnapshotBitmap = snap
            val updated = p.copy(cameraSnapshotRef = ref, updatedAt = nowIso())
            _ui.update {
                it.copy(project = updated, cameraError = null,
                    notice = "Camera snapshot captured (${if (masked) "feathered alpha" else "opaque"}) at ${tw}x$th. Offline export now includes this snapshot; live preview uses the live camera.")
            }
        } catch (e: Exception) {
            _ui.update { it.copy(cameraError = "Camera snapshot failed: ${e.message}") }
        }
    }

    // ---------- Project bundle ----------

    fun saveBundle(uri: Uri) {
        val p = _ui.value.project ?: return
        viewModelScope.launch {
            _ui.update { it.copy(busyMessage = "Saving .tsplat bundle...", error = null) }
            try {
                val current = _ui.value.project ?: p
                val referenced = linkedMapOf<String, ByteArray>()
                fun add(ref: String) { assetBytes[ref]?.let { referenced[ref] = it } ?: error("Missing asset for $ref") }
                add(current.sourceArtworkRef); add(current.audioSidecarRef)
                add(current.derivedAssets.heightMapRef); add(current.derivedAssets.normalMapRef); add(current.derivedAssets.pinMaskRef)
                current.cameraSnapshotRef?.let { add(it) }
                current.timeline?.clips?.forEach { clip -> assetBytes[clip.assetRef]?.let { referenced[clip.assetRef] = it } }
                val app = getApplication<Application>()
                withContext(Dispatchers.IO) {
                    app.contentResolver.openOutputStream(uri, "wt")?.use { out -> ProjectBundle.write(current.copy(updatedAt = nowIso()), referenced, out) }
                        ?: error("Cannot open the selected output file.")
                }
                _ui.update { it.copy(busyMessage = null, notice = "Saved .tsplat project with ${referenced.size} embedded assets.") }
            } catch (e: Exception) {
                _ui.update { it.copy(busyMessage = null, error = "Project save failed: ${e.message}") }
            }
        }
    }

    fun openBundle(uri: Uri) {
        if (_ui.value.export.running) return
        viewModelScope.launch {
            stopPlaybackInternal()
            previewOverlay.release()
            _ui.update { it.copy(busyMessage = "Opening .tsplat project...", error = null, notice = null, isPlaying = false, lyricsError = null, lyricsMessage = null) }
            try {
                val app = getApplication<Application>()
                val bytes = app.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: error("Cannot read the project bundle.")
                val loaded = withContext(Dispatchers.IO) { ProjectBundle.read(ByteArrayInputStream(bytes)) }
                val p = loaded.project
                val artBytes = loaded.assets[p.sourceArtworkRef] ?: error("Bundle is missing source artwork.")
                val audioBytes = loaded.assets[p.audioSidecarRef] ?: error("Bundle is missing audio.")
                val audioFile = File(app.cacheDir, "tonesplat_bundle_${p.audioSha256.take(16)}.bin").apply { writeBytes(audioBytes) }
                val decoded = withContext(Dispatchers.Default) { AudioDecoder.decode(audioFile, p.sampleRate) }
                val install = withContext(Dispatchers.Default) {
                    val source = decodeArtwork(artBytes, MAX_ARTWORK_DIM)
                    val height = BitmapFactory.decodeByteArray(loaded.assets[p.derivedAssets.heightMapRef]!!, 0, loaded.assets[p.derivedAssets.heightMapRef]!!.size)
                        ?: error("Height map is not a readable PNG.")
                    val normal = BitmapFactory.decodeByteArray(loaded.assets[p.derivedAssets.normalMapRef]!!, 0, loaded.assets[p.derivedAssets.normalMapRef]!!.size)
                        ?: error("Normal map is not a readable PNG.")
                    val pin = BitmapFactory.decodeByteArray(loaded.assets[p.derivedAssets.pinMaskRef]!!, 0, loaded.assets[p.derivedAssets.pinMaskRef]!!.size)
                        ?: error("Pin mask is not a readable PNG.")
                    val camera = p.cameraSnapshotRef?.let { ref ->
                        loaded.assets[ref]?.let { b -> BitmapFactory.decodeByteArray(b, 0, b.size) }
                    }
                    Triple(DerivedBitmaps(height.width, height.height, height, normal, pin), source, camera)
                }
                assetBytes.clear(); assetBytes.putAll(loaded.assets)
                clipBitmaps.clear()
                videoSources.values.forEach { it.release() }
                videoSources.clear()
                val openedTimeline = ensureTimeline(p.timeline, p.durationSec)
                for (clip in openedTimeline.clips) {
                    val clipBytes = loaded.assets[clip.assetRef] ?: continue
                    if (clip.isVideo) {
                        val ext = clip.assetRef.substringAfterLast('.', "mp4").filter { it.isLetterOrDigit() }.take(5).ifEmpty { "mp4" }
                        val file = File(app.cacheDir, "tonesplat_clip_${clip.assetRef.hashCode().toUInt().toString(16)}.$ext").apply {
                            if (!exists() || length() != clipBytes.size.toLong()) writeBytes(clipBytes)
                        }
                        val dur = withContext(Dispatchers.Default) { probeVideo(file) }
                        if (dur != null) videoSources[clip.assetRef] = VideoClipSource(clip.assetRef, file, dur)
                    } else {
                        BitmapFactory.decodeByteArray(clipBytes, 0, clipBytes.size)?.let { clipBitmaps[clip.assetRef] = it }
                    }
                }
                val openedProject = p.copy(timeline = openedTimeline)
                pcm = decoded.pcmMono
                audioDurationSec = decoded.durationSec
                audioInputFile = audioFile
                audioRef = openedProject.audioSidecarRef; audioSha = openedProject.audioSha256; audioMime = openedProject.audioMime
                artworkRef = openedProject.sourceArtworkRef; artworkSha = openedProject.sourceArtworkSha256; artworkMime = openedProject.artworkMime; derivedRefs = openedProject.derivedAssets
                artworkSource = install.second
                derivedBitmaps = install.first
                cameraSnapshotBitmap?.recycle(); cameraSnapshotBitmap = install.third
                _ui.update {
                    it.copy(project = openedProject, hasAudio = true, hasArtwork = true, audioName = openedProject.audioSidecarRef.substringAfterLast('/'), artworkName = openedProject.sourceArtworkRef.substringAfterLast('/'),
                        currentFrame = openedProject.frameIndex, busyMessage = "Re-analyzing opened project...", error = null)
                }
                publishArtwork()
                analyze(openedProject)
                _ui.update { it.copy(notice = "Opened ${openedProject.title} (${openedProject.layers.size} layers, ${openedProject.frameCount} frames at ${openedProject.fps} fps, ${openedTimeline.effects.size} timeline effects).") }
            } catch (e: Exception) {
                _ui.update { it.copy(busyMessage = null, error = "Project open failed: ${e.message ?: e.javaClass.simpleName}") }
            }
        }
    }

    // ---------- Timeline ----------

    fun updateTimeline(noticeMessage: String? = null, transform: (TimelineState, StudioProject) -> TimelineState) {
        val p = _ui.value.project ?: return
        if (_ui.value.export.running) return
        val current = ensureTimeline(p.timeline, p.durationSec)
        val updated = p.copy(timeline = transform(current, p), updatedAt = nowIso())
        _ui.update { it.copy(project = updated, notice = noticeMessage ?: it.notice) }
        pushPreview(updated, _ui.value.currentFrame, reset = false, cameraOverride = liveCameraForPreview(updated))
    }

    fun detectTimelineBeats() {
        val p = _ui.value.project ?: return
        val frames = audioAnalysis?.frames ?: return
        val beats = detectBeats(frames, p.fps)
        updateTimeline("Found ${beats.size} beats on the song.") { t, _ -> t.copy(beats = beats) }
    }

    fun addTimelineBeatHere() {
        updateTimeline { t, pr ->
            val here = _ui.value.currentFrame.toDouble() / pr.fps
            t.copy(beats = (t.beats + BeatMarker(timelineId("beat"), here, "manual", 1.0)).sortedBy { it.timeSec })
        }
    }

    fun addTimelineEffect(kind: TimelineEffectKind) {
        updateTimeline { t, pr -> t.copy(effects = t.effects + createTimelineEffect(kind, 0.0, pr.durationSec)) }
    }

    fun toggleTimelineEffect(id: String, enabled: Boolean) {
        updateTimeline { t, _ -> t.copy(effects = t.effects.map { if (it.id == id) it.copy(enabled = enabled) else it }) }
    }

    fun updateTimelineEffect(id: String, transform: (TimelineEffect) -> TimelineEffect) {
        updateTimeline { t, _ -> t.copy(effects = t.effects.map { if (it.id == id) transform(it) else it }) }
    }

    fun removeTimelineEffect(id: String) {
        updateTimeline { t, _ -> t.copy(effects = t.effects.filter { it.id != id }) }
    }

    fun spanTimelineEffect(id: String, fromHere: Boolean) {
        updateTimeline { t, pr ->
            val start = if (fromHere) minOf(_ui.value.currentFrame.toDouble() / pr.fps, maxOf(0.0, pr.durationSec - 0.2)) else 0.0
            t.copy(effects = t.effects.map { if (it.id == id) it.copy(startSec = start, endSec = pr.durationSec) else it })
        }
    }

    fun addTimelineOverlay(kind: OverlayKind, text: String = "") {
        val trimmed = text.trim().take(60)
        if (kind == OverlayKind.text && trimmed.isEmpty()) return
        updateTimeline { t, pr ->
            val start = minOf(_ui.value.currentFrame.toDouble() / pr.fps, maxOf(0.0, pr.durationSec - 0.5))
            val overlay = TimelineOverlay(
                id = timelineId("overlay"), kind = kind, text = if (kind == OverlayKind.text) trimmed else "",
                startSec = start, endSec = minOf(pr.durationSec, start + 4.0),
                x = 0.5, y = if (kind == OverlayKind.text) 0.16 else 0.3,
                size = if (kind == OverlayKind.text) 0.07 else 0.16, color = "#ffffff",
            )
            t.copy(overlays = t.overlays + overlay)
        }
    }

    fun removeTimelineOverlay(id: String) {
        updateTimeline { t, _ -> t.copy(overlays = t.overlays.filter { it.id != id }) }
    }

    fun removeTimelineClip(id: String) {
        updateTimeline { t, _ -> t.copy(clips = t.clips.filter { it.id != id }) }
    }

    fun updateClip(id: String, noticeMessage: String? = null, transform: (TimelineClip) -> TimelineClip) {
        updateTimeline(noticeMessage) { t, _ -> t.copy(clips = t.clips.map { if (it.id == id) transform(it) else it }) }
    }

    fun bringClipToFront(id: String) {
        updateTimeline { t, _ -> t.copy(clips = bringClipToFront(t.clips, id)) }
    }

    fun sendClipToBack(id: String) {
        updateTimeline { t, _ -> t.copy(clips = sendClipToBack(t.clips, id)) }
    }

    fun moveClipToStart(id: String) {
        updateTimeline { t, pr -> t.copy(clips = t.clips.map { if (it.id == id) moveClip(it, 0.0, pr.durationSec) else it }) }
    }

    fun moveClipToEnd(id: String) {
        updateTimeline { t, pr -> t.copy(clips = t.clips.map { if (it.id == id) moveClip(it, pr.durationSec - (it.endSec - it.startSec), pr.durationSec) else it }) }
    }

    fun splitClipAtPlayhead(id: String) {
        updateTimeline { t, pr ->
            val here = _ui.value.currentFrame.toDouble() / pr.fps
            t.copy(clips = t.clips.flatMap { if (it.id == id) splitClip(it, here) else listOf(it) })
        }
    }

    fun arrangeTimelineToSections() {
        val sections = _ui.value.sections
        if (sections.isEmpty()) { _ui.update { it.copy(notice = "No song sections yet. Import audio first.") }; return }
        updateTimeline { t, pr -> t.copy(clips = arrangeClipsToSections(t.clips, sections, pr.durationSec)) }
    }

    private fun clipBitmapsAt(project: StudioProject, timeSec: Double, maxDim: Int): Map<String, Bitmap> {
        val timeline = ensureTimeline(project.timeline, project.durationSec)
        val pair = activeClipsAt(timeline.clips, timeSec)
        if (pair.current == null && pair.next == null) return emptyMap()
        val out = HashMap<String, Bitmap>()
        for (clip in listOfNotNull(pair.current, pair.next)) {
            val bmp = clipBitmaps[clip.assetRef] ?: if (clip.isVideo) {
                videoSources[clip.assetRef]?.frameAt((clip.sourceStartSec ?: 0.0) + (timeSec - clip.startSec), maxDim)
            } else null
            if (bmp != null) out[clip.assetRef] = bmp
        }
        return out
    }

    fun addClipVideo(uri: Uri) {
        if (_ui.value.export.running) return
        viewModelScope.launch {
            try {
                val app = getApplication<Application>()
                val bytes = app.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: error("Cannot open the selected video.")
                if (bytes.isEmpty()) error("The selected video is empty.")
                val name = displayName(uri) ?: "Video"
                val mime = app.contentResolver.getType(uri) ?: "video/mp4"
                val sha = sha256Hex(bytes)
                val ext = when {
                    mime.contains("webm") -> "webm"
                    mime.contains("3gpp") -> "3gp"
                    mime.contains("quicktime") -> "mov"
                    else -> "mp4"
                }
                val ref = "clips/$sha.$ext"
                val file = File(app.cacheDir, "tonesplat_clip_${sha.take(16)}.$ext").apply {
                    if (!exists() || length() != bytes.size.toLong()) writeBytes(bytes)
                }
                val duration = withContext(Dispatchers.Default) { probeVideo(file) } ?: error("The video could not be decoded on this phone.")
                assetBytes[ref] = bytes
                videoSources[ref]?.release()
                videoSources[ref] = VideoClipSource(ref, file, duration)
                updateTimeline("Added video clip \"${name.take(24)}\" (${"%.1f".format(duration)} s).") { t, pr ->
                    val playheadSec = _ui.value.currentFrame.toDouble() / pr.fps
                    val clip = TimelineClip(
                        id = timelineId("clip"), assetRef = ref, name = name, startSec = 0.0, endSec = 0.0,
                        layer = t.clips.size, transition = TransitionKind.fade, transitionSec = 0.6,
                        opacity = 1.0, scale = 1.0, mediaType = "video", sourceStartSec = 0.0,
                    )
                    val placed = placeClipAt(clip, playheadSec, t.beats, t.snapToBeats, pr.durationSec)
                    val capped = placed.copy(endSec = minOf(placed.endSec, placed.startSec + duration))
                    t.copy(clips = t.clips + capped)
                }
            } catch (e: Exception) {
                _ui.update { it.copy(error = "Video clip import failed: ${e.message ?: e.javaClass.simpleName}") }
            }
        }
    }

    fun arrangeTimelineToBeats() {
        updateTimeline { t, pr -> t.copy(clips = arrangeClipsToBeats(t.clips, t.beats, t.cutMode, pr.durationSec)) }
    }

    fun setTimelineExportPreset(presetId: String) {
        val preset = TIMELINE_EXPORT_PRESETS.firstOrNull { it.id == presetId } ?: return
        val p = _ui.value.project ?: return
        updateTimeline { t, _ -> t.copy(exportPresetId = preset.id) }
        setExportSettings(preset.width, preset.height, p.fps, p.exportSettings.videoBitrate)
    }

    fun setTimelineLengthMode(mode: TimelineLengthMode) {
        updateTimeline { t, _ -> t.copy(lengthMode = mode) }
    }

    fun addClipImage(uri: Uri) {
        if (_ui.value.export.running) return
        viewModelScope.launch {
            try {
                val app = getApplication<Application>()
                val bytes = app.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: error("Cannot open the selected image.")
                if (bytes.isEmpty()) error("The selected image is empty.")
                val name = displayName(uri) ?: "Photo"
                val mime = app.contentResolver.getType(uri) ?: "image/png"
                val sha = sha256Hex(bytes)
                val ext = extensionFor(mime, name, "jpg")
                val ref = "clips/$sha.$ext"
                val bmp = withContext(Dispatchers.Default) { decodeArtwork(bytes, MAX_ARTWORK_DIM) }
                assetBytes[ref] = bytes
                clipBitmaps[ref] = bmp
                updateTimeline("Added photo clip \"${name.take(24)}\" at the playhead.") { t, pr ->
                    val playheadSec = _ui.value.currentFrame.toDouble() / pr.fps
                    val clip = TimelineClip(
                        id = timelineId("clip"), assetRef = ref, name = name, startSec = 0.0, endSec = 0.0,
                        layer = t.clips.size, transition = TransitionKind.fade, transitionSec = 0.6,
                        opacity = 1.0, scale = 1.0, mediaType = "image",
                    )
                    t.copy(clips = t.clips + placeClipAt(clip, playheadSec, t.beats, t.snapToBeats, pr.durationSec))
                }
            } catch (e: Exception) {
                _ui.update { it.copy(error = "Photo clip import failed: ${e.message ?: e.javaClass.simpleName}") }
            }
        }
    }

    // ---------- Deterministic export ----------

    fun exportMp4() {
        val p = _ui.value.project ?: return
        val src = artworkSource
        val maps = derivedBitmaps
        val audioFile = audioInputFile
        if (_ui.value.export.running) return
        if (src == null || maps == null || audioFile == null) { _ui.update { it.copy(export = ExportUiState(error = "Add audio and artwork before exporting.")) }; return }
        if (_ui.value.isPlaying) { stopPlaybackInternal(); _ui.update { it.copy(isPlaying = false) } }
        val app = getApplication<Application>()
        exportJob = viewModelScope.launch {
            _ui.update { it.copy(export = ExportUiState(running = true, progress = ExportProgress("Preparing export", 0, p.frameCount, 0f, 0, 0.0))) }
            try {
                val outDir = File(app.getExternalFilesDir(android.os.Environment.DIRECTORY_MOVIES) ?: app.filesDir, "ToneSplat")
                outDir.mkdirs()
                val stamp = java.text.SimpleDateFormat("yyyyMMdd_HHmmss", java.util.Locale.US).format(java.util.Date())
                val output = File(outDir, "tonesplat_${stamp}.mp4")
                val result = VideoExporter.export(
                    context = app.applicationContext,
                    project = p,
                    audioFile = audioFile,
                    sourceBitmap = src,
                    heightMap = maps.heightMap,
                    normalMap = maps.normalMap,
                    pinMask = maps.pinMask,
                    cameraSnapshot = cameraSnapshotBitmap,
                    outputFile = output,
                    clipBitmaps = clipBitmaps.toMap(),
                    videoSources = videoSources.toMap(),
                ) { progress ->
                    _ui.update { it.copy(export = it.export.copy(running = true, progress = progress)) }
                }
                _ui.update { it.copy(export = ExportUiState(running = false, result = result), notice = result.message) }
            } catch (e: ExportException) {
                _ui.update {
                    it.copy(export = ExportUiState(running = false, error = e.message, errorStage = e.stage.name),
                        error = "Export failed at ${e.stage}: ${e.message}")
                }
            } catch (e: Exception) {
                _ui.update {
                    it.copy(export = ExportUiState(running = false, error = e.message ?: e.javaClass.simpleName, errorStage = "FINALIZE"),
                        error = "Export failed: ${e.message}")
                }
            }
        }
    }

    fun cancelExport() {
        exportJob?.cancel()
        _ui.update { it.copy(export = it.export.copy(running = false, error = "Export cancelled by user. The partial file was not accepted.", errorStage = "CANCELLED")) }
    }

    fun clearExportError() {
        _ui.update { it.copy(export = it.export.copy(error = null, errorStage = null)) }
    }

    /** Copies the finished MP4 into the shared Movies/ToneSplat collection (Android 10+). */
    fun saveExportToDownloads() {
        val result = _ui.value.export.result ?: return
        if (android.os.Build.VERSION.SDK_INT < 29) {
            _ui.update { it.copy(notice = "Direct Downloads save needs Android 10+. Use Share to send the MP4 to Files or another app.") }
            return
        }
        viewModelScope.launch {
            try {
                val app = getApplication<Application>()
                withContext(Dispatchers.IO) {
                    val values = android.content.ContentValues().apply {
                        put(android.provider.MediaStore.Video.Media.DISPLAY_NAME, result.file.name)
                        put(android.provider.MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                        put(android.provider.MediaStore.Video.Media.RELATIVE_PATH, android.os.Environment.DIRECTORY_MOVIES + "/ToneSplat")
                        put(android.provider.MediaStore.Video.Media.IS_PENDING, 1)
                    }
                    val resolver = app.contentResolver
                    val uri = resolver.insert(android.provider.MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values) ?: error("MediaStore insert failed")
                    resolver.openOutputStream(uri)?.use { out -> result.file.inputStream().use { input -> input.copyTo(out) } } ?: error("Cannot open MediaStore output")
                    values.clear()
                    values.put(android.provider.MediaStore.Video.Media.IS_PENDING, 0)
                    resolver.update(uri, values, null, null)
                }
                _ui.update { it.copy(notice = "Saved MP4 to Movies/ToneSplat in shared storage.") }
            } catch (e: Exception) {
                _ui.update { it.copy(error = "Saving to Downloads failed: ${e.message}. Use Share instead.") }
            }
        }
    }

    fun exportLyricsText(uri: Uri, json: Boolean) {
        val p = _ui.value.project ?: return
        viewModelScope.launch {
            try {
                val text = if (json) Lyrics.exportLyricsJson(p.lyricsTrack) else Lyrics.formatLrc(p.lyricsTrack)
                val app = getApplication<Application>()
                withContext(Dispatchers.IO) {
                    app.contentResolver.openOutputStream(uri, "wt")?.use { it.write(text.toByteArray(Charsets.UTF_8)) } ?: error("Cannot open output file.")
                }
                _ui.update { it.copy(notice = "Lyrics exported as ${if (json) "word-level JSON" else "enhanced LRC"}.") }
            } catch (e: Exception) {
                _ui.update { it.copy(lyricsError = "Lyrics export failed: ${e.message}") }
            }
        }
    }

    fun dismissNotice() = _ui.update { it.copy(notice = null) }
    fun dismissError() = _ui.update { it.copy(error = null) }

    private fun displayName(uri: Uri): String? {
        val app = getApplication<Application>()
        var name: String? = null
        app.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0) name = c.getString(idx)
            }
        }
        return name
    }

    private fun extensionFor(mime: String, name: String, fallback: String): String {
        val fromName = name.substringAfterLast('.', "").lowercase().filter { it.isLetterOrDigit() }.take(5)
        if (fromName in listOf("mp3", "wav", "m4a", "aac", "ogg", "opus", "flac", "png", "jpg", "jpeg", "webp")) return fromName
        return when {
            mime.contains("mpeg") || mime.contains("mp3") -> "mp3"
            mime.contains("wav") -> "wav"
            mime.contains("mp4") || mime.contains("m4a") -> "m4a"
            mime.contains("aac") -> "aac"
            mime.contains("ogg") -> "ogg"
            mime.contains("flac") -> "flac"
            mime.contains("jpeg") -> "jpg"
            mime.contains("webp") -> "webp"
            mime.contains("png") -> "png"
            else -> fallback
        }
    }

    override fun onCleared() {
        try { player.stop() } catch (_: Exception) {}
        try { cameraController.shutdown() } catch (_: Exception) {}
        try { previewOverlay.release() } catch (_: Exception) {}
        try { previewTimelineOverlay.release() } catch (_: Exception) {}
        try { videoSources.values.forEach { it.release() } } catch (_: Exception) {}
        super.onCleared()
    }

    // Keep preview holder errors visible in the UI.
    init {
        previewHolder.onError = { msg ->
            viewModelScope.launch(Dispatchers.Main.immediate) { _ui.update { it.copy(error = msg) } }
        }
    }
}
