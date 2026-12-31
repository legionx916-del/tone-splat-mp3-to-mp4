package com.tonesplat.studio.engine

import kotlinx.serialization.json.JsonElement
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

object LayerIds {
    const val IMPASTO = "impasto"
    const val RIPPLES = "ripples"
    const val SPLAT = "splat"
    const val PARTICLES = "particles"
    const val FEEDBACK = "feedback"
    const val CAMERA_WARP = "cameraWarp"
    const val LYRICS = "lyrics"
    const val COLOR_EMISSION = "colorEmission"
}

fun createBaseLayers(): List<LayerDefinition> = listOf(
    LayerDefinition(
        layerId = LayerIds.IMPASTO, kind = EffectKind.impasto, name = "Impasto relief", enabled = true,
        blendMode = BlendMode.NORMAL, bandSource = BandSource.mids, intensity = 0.72,
        pinMaskId = PinMaskId.edgeFocal, flowSpeed = 0.45, seed = 11, exportVisible = true,
        params = jsonParams("strength" to 0.72, "lightAngle" to 0.82, "ridge" to 0.9, "displacement" to 0.017),
    ),
    LayerDefinition(
        layerId = LayerIds.RIPPLES, kind = EffectKind.ripples, name = "Radial ripples", enabled = true,
        blendMode = BlendMode.ADD, bandSource = BandSource.bass, intensity = 0.85,
        pinMaskId = PinMaskId.focal, flowSpeed = 0.62, seed = 3, exportVisible = true,
        params = jsonParams("frequency" to 34.0, "amplitude" to 0.021, "centerX" to 0.5, "centerY" to 0.52, "beatWarp" to 0.55),
    ),
    LayerDefinition(
        layerId = LayerIds.SPLAT, kind = EffectKind.splat, name = "Tone splat shockwaves", enabled = true,
        blendMode = BlendMode.ADD, bandSource = BandSource.transient, intensity = 0.88,
        pinMaskId = PinMaskId.edgeFocal, flowSpeed = 0.8, seed = 19, exportVisible = true,
        params = jsonParams("rings" to 3.0, "width" to 0.075, "amplitude" to 0.028, "glow" to 0.62, "frequency" to 7.5),
    ),
    LayerDefinition(
        layerId = LayerIds.PARTICLES, kind = EffectKind.particles, name = "Edge-gated flecks", enabled = true,
        blendMode = BlendMode.ADD, bandSource = BandSource.highs, intensity = 0.58,
        pinMaskId = PinMaskId.edges, flowSpeed = 0.55, seed = 29, exportVisible = true,
        params = jsonParams("density" to 26.0, "speed" to 0.55, "size" to 0.0036, "edgeGate" to 0.7),
    ),
    LayerDefinition(
        layerId = LayerIds.FEEDBACK, kind = EffectKind.feedback, name = "Feedback trails", enabled = true,
        blendMode = BlendMode.SCREEN, bandSource = BandSource.rms, intensity = 0.52,
        pinMaskId = PinMaskId.none, flowSpeed = 0.3, seed = 5, exportVisible = true,
        params = jsonParams("zoom" to 0.012, "swirl" to 0.09, "decay" to 0.8, "chroma" to 0.1),
    ),
    LayerDefinition(
        layerId = LayerIds.CAMERA_WARP, kind = EffectKind.cameraWarp, name = "Camera warp", enabled = true,
        blendMode = BlendMode.SCREEN, bandSource = BandSource.bass, intensity = 0.45,
        pinMaskId = PinMaskId.focal, flowSpeed = 0.4, seed = 17, exportVisible = true,
        params = jsonParams("warp" to 0.02, "opacity" to 0.9, "mirror" to 1, "feather" to 0.35),
    ),
    LayerDefinition(
        layerId = LayerIds.LYRICS, kind = EffectKind.lyrics, name = "Play-along lyrics", enabled = true,
        blendMode = BlendMode.NORMAL, bandSource = BandSource.transient, intensity = 0.55,
        pinMaskId = PinMaskId.none, flowSpeed = 0.25, seed = 0, exportVisible = true,
        params = jsonParams("style" to "editorial", "opacity" to 0.96, "scale" to 1.0, "highlight" to 0.82),
    ),
    LayerDefinition(
        layerId = LayerIds.COLOR_EMISSION, kind = EffectKind.colorEmission, name = "Colour emission", enabled = true,
        blendMode = BlendMode.ADD, bandSource = BandSource.highs, intensity = 0.6,
        pinMaskId = PinMaskId.none, flowSpeed = 0.18, seed = 7, exportVisible = true,
        params = jsonParams("hueShift" to 0.05, "saturation" to 1.08, "contrast" to 1.06, "glow" to 0.42, "tintR" to 1.0, "tintG" to 0.46, "tintB" to 0.24),
    ),
)

private fun preset(id: String, name: String, edit: (MutableList<LayerDefinition>) -> Unit): StudioPreset {
    val layers = createBaseLayers().toMutableList()
    edit(layers)
    return StudioPreset(id, name, true, layers)
}

private fun MutableList<LayerDefinition>.edit(id: String, block: (LayerDefinition) -> LayerDefinition) {
    val i = indexOfFirst { it.layerId == id }
    require(i >= 0) { "Preset references missing layer $id" }
    this[i] = block(this[i])
}

/** Built-in looks. Switching presets swaps LayerModulation records only; GPU resources stay alive. */
fun createBuiltInPresets(): List<StudioPreset> = listOf(
    preset("ember-bloom", "Ember Bloom") { _ -> },
    preset("ion-splay", "Ion Splay") { layers ->
        layers.edit(LayerIds.RIPPLES) { it.copy(intensity = 0.96, params = it.params + jsonParams("frequency" to 42.0, "amplitude" to 0.026)) }
        layers.edit(LayerIds.SPLAT) { it.copy(intensity = 1.0, params = it.params + jsonParams("glow" to 0.82)) }
        layers.edit(LayerIds.FEEDBACK) { it.copy(intensity = 0.68, params = it.params + jsonParams("swirl" to 0.16, "chroma" to 0.18)) }
        layers.edit(LayerIds.CAMERA_WARP) { it.copy(blendMode = BlendMode.ADD) }
        layers.edit(LayerIds.COLOR_EMISSION) { it.copy(params = it.params + jsonParams("tintR" to 0.2, "tintG" to 0.85, "tintB" to 1.0, "glow" to 0.58)) }
        layers.edit(LayerIds.IMPASTO) { it.copy(params = it.params + jsonParams("strength" to 0.6, "lightAngle" to -0.6)) }
    },
    preset("oil-and-neon", "Oil & Neon") { layers ->
        layers.edit(LayerIds.IMPASTO) { it.copy(intensity = 0.9, bandSource = BandSource.bass, params = it.params + jsonParams("strength" to 0.92)) }
        layers.edit(LayerIds.SPLAT) { it.copy(intensity = 0.68) }
        layers.edit(LayerIds.PARTICLES) { it.copy(intensity = 0.4) }
        layers.edit(LayerIds.LYRICS) { it.copy(params = it.params + jsonParams("style" to "bold")) }
        layers.edit(LayerIds.COLOR_EMISSION) { it.copy(params = it.params + jsonParams("tintR" to 1.0, "tintG" to 0.35, "tintB" to 0.55, "saturation" to 1.16)) }
    },
    preset("quiet-ink", "Quiet Ink") { layers ->
        layers.edit(LayerIds.IMPASTO) { it.copy(intensity = 0.66) }
        layers.edit(LayerIds.RIPPLES) { it.copy(intensity = 0.55, bandSource = BandSource.mids, params = it.params + jsonParams("amplitude" to 0.013)) }
        layers.edit(LayerIds.SPLAT) { it.copy(intensity = 0.52) }
        layers.edit(LayerIds.PARTICLES) { it.copy(intensity = 0.26) }
        layers.edit(LayerIds.FEEDBACK) { it.copy(intensity = 0.36, params = it.params + jsonParams("decay" to 0.7)) }
        layers.edit(LayerIds.LYRICS) { it.copy(params = it.params + jsonParams("style" to "minimal")) }
        layers.edit(LayerIds.COLOR_EMISSION) { it.copy(params = it.params + jsonParams("tintR" to 0.86, "tintG" to 0.88, "tintB" to 1.0, "glow" to 0.24, "saturation" to 0.94)) }
    },
    preset("solar-riot", "Solar Riot") { layers ->
        layers.edit(LayerIds.IMPASTO) { it.copy(intensity = 0.84) }
        layers.edit(LayerIds.RIPPLES) { it.copy(intensity = 1.0, bandSource = BandSource.transient, params = it.params + jsonParams("frequency" to 28.0)) }
        layers.edit(LayerIds.SPLAT) { it.copy(intensity = 0.96, bandSource = BandSource.bass) }
        layers.edit(LayerIds.PARTICLES) { it.copy(intensity = 0.86, bandSource = BandSource.transient) }
        layers.edit(LayerIds.CAMERA_WARP) { it.copy(blendMode = BlendMode.MASKED) }
        layers.edit(LayerIds.COLOR_EMISSION) { it.copy(params = it.params + jsonParams("tintR" to 1.0, "tintG" to 0.7, "tintB" to 0.12, "glow" to 0.62, "hueShift" to 0.1)) }
    },
)

fun nowIso(): String {
    val fmt = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US)
    fmt.timeZone = TimeZone.getTimeZone("UTC")
    return fmt.format(Date())
}

fun aspectFromResolution(width: Int, height: Int): String = when {
    width == height -> "1:1"
    width > height -> "16:9"
    height.toDouble() / width > 1.5 -> "9:16"
    else -> "4:3"
}

data class NewProjectInput(
    val title: String = "Untitled Tone-Splat",
    val fps: Int,
    val sampleRate: Int,
    val audioDurationSec: Double,
    val frameCount: Int = totalFrames(audioDurationSec, fps),
    val resolution: Resolution = Resolution(1920, 1080),
    val sourceArtworkRef: String,
    val sourceArtworkSha256: String,
    val derivedAssets: DerivedAssetRefs,
    val audioSidecarRef: String,
    val audioSha256: String,
    val audioMime: String,
    val artworkMime: String,
    val cameraSnapshotRef: String? = null,
    val seed: Int = 1337,
)

fun createStudioProject(input: NewProjectInput): StudioProject {
    require(input.fps > 0 && input.sampleRate > 0 && input.frameCount > 0)
    val presets = createBuiltInPresets()
    val now = nowIso()
    return StudioProject(
        title = input.title.ifBlank { "Untitled Tone-Splat" },
        fps = input.fps,
        sampleRate = input.sampleRate,
        frameCount = input.frameCount,
        durationSec = input.frameCount.toDouble() / input.fps,
        frameIndex = 0,
        ptsUs = 0L,
        resolution = input.resolution,
        aspectRatio = aspectFromResolution(input.resolution.width, input.resolution.height),
        seed = input.seed,
        sourceArtworkRef = input.sourceArtworkRef,
        sourceArtworkSha256 = input.sourceArtworkSha256,
        derivedAssets = input.derivedAssets,
        audioSidecarRef = input.audioSidecarRef,
        audioSha256 = input.audioSha256,
        audioMime = input.audioMime,
        artworkMime = input.artworkMime,
        cameraSnapshotRef = input.cameraSnapshotRef,
        layers = createBaseLayers(),
        lyricsTrack = LyricsTrack(styleId = "editorial"),
        presets = presets,
        activePresetId = presets.first().id,
        exportSettings = ExportSettings(width = input.resolution.width, height = input.resolution.height),
        timeline = defaultTimeline(input.frameCount.toDouble() / input.fps),
        createdAt = now,
        updatedAt = now,
    )
}

fun StudioProject.withPlayhead(frameIndex: Int): StudioProject {
    val clamped = frameIndex.coerceIn(0, frameCount - 1)
    return copy(frameIndex = clamped, ptsUs = ptsUs(clamped, fps))
}

/** Switch preset without touching assets, lyrics, timing, or renderer objects. */
fun StudioProject.applyPreset(presetId: String): StudioProject {
    val preset = presets.firstOrNull { it.id == presetId } ?: error("Preset not found: $presetId")
    val newLayers = preset.layers.map { it.copy(params = it.params.toMap()) }
    val style = newLayers.firstOrNull { it.kind == EffectKind.lyrics }?.text("style", lyricsTrack.styleId) ?: lyricsTrack.styleId
    return copy(activePresetId = preset.id, layers = newLayers, lyricsTrack = lyricsTrack.copy(styleId = style), updatedAt = nowIso())
}

fun StudioProject.savePreset(id: String, name: String): StudioProject {
    val newPreset = StudioPreset(id, name, false, layers.map { it.copy(params = it.params.toMap()) })
    val updated = presets.toMutableList()
    val idx = updated.indexOfFirst { it.id == id }
    if (idx >= 0) updated[idx] = newPreset else updated.add(newPreset)
    return copy(presets = updated, activePresetId = id, updatedAt = nowIso())
}

fun StudioProject.updateLayer(layerId: String, transform: (LayerDefinition) -> LayerDefinition): StudioProject {
    val idx = layers.indexOfFirst { it.layerId == layerId }
    require(idx >= 0) { "Layer not found: $layerId" }
    val updated = layers.toMutableList()
    val next = transform(layers[idx])
    updated[idx] = next
    val style = if (next.kind == EffectKind.lyrics) next.text("style", lyricsTrack.styleId) else lyricsTrack.styleId
    return copy(layers = updated, lyricsTrack = lyricsTrack.copy(styleId = style), updatedAt = nowIso())
}

fun StudioProject.updateLayerParams(layerId: String, params: Map<String, JsonElement>): StudioProject =
    updateLayer(layerId) { it.copy(params = it.params + params) }

fun StudioProject.updateExportSettings(settings: ExportSettings): StudioProject = copy(
    resolution = Resolution(settings.width, settings.height),
    aspectRatio = aspectFromResolution(settings.width, settings.height),
    exportSettings = settings,
    updatedAt = nowIso(),
)
