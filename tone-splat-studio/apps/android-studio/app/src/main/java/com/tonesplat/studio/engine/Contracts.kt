package com.tonesplat.studio.engine

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import java.security.MessageDigest
import kotlin.math.ceil
import kotlin.math.max

const val PROJECT_FORMAT = "studio-project.v1"

val StudioJson: Json = Json {
    encodeDefaults = true
    ignoreUnknownKeys = false
    prettyPrint = true
    prettyPrintIndent = "  "
}

@Serializable
enum class BlendMode { NORMAL, ADD, SCREEN, MASKED }

@Serializable
enum class BandSource { bass, mids, highs, rms, transient, beatPhase }

@Serializable
enum class PinMaskId { none, edges, focal, edgeFocal, border }

@Serializable
enum class EffectKind { impasto, ripples, splat, particles, feedback, cameraWarp, lyrics, colorEmission }

/** One modulation record drives every effect. No effect reads a clock or envelope directly. */
@Serializable
data class LayerModulation(
    val layerId: String,
    val blendMode: BlendMode,
    val bandSource: BandSource,
    val intensity: Double,
    val pinMaskId: PinMaskId,
    val flowSpeed: Double,
    val seed: Int,
    val exportVisible: Boolean,
)

@Serializable
data class LayerDefinition(
    val layerId: String,
    val kind: EffectKind,
    val name: String,
    val enabled: Boolean,
    val blendMode: BlendMode,
    val bandSource: BandSource,
    val intensity: Double,
    val pinMaskId: PinMaskId,
    val flowSpeed: Double,
    val seed: Int,
    val exportVisible: Boolean,
    val params: Map<String, JsonElement> = emptyMap(),
) {
    fun modulation(): LayerModulation =
        LayerModulation(layerId, blendMode, bandSource, intensity, pinMaskId, flowSpeed, seed, exportVisible)
}

/** Frozen audio feature contract. One record per video frame. */
@Serializable
data class AudioFeatureFrame(
    val timeSec: Double,
    val frameIndex: Int,
    val bass: Double,
    val mids: Double,
    val highs: Double,
    val rms: Double,
    val transient: Double,
    val beatPhase: Double,
    val activeWordIndex: Int,
)

@Serializable
data class AudioAnalysis(
    val frames: List<AudioFeatureFrame>,
    val bpm: Double,
    val frameCount: Int,
    val durationSec: Double,
    val fps: Int,
    val sampleRate: Int,
)

@Serializable
data class LyricWord(
    val index: Int,
    val text: String,
    val startMs: Double,
    val endMs: Double,
    val confidence: Double,
)

@Serializable
data class LyricEvent(
    val id: String,
    val startMs: Double,
    val endMs: Double,
    val text: String,
    val words: List<LyricWord>,
)

@Serializable
data class LyricsTrack(
    val enabled: Boolean = true,
    val offsetMs: Double = 0.0,
    val styleId: String = "editorial",
    val exportVisible: Boolean = true,
    val events: List<LyricEvent> = emptyList(),
)

@Serializable
data class Resolution(val width: Int, val height: Int)

@Serializable
data class DerivedAssetRefs(val heightMapRef: String, val normalMapRef: String, val pinMaskRef: String)

@Serializable
data class StudioPreset(val id: String, val name: String, val builtIn: Boolean, val layers: List<LayerDefinition>)

@Serializable
data class ExportSettings(
    val width: Int = 1920,
    val height: Int = 1080,
    val videoBitrate: Int = 12_000_000,
    val audioBitrate: Int = 192_000,
    val keyFrameIntervalSec: Double = 2.0,
)

/** Contents of studio-project.v1.json. Asset refs are relative paths inside a .tsplat bundle. */
@Serializable
data class StudioProject(
    val format: String = PROJECT_FORMAT,
    val title: String,
    val fps: Int,
    val sampleRate: Int,
    val frameCount: Int,
    val durationSec: Double,
    val frameIndex: Int,
    val ptsUs: Long,
    val resolution: Resolution,
    val aspectRatio: String,
    val seed: Int,
    val sourceArtworkRef: String,
    val sourceArtworkSha256: String,
    val derivedAssets: DerivedAssetRefs,
    val audioSidecarRef: String,
    val audioSha256: String,
    val audioMime: String,
    val artworkMime: String,
    val cameraSnapshotRef: String? = null,
    val layers: List<LayerDefinition>,
    val lyricsTrack: LyricsTrack,
    val presets: List<StudioPreset>,
    val activePresetId: String,
    val exportSettings: ExportSettings,
    /** Shared song timeline (clips, stacked beat effects, overlays, beats). Null in older bundles. */
    val timeline: TimelineState? = null,
    val createdAt: String,
    val updatedAt: String,
)

data class ValidationResult(val ok: Boolean, val errors: List<String>)

fun sha256Hex(bytes: ByteArray): String =
    MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

/** 180 s at 60 fps -> exactly 10,800 frames. */
fun totalFrames(durationSec: Double, fps: Int): Int {
    if (!durationSec.isFinite() || durationSec <= 0.0) return 1
    require(fps > 0) { "fps must be a positive integer, got $fps" }
    return max(1, ceil(durationSec * fps - 1e-9).toInt())
}

/** Integer division, never float time. */
fun ptsUs(frameIndex: Int, fps: Int): Long {
    require(frameIndex >= 0) { "frameIndex must be non-negative, got $frameIndex" }
    require(fps > 0) { "fps must be positive, got $fps" }
    return frameIndex.toLong() * 1_000_000L / fps.toLong()
}

fun frameDurationUs(frameIndex: Int, fps: Int): Long =
    max(1L, ptsUs(frameIndex + 1, fps) - ptsUs(frameIndex, fps))

data class TimestampAudit(
    val ok: Boolean,
    val submittedFrameCount: Int,
    val muxedFrameCount: Int?,
    val mismatches: List<PtsMismatch>,
    val message: String,
)

data class PtsMismatch(val frameIndex: Int, val submittedPtsUs: Long, val muxedPtsUs: Long)

fun auditFrameTimestamps(submitted: List<Long>, muxed: List<Long>?): TimestampAudit {
    if (muxed == null) {
        return TimestampAudit(false, submitted.size, null, emptyList(), "The muxed track could not be read back for timestamp verification.")
    }
    val mismatches = ArrayList<PtsMismatch>()
    val count = minOf(submitted.size, muxed.size)
    for (i in 0 until count) {
        if (submitted[i] != muxed[i]) mismatches.add(PtsMismatch(i, submitted[i], muxed[i]))
    }
    val ok = submitted.size == muxed.size && mismatches.isEmpty()
    val message = if (ok) {
        "All ${submitted.size} frames kept their submitted PTS."
    } else {
        "A/V timestamp audit failed: submitted ${submitted.size}, muxed ${muxed.size}, ${mismatches.size} mismatched PTS values."
    }
    return TimestampAudit(ok, submitted.size, muxed.size, mismatches, message)
}

// ---- Modulation contract ----

val PIN_MASK_CODES: Map<PinMaskId, Int> = mapOf(
    PinMaskId.none to 0, PinMaskId.edges to 1, PinMaskId.focal to 2, PinMaskId.edgeFocal to 3, PinMaskId.border to 4,
)
val BLEND_MODE_CODES: Map<BlendMode, Int> = mapOf(
    BlendMode.NORMAL to 0, BlendMode.ADD to 1, BlendMode.SCREEN to 2, BlendMode.MASKED to 3,
)
val BLEND_LIGHT_WEIGHT: Map<BlendMode, Double> = mapOf(
    BlendMode.NORMAL to 0.6, BlendMode.ADD to 1.0, BlendMode.SCREEN to 0.8, BlendMode.MASKED to 0.65,
)

fun clamp01(v: Double): Double = when {
    !v.isFinite() -> 0.0
    v < 0.0 -> 0.0
    v > 1.0 -> 1.0
    else -> v
}

fun sampleBandSource(frame: AudioFeatureFrame, source: BandSource): Double = clamp01(
    when (source) {
        BandSource.bass -> frame.bass
        BandSource.mids -> frame.mids
        BandSource.highs -> frame.highs
        BandSource.rms -> frame.rms
        BandSource.transient -> frame.transient
        BandSource.beatPhase -> frame.beatPhase
    }
)

data class ResolvedModulation(
    val layerId: String,
    val blendModeCode: Int,
    val blendWeight: Double,
    val bandSource: BandSource,
    val bandValue: Double,
    val drive: Double,
    val active: Boolean,
    val flowSpeed: Double,
    val seed: Int,
    val pinMaskCode: Int,
)

/** Resolve one LayerModulation against one AudioFeatureFrame. Exported=true applies exportVisible. */
fun resolveLayerModulation(layer: LayerDefinition, frame: AudioFeatureFrame, exported: Boolean): ResolvedModulation {
    val blendWeight = BLEND_LIGHT_WEIGHT[layer.blendMode] ?: 1.0
    val active = layer.enabled && (!exported || layer.exportVisible)
    val bandValue = sampleBandSource(frame, layer.bandSource)
    val drive = if (active) clamp01(layer.intensity) * bandValue * blendWeight else 0.0
    return ResolvedModulation(
        layerId = layer.layerId,
        blendModeCode = BLEND_MODE_CODES[layer.blendMode] ?: 0,
        blendWeight = blendWeight,
        bandSource = layer.bandSource,
        bandValue = bandValue,
        drive = drive,
        active = active,
        flowSpeed = layer.flowSpeed,
        seed = layer.seed,
        pinMaskCode = PIN_MASK_CODES[layer.pinMaskId] ?: 0,
    )
}

// ---- Typed parameter helpers ----

fun LayerDefinition.number(key: String, fallback: Double): Double =
    (params[key] as? JsonPrimitive)?.doubleOrNull ?: fallback

fun LayerDefinition.intNumber(key: String, fallback: Int): Int =
    (params[key] as? JsonPrimitive)?.intOrNull ?: fallback

fun LayerDefinition.text(key: String, fallback: String): String =
    (params[key] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: fallback

fun LayerDefinition.flag(key: String, fallback: Boolean): Boolean =
    (params[key] as? JsonPrimitive)?.booleanOrNull ?: fallback

fun jsonParams(vararg pairs: Pair<String, Any>): Map<String, JsonElement> =
    pairs.associate { (k, v) ->
        k to when (v) {
            is Boolean -> JsonPrimitive(v)
            is Int -> JsonPrimitive(v)
            is Number -> JsonPrimitive(v.toDouble())
            else -> JsonPrimitive(v.toString())
        }
    }

fun layerById(project: StudioProject, kind: EffectKind): LayerDefinition =
    project.layers.firstOrNull { it.kind == kind } ?: error("Project has no $kind layer")

fun StudioProject.toJson(): String = StudioJson.encodeToString(this)

fun parseProjectJson(text: String): StudioProject {
    val project = StudioJson.decodeFromString<StudioProject>(text)
    validateProject(project).let { result ->
        if (!result.ok) error("Invalid $PROJECT_FORMAT:\n" + result.errors.joinToString("\n"))
    }
    return project
}

fun validateProject(p: StudioProject): ValidationResult {
    val errors = ArrayList<String>()
    if (p.format != PROJECT_FORMAT) errors.add("format must be \"$PROJECT_FORMAT\"")
    if (p.fps <= 0) errors.add("fps must be a positive integer")
    if (p.sampleRate <= 0) errors.add("sampleRate must be a positive integer")
    if (p.frameCount <= 0) errors.add("frameCount must be a positive integer")
    if (p.frameIndex < 0 || p.frameIndex >= p.frameCount) errors.add("frameIndex must be in 0 until frameCount")
    if (p.fps > 0 && p.frameIndex >= 0 && p.ptsUs != ptsUs(p.frameIndex, p.fps)) errors.add("ptsUs must equal frameIndex * 1_000_000 / fps")
    if (p.fps > 0 && kotlin.math.abs(p.durationSec - p.frameCount.toDouble() / p.fps) > 1e-6) errors.add("durationSec must equal frameCount / fps")
    val hashRe = Regex("^[a-f0-9]{64}$")
    if (!hashRe.matches(p.sourceArtworkSha256)) errors.add("sourceArtworkSha256 must be a 64-character lowercase SHA-256")
    if (!hashRe.matches(p.audioSha256)) errors.add("audioSha256 must be a 64-character lowercase SHA-256")
    if (p.sourceArtworkRef.isBlank() || p.audioSidecarRef.isBlank()) errors.add("asset refs are required")
    if (p.derivedAssets.heightMapRef.isBlank() || p.derivedAssets.normalMapRef.isBlank() || p.derivedAssets.pinMaskRef.isBlank()) errors.add("derived asset refs are required")
    if (p.layers.size != EffectKind.entries.size) errors.add("layers must include one layer for every effect kind")
    val kinds = p.layers.map { it.kind }.toSet()
    for (kind in EffectKind.entries) if (kind !in kinds) errors.add("layers must include one $kind effect")
    if (p.layers.map { it.layerId }.toSet().size != p.layers.size) errors.add("layerId values must be unique")
    for (layer in p.layers) {
        if (layer.intensity < 0.0 || layer.intensity > 1.0) errors.add("layer ${layer.layerId}: intensity must be 0..1")
        if (!layer.flowSpeed.isFinite()) errors.add("layer ${layer.layerId}: flowSpeed must be finite")
    }
    if (p.presets.isEmpty()) errors.add("presets must not be empty")
    if (p.presets.none { it.id == p.activePresetId }) errors.add("activePresetId must reference a saved preset")
    if (p.resolution.width <= 0 || p.resolution.height <= 0) errors.add("resolution must be positive")
    if (p.exportSettings.width <= 0 || p.exportSettings.height <= 0) errors.add("export resolution must be positive")
    return ValidationResult(errors.isEmpty(), errors)
}
