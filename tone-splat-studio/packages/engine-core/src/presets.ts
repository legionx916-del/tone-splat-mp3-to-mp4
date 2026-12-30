import type { LayerDefinition, StudioPreset } from './types';

export const LAYER_IDS = {
  impasto: 'impasto',
  ripples: 'ripples',
  splat: 'splat',
  particles: 'particles',
  feedback: 'feedback',
  cameraWarp: 'cameraWarp',
  lyrics: 'lyrics',
  colorEmission: 'colorEmission',
} as const;

export type EffectLayerId = (typeof LAYER_IDS)[keyof typeof LAYER_IDS];

export function createBaseLayers(): LayerDefinition[] {
  return [
    {
      layerId: LAYER_IDS.impasto,
      kind: 'impasto',
      name: 'Impasto relief',
      enabled: true,
      blendMode: 'NORMAL',
      bandSource: 'mids',
      intensity: 0.72,
      pinMaskId: 'edgeFocal',
      flowSpeed: 0.45,
      seed: 11,
      exportVisible: true,
      params: { strength: 0.72, lightAngle: 0.82, ridge: 0.9, displacement: 0.017 },
    },
    {
      layerId: LAYER_IDS.ripples,
      kind: 'ripples',
      name: 'Radial ripples',
      enabled: true,
      blendMode: 'ADD',
      bandSource: 'bass',
      intensity: 0.85,
      pinMaskId: 'focal',
      flowSpeed: 0.62,
      seed: 3,
      exportVisible: true,
      params: { frequency: 34, amplitude: 0.021, centerX: 0.5, centerY: 0.52, beatWarp: 0.55 },
    },
    {
      layerId: LAYER_IDS.splat,
      kind: 'splat',
      name: 'Tone splat shockwaves',
      enabled: true,
      blendMode: 'ADD',
      bandSource: 'transient',
      intensity: 0.88,
      pinMaskId: 'edgeFocal',
      flowSpeed: 0.8,
      seed: 19,
      exportVisible: true,
      params: { rings: 3, width: 0.075, amplitude: 0.028, glow: 0.62, frequency: 7.5 },
    },
    {
      layerId: LAYER_IDS.particles,
      kind: 'particles',
      name: 'Edge-gated flecks',
      enabled: true,
      blendMode: 'ADD',
      bandSource: 'highs',
      intensity: 0.58,
      pinMaskId: 'edges',
      flowSpeed: 0.55,
      seed: 29,
      exportVisible: true,
      params: { density: 26, speed: 0.55, size: 0.0036, edgeGate: 0.7 },
    },
    {
      layerId: LAYER_IDS.feedback,
      kind: 'feedback',
      name: 'Feedback trails',
      enabled: true,
      blendMode: 'SCREEN',
      bandSource: 'rms',
      intensity: 0.52,
      pinMaskId: 'none',
      flowSpeed: 0.3,
      seed: 5,
      exportVisible: true,
      params: { zoom: 0.012, swirl: 0.09, decay: 0.8, chroma: 0.1 },
    },
    {
      layerId: LAYER_IDS.cameraWarp,
      kind: 'cameraWarp',
      name: 'Camera warp',
      enabled: true,
      blendMode: 'SCREEN',
      bandSource: 'bass',
      intensity: 0.45,
      pinMaskId: 'focal',
      flowSpeed: 0.4,
      seed: 17,
      exportVisible: true,
      params: { warp: 0.02, opacity: 0.9, mirror: 1, feather: 0.35 },
    },
    {
      layerId: LAYER_IDS.lyrics,
      kind: 'lyrics',
      name: 'Play-along lyrics',
      enabled: true,
      blendMode: 'NORMAL',
      bandSource: 'transient',
      intensity: 0.55,
      pinMaskId: 'none',
      flowSpeed: 0.25,
      seed: 0,
      exportVisible: true,
      params: { style: 'editorial', opacity: 0.96, scale: 1, highlight: 0.82 },
    },
    {
      layerId: LAYER_IDS.colorEmission,
      kind: 'colorEmission',
      name: 'Colour emission',
      enabled: true,
      blendMode: 'ADD',
      bandSource: 'highs',
      intensity: 0.6,
      pinMaskId: 'none',
      flowSpeed: 0.18,
      seed: 7,
      exportVisible: true,
      params: { hueShift: 0.05, saturation: 1.08, contrast: 1.06, glow: 0.42, tintR: 1, tintG: 0.46, tintB: 0.24 },
    },
  ];
}

function variant(
  id: string,
  name: string,
  edit: (layers: LayerDefinition[]) => void,
): StudioPreset {
  const layers = createBaseLayers().map((l) => ({ ...l, params: { ...l.params } }));
  edit(layers);
  return { id, name, builtIn: true, layers };
}

function layer(layers: LayerDefinition[], id: string): LayerDefinition {
  const found = layers.find((l) => l.layerId === id);
  if (!found) throw new Error(`Preset references a missing layer: ${id}`);
  return found;
}

/** Built-in looks. Switching presets swaps LayerModulation records only; GPU resources stay alive. */
export function createBuiltInPresets(): StudioPreset[] {
  return [
    variant('ember-bloom', 'Ember Bloom', (layers) => {
      // Base layers are already tuned for this look.
      void layers;
    }),
    variant('ion-splay', 'Ion Splay', (layers) => {
      layer(layers, LAYER_IDS.ripples).intensity = 0.96;
      layer(layers, LAYER_IDS.ripples).params.frequency = 42;
      layer(layers, LAYER_IDS.ripples).params.amplitude = 0.026;
      layer(layers, LAYER_IDS.splat).intensity = 1.0;
      layer(layers, LAYER_IDS.splat).params.glow = 0.82;
      layer(layers, LAYER_IDS.feedback).intensity = 0.68;
      layer(layers, LAYER_IDS.feedback).params.swirl = 0.16;
      layer(layers, LAYER_IDS.feedback).params.chroma = 0.18;
      layer(layers, LAYER_IDS.cameraWarp).blendMode = 'ADD';
      Object.assign(layer(layers, LAYER_IDS.colorEmission).params, { tintR: 0.2, tintG: 0.85, tintB: 1, glow: 0.58 });
      Object.assign(layer(layers, LAYER_IDS.impasto).params, { strength: 0.6, lightAngle: -0.6 });
    }),
    variant('oil-and-neon', 'Oil & Neon', (layers) => {
      layer(layers, LAYER_IDS.impasto).intensity = 0.9;
      layer(layers, LAYER_IDS.impasto).bandSource = 'bass';
      layer(layers, LAYER_IDS.impasto).params.strength = 0.92;
      layer(layers, LAYER_IDS.splat).intensity = 0.68;
      layer(layers, LAYER_IDS.particles).intensity = 0.4;
      layer(layers, LAYER_IDS.lyrics).params.style = 'bold';
      Object.assign(layer(layers, LAYER_IDS.colorEmission).params, { tintR: 1, tintG: 0.35, tintB: 0.55, saturation: 1.16 });
    }),
    variant('quiet-ink', 'Quiet Ink', (layers) => {
      layer(layers, LAYER_IDS.impasto).intensity = 0.66;
      layer(layers, LAYER_IDS.ripples).intensity = 0.55;
      layer(layers, LAYER_IDS.ripples).params.amplitude = 0.013;
      layer(layers, LAYER_IDS.ripples).bandSource = 'mids';
      layer(layers, LAYER_IDS.splat).intensity = 0.52;
      layer(layers, LAYER_IDS.particles).intensity = 0.26;
      layer(layers, LAYER_IDS.feedback).intensity = 0.36;
      layer(layers, LAYER_IDS.feedback).params.decay = 0.7;
      layer(layers, LAYER_IDS.lyrics).params.style = 'minimal';
      Object.assign(layer(layers, LAYER_IDS.colorEmission).params, { tintR: 0.86, tintG: 0.88, tintB: 1, glow: 0.24, saturation: 0.94 });
    }),
    variant('solar-riot', 'Solar Riot', (layers) => {
      layer(layers, LAYER_IDS.impasto).intensity = 0.84;
      layer(layers, LAYER_IDS.ripples).intensity = 1.0;
      layer(layers, LAYER_IDS.ripples).bandSource = 'transient';
      layer(layers, LAYER_IDS.ripples).params.frequency = 28;
      layer(layers, LAYER_IDS.splat).intensity = 0.96;
      layer(layers, LAYER_IDS.splat).bandSource = 'bass';
      layer(layers, LAYER_IDS.particles).intensity = 0.86;
      layer(layers, LAYER_IDS.particles).bandSource = 'transient';
      layer(layers, LAYER_IDS.cameraWarp).blendMode = 'MASKED';
      Object.assign(layer(layers, LAYER_IDS.colorEmission).params, { tintR: 1, tintG: 0.7, tintB: 0.12, glow: 0.62, hueShift: 0.1 });
    }),
  ];
}
