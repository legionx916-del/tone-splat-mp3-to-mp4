import type { AudioFeatureFrame, BandSource, BlendMode, LayerDefinition, LayerModulation, PinMaskId } from './types';

export const PIN_MASK_CODES: Record<PinMaskId, number> = {
  none: 0,
  edges: 1,
  focal: 2,
  edgeFocal: 3,
  border: 4,
};

export const BLEND_MODE_CODES: Record<BlendMode, number> = {
  NORMAL: 0,
  ADD: 1,
  SCREEN: 2,
  MASKED: 3,
};

export const BAND_SOURCES: readonly BandSource[] = ['bass', 'mids', 'highs', 'rms', 'transient', 'beatPhase'];

/** Non-camera layers use blend mode as a light weight so every modulation field stays active. */
export const BLEND_LIGHT_WEIGHT: Record<BlendMode, number> = {
  NORMAL: 0.6,
  ADD: 1,
  SCREEN: 0.8,
  MASKED: 0.65,
};

export function clamp01(v: number): number {
  return v < 0 ? 0 : v > 1 ? 1 : Number.isFinite(v) ? v : 0;
}

/** Read the audio band named by the LayerModulation contract. No other envelope access is allowed. */
export function sampleBandSource(frame: AudioFeatureFrame, source: BandSource): number {
  return clamp01(frame[source]);
}

export interface ResolvedModulation {
  layerId: string;
  blendModeCode: number;
  blendWeight: number;
  bandSource: BandSource;
  bandValue: number;
  /** intensity * bandValue, gated to 0 when this layer is hidden for the current sink. */
  drive: number;
  /** True when the layer is enabled for this sink (preview always, export respects exportVisible). */
  active: boolean;
  flowSpeed: number;
  seed: number;
  pinMaskCode: number;
  visible: boolean;
}

/**
 * Resolve one LayerModulation against one AudioFeatureFrame.
 * exported=true applies exportVisible. Preview shows the full editable stack.
 */
export function resolveLayerModulation(
  layer: LayerModulation & { enabled?: boolean },
  frame: AudioFeatureFrame,
  exported: boolean,
): ResolvedModulation {
  const blendWeight = BLEND_LIGHT_WEIGHT[layer.blendMode];
  const visible = layer.enabled !== false && (!exported || layer.exportVisible);
  const bandValue = sampleBandSource(frame, layer.bandSource);
  const drive = visible ? clamp01(layer.intensity) * bandValue * blendWeight : 0;
  return {
    layerId: layer.layerId,
    blendModeCode: BLEND_MODE_CODES[layer.blendMode] ?? 0,
    blendWeight,
    bandSource: layer.bandSource,
    bandValue,
    drive,
    active: visible,
    flowSpeed: layer.flowSpeed,
    seed: layer.seed,
    pinMaskCode: PIN_MASK_CODES[layer.pinMaskId] ?? 0,
    visible,
  };
}

export function numParam(layer: LayerDefinition, key: string, fallback: number): number {
  const v = layer.params[key];
  return typeof v === 'number' && Number.isFinite(v) ? v : fallback;
}

export function strParam(layer: LayerDefinition, key: string, fallback: string): string {
  const v = layer.params[key];
  return typeof v === 'string' ? v : fallback;
}
