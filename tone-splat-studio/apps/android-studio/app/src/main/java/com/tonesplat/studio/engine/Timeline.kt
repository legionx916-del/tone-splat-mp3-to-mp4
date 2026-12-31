package com.tonesplat.studio.engine

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Android twin of the shared web timeline model. Field names and JSON values match
 * `packages/engine-core/src/timeline.ts` one-to-one, so a .tsplat bundle written by
 * Web Studio keeps its clips, stacked effects, overlays, beats, cut length and export
 * shape on Android, and the reverse. Resolution functions below mirror the TypeScript
 * math; StudioRenderer consumes [TimelineUniforms] to drive the canonical shader.
 */

// ---- Clips ----

@Serializable
enum class TransitionKind { cut, fade, slide, zoom, splatWipe }

@Serializable
data class TimelineClip(
    val id: String,
    val assetRef: String,
    val name: String,
    val startSec: Double,
    val endSec: Double,
    val layer: Int,
    val transition: TransitionKind,
    val transitionSec: Double,
    val opacity: Double,
    val scale: Double,
    val mediaType: String? = null,
    val sourceStartSec: Double? = null,
) {
    val isVideo: Boolean get() = mediaType == "video"
}

// ---- Stackable effects ----

@Serializable
enum class TimelineEffectKind {
    beatPulse, shake, glitch, filmGrain, vignette, lightLeak, sparkles, kaleidoscope, neonGlow,
    splatBurst, blur, sharpen, liquidMirror, drizzle, bubbles, gradeWarm, gradeCold, gradeNoir, gradeVivid,
}

enum class EffectGroup { liquid, motion, texture, grade }

data class EffectLibraryEntry(
    val kind: TimelineEffectKind,
    val label: String,
    val hint: String,
    val defaultIntensity: Double,
    /** Beat envelope decay: higher = snappier. Each effect hits the beat its own way. */
    val beatDecay: Double,
    val group: EffectGroup,
)

val EFFECT_LIBRARY: List<EffectLibraryEntry> = listOf(
    EffectLibraryEntry(TimelineEffectKind.liquidMirror, "Liquid Mirror", "Music moves the surface: bass waves, mids flow, highs shimmer", 0.7, 3.0, EffectGroup.liquid),
    EffectLibraryEntry(TimelineEffectKind.drizzle, "Drizzle Rain", "Rain streaks and sliding drops surge on the beat", 0.6, 5.0, EffectGroup.liquid),
    EffectLibraryEntry(TimelineEffectKind.bubbles, "Bubbles", "Bubbles rise, swell and pop with the bass", 0.6, 4.0, EffectGroup.liquid),
    EffectLibraryEntry(TimelineEffectKind.beatPulse, "Beat Pulse", "Zoom kick on every beat", 0.55, 9.0, EffectGroup.motion),
    EffectLibraryEntry(TimelineEffectKind.shake, "Shake", "Camera shake on hits", 0.4, 12.0, EffectGroup.motion),
    EffectLibraryEntry(TimelineEffectKind.glitch, "Glitch", "RGB split and slice jumps", 0.5, 14.0, EffectGroup.motion),
    EffectLibraryEntry(TimelineEffectKind.kaleidoscope, "Kaleidoscope", "Mirror-fold the picture", 0.6, 2.0, EffectGroup.motion),
    EffectLibraryEntry(TimelineEffectKind.splatBurst, "Splat Burst", "Paint splatter bursts on drops", 0.55, 8.0, EffectGroup.texture),
    EffectLibraryEntry(TimelineEffectKind.sparkles, "Sparkles", "Twinkling star particles", 0.55, 6.0, EffectGroup.texture),
    EffectLibraryEntry(TimelineEffectKind.lightLeak, "Light Leak", "Warm film light washing in", 0.45, 2.0, EffectGroup.texture),
    EffectLibraryEntry(TimelineEffectKind.filmGrain, "Film Grain", "Analog grain", 0.4, 1.0, EffectGroup.texture),
    EffectLibraryEntry(TimelineEffectKind.vignette, "Vignette", "Darkened edges, focus centre", 0.5, 1.0, EffectGroup.texture),
    EffectLibraryEntry(TimelineEffectKind.neonGlow, "Neon Glow", "Glowing edges", 0.55, 5.0, EffectGroup.texture),
    EffectLibraryEntry(TimelineEffectKind.blur, "Soft Blur", "Dreamy soft focus", 0.4, 2.0, EffectGroup.texture),
    EffectLibraryEntry(TimelineEffectKind.sharpen, "Sharpen", "Crisp detail pop", 0.5, 4.0, EffectGroup.texture),
    EffectLibraryEntry(TimelineEffectKind.gradeWarm, "Warm Grade", "Golden warm colour", 0.6, 1.0, EffectGroup.grade),
    EffectLibraryEntry(TimelineEffectKind.gradeCold, "Cold Grade", "Icy blue colour", 0.6, 1.0, EffectGroup.grade),
    EffectLibraryEntry(TimelineEffectKind.gradeNoir, "Noir Grade", "Black and white contrast", 0.8, 1.0, EffectGroup.grade),
    EffectLibraryEntry(TimelineEffectKind.gradeVivid, "Vivid Grade", "Saturated pop colour", 0.6, 3.0, EffectGroup.grade),
)

@Serializable
data class TimelineEffect(
    val id: String,
    val kind: TimelineEffectKind,
    val intensity: Double,
    val startSec: Double,
    val endSec: Double,
    val enabled: Boolean,
    /** Per-effect beat envelope decay: higher = snappier hit on the beat. */
    val beatDecay: Double,
)

// ---- Overlays ----

@Serializable
enum class OverlayKind { text, star, bolt, splat, ring }

@Serializable
data class TimelineOverlay(
    val id: String,
    val kind: OverlayKind,
    val text: String,
    val startSec: Double,
    val endSec: Double,
    val x: Double,
    val y: Double,
    val size: Double,
    val color: String,
)

// ---- Beats, cut/length modes, export presets ----

@Serializable
data class BeatMarker(
    val id: String,
    val timeSec: Double,
    val source: String,
    val strength: Double,
)

@Serializable
enum class TimelineCutMode { beat, twoBeats, bar, bigMoments }

/** Web values are "15", "30", "60" and "whole". */
@Serializable
enum class TimelineLengthMode {
    @SerialName("15") s15,
    @SerialName("30") s30,
    @SerialName("60") s60,
    @SerialName("whole") whole,
}

data class TimelineExportPreset(
    val id: String,
    val label: String,
    val width: Int,
    val height: Int,
    val aspect: String,
    val captionSafeBottom: Double,
)

val TIMELINE_EXPORT_PRESETS: List<TimelineExportPreset> = listOf(
    TimelineExportPreset("tiktok-reels-shorts", "TikTok / Reels / Shorts · 9:16", 1080, 1920, "9:16", 0.2),
    TimelineExportPreset("youtube", "YouTube · 16:9", 1920, 1080, "16:9", 0.08),
    TimelineExportPreset("square", "Square · 1:1", 1080, 1080, "1:1", 0.12),
    TimelineExportPreset("feed-45", "Feed · 4:5", 1080, 1350, "4:5", 0.14),
)

/** Song-first timeline: the song defines length; photos/effects/overlays sit on it. */
@Serializable
data class TimelineState(
    val clips: List<TimelineClip> = emptyList(),
    val effects: List<TimelineEffect> = emptyList(),
    val overlays: List<TimelineOverlay> = emptyList(),
    val beats: List<BeatMarker> = emptyList(),
    val cutMode: TimelineCutMode = TimelineCutMode.bar,
    val lengthMode: TimelineLengthMode = TimelineLengthMode.whole,
    val snapToBeats: Boolean = true,
    val sectionIntensity: Boolean = true,
    val exportPresetId: String = "youtube",
)

private var timelineIdCounter = 0L

fun timelineId(prefix: String): String {
    timelineIdCounter += 1
    return "$prefix-${System.currentTimeMillis().toString(36)}-${timelineIdCounter.toString(36)}"
}

private fun entryFor(kind: TimelineEffectKind): EffectLibraryEntry =
    EFFECT_LIBRARY.firstOrNull { it.kind == kind } ?: EFFECT_LIBRARY.first()

fun createTimelineEffect(kind: TimelineEffectKind, startSec: Double, endSec: Double): TimelineEffect {
    val entry = entryFor(kind)
    return TimelineEffect(
        id = timelineId("fx"),
        kind = kind,
        intensity = entry.defaultIntensity,
        startSec = max(0.0, startSec),
        endSec = max(startSec + 0.1, endSec),
        enabled = true,
        beatDecay = entry.beatDecay,
    )
}

/** Default timeline: liquid mirror on, so the music moves the video from the first frame. */
fun defaultTimeline(durationSec: Double): TimelineState = TimelineState(
    clips = emptyList(),
    effects = listOf(createTimelineEffect(TimelineEffectKind.liquidMirror, 0.0, max(0.1, durationSec))),
    overlays = emptyList(),
    beats = emptyList(),
    cutMode = TimelineCutMode.bar,
    lengthMode = TimelineLengthMode.whole,
    snapToBeats = true,
    sectionIntensity = true,
    exportPresetId = "youtube",
)

/** Rehydrate an optional/incomplete timeline, same defaults as the web studio. */
fun ensureTimeline(timeline: TimelineState?, durationSec: Double): TimelineState {
    val base = defaultTimeline(durationSec)
    if (timeline == null) return base
    return timeline.copy(
        clips = timeline.clips,
        effects = timeline.effects,
        overlays = timeline.overlays,
        beats = timeline.beats,
    )
}

// ---- Beats ----

/**
 * Auto beat markers from the precomputed feature frames: beatPhase wraps at each beat;
 * strength comes from the transient (onset) envelope at that frame.
 */
fun detectBeats(frames: List<AudioFeatureFrame>, fps: Int): List<BeatMarker> {
    val beats = ArrayList<BeatMarker>()
    for (i in 1 until frames.size) {
        val prev = frames[i - 1].beatPhase
        val cur = frames[i].beatPhase
        if (cur < prev - 0.5) {
            val strength = clamp01(0.35 + frames[i].transient * 0.65)
            beats.add(BeatMarker("beat-$i", i.toDouble() / fps, "auto", strength))
        }
    }
    if (beats.isEmpty() && frames.isNotEmpty()) {
        val sorted = frames.withIndex().sortedByDescending { it.value.transient }
        val taken = ArrayList<Double>()
        for ((i, f) in sorted) {
            if (f.transient < 0.35 || taken.size >= 256) break
            val timeSec = i.toDouble() / fps
            if (taken.any { abs(it - timeSec) < 0.3 }) continue
            taken.add(timeSec)
            beats.add(BeatMarker("beat-$i", timeSec, "auto", clamp01(f.transient)))
        }
        beats.sortBy { it.timeSec }
    }
    return beats
}

fun snapToBeat(timeSec: Double, beats: List<BeatMarker>, toleranceSec: Double = 0.18): Double {
    var best = timeSec
    var bestDist = toleranceSec
    for (beat in beats) {
        val d = abs(beat.timeSec - timeSec)
        if (d < bestDist) { bestDist = d; best = beat.timeSec }
    }
    return best
}

/** Cut points for a cut mode: every beat, every 2 beats, every bar (4), or big moments only. */
fun cutPoints(beats: List<BeatMarker>, mode: TimelineCutMode, durationSec: Double): List<Double> {
    val times = beats.map { it.timeSec }.filter { it > 0.05 && it < durationSec - 0.05 }
    val picked: List<Double> = when (mode) {
        TimelineCutMode.beat -> times
        TimelineCutMode.twoBeats -> times.filterIndexed { i, _ -> i % 2 == 0 }
        TimelineCutMode.bar -> times.filterIndexed { i, _ -> i % 4 == 0 }
        TimelineCutMode.bigMoments -> beats.filter { it.strength >= 0.75 }.map { it.timeSec }.filter { it > 0.05 && it < durationSec - 0.05 }
    }
    return listOf(0.0) + picked + listOf(durationSec)
}

/** Spread clips across the song on the beat. Clip i fills segment i. */
fun arrangeClipsToBeats(clips: List<TimelineClip>, beats: List<BeatMarker>, mode: TimelineCutMode, durationSec: Double): List<TimelineClip> {
    if (clips.isEmpty()) return clips
    var points = cutPoints(beats, mode, durationSec)
    if (points.size - 1 < clips.size) {
        points = List(clips.size + 1) { i -> durationSec * i / clips.size }
    }
    val sorted = clips.sortedWith(compareBy<TimelineClip> { it.layer }.thenBy { it.startSec })
    return sorted.mapIndexed { i, clip ->
        val seg = min(i, points.size - 2)
        val startSec = points[seg]
        val endSec = if (i == sorted.size - 1) durationSec else points[seg + 1]
        clip.copy(startSec = startSec, endSec = max(startSec + 0.1, endSec), layer = i)
    }
}

/** Place a photo at the playhead: fills to the next cut or 4 s. */
fun placeClipAt(clip: TimelineClip, playheadSec: Double, beats: List<BeatMarker>, snap: Boolean, durationSec: Double): TimelineClip {
    val startSec = max(0.0, min(durationSec - 0.1, if (snap) snapToBeat(playheadSec, beats) else playheadSec))
    val nextBeat = beats.firstOrNull { it.timeSec > startSec + 1.2 }
    val endSec = min(durationSec, max(startSec + 0.5, nextBeat?.timeSec ?: (startSec + 4.0)))
    return clip.copy(startSec = startSec, endSec = endSec)
}

fun moveClip(clip: TimelineClip, startSec: Double, durationSec: Double): TimelineClip {
    val len = clip.endSec - clip.startSec
    val start = max(0.0, min(durationSec - len, startSec))
    return clip.copy(startSec = start, endSec = start + len)
}

fun trimClip(clip: TimelineClip, edge: String, timeSec: Double, durationSec: Double): TimelineClip =
    if (edge == "start") clip.copy(startSec = max(0.0, min(clip.endSec - 0.1, timeSec)))
    else clip.copy(endSec = min(durationSec, max(clip.startSec + 0.1, timeSec)))

fun splitClip(clip: TimelineClip, timeSec: Double): List<TimelineClip> {
    if (timeSec <= clip.startSec + 0.05 || timeSec >= clip.endSec - 0.05) return listOf(clip)
    val first = clip.copy(endSec = timeSec)
    val second = clip.copy(
        id = timelineId("clip"),
        startSec = timeSec,
        transition = TransitionKind.cut,
        transitionSec = 0.0,
        sourceStartSec = (clip.sourceStartSec ?: 0.0) + (timeSec - clip.startSec),
    )
    return listOf(first, second)
}

fun reorderClip(clips: List<TimelineClip>, clipId: String, direction: Int): List<TimelineClip> {
    val sorted = clips.sortedBy { it.layer }.toMutableList()
    val idx = sorted.indexOfFirst { it.id == clipId }
    val swap = idx + direction
    if (idx < 0 || swap < 0 || swap >= sorted.size) return clips
    val tmp = sorted[idx]; sorted[idx] = sorted[swap]; sorted[swap] = tmp
    return sorted.mapIndexed { i, c -> c.copy(layer = i) }
}

// ---- Active clips + transitions ----

data class ActiveClipPair(
    val current: TimelineClip?,
    val next: TimelineClip?,
    val progress: Double,
    val transition: TransitionKind,
)

/** Which clip is on screen at timeSec and whether a transition is running. Highest layer wins. */
fun activeClipsAt(clips: List<TimelineClip>, timeSec: Double): ActiveClipPair {
    val sorted = clips.sortedBy { it.layer }
    val active = sorted.filter { timeSec >= it.startSec && timeSec < it.endSec }
    val current = active.lastOrNull()
    if (current != null && current.transition != TransitionKind.cut && current.transitionSec > 0.0) {
        val into = timeSec - current.startSec
        if (into < current.transitionSec) {
            val previous = sorted.reversed().firstOrNull {
                it.id != current.id && it.endSec >= current.startSec - 0.001 && it.startSec < current.startSec
            }
            val prog = clamp01(into / current.transitionSec)
            return if (previous != null) ActiveClipPair(previous, current, prog, current.transition)
            else ActiveClipPair(null, current, prog, current.transition)
        }
    }
    return ActiveClipPair(current, null, 0.0, TransitionKind.cut)
}

fun transitionCode(kind: TransitionKind): Int = when (kind) {
    TransitionKind.cut -> 0; TransitionKind.fade -> 1; TransitionKind.slide -> 2; TransitionKind.zoom -> 3; TransitionKind.splatWipe -> 4
}

// ---- Energy + beat envelope + effect resolution ----

/** Smoothed song energy around t: calm verse low, chorus/drop high. */
fun sectionEnergyAt(frames: List<AudioFeatureFrame>, fps: Int, timeSec: Double): Double {
    if (frames.isEmpty()) return 0.5
    val centre = (timeSec * fps).roundToInt()
    val half = max(1, (fps * 1.5).roundToInt())
    var sum = 0.0
    var count = 0
    for (i in max(0, centre - half)..min(frames.size - 1, centre + half)) {
        sum += frames[i].rms * 0.7 + frames[i].bass * 0.3
        count += 1
    }
    return clamp01(if (count > 0) sum / count else 0.5)
}

/** Beat envelope: 1 on the beat, exponential decay after. Own decay per effect. */
fun beatEnvelope(beatPhase: Double, beatPeriodSec: Double, decay: Double): Double {
    val sinceBeat = max(0.0, beatPhase) * max(0.05, beatPeriodSec)
    return exp(-sinceBeat * max(0.1, decay))
}

data class ResolvedTimelineFx(
    val values: Map<TimelineEffectKind, Double>,
    val beat: Map<TimelineEffectKind, Double>,
)

fun resolveTimelineEffects(
    timeline: TimelineState,
    timeSec: Double,
    frame: AudioFeatureFrame?,
    bpm: Double,
    energy: Double,
): ResolvedTimelineFx {
    val values = HashMap<TimelineEffectKind, Double>()
    val beat = HashMap<TimelineEffectKind, Double>()
    val sectionScale = if (timeline.sectionIntensity) 0.55 + 0.85 * clamp01(energy) else 1.0
    val beatPeriodSec = if (bpm > 20.0) 60.0 / bpm else 0.5
    for (fx in timeline.effects) {
        if (!fx.enabled || timeSec < fx.startSec || timeSec >= fx.endSec) continue
        val v = clamp01(fx.intensity * sectionScale)
        values[fx.kind] = max(values[fx.kind] ?: 0.0, v)
        val env = if (frame != null) beatEnvelope(frame.beatPhase, beatPeriodSec, fx.beatDecay) else 0.0
        beat[fx.kind] = max(beat[fx.kind] ?: 0.0, env)
    }
    return ResolvedTimelineFx(values, beat)
}

/** Shader-ready vec4 groups for the canonical timeline uniforms. */
data class TimelineUniforms(
    val fxA: FloatArray,
    val fxB: FloatArray,
    val fxC: FloatArray,
    val fxD: FloatArray,
    val grades: FloatArray,
    val fxBeat: FloatArray,
    val fxBeatB: FloatArray,
)

fun ResolvedTimelineFx.toUniforms(): TimelineUniforms {
    fun v(kind: TimelineEffectKind): Float = (values[kind] ?: 0.0).toFloat()
    fun b(kind: TimelineEffectKind): Float = (beat[kind] ?: 0.0).toFloat()
    return TimelineUniforms(
        fxA = floatArrayOf(v(TimelineEffectKind.liquidMirror), v(TimelineEffectKind.drizzle), v(TimelineEffectKind.bubbles), v(TimelineEffectKind.beatPulse)),
        fxB = floatArrayOf(v(TimelineEffectKind.shake), v(TimelineEffectKind.glitch), v(TimelineEffectKind.filmGrain), v(TimelineEffectKind.vignette)),
        fxC = floatArrayOf(v(TimelineEffectKind.lightLeak), v(TimelineEffectKind.sparkles), v(TimelineEffectKind.kaleidoscope), v(TimelineEffectKind.neonGlow)),
        fxD = floatArrayOf(v(TimelineEffectKind.splatBurst), v(TimelineEffectKind.blur), v(TimelineEffectKind.sharpen), 0f),
        grades = floatArrayOf(v(TimelineEffectKind.gradeWarm), v(TimelineEffectKind.gradeCold), v(TimelineEffectKind.gradeNoir), v(TimelineEffectKind.gradeVivid)),
        fxBeat = floatArrayOf(b(TimelineEffectKind.liquidMirror), b(TimelineEffectKind.drizzle), b(TimelineEffectKind.bubbles), b(TimelineEffectKind.beatPulse)),
        fxBeatB = floatArrayOf(b(TimelineEffectKind.shake), b(TimelineEffectKind.glitch), b(TimelineEffectKind.splatBurst), b(TimelineEffectKind.sparkles)),
    )
}

// ---- Song sections ----

data class SongSection(val label: String, val startSec: Double, val endSec: Double, val energy: Double)

/** Split the song into up to 8 short sections and label each one by its mean energy. */
fun detectSections(frames: List<AudioFeatureFrame>, fps: Int, durationSec: Double): List<SongSection> {
    if (frames.isEmpty() || durationSec <= 0.0) return emptyList()
    val count = max(1, min(8, kotlin.math.ceil(durationSec / 4.0).toInt()))
    val seg = durationSec / count
    return (0 until count).map { i ->
        val start = i * seg
        val end = if (i == count - 1) durationSec else (i + 1) * seg
        val energy = sectionEnergyAt(frames, fps, (start + end) / 2.0)
        val label = when {
            energy < 0.34 -> "CALM"
            energy < 0.67 -> "BUILD"
            else -> "PEAK"
        }
        SongSection("$label ${i + 1}", start, end, energy)
    }
}

/** Lay clips across the song sections; one clip per section when they fit, otherwise an even split. */
fun arrangeClipsToSections(clips: List<TimelineClip>, sections: List<SongSection>, durationSec: Double): List<TimelineClip> {
    if (clips.isEmpty() || sections.isEmpty()) return clips
    val sorted = clips.sortedWith(compareBy<TimelineClip> { it.layer }.thenBy { it.startSec })
    val n = sorted.size
    return if (n <= sections.size) {
        sorted.mapIndexed { i, clip ->
            val s = sections[i]
            clip.copy(startSec = s.startSec, endSec = max(s.startSec + 0.1, s.endSec), layer = i)
        }
    } else {
        sorted.mapIndexed { i, clip ->
            val start = durationSec * i / n
            val end = durationSec * (i + 1) / n
            clip.copy(startSec = start, endSec = max(start + 0.1, end), layer = i)
        }
    }
}

fun bringClipToFront(clips: List<TimelineClip>, clipId: String): List<TimelineClip> {
    val sorted = clips.sortedBy { it.layer }
    val picked = sorted.firstOrNull { it.id == clipId } ?: return clips
    val rest = sorted.filter { it.id != clipId }
    return (rest + picked).mapIndexed { i, c -> c.copy(layer = i) }
}

fun sendClipToBack(clips: List<TimelineClip>, clipId: String): List<TimelineClip> {
    val sorted = clips.sortedBy { it.layer }
    val picked = sorted.firstOrNull { it.id == clipId } ?: return clips
    val rest = sorted.filter { it.id != clipId }
    return (listOf(picked) + rest).mapIndexed { i, c -> c.copy(layer = i) }
}

/** Trim the start edge; video clips advance their source offset so the visible moment stays the same. */
fun trimClipStart(clip: TimelineClip, timeSec: Double): TimelineClip {
    val start = max(0.0, min(clip.endSec - 0.1, timeSec))
    val delta = start - clip.startSec
    val sourceStart = if (clip.isVideo) max(0.0, (clip.sourceStartSec ?: 0.0) + delta) else clip.sourceStartSec
    return clip.copy(startSec = start, sourceStartSec = sourceStart)
}

fun activeOverlaysAt(overlays: List<TimelineOverlay>, timeSec: Double): List<TimelineOverlay> =
    overlays.filter { timeSec >= it.startSec && timeSec < it.endSec }

fun exportDurationSec(lengthMode: TimelineLengthMode, durationSec: Double): Double =
    if (lengthMode == TimelineLengthMode.whole) durationSec
    else min(durationSec, when (lengthMode) { TimelineLengthMode.s15 -> 15.0; TimelineLengthMode.s30 -> 30.0; TimelineLengthMode.s60 -> 60.0; TimelineLengthMode.whole -> durationSec })

// ---- Validation ----

fun validateTimeline(timeline: TimelineState?, durationSec: Double): List<String> {
    val errors = ArrayList<String>()
    if (timeline == null) return errors
    fun checkWindow(label: String, start: Double, end: Double) {
        if (!start.isFinite() || !end.isFinite() || start < 0.0 || end <= start || end > durationSec + 0.5) {
            errors.add("$label needs 0 <= startSec < endSec <= duration")
        }
    }
    for (clip in timeline.clips) {
        if (clip.id.isEmpty() || clip.assetRef.isEmpty()) errors.add("clip ${clip.id}: bad assetRef")
        checkWindow("clip ${clip.id}", clip.startSec, clip.endSec)
    }
    for (fx in timeline.effects) {
        if (fx.intensity < 0.0 || fx.intensity > 1.0) errors.add("effect ${fx.id}: intensity must be 0..1")
        checkWindow("effect ${fx.id}", fx.startSec, fx.endSec)
    }
    for (o in timeline.overlays) checkWindow("overlay ${o.id}", o.startSec, o.endSec)
    return errors
}
