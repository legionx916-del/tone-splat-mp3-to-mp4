/** Shared contracts for Tone-Splat Studio. Web and Android use these exact names. */

export const PROJECT_FORMAT = 'studio-project.v1' as const;

export type BlendMode = 'NORMAL' | 'ADD' | 'SCREEN' | 'MASKED';
export type BandSource = 'bass' | 'mids' | 'highs' | 'rms' | 'transient' | 'beatPhase';
export type PinMaskId = 'none' | 'edges' | 'focal' | 'edgeFocal' | 'border';
export type EffectKind =
  | 'impasto'
  | 'ripples'
  | 'splat'
  | 'particles'
  | 'feedback'
  | 'cameraWarp'
  | 'lyrics'
  | 'colorEmission';

export type LayerParamValue = number | string | boolean;

/**
 * One modulation record drives every effect. No effect may read a clock or
 * an audio envelope directly. The renderer resolves this record per frame.
 */
export interface LayerModulation {
  layerId: string;
  blendMode: BlendMode;
  bandSource: BandSource;
  intensity: number;
  pinMaskId: PinMaskId;
  flowSpeed: number;
  seed: number;
  exportVisible: boolean;
}

export interface LayerDefinition extends LayerModulation {
  kind: EffectKind;
  name: string;
  enabled: boolean;
  params: Record<string, LayerParamValue>;
}

/** Frozen audio feature contract. One record per video frame. */
export interface AudioFeatureFrame {
  timeSec: number;
  frameIndex: number;
  bass: number;
  mids: number;
  highs: number;
  rms: number;
  transient: number;
  beatPhase: number;
  activeWordIndex: number;
}

export interface LyricWord {
  index: number;
  text: string;
  startMs: number;
  endMs: number;
  confidence: number;
}

export interface LyricEvent {
  id: string;
  startMs: number;
  endMs: number;
  text: string;
  words: LyricWord[];
}

export interface LyricsTrack {
  enabled: boolean;
  offsetMs: number;
  styleId: string;
  exportVisible: boolean;
  events: LyricEvent[];
}

export interface Resolution {
  width: number;
  height: number;
}

export type AspectRatio = '16:9' | '9:16' | '1:1' | '4:3' | '4:5';

export interface DerivedAssetRefs {
  heightMapRef: string;
  normalMapRef: string;
  pinMaskRef: string;
}

export interface StudioPreset {
  id: string;
  name: string;
  builtIn: boolean;
  layers: LayerDefinition[];
}

export type TransitionKind = 'cut' | 'fade' | 'slide' | 'zoom' | 'splatWipe';
export type CutMode = 'beat' | 'twoBeats' | 'bar' | 'bigMoments';
export type LengthMode = '15' | '30' | '60' | 'whole';
export type TimelineEffectKind =
  | 'beatPulse' | 'shake' | 'glitch' | 'filmGrain' | 'vignette' | 'lightLeak'
  | 'sparkles' | 'kaleidoscope' | 'neonGlow' | 'splatBurst' | 'blur' | 'sharpen'
  | 'liquidMirror' | 'drizzle' | 'bubbles'
  | 'gradeWarm' | 'gradeCold' | 'gradeNoir' | 'gradeVivid';

export interface TimelineClip {
  id: string;
  assetRef: string;
  name: string;
  startSec: number;
  endSec: number;
  layer: number;
  transition: TransitionKind;
  transitionSec: number;
  opacity: number;
  scale: number;
  /** image photo, or video (camera performance take). Defaults to image. */
  mediaType?: 'image' | 'video';
  /** Offset into a recorded video clip where this timeline window starts. */
  sourceStartSec?: number;
}

export interface TimelineEffect {
  id: string;
  kind: TimelineEffectKind;
  intensity: number;
  startSec: number;
  endSec: number;
  enabled: boolean;
  /** Per-effect beat envelope decay: higher = snappier hit on the beat. */
  beatDecay: number;
}

export type OverlayKind = 'text' | 'star' | 'bolt' | 'splat' | 'ring';
export interface TimelineOverlay {
  id: string;
  kind: OverlayKind;
  text: string;
  startSec: number;
  endSec: number;
  x: number;
  y: number;
  size: number;
  color: string;
}

export interface BeatMarker {
  id: string;
  timeSec: number;
  source: 'auto' | 'manual';
  strength: number;
}

/** Song-first timeline: the song defines length; photos/effects/overlays sit on it. */
export interface TimelineState {
  clips: TimelineClip[];
  effects: TimelineEffect[];
  overlays: TimelineOverlay[];
  beats: BeatMarker[];
  cutMode: CutMode;
  lengthMode: LengthMode;
  snapToBeats: boolean;
  sectionIntensity: boolean;
  exportPresetId: string;
}

export interface ExportSettings {
  width: number;
  height: number;
  videoBitrate: number;
  audioBitrate: number;
  keyFrameIntervalSec: number;
}

/** Contents of studio-project.v1.json. Asset refs are relative paths inside a .tsplat bundle. */
export interface StudioProject {
  format: typeof PROJECT_FORMAT;
  title: string;
  fps: number;
  sampleRate: number;
  frameCount: number;
  durationSec: number;
  frameIndex: number;
  /** Always floor(frameIndex * 1_000_000 / fps). */
  ptsUs: number;
  resolution: Resolution;
  aspectRatio: AspectRatio;
  seed: number;
  sourceArtworkRef: string;
  sourceArtworkSha256: string;
  derivedAssets: DerivedAssetRefs;
  audioSidecarRef: string;
  audioSha256: string;
  audioMime: string;
  artworkMime: string;
  cameraSnapshotRef: string | null;
  layers: LayerDefinition[];
  lyricsTrack: LyricsTrack;
  presets: StudioPreset[];
  activePresetId: string;
  exportSettings: ExportSettings;
  /** Optional for projects saved before the timeline existed; rehydrate fills it. */
  timeline?: TimelineState;
  createdAt: string;
  updatedAt: string;
}

export const DEFAULT_EXPORT_SETTINGS: ExportSettings = {
  width: 1920,
  height: 1080,
  videoBitrate: 12_000_000,
  audioBitrate: 192_000,
  keyFrameIntervalSec: 2,
};

/** Analyzer output includes timing metadata that never enters AudioFeatureFrame. */
export interface AudioAnalysis {
  frames: AudioFeatureFrame[];
  bpm: number;
  frameCount: number;
  durationSec: number;
  fps: number;
  sampleRate: number;
}
