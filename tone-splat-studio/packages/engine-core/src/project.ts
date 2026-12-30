import { createBaseLayers, createBuiltInPresets } from './presets';
import { defaultTimeline, ensureTimeline, validateTimeline } from './timeline';
import { ptsUs, totalFrames } from './timing';
import {
  BAND_SOURCES,
  PIN_MASK_CODES,
  BLEND_MODE_CODES,
} from './modulation';
import {
  DEFAULT_EXPORT_SETTINGS,
  PROJECT_FORMAT,
  type AspectRatio,
  type DerivedAssetRefs,
  type EffectKind,
  type LayerDefinition,
  type LyricsTrack,
  type Resolution,
  type StudioPreset,
  type StudioProject,
  type TimelineState,
} from './types';

export const EFFECT_KINDS: readonly EffectKind[] = [
  'impasto',
  'ripples',
  'splat',
  'particles',
  'feedback',
  'cameraWarp',
  'lyrics',
  'colorEmission',
];

export const EMPTY_LYRICS: LyricsTrack = {
  enabled: true,
  offsetMs: 0,
  styleId: 'editorial',
  exportVisible: true,
  events: [],
};

export interface CreateProjectInput {
  title?: string;
  fps: number;
  sampleRate: number;
  /** Audio duration in seconds. The timeline uses frameCount / fps. */
  durationSec: number;
  frameCount?: number;
  resolution?: Resolution;
  aspectRatio?: AspectRatio;
  sourceArtworkRef: string;
  sourceArtworkSha256: string;
  derivedAssets: DerivedAssetRefs;
  audioSidecarRef: string;
  audioSha256: string;
  audioMime: string;
  artworkMime: string;
  cameraSnapshotRef?: string | null;
  layers?: LayerDefinition[];
  lyricsTrack?: LyricsTrack;
  presets?: StudioPreset[];
  seed?: number;
  timeline?: TimelineState;
}

export function aspectFromResolution(width: number, height: number): AspectRatio {
  if (width === height) return '1:1';
  if (width > height) return Math.abs(width / height - 16 / 9) < 0.02 ? '16:9' : '16:9';
  if (height / width > 1.5) return '9:16';
  return Math.abs(width / height - 4 / 5) < 0.02 ? '4:5' : '4:3';
}

export function createStudioProject(input: CreateProjectInput): StudioProject {
  if (!Number.isInteger(input.fps) || input.fps <= 0) throw new Error('Project fps must be a positive integer');
  if (!Number.isInteger(input.sampleRate) || input.sampleRate <= 0) throw new Error('Project sampleRate must be an integer');
  const frameCount = input.frameCount ?? totalFrames(input.durationSec, input.fps);
  if (!Number.isInteger(frameCount) || frameCount <= 0) throw new Error('frameCount must be a positive integer');
  const fps = input.fps;
  const resolution = input.resolution ?? { width: 1920, height: 1080 };
  const presets = input.presets ?? createBuiltInPresets();
  const layers = input.layers ?? createBaseLayers();
  const now = new Date().toISOString();
  return {
    format: PROJECT_FORMAT,
    title: input.title ?? 'Untitled Tone-Splat',
    fps,
    sampleRate: input.sampleRate,
    frameCount,
    durationSec: frameCount / fps,
    frameIndex: 0,
    ptsUs: ptsUs(0, fps),
    resolution,
    aspectRatio: input.aspectRatio ?? aspectFromResolution(resolution.width, resolution.height),
    seed: input.seed ?? 1337,
    sourceArtworkRef: input.sourceArtworkRef,
    sourceArtworkSha256: input.sourceArtworkSha256,
    derivedAssets: { ...input.derivedAssets },
    audioSidecarRef: input.audioSidecarRef,
    audioSha256: input.audioSha256,
    audioMime: input.audioMime,
    artworkMime: input.artworkMime,
    cameraSnapshotRef: input.cameraSnapshotRef ?? null,
    layers,
    lyricsTrack: input.lyricsTrack ?? { ...EMPTY_LYRICS, events: [] },
    presets,
    activePresetId: presets[0]?.id ?? 'ember-bloom',
    exportSettings: { ...DEFAULT_EXPORT_SETTINGS, width: resolution.width, height: resolution.height },
    timeline: input.timeline ?? defaultTimeline(frameCount / fps),
    createdAt: now,
    updatedAt: now,
  };
}

export function cloneProject(project: StudioProject): StudioProject {
  return JSON.parse(JSON.stringify(project)) as StudioProject;
}

/** Update the editing playhead and its integer PTS. The stored frameIndex never drives export. */
export function withPlayhead(project: StudioProject, frameIndex: number): StudioProject {
  const next = cloneProject(project);
  const clamped = Math.max(0, Math.min(project.frameCount - 1, Math.round(frameIndex)));
  next.frameIndex = clamped;
  next.ptsUs = ptsUs(clamped, project.fps);
  return next;
}

/** Switch a preset without touching assets, lyrics, timing, or renderer resources. */
export function applyPreset(project: StudioProject, presetId: string): StudioProject {
  const preset = project.presets.find((p) => p.id === presetId);
  if (!preset) throw new Error(`Preset not found: ${presetId}`);
  const next = cloneProject(project);
  next.activePresetId = preset.id;
  next.layers = preset.layers.map((l) => ({ ...l, params: { ...l.params } }));
  next.lyricsTrack.styleId = String(next.layers.find((l) => l.kind === 'lyrics')?.params.style ?? next.lyricsTrack.styleId);
  next.updatedAt = new Date().toISOString();
  return next;
}

export function savePreset(project: StudioProject, id: string, name: string): StudioProject {
  const next = cloneProject(project);
  const preset: StudioPreset = {
    id,
    name,
    builtIn: false,
    layers: next.layers.map((l) => ({ ...l, params: { ...l.params } })),
  };
  const existing = next.presets.findIndex((p) => p.id === id);
  if (existing >= 0) next.presets[existing] = preset;
  else next.presets.push(preset);
  next.activePresetId = id;
  next.updatedAt = new Date().toISOString();
  return next;
}

export function updateLayer(
  project: StudioProject,
  layerId: string,
  patch: Partial<LayerDefinition>,
  paramsPatch?: Record<string, number | string | boolean>,
): StudioProject {
  const next = cloneProject(project);
  const layer = next.layers.find((l) => l.layerId === layerId);
  if (!layer) throw new Error(`Layer not found: ${layerId}`);
  Object.assign(layer, patch);
  if (paramsPatch) layer.params = { ...layer.params, ...paramsPatch };
  if (layer.kind === 'lyrics' && typeof layer.params.style === 'string') next.lyricsTrack.styleId = layer.params.style;
  next.updatedAt = new Date().toISOString();
  return next;
}

export interface ValidationResult {
  ok: boolean;
  errors: string[];
}

const SHA256_RE = /^[a-f0-9]{64}$/;
const REF_RE = /^[A-Za-z0-9._/-]+$/;

export function validateProject(value: unknown): ValidationResult {
  const errors: string[] = [];
  const p = value as Partial<StudioProject> | null;
  if (!p || typeof p !== 'object') return { ok: false, errors: ['Project must be a JSON object'] };
  if (p.format !== PROJECT_FORMAT) errors.push(`format must be "${PROJECT_FORMAT}"`);
  if (!Number.isInteger(p.fps) || (p.fps as number) <= 0) errors.push('fps must be a positive integer');
  if (!Number.isInteger(p.sampleRate) || (p.sampleRate as number) <= 0) errors.push('sampleRate must be a positive integer');
  if (!Number.isInteger(p.frameCount) || (p.frameCount as number) <= 0) errors.push('frameCount must be a positive integer');
  if (!Number.isInteger(p.frameIndex) || (p.frameIndex as number) < 0) errors.push('frameIndex must be a non-negative integer');
  if (Number.isInteger(p.fps) && Number.isInteger(p.frameCount) && Number.isInteger(p.frameIndex)) {
    if ((p.frameIndex as number) >= (p.frameCount as number)) errors.push('frameIndex must be less than frameCount');
    if (typeof p.ptsUs !== 'number' || p.ptsUs !== Math.floor(((p.frameIndex as number) * 1_000_000) / (p.fps as number))) {
      errors.push('ptsUs must equal floor(frameIndex * 1_000_000 / fps)');
    }
    if (typeof p.durationSec !== 'number' || Math.abs(p.durationSec - (p.frameCount as number) / (p.fps as number)) > 1e-6) {
      errors.push('durationSec must equal frameCount / fps');
    }
  }
  for (const key of ['sourceArtworkRef', 'audioSidecarRef', 'sourceArtworkSha256', 'audioSha256'] as const) {
    if (typeof p[key] !== 'string' || !(p[key] as string).length) errors.push(`${key} is required`);
  }
  if (typeof p.sourceArtworkRef === 'string' && !REF_RE.test(p.sourceArtworkRef)) errors.push('sourceArtworkRef is not a safe relative path');
  if (typeof p.audioSidecarRef === 'string' && !REF_RE.test(p.audioSidecarRef)) errors.push('audioSidecarRef is not a safe relative path');
  if (typeof p.sourceArtworkSha256 === 'string' && !SHA256_RE.test(p.sourceArtworkSha256)) errors.push('sourceArtworkSha256 must be a 64-character lowercase SHA-256');
  if (typeof p.audioSha256 === 'string' && !SHA256_RE.test(p.audioSha256)) errors.push('audioSha256 must be a 64-character lowercase SHA-256');
  const derived = p.derivedAssets;
  if (!derived || typeof derived !== 'object') errors.push('derivedAssets is required');
  else {
    for (const key of ['heightMapRef', 'normalMapRef', 'pinMaskRef'] as const) {
      if (typeof derived[key] !== 'string' || !REF_RE.test(derived[key] || '')) errors.push(`derivedAssets.${key} must be a relative path`);
    }
  }
  if (!p.resolution || !Number.isInteger(p.resolution.width) || !Number.isInteger(p.resolution.height) || p.resolution.width <= 0 || p.resolution.height <= 0) {
    errors.push('resolution must have positive integer width and height');
  }
  if (!Array.isArray(p.layers) || p.layers.length === 0) errors.push('layers must be a non-empty array');
  else {
    const kinds = new Set<string>();
    const ids = new Set<string>();
    for (const layer of p.layers) {
      if (!layer || typeof layer !== 'object') {
        errors.push('every layer must be an object');
        continue;
      }
      if (!EFFECT_KINDS.includes(layer.kind)) errors.push(`layer ${layer.layerId}: unknown effect kind ${layer.kind}`);
      else kinds.add(layer.kind);
      if (ids.has(layer.layerId)) errors.push(`duplicate layerId ${layer.layerId}`);
      ids.add(layer.layerId);
      if (!(layer.blendMode in BLEND_MODE_CODES)) errors.push(`layer ${layer.layerId}: bad blendMode`);
      if (!BAND_SOURCES.includes(layer.bandSource)) errors.push(`layer ${layer.layerId}: bad bandSource`);
      if (!(layer.pinMaskId in PIN_MASK_CODES)) errors.push(`layer ${layer.layerId}: bad pinMaskId`);
      if (typeof layer.intensity !== 'number' || layer.intensity < 0 || layer.intensity > 1) errors.push(`layer ${layer.layerId}: intensity must be 0..1`);
      if (typeof layer.flowSpeed !== 'number') errors.push(`layer ${layer.layerId}: flowSpeed must be numeric`);
      if (!Number.isInteger(layer.seed)) errors.push(`layer ${layer.layerId}: seed must be an integer`);
      if (typeof layer.exportVisible !== 'boolean') errors.push(`layer ${layer.layerId}: exportVisible must be boolean`);
      if (typeof layer.enabled !== 'boolean') errors.push(`layer ${layer.layerId}: enabled must be boolean`);
      if (!layer.params || typeof layer.params !== 'object') errors.push(`layer ${layer.layerId}: params object is required`);
    }
    for (const kind of EFFECT_KINDS) if (!kinds.has(kind)) errors.push(`layers must include one ${kind} effect`);
  }
  const lt = p.lyricsTrack;
  if (!lt || typeof lt !== 'object') errors.push('lyricsTrack is required');
  else {
    if (typeof lt.enabled !== 'boolean') errors.push('lyricsTrack.enabled must be boolean');
    if (typeof lt.offsetMs !== 'number') errors.push('lyricsTrack.offsetMs must be numeric');
    if (typeof lt.styleId !== 'string') errors.push('lyricsTrack.styleId must be a string');
    if (typeof lt.exportVisible !== 'boolean') errors.push('lyricsTrack.exportVisible must be boolean');
    if (!Array.isArray(lt.events)) errors.push('lyricsTrack.events must be an array');
    else {
      for (const event of lt.events) {
        if (!event || !Array.isArray(event.words) || typeof event.startMs !== 'number' || typeof event.endMs !== 'number') {
          errors.push('every lyric event needs startMs, endMs, and words[]');
          break;
        }
      }
    }
  }
  if (!Array.isArray(p.presets) || p.presets.length === 0) errors.push('presets must be a non-empty array');
  if (typeof p.durationSec === 'number') errors.push(...validateTimeline(p.timeline, p.durationSec));
  return { ok: errors.length === 0, errors };
}

export function assertValidProject(value: unknown): asserts value is StudioProject {
  const result = validateProject(value);
  if (!result.ok) throw new Error(`Invalid studio-project.v1.json:\n${result.errors.join('\n')}`);
}

/** Rebuild a project loaded from disk, preserving its layers but normalizing derived timing. */
export function rehydrateProject(raw: unknown): StudioProject {
  assertValidProject(raw);
  const next = cloneProject(raw);
  next.frameIndex = Math.max(0, Math.min(next.frameCount - 1, Math.round(next.frameIndex)));
  next.ptsUs = ptsUs(next.frameIndex, next.fps);
  next.durationSec = next.frameCount / next.fps;
  next.timeline = ensureTimeline(next.timeline, next.durationSec);
  return next;
}
