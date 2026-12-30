import type {
  AudioFeatureFrame, BeatMarker, CutMode, LengthMode, TimelineClip, TimelineEffect,
  TimelineEffectKind, TimelineOverlay, TimelineState, TransitionKind,
} from './types';

export const TRANSITION_KINDS: readonly TransitionKind[] = ['cut', 'fade', 'slide', 'zoom', 'splatWipe'];
export const TRANSITION_CODES: Record<TransitionKind, number> = { cut: 0, fade: 1, slide: 2, zoom: 3, splatWipe: 4 };

export interface EffectLibraryEntry {
  kind: TimelineEffectKind;
  label: string;
  hint: string;
  defaultIntensity: number;
  /** Beat envelope decay: higher = snappier. Each effect does its own thing in the beat. */
  beatDecay: number;
  group: 'liquid' | 'motion' | 'texture' | 'grade';
}

/** Every effect is stackable; add as many as you want, each hits the beat its own way. */
export const EFFECT_LIBRARY: readonly EffectLibraryEntry[] = [
  { kind: 'liquidMirror', label: 'Liquid Mirror', hint: 'Music moves the surface: bass waves, mids flow, highs shimmer', defaultIntensity: 0.7, beatDecay: 3, group: 'liquid' },
  { kind: 'drizzle', label: 'Drizzle Rain', hint: 'Rain streaks and sliding drops surge on the beat', defaultIntensity: 0.6, beatDecay: 5, group: 'liquid' },
  { kind: 'bubbles', label: 'Bubbles', hint: 'Bubbles rise, swell and pop with the bass', defaultIntensity: 0.6, beatDecay: 4, group: 'liquid' },
  { kind: 'beatPulse', label: 'Beat Pulse', hint: 'Zoom kick on every beat', defaultIntensity: 0.55, beatDecay: 9, group: 'motion' },
  { kind: 'shake', label: 'Shake', hint: 'Camera shake on hits', defaultIntensity: 0.4, beatDecay: 12, group: 'motion' },
  { kind: 'glitch', label: 'Glitch', hint: 'RGB split and slice jumps', defaultIntensity: 0.5, beatDecay: 14, group: 'motion' },
  { kind: 'kaleidoscope', label: 'Kaleidoscope', hint: 'Mirror-fold the picture', defaultIntensity: 0.6, beatDecay: 2, group: 'motion' },
  { kind: 'splatBurst', label: 'Splat Burst', hint: 'Paint splatter bursts on drops', defaultIntensity: 0.55, beatDecay: 8, group: 'texture' },
  { kind: 'sparkles', label: 'Sparkles', hint: 'Twinkling star particles', defaultIntensity: 0.55, beatDecay: 6, group: 'texture' },
  { kind: 'lightLeak', label: 'Light Leak', hint: 'Warm film light washing in', defaultIntensity: 0.45, beatDecay: 2, group: 'texture' },
  { kind: 'filmGrain', label: 'Film Grain', hint: 'Analog grain', defaultIntensity: 0.4, beatDecay: 1, group: 'texture' },
  { kind: 'vignette', label: 'Vignette', hint: 'Darkened edges, focus centre', defaultIntensity: 0.5, beatDecay: 1, group: 'texture' },
  { kind: 'neonGlow', label: 'Neon Glow', hint: 'Glowing edges', defaultIntensity: 0.55, beatDecay: 5, group: 'texture' },
  { kind: 'blur', label: 'Soft Blur', hint: 'Dreamy soft focus', defaultIntensity: 0.4, beatDecay: 2, group: 'texture' },
  { kind: 'sharpen', label: 'Sharpen', hint: 'Crisp detail pop', defaultIntensity: 0.5, beatDecay: 4, group: 'texture' },
  { kind: 'gradeWarm', label: 'Warm Grade', hint: 'Golden warm colour', defaultIntensity: 0.6, beatDecay: 1, group: 'grade' },
  { kind: 'gradeCold', label: 'Cold Grade', hint: 'Icy blue colour', defaultIntensity: 0.6, beatDecay: 1, group: 'grade' },
  { kind: 'gradeNoir', label: 'Noir Grade', hint: 'Black and white contrast', defaultIntensity: 0.8, beatDecay: 1, group: 'grade' },
  { kind: 'gradeVivid', label: 'Vivid Grade', hint: 'Saturated pop colour', defaultIntensity: 0.6, beatDecay: 3, group: 'grade' },
];

export const TIMELINE_EFFECT_KINDS: readonly TimelineEffectKind[] = EFFECT_LIBRARY.map((e) => e.kind);

export interface ExportPreset {
  id: string;
  label: string;
  width: number;
  height: number;
  aspect: '16:9' | '9:16' | '1:1' | '4:5';
  /** Fraction of height at the bottom kept clear of captions (platform UI zone). */
  captionSafeBottom: number;
}

export const EXPORT_PRESETS: readonly ExportPreset[] = [
  { id: 'tiktok-reels-shorts', label: 'TikTok / Reels / Shorts · 9:16', width: 1080, height: 1920, aspect: '9:16', captionSafeBottom: 0.2 },
  { id: 'youtube', label: 'YouTube · 16:9', width: 1920, height: 1080, aspect: '16:9', captionSafeBottom: 0.08 },
  { id: 'square', label: 'Square · 1:1', width: 1080, height: 1080, aspect: '1:1', captionSafeBottom: 0.12 },
  { id: 'feed-45', label: 'Feed · 4:5', width: 1080, height: 1350, aspect: '4:5', captionSafeBottom: 0.14 },
];

let idCounter = 0;
export function timelineId(prefix: string): string {
  idCounter += 1;
  return `${prefix}-${Date.now().toString(36)}-${idCounter.toString(36)}`;
}

const clamp01 = (v: number) => Math.max(0, Math.min(1, v));

/** Default timeline: liquid mirror on, so the music moves the video from the first frame. */
export function defaultTimeline(durationSec: number): TimelineState {
  return {
    clips: [],
    effects: [createTimelineEffect('liquidMirror', 0, Math.max(0.1, durationSec))],
    overlays: [],
    beats: [],
    cutMode: 'bar',
    lengthMode: 'whole',
    snapToBeats: true,
    sectionIntensity: true,
    exportPresetId: 'youtube',
  };
}

export function createTimelineEffect(kind: TimelineEffectKind, startSec: number, endSec: number): TimelineEffect {
  const entry = EFFECT_LIBRARY.find((e) => e.kind === kind);
  return {
    id: timelineId('fx'),
    kind,
    intensity: entry?.defaultIntensity ?? 0.5,
    startSec: Math.max(0, startSec),
    endSec: Math.max(startSec + 0.1, endSec),
    enabled: true,
    beatDecay: entry?.beatDecay ?? 4,
  };
}

export function ensureTimeline(timeline: TimelineState | undefined, durationSec: number): TimelineState {
  if (!timeline || typeof timeline !== 'object') return defaultTimeline(durationSec);
  const base = defaultTimeline(durationSec);
  return {
    clips: Array.isArray(timeline.clips) ? timeline.clips : [],
    effects: Array.isArray(timeline.effects) ? timeline.effects : base.effects,
    overlays: Array.isArray(timeline.overlays) ? timeline.overlays : [],
    beats: Array.isArray(timeline.beats) ? timeline.beats : [],
    cutMode: timeline.cutMode ?? base.cutMode,
    lengthMode: timeline.lengthMode ?? base.lengthMode,
    snapToBeats: timeline.snapToBeats ?? true,
    sectionIntensity: timeline.sectionIntensity ?? true,
    exportPresetId: timeline.exportPresetId ?? base.exportPresetId,
  };
}

/**
 * Auto beat markers from the precomputed feature frames: beatPhase wraps at each
 * beat; strength comes from the transient (onset) envelope at that frame.
 */
export function detectBeats(frames: AudioFeatureFrame[], fps: number): BeatMarker[] {
  const beats: BeatMarker[] = [];
  for (let i = 1; i < frames.length; i++) {
    const prev = frames[i - 1].beatPhase;
    const cur = frames[i].beatPhase;
    if (cur < prev - 0.5) {
      const strength = clamp01(0.35 + frames[i].transient * 0.65);
      beats.push({ id: `beat-${i}`, timeSec: i / fps, source: 'auto', strength });
    }
  }
  if (!beats.length && frames.length) {
    // Fallback: strongest transients, at least 0.3 s apart.
    const sorted = frames.map((f, i) => ({ i, t: f.transient })).sort((a, b) => b.t - a.t);
    const taken: number[] = [];
    for (const s of sorted) {
      if (s.t < 0.35 || taken.length >= 256) break;
      const timeSec = s.i / fps;
      if (taken.some((t) => Math.abs(t - timeSec) < 0.3)) continue;
      taken.push(timeSec);
      beats.push({ id: `beat-${s.i}`, timeSec, source: 'auto', strength: clamp01(s.t) });
    }
    beats.sort((a, b) => a.timeSec - b.timeSec);
  }
  return beats;
}

export function snapToBeat(timeSec: number, beats: BeatMarker[], toleranceSec = 0.18): number {
  let best = timeSec;
  let bestDist = toleranceSec;
  for (const beat of beats) {
    const dist = Math.abs(beat.timeSec - timeSec);
    if (dist < bestDist) { bestDist = dist; best = beat.timeSec; }
  }
  return best;
}

/** Cut points for a cut mode: every beat, every 2 beats, every bar (4), or big moments only. */
export function cutPoints(beats: BeatMarker[], mode: CutMode, durationSec: number): number[] {
  const times = beats.map((b) => b.timeSec).filter((t) => t > 0.05 && t < durationSec - 0.05);
  let picked: number[];
  if (mode === 'beat') picked = times;
  else if (mode === 'twoBeats') picked = times.filter((_, i) => i % 2 === 0);
  else if (mode === 'bar') picked = times.filter((_, i) => i % 4 === 0);
  else picked = beats.filter((b) => b.strength >= 0.75).map((b) => b.timeSec).filter((t) => t > 0.05 && t < durationSec - 0.05);
  return [0, ...picked, durationSec];
}

/**
 * Spread photos across the song on the beat: clip i fills segment i, cycling
 * through segments when there are more photos than segments (splitting evenly).
 */
export function arrangeClipsToBeats(clips: TimelineClip[], beats: BeatMarker[], mode: CutMode, durationSec: number): TimelineClip[] {
  if (!clips.length) return clips;
  let points = cutPoints(beats, mode, durationSec);
  if (points.length - 1 < clips.length) {
    points = Array.from({ length: clips.length + 1 }, (_, i) => (durationSec * i) / clips.length);
  }
  const sorted = [...clips].sort((a, b) => a.layer - b.layer || a.startSec - b.startSec);
  return sorted.map((clip, i) => {
    const seg = Math.min(i, points.length - 2);
    const startSec = points[seg];
    const endSec = i === sorted.length - 1 ? durationSec : points[seg + 1];
    return { ...clip, startSec, endSec: Math.max(startSec + 0.1, endSec), layer: i };
  });
}

/** Place a photo at the playhead (pause-to-place / live add): fills to the next cut or 4 s. */
export function placeClipAt(
  clip: TimelineClip, playheadSec: number, beats: BeatMarker[], snap: boolean, durationSec: number,
): TimelineClip {
  const startSec = Math.max(0, Math.min(durationSec - 0.1, snap ? snapToBeat(playheadSec, beats) : playheadSec));
  const nextBeat = beats.find((b) => b.timeSec > startSec + 1.2);
  const endSec = Math.min(durationSec, Math.max(startSec + 0.5, nextBeat ? nextBeat.timeSec : startSec + 4));
  return { ...clip, startSec, endSec };
}

export function moveClip(clip: TimelineClip, startSec: number, durationSec: number): TimelineClip {
  const len = clip.endSec - clip.startSec;
  const start = Math.max(0, Math.min(durationSec - len, startSec));
  return { ...clip, startSec: start, endSec: start + len };
}

export function trimClip(clip: TimelineClip, edge: 'start' | 'end', timeSec: number, durationSec: number): TimelineClip {
  if (edge === 'start') {
    const start = Math.max(0, Math.min(clip.endSec - 0.1, timeSec));
    return { ...clip, startSec: start };
  }
  const end = Math.min(durationSec, Math.max(clip.startSec + 0.1, timeSec));
  return { ...clip, endSec: end };
}

/** Split a clip at a time (playhead/beat). Video source offset advances for the second piece. */
export function splitClip(clip: TimelineClip, timeSec: number): TimelineClip[] {
  if (timeSec <= clip.startSec + 0.05 || timeSec >= clip.endSec - 0.05) return [clip];
  const first: TimelineClip = { ...clip, endSec: timeSec };
  const second: TimelineClip = {
    ...clip,
    id: timelineId('clip'),
    startSec: timeSec,
    transition: 'cut',
    transitionSec: 0,
    sourceStartSec: (clip.sourceStartSec ?? 0) + (timeSec - clip.startSec),
  };
  return [first, second];
}

export function reorderClip(clips: TimelineClip[], clipId: string, direction: -1 | 1): TimelineClip[] {
  const sorted = [...clips].sort((a, b) => a.layer - b.layer);
  const idx = sorted.findIndex((c) => c.id === clipId);
  const swap = idx + direction;
  if (idx < 0 || swap < 0 || swap >= sorted.length) return clips;
  [sorted[idx], sorted[swap]] = [sorted[swap], sorted[idx]];
  return sorted.map((c, i) => ({ ...c, layer: i }));
}

export interface ActiveClipPair {
  current: TimelineClip | null;
  next: TimelineClip | null;
  /** 0..1 transition progress into `next` (0 when no transition running). */
  progress: number;
  transition: TransitionKind;
}

/**
 * Which photo is on screen at time t, and whether we are transitioning into the
 * next one. The incoming clip's transition runs over its first transitionSec.
 * Highest layer wins when clips overlap.
 */
export function activeClipsAt(clips: TimelineClip[], timeSec: number): ActiveClipPair {
  const sorted = [...clips].sort((a, b) => a.layer - b.layer);
  const active = sorted.filter((c) => timeSec >= c.startSec && timeSec < c.endSec);
  const current = active.length ? active[active.length - 1] : null;
  // Transition: an active clip that just started, over the previous clip.
  if (current && current.transition !== 'cut' && current.transitionSec > 0) {
    const into = timeSec - current.startSec;
    if (into < current.transitionSec) {
      const previous = [...sorted].reverse().find((c) => c.id !== current.id && c.endSec >= current.startSec - 0.001 && c.startSec < current.startSec);
      if (previous) {
        return { current: previous, next: current, progress: clamp01(into / current.transitionSec), transition: current.transition };
      }
      return { current: null, next: current, progress: clamp01(into / current.transitionSec), transition: current.transition };
    }
  }
  return { current, next: null, progress: 0, transition: 'cut' };
}

/** Smoothed song energy around t: calm verse low, chorus/drop high. */
export function sectionEnergyAt(frames: AudioFeatureFrame[], fps: number, timeSec: number): number {
  if (!frames.length) return 0.5;
  const centre = Math.round(timeSec * fps);
  const half = Math.max(1, Math.round(fps * 1.5));
  let sum = 0;
  let count = 0;
  for (let i = Math.max(0, centre - half); i <= Math.min(frames.length - 1, centre + half); i++) {
    sum += frames[i].rms * 0.7 + frames[i].bass * 0.3;
    count += 1;
  }
  return clamp01(count ? sum / count : 0.5);
}

/** Beat envelope: 1 on the beat, exponential decay after. Own decay per effect. */
export function beatEnvelope(beatPhase: number, beatPeriodSec: number, decay: number): number {
  const sinceBeat = Math.max(0, beatPhase) * Math.max(0.05, beatPeriodSec);
  return Math.exp(-sinceBeat * Math.max(0.1, decay));
}

export interface ResolvedTimelineEffects {
  /** kind -> final intensity 0..1 (stacked duplicates take the max). */
  values: Partial<Record<TimelineEffectKind, number>>;
  /** kind -> beat envelope 0..1 with that effect's own decay. */
  beat: Partial<Record<TimelineEffectKind, number>>;
}

export function resolveTimelineEffects(
  timeline: TimelineState, timeSec: number, frame: AudioFeatureFrame | null,
  bpm: number, energy: number,
): ResolvedTimelineEffects {
  const values: ResolvedTimelineEffects['values'] = {};
  const beat: ResolvedTimelineEffects['beat'] = {};
  const sectionScale = timeline.sectionIntensity ? 0.55 + 0.85 * clamp01(energy) : 1;
  const beatPeriodSec = bpm > 20 ? 60 / bpm : 0.5;
  for (const fx of timeline.effects) {
    if (!fx.enabled || timeSec < fx.startSec || timeSec >= fx.endSec) continue;
    const v = clamp01(fx.intensity * sectionScale);
    values[fx.kind] = Math.max(values[fx.kind] ?? 0, v);
    const env = frame ? beatEnvelope(frame.beatPhase, beatPeriodSec, fx.beatDecay) : 0;
    beat[fx.kind] = Math.max(beat[fx.kind] ?? 0, env);
  }
  return { values, beat };
}

export function activeOverlaysAt(overlays: TimelineOverlay[], timeSec: number): TimelineOverlay[] {
  return overlays.filter((o) => timeSec >= o.startSec && timeSec < o.endSec);
}

export function exportDurationSec(lengthMode: LengthMode, durationSec: number): number {
  if (lengthMode === 'whole') return durationSec;
  return Math.min(durationSec, Number(lengthMode));
}

export function validateTimeline(timeline: unknown, durationSec: number): string[] {
  const errors: string[] = [];
  if (timeline === undefined) return errors;
  const t = timeline as Partial<TimelineState> | null;
  if (!t || typeof t !== 'object') return ['timeline must be an object'];
  const checkWindow = (label: string, start: unknown, end: unknown) => {
    if (typeof start !== 'number' || typeof end !== 'number' || start < 0 || end <= start || end > durationSec + 0.5) {
      errors.push(`${label} needs 0 <= startSec < endSec <= duration`);
    }
  };
  if (!Array.isArray(t.clips)) errors.push('timeline.clips must be an array');
  else for (const clip of t.clips) {
    if (!clip.id || !/^[A-Za-z0-9._/-]+$/.test(clip.assetRef || '')) errors.push(`clip ${clip.id}: bad assetRef`);
    if (!TRANSITION_KINDS.includes(clip.transition)) errors.push(`clip ${clip.id}: bad transition`);
    checkWindow(`clip ${clip.id}`, clip.startSec, clip.endSec);
  }
  if (!Array.isArray(t.effects)) errors.push('timeline.effects must be an array');
  else for (const fx of t.effects) {
    if (!TIMELINE_EFFECT_KINDS.includes(fx.kind)) errors.push(`effect ${fx.id}: unknown kind ${fx.kind}`);
    if (typeof fx.intensity !== 'number' || fx.intensity < 0 || fx.intensity > 1) errors.push(`effect ${fx.id}: intensity must be 0..1`);
    checkWindow(`effect ${fx.id}`, fx.startSec, fx.endSec);
  }
  if (!Array.isArray(t.overlays)) errors.push('timeline.overlays must be an array');
  else for (const o of t.overlays) checkWindow(`overlay ${o.id}`, o.startSec, o.endSec);
  if (!Array.isArray(t.beats)) errors.push('timeline.beats must be an array');
  return errors;
}
