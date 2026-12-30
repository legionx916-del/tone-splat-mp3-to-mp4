package com.tonesplat.studio.engine

import kotlinx.serialization.Serializable
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min

/**
 * Android twin of the shared timeline model: clips, stackable effects, beat markers,
 * cut/length modes, and export presets. Pure Kotlin, no Android dependencies, so the
 * same names and math can run in unit tests and mirror the web timeline one-to-one.
 *
 * The canonical GLSL shader is shared, so Android gets the visual effects through the
 * same shader once uniforms exist there. Android renderer uniform wiring is NOT YET
 * connected: StudioRenderer.drawFrame currently takes only StudioProject +
 * AudioFeatureFrame, and feeding it resolved timeline effects needs a signature change
 * plus caller updates in UI/export code. Until that lands, [resolveEffectsAtTime]
 * output is the contract the renderer will consume (one drive value per effect kind),
 * and nothing here claims the effects are visible on Android yet.
 */

// ---- Clips ----

@Serializable
enum class ClipKind { photo, video, artwork, camera }

@Serializable
enum class ClipTransition { cut, crossfade, dipToBlack, zoomPunch, glitchCut }

/**
 * One placed clip on the timeline. Photos are placed pause-to-place: playback pauses,
 * the user drops a photo at the playhead ([startSec]), and it holds for [durationSec]
 * (usually snapped to the next beat/bar by [arrangeClipsToBeats]) before the next clip.
 */
@Serializable
data class TimelineClip(
    val clipId: String,
    val kind: ClipKind,
    val sourceRef: String,
    val startSec: Double,
    val durationSec: Double,
    val trimStartSec: Double = 0.0,
    val transitionIn: ClipTransition = ClipTransition.crossfade,
    val transitionDurationSec: Double = 0.25,
    val scale: Double = 1.0,
    val offsetX: Double = 0.0,
    val offsetY: Double = 0.0,
) {
    val endSec: Double get() = startSec + durationSec
}

// ---- Stackable effects ----

/**
 * Every stackable timeline effect. Each instance in a stack carries its own beat
 * envelope decay, so stacked effects each do their own thing inside the beat instead
 * of all pulsing in lockstep.
 */
@Serializable
enum class TimelineEffectKind {
    liquidMirror,
    drizzleRain,
    bubbles,
    beatPulse,
    shake,
    glitch,
    grain,
    vignette,
    lightLeak,
    sparkles,
    kaleidoscope,
    neon,
    splatBurst,
    blurSharpen,
    grade,
}

@Serializable
enum class ColorGrade { none, warm, cool, vivid, mono, vintage, tealOrange, pastel }

/**
 * One effect in the stack. [intensity] is the steady amount; on each beat the effect
 * additionally surges by [beatSensitivity] times its own envelope
 * `exp(-secondsSinceBeat * beatDecay)`, so a fast-decay glitch snaps and dies while a
 * slow-decay light leak breathes across the whole beat.
 *
 * [params] holds kind-specific numbers (drizzle density/speed, bubble count/size,
 * kaleidoscope segments, blur radius sign, ...). [grade] only applies to
 * [TimelineEffectKind.grade].
 */
@Serializable
data class TimelineEffect(
    val effectId: String,
    val kind: TimelineEffectKind,
    val enabled: Boolean = true,
    val intensity: Double = 0.5,
    val beatSensitivity: Double = 0.5,
    val beatDecay: Double = 6.0,
    val startSec: Double = 0.0,
    val durationSec: Double = -1.0, // -1 = active for the whole timeline
    val seed: Int = 0,
    val grade: ColorGrade = ColorGrade.none,
    val params: Map<String, Double> = emptyMap(),
) {
    fun isActiveAt(timeSec: Double): Boolean =
        enabled && timeSec >= startSec && (durationSec < 0.0 || timeSec < startSec + durationSec)

    fun param(key: String, fallback: Double): Double = params[key]?.takeIf { it.isFinite() } ?: fallback
}

/** Sensible per-kind defaults: fast decay for hits, slow decay for atmosphere. */
fun defaultTimelineEffect(kind: TimelineEffectKind, effectId: String = kind.name): TimelineEffect =
    when (kind) {
        // Default on: the liquid surface the whole timeline sits under. Slow decay so
        // the height field breathes across the beat instead of snapping per hit.
        TimelineEffectKind.liquidMirror -> TimelineEffect(
            effectId, kind, intensity = 0.55, beatSensitivity = 0.65, beatDecay = 2.2,
            params = mapOf("refraction" to 0.5, "caustics" to 0.45, "specular" to 0.5, "flowWarp" to 0.4),
        )
        TimelineEffectKind.drizzleRain -> TimelineEffect(
            effectId, kind, intensity = 0.45, beatSensitivity = 0.6, beatDecay = 3.0,
            params = mapOf("density" to 0.6, "speed" to 0.5, "dropSize" to 0.5, "slant" to 0.15),
        )
        TimelineEffectKind.bubbles -> TimelineEffect(
            effectId, kind, intensity = 0.5, beatSensitivity = 0.7, beatDecay = 4.0,
            params = mapOf("count" to 0.5, "size" to 0.5, "riseSpeed" to 0.45, "wobble" to 0.5),
        )
        TimelineEffectKind.beatPulse -> TimelineEffect(effectId, kind, intensity = 0.35, beatSensitivity = 1.0, beatDecay = 9.0)
        TimelineEffectKind.shake -> TimelineEffect(effectId, kind, intensity = 0.0, beatSensitivity = 0.8, beatDecay = 14.0)
        TimelineEffectKind.glitch -> TimelineEffect(effectId, kind, intensity = 0.0, beatSensitivity = 0.9, beatDecay = 18.0)
        TimelineEffectKind.grain -> TimelineEffect(effectId, kind, intensity = 0.25, beatSensitivity = 0.25, beatDecay = 5.0)
        TimelineEffectKind.vignette -> TimelineEffect(effectId, kind, intensity = 0.4, beatSensitivity = 0.2, beatDecay = 2.5)
        TimelineEffectKind.lightLeak -> TimelineEffect(effectId, kind, intensity = 0.3, beatSensitivity = 0.5, beatDecay = 1.8)
        TimelineEffectKind.sparkles -> TimelineEffect(effectId, kind, intensity = 0.35, beatSensitivity = 0.8, beatDecay = 7.0)
        TimelineEffectKind.kaleidoscope -> TimelineEffect(
            effectId, kind, intensity = 0.0, beatSensitivity = 0.4, beatDecay = 3.5,
            params = mapOf("segments" to 6.0),
        )
        TimelineEffectKind.neon -> TimelineEffect(effectId, kind, intensity = 0.3, beatSensitivity = 0.6, beatDecay = 6.0)
        TimelineEffectKind.splatBurst -> TimelineEffect(effectId, kind, intensity = 0.0, beatSensitivity = 1.0, beatDecay = 8.0)
        TimelineEffectKind.blurSharpen -> TimelineEffect(
            effectId, kind, intensity = 0.0, beatSensitivity = 0.5, beatDecay = 10.0,
            params = mapOf("amount" to 0.0), // negative = blur, positive = sharpen
        )
        TimelineEffectKind.grade -> TimelineEffect(effectId, kind, intensity = 0.7, beatSensitivity = 0.0, beatDecay = 1.0)
    }

/** The full default stack, in draw order (atmosphere first, grade last). */
fun defaultEffectStack(): List<TimelineEffect> = listOf(
    TimelineEffectKind.liquidMirror,
    TimelineEffectKind.drizzleRain,
    TimelineEffectKind.bubbles,
    TimelineEffectKind.kaleidoscope,
    TimelineEffectKind.blurSharpen,
    TimelineEffectKind.neon,
    TimelineEffectKind.sparkles,
    TimelineEffectKind.splatBurst,
    TimelineEffectKind.lightLeak,
    TimelineEffectKind.beatPulse,
    TimelineEffectKind.shake,
    TimelineEffectKind.glitch,
    TimelineEffectKind.grain,
    TimelineEffectKind.vignette,
    TimelineEffectKind.grade,
).map { defaultTimelineEffect(it) }

// ---- Beats, sections, cut/length modes ----

@Serializable
data class BeatMarker(
    val timeSec: Double,
    val strength: Double = 1.0,
    val beatInBar: Int = 0,
    val barIndex: Int = 0,
) {
    val isDownbeat: Boolean get() = beatInBar == 0
}

/** A song section (intro/verse/chorus/...) with normalized energy 0..1. */
@Serializable
data class TimelineSection(
    val label: String,
    val startSec: Double,
    val endSec: Double,
    val energy: Double,
)

@Serializable
enum class CutMode { everyBeat, everyTwoBeats, everyBar, everyTwoBars, halfBeat, manual }

@Serializable
enum class LengthMode { fullSong, fifteenSeconds, thirtySeconds, sixtySeconds, custom }

fun lengthModeSeconds(mode: LengthMode, songDurationSec: Double, customSec: Double = 30.0): Double =
    when (mode) {
        LengthMode.fullSong -> max(0.0, songDurationSec)
        LengthMode.fifteenSeconds -> min(15.0, max(0.0, songDurationSec))
        LengthMode.thirtySeconds -> min(30.0, max(0.0, songDurationSec))
        LengthMode.sixtySeconds -> min(60.0, max(0.0, songDurationSec))
        LengthMode.custom -> min(max(0.0, customSec), max(0.0, songDurationSec))
    }

// ---- Export presets ----

@Serializable
enum class ExportPreset(
    val label: String,
    val aspectRatio: String,
    val width: Int,
    val height: Int,
) {
    vertical9x16("Vertical 9:16", "9:16", 1080, 1920),
    wide16x9("Wide 16:9", "16:9", 1920, 1080),
    square1x1("Square 1:1", "1:1", 1080, 1080),
    portrait4x5("Portrait 4:5", "4:5", 1080, 1350),
}

// ---- Timeline ----

@Serializable
data class Timeline(
    val clips: List<TimelineClip> = emptyList(),
    val effects: List<TimelineEffect> = defaultEffectStack(),
    val beatMarkers: List<BeatMarker> = emptyList(),
    val sections: List<TimelineSection> = emptyList(),
    val cutMode: CutMode = CutMode.everyBeat,
    val lengthMode: LengthMode = LengthMode.fullSong,
    val exportPreset: ExportPreset = ExportPreset.vertical9x16,
    val durationSec: Double = 0.0,
)

fun sectionEnergyAt(timeline: Timeline, timeSec: Double): Double {
    val section = timeline.sections.firstOrNull { timeSec >= it.startSec && timeSec < it.endSec }
        ?: timeline.sections.lastOrNull { timeSec >= it.endSec }
        ?: return 0.5
    return clamp01(section.energy)
}

/**
 * Beat envelope for one effect at [timeSec]: sharp attack on the most recent beat,
 * exponential release at the effect's own [TimelineEffect.beatDecay] rate. Downbeats
 * hit at full marker strength; off-beats are scaled down so bars breathe.
 */
fun beatEnvelopeAt(timeline: Timeline, effect: TimelineEffect, timeSec: Double): Double {
    val beat = timeline.beatMarkers.lastOrNull { it.timeSec <= timeSec } ?: return 0.0
    val sinceBeat = timeSec - beat.timeSec
    val accent = clamp01(beat.strength) * if (beat.isDownbeat) 1.0 else 0.75
    return clamp01(accent * exp(-sinceBeat * max(0.0, effect.beatDecay)))
}

data class ResolvedTimelineEffect(
    val effectId: String,
    val kind: TimelineEffectKind,
    val drive: Double,
    val beatEnvelope: Double,
    val sectionEnergy: Double,
    val seed: Int,
    val grade: ColorGrade,
    val params: Map<String, Double>,
)

/**
 * Resolve the whole stack at [timeSec]. Drive = steady intensity plus the effect's
 * own beat surge, scaled by section energy so choruses hit harder than verses:
 * `drive = clamp01((intensity + beatSensitivity * envelope) * (0.55 + 0.45 * energy))`.
 * Inactive/disabled effects resolve to drive 0 rather than disappearing, so the
 * renderer uniform set stays stable frame to frame.
 */
fun resolveEffectsAtTime(timeline: Timeline, timeSec: Double): List<ResolvedTimelineEffect> {
    val energy = sectionEnergyAt(timeline, timeSec)
    val energyScale = 0.55 + 0.45 * energy
    return timeline.effects.map { effect ->
        val envelope = if (effect.isActiveAt(timeSec)) beatEnvelopeAt(timeline, effect, timeSec) else 0.0
        val drive = if (effect.isActiveAt(timeSec)) {
            clamp01((clamp01(effect.intensity) + clamp01(effect.beatSensitivity) * envelope) * energyScale)
        } else {
            0.0
        }
        ResolvedTimelineEffect(
            effectId = effect.effectId,
            kind = effect.kind,
            drive = drive,
            beatEnvelope = envelope,
            sectionEnergy = energy,
            seed = effect.seed,
            grade = effect.grade,
            params = effect.params,
        )
    }
}

// ---- Active clip + transition ----

data class ActiveClip(
    val clip: TimelineClip,
    val index: Int,
    val localTimeSec: Double,
    val progress: Double,
    val previousClip: TimelineClip?,
    /** 0 = still fully on [previousClip], 1 = fully on [clip]; 1 when there is no transition. */
    val transitionProgress: Double,
)

/** The clip showing at [timeSec], or null before the first clip / in a gap / past the end. */
fun activeClipAtTime(timeline: Timeline, timeSec: Double): ActiveClip? {
    val sorted = timeline.clips.sortedBy { it.startSec }
    val index = sorted.indexOfFirst { timeSec >= it.startSec && timeSec < it.endSec }
    if (index < 0) return null
    val clip = sorted[index]
    val local = timeSec - clip.startSec
    val previous = sorted.getOrNull(index - 1)?.takeIf { abs(it.endSec - clip.startSec) < 1e-6 }
    val transitionProgress = when {
        previous == null || clip.transitionIn == ClipTransition.cut -> 1.0
        clip.transitionDurationSec <= 0.0 -> 1.0
        else -> clamp01(local / clip.transitionDurationSec)
    }
    return ActiveClip(
        clip = clip,
        index = index,
        localTimeSec = local,
        progress = if (clip.durationSec > 0.0) clamp01(local / clip.durationSec) else 1.0,
        previousClip = if (transitionProgress < 1.0) previous else null,
        transitionProgress = transitionProgress,
    )
}

// ---- Beat snapping + arranging ----

/** Snap [timeSec] to the nearest beat marker within [toleranceSec]; unchanged if none is close. */
fun snapToBeat(timeSec: Double, beatMarkers: List<BeatMarker>, toleranceSec: Double = 0.18): Double {
    val nearest = beatMarkers.minByOrNull { abs(it.timeSec - timeSec) } ?: return timeSec
    return if (abs(nearest.timeSec - timeSec) <= toleranceSec) nearest.timeSec else timeSec
}

private fun cutStepBeats(mode: CutMode, beatsPerBar: Int): Int = when (mode) {
    CutMode.everyBeat -> 1
    CutMode.everyTwoBeats -> 2
    CutMode.everyBar -> max(1, beatsPerBar)
    CutMode.everyTwoBars -> max(1, beatsPerBar) * 2
    CutMode.halfBeat -> 1 // half-beat cuts subdivide the interval below
    CutMode.manual -> 0
}

/**
 * Lay clips end-to-end on beat boundaries starting at [startSec]. Each clip lasts
 * until the next cut point for [cutMode]; when markers run out, the last known beat
 * interval is extrapolated so late clips still land on the grid. Manual mode returns
 * the clips untouched. Clip order and identity are preserved; only start/duration move.
 */
fun arrangeClipsToBeats(
    clips: List<TimelineClip>,
    beatMarkers: List<BeatMarker>,
    cutMode: CutMode,
    startSec: Double = 0.0,
    beatsPerBar: Int = 4,
): List<TimelineClip> {
    if (clips.isEmpty() || cutMode == CutMode.manual) return clips
    val markers = beatMarkers.filter { it.timeSec >= startSec - 1e-9 }.sortedBy { it.timeSec }
    if (markers.isEmpty()) return clips

    val step = cutStepBeats(cutMode, beatsPerBar)
    val fallbackInterval = if (markers.size >= 2) {
        val intervals = markers.zipWithNext { a, b -> b.timeSec - a.timeSec }.filter { it > 0.0 }
        if (intervals.isEmpty()) 0.5 else intervals.sorted()[intervals.size / 2]
    } else {
        0.5
    }

    // Cut points: every `step`-th marker from the first, extrapolated past the end.
    fun cutPoint(n: Int): Double {
        val markerIndex = n * step
        return if (markerIndex < markers.size) {
            markers[markerIndex].timeSec
        } else {
            val extraBeats = markerIndex - (markers.size - 1)
            markers.last().timeSec + extraBeats * fallbackInterval
        }
    }

    return clips.mapIndexed { i, clip ->
        val start: Double
        val end: Double
        if (cutMode == CutMode.halfBeat) {
            // Two clips per beat: even clips start on the beat, odd clips mid-beat.
            val beatStart = cutPoint(i / 2)
            val beatEnd = cutPoint(i / 2 + 1)
            val mid = (beatStart + beatEnd) / 2.0
            if (i % 2 == 0) { start = beatStart; end = mid } else { start = mid; end = beatEnd }
        } else {
            start = cutPoint(i)
            end = cutPoint(i + 1)
        }
        clip.copy(startSec = start, durationSec = max(0.01, end - start))
    }
}

// ---- Validation ----

fun validateTimeline(timeline: Timeline): ValidationResult {
    val errors = ArrayList<String>()
    if (timeline.durationSec < 0.0 || !timeline.durationSec.isFinite()) {
        errors.add("durationSec must be finite and non-negative")
    }
    if (timeline.clips.map { it.clipId }.toSet().size != timeline.clips.size) {
        errors.add("clipId values must be unique")
    }
    for (clip in timeline.clips) {
        if (clip.startSec < 0.0 || !clip.startSec.isFinite()) errors.add("clip ${clip.clipId}: startSec must be finite and non-negative")
        if (clip.durationSec <= 0.0 || !clip.durationSec.isFinite()) errors.add("clip ${clip.clipId}: durationSec must be positive")
        if (clip.transitionDurationSec < 0.0) errors.add("clip ${clip.clipId}: transitionDurationSec must be non-negative")
    }
    if (timeline.effects.map { it.effectId }.toSet().size != timeline.effects.size) {
        errors.add("effectId values must be unique")
    }
    for (effect in timeline.effects) {
        if (effect.intensity < 0.0 || effect.intensity > 1.0) errors.add("effect ${effect.effectId}: intensity must be 0..1")
        if (effect.beatSensitivity < 0.0 || effect.beatSensitivity > 1.0) errors.add("effect ${effect.effectId}: beatSensitivity must be 0..1")
        if (effect.beatDecay < 0.0 || !effect.beatDecay.isFinite()) errors.add("effect ${effect.effectId}: beatDecay must be finite and non-negative")
    }
    val sortedBeats = timeline.beatMarkers.sortedBy { it.timeSec }
    if (sortedBeats != timeline.beatMarkers) errors.add("beatMarkers must be sorted by timeSec")
    for (beat in timeline.beatMarkers) {
        if (beat.timeSec < 0.0 || !beat.timeSec.isFinite()) errors.add("beatMarker timeSec must be finite and non-negative")
        if (beat.strength < 0.0 || beat.strength > 1.0) errors.add("beatMarker strength must be 0..1")
    }
    for (section in timeline.sections) {
        if (section.endSec <= section.startSec) errors.add("section ${section.label}: endSec must be after startSec")
        if (section.energy < 0.0 || section.energy > 1.0) errors.add("section ${section.label}: energy must be 0..1")
    }
    return ValidationResult(errors.isEmpty(), errors)
}
