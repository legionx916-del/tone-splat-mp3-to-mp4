/**
 * Dev-only generator for the cross-platform shader histogram parity fixture.
 * Open /parity.html in the Vite dev server. The page renders the fixture with the real
 * WebGL2 renderer, then exposes window.__parityFixture and a download button.
 * Copy the downloaded JSON into:
 *   packages/engine-core/fixtures/shader-parity-histogram.json
 *   apps/android-studio/app/src/androidTest/assets/shader-parity-histogram.json
 */
import {
  createBaseLayers,
  createBuiltInPresets,
  createStudioProject,
  deriveImpastoMaps,
  histogramFromRgba,
  type AudioFeatureFrame,
  type LayerDefinition,
} from '@tonesplat/engine-core';
import { StudioRenderer } from '../renderer/StudioRenderer';
import artworkUrl from '../../../../packages/engine-core/fixtures/shader-parity-artwork.png';
import artworkDataUrl from '../../../../packages/engine-core/fixtures/shader-parity-artwork.png?inline';

const WIDTH = 640;
const HEIGHT = 360;
const FRAME_INDEX = 137;
const FPS = 30;
const FIXTURE_FRAME: AudioFeatureFrame = {
  timeSec: FRAME_INDEX / FPS,
  frameIndex: FRAME_INDEX,
  bass: 0.78,
  mids: 0.52,
  highs: 0.34,
  rms: 0.61,
  transient: 0.71,
  beatPhase: 0.42,
  activeWordIndex: -1,
};

const log = document.getElementById('log') as HTMLPreElement;
const button = document.getElementById('download') as HTMLButtonElement;

function loadImage(src: string): Promise<HTMLImageElement> {
  return new Promise((resolve, reject) => {
    const img = new Image();
    img.onload = () => resolve(img);
    img.onerror = () => reject(new Error(`Could not load ${src}`));
    img.src = src;
  });
}

async function generate(): Promise<void> {
  log.textContent = 'Loading fixture artwork…';
  const image = await loadImage(artworkUrl);
  const pixelCanvas = document.createElement('canvas');
  pixelCanvas.width = image.naturalWidth;
  pixelCanvas.height = image.naturalHeight;
  const pctx = pixelCanvas.getContext('2d', { willReadFrequently: true });
  if (!pctx) throw new Error('2D canvas unavailable');
  pctx.drawImage(image, 0, 0);
  const pixels = pctx.getImageData(0, 0, pixelCanvas.width, pixelCanvas.height);
  const maps = deriveImpastoMaps(pixels);
  const toBitmap = async (data: Uint8ClampedArray, w: number, h: number): Promise<ImageBitmap> =>
    createImageBitmap(new ImageData(new Uint8ClampedArray(data), w, h));
  const [artwork, height, normal, pin] = await Promise.all([
    createImageBitmap(image),
    toBitmap(maps.heightMap, maps.width, maps.height),
    toBitmap(maps.normalMap, maps.width, maps.height),
    toBitmap(maps.pinMask, maps.width, maps.height),
  ]);

  // A complete layer stack from the shipped presets, so the fixture exercises every effect branch.
  const layers: LayerDefinition[] = createBaseLayers();
  const presets = createBuiltInPresets();
  const ion = presets.find((preset) => preset.id === 'ion-splay');
  if (ion) {
    for (const layer of ion.layers) {
      const target = layers.find((item) => item.layerId === layer.layerId);
      if (target) Object.assign(target, JSON.parse(JSON.stringify(layer)));
    }
  }

  const seed = 1337;
  const sha = 'a'.repeat(64);
  const project = createStudioProject({
    title: 'Shader Parity',
    fps: FPS,
    sampleRate: 48000,
    durationSec: 8,
    resolution: { width: WIDTH, height: HEIGHT },
    sourceArtworkRef: `artwork/${sha}.png`,
    sourceArtworkSha256: sha,
    derivedAssets: {
      heightMapRef: `derived/${sha}.height.png`,
      normalMapRef: `derived/${sha}.normal.png`,
      pinMaskRef: `derived/${sha}.pin.png`,
    },
    audioSidecarRef: `audio/${sha}.wav`,
    audioSha256: sha,
    audioMime: 'audio/wav',
    artworkMime: 'image/png',
    layers,
    seed,
  });
  project.lyricsTrack.enabled = false;
  project.exportSettings.width = WIDTH;
  project.exportSettings.height = HEIGHT;

  log.textContent = 'Rendering fixture frame with WebGL2…';
  const view = document.getElementById('preview') as HTMLCanvasElement;
  const renderer = new StudioRenderer(view);
  renderer.setSize(WIDTH, HEIGHT);
  renderer.setArtwork({ artwork, height, normal, pin, artworkAspect: artwork.width / artwork.height });
  renderer.setCamera(null);
  renderer.resetFeedback();
  renderer.renderFrame(FIXTURE_FRAME, project, { exported: true });
  const histogram = histogramFromRgba(renderer.readPixels(), 32);
  renderer.dispose();

  const fixture = {
    fixture: 'shader-parity-histogram-v1',
    description:
      'Canonical Tone-Splat shader parity fixture. Rendered with the WebGL2 StudioRenderer at one fixed frame; Android ShaderParityTest renders the same layers/frame/artwork through GLES3 and compares histograms.',
    width: WIDTH,
    height: HEIGHT,
    seed,
    frame: FIXTURE_FRAME,
    layers,
    histogram,
    tolerance: 0.055,
    artworkBase64: artworkDataUrl.replace(/^data:[^,]+,/, ''),
  };
  (window as unknown as { __parityFixture?: typeof fixture }).__parityFixture = fixture;
  button.disabled = false;
  button.onclick = () => {
    const blob = new Blob([JSON.stringify(fixture, null, 2)], { type: 'application/json' });
    const a = document.createElement('a');
    a.href = URL.createObjectURL(blob);
    a.download = 'shader-parity-histogram.json';
    a.click();
    setTimeout(() => URL.revokeObjectURL(a.href), 5000);
  };
  log.textContent = JSON.stringify(
    {
      fixture: fixture.fixture,
      size: `${WIDTH}x${HEIGHT}`,
      frameIndex: FRAME_INDEX,
      layers: layers.length,
      meanRgb: histogram.meanRgb.map((v: number) => Number(v.toFixed(3))),
      jsonBytes: JSON.stringify(fixture).length,
    },
    null,
    2,
  );
}

generate().catch((err) => {
  log.textContent = `Fixture generation failed: ${err instanceof Error ? err.message : String(err)}`;
  (window as unknown as { __parityError?: string }).__parityError = String(err);
});
