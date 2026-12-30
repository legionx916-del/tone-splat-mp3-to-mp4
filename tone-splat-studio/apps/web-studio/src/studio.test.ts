import { describe, expect, it } from 'vitest';
import { createHash } from 'node:crypto';
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { dirname, resolve } from 'node:path';
import {
  EFFECT_KINDS,
  compareHistograms,
  createStudioProject,
  ptsUs,
  rehydrateProject,
  resolveLayerModulation,
  validateProject,
  type AudioFeatureFrame,
  type FrameHistogram,
  type LayerDefinition,
} from '@tonesplat/engine-core';
import { collectAssetRefs } from './storage/bundle';

const here = dirname(fileURLToPath(import.meta.url));
const fixturesDir = resolve(here, '../../../packages/engine-core/fixtures');

interface ParityFixture {
  fixture: string;
  width: number;
  height: number;
  seed: number;
  frame: AudioFeatureFrame;
  layers: LayerDefinition[];
  histogram: FrameHistogram;
  tolerance: number;
  artworkBase64: string;
}

function readParityFixture(): ParityFixture {
  return JSON.parse(readFileSync(resolve(fixturesDir, 'shader-parity-histogram.json'), 'utf8')) as ParityFixture;
}

function baseProject() {
  const sha = 'b'.repeat(64);
  return createStudioProject({
    title: 'Web test',
    fps: 60,
    sampleRate: 48000,
    durationSec: 180,
    resolution: { width: 1920, height: 1080 },
    sourceArtworkRef: `artwork/${sha}.png`,
    sourceArtworkSha256: sha,
    derivedAssets: {
      heightMapRef: `derived/${sha}.height.png`,
      normalMapRef: `derived/${sha}.normal.png`,
      pinMaskRef: `derived/${sha}.pin.png`,
    },
    audioSidecarRef: `audio/${sha}.mp3`,
    audioSha256: sha,
    audioMime: 'audio/mpeg',
    artworkMime: 'image/png',
  });
}

describe('web project bundle manifest', () => {
  it('keeps the 180 s @ 60 fps timeline exact and PTS integer', () => {
    const project = baseProject();
    expect(project.frameCount).toBe(10_800);
    expect(project.durationSec).toBe(180);
    expect(ptsUs(10_799, 60)).toBe(179_983_333);
    const raw = JSON.parse(JSON.stringify(project));
    const hydrated = rehydrateProject(raw);
    expect(validateProject(hydrated).ok).toBe(true);
    expect(hydrated.frameCount).toBe(10_800);
  });

  it('collects source artwork, all derived maps, audio, and camera snapshot refs for the bundle', () => {
    const project = baseProject();
    project.cameraSnapshotRef = `camera/${'c'.repeat(64)}.png`;
    const refs = collectAssetRefs(project);
    expect(new Set(refs).size).toBe(refs.length);
    expect(refs).toEqual(expect.arrayContaining([
      project.sourceArtworkRef,
      project.derivedAssets.heightMapRef,
      project.derivedAssets.normalMapRef,
      project.derivedAssets.pinMaskRef,
      project.audioSidecarRef,
      project.cameraSnapshotRef,
    ]));
    project.cameraSnapshotRef = null;
    expect(collectAssetRefs(project)).not.toContain('camera/null');
  });
});

describe('cross-platform shader parity fixture', () => {
  const fixture = readParityFixture();

  it('embeds the exact artwork snapshot used by the WebGL2 histogram', () => {
    const bytes = Buffer.from(fixture.artworkBase64, 'base64');
    const png = readFileSync(resolve(fixturesDir, 'shader-parity-artwork.png'));
    expect(bytes.subarray(0, 8).toString('hex')).toBe('89504e470d0a1a0a');
    expect(bytes.equals(png)).toBe(true);
    const sha = createHash('sha256').update(bytes).digest('hex');
    expect(sha).toMatch(/^[0-9a-f]{64}$/);
    expect(fixture.width).toBe(640);
    expect(fixture.height).toBe(360);
  });

  it('covers all eight effects and drives every one through LayerModulation', () => {
    expect(fixture.fixture).toBe('shader-parity-histogram-v1');
    const kinds = fixture.layers.map((layer) => layer.kind);
    for (const kind of EFFECT_KINDS) expect(kinds).toContain(kind);
    expect(fixture.frame.timeSec).toBeCloseTo(fixture.frame.frameIndex / 30, 10);
    for (const layer of fixture.layers) {
      const resolved = resolveLayerModulation(layer, fixture.frame, true);
      expect(resolved.layerId).toBe(layer.layerId);
      expect(resolved.drive).toBeGreaterThanOrEqual(0);
      expect(resolved.drive).toBeLessThanOrEqual(1);
      expect(resolved.flowSpeed).toBe(layer.flowSpeed);
      expect(resolved.pinMaskCode).toBeGreaterThanOrEqual(0);
    }
    // Disabling export visibility must mute the same effect without touching timing.
    const hidden = fixture.layers.map((layer) => ({ ...layer, exportVisible: false }));
    for (const layer of hidden) {
      expect(resolveLayerModulation(layer, fixture.frame, true).drive).toBe(0);
    }
  });

  it('stores normalized histograms that pass strict self-parity and reject a shifted frame', () => {
    const h = fixture.histogram;
    expect(h.bins).toBe(32);
    expect(h.pixels).toBe(fixture.width * fixture.height);
    for (const channel of [h.r, h.g, h.b, h.luma]) {
      expect(channel).toHaveLength(32);
      expect(channel.reduce((a, b) => a + b, 0)).toBeCloseTo(1, 9);
    }
    const self = compareHistograms(h, h, 0.000001);
    expect(self.ok).toBe(true);
    const shifted: FrameHistogram = {
      ...h,
      r: [...h.r.slice(1), 0],
      g: [...h.g.slice(1), 0],
      b: [...h.b.slice(1), 0],
      luma: [...h.luma.slice(1), 0],
      meanRgb: [h.meanRgb[0] + 40, h.meanRgb[1] + 40, h.meanRgb[2] + 40],
    };
    expect(compareHistograms(h, shifted, fixture.tolerance).ok).toBe(false);
  });

  it('keeps the Android androidTest copy byte-identical to the canonical fixture', () => {
    const androidCopy = resolve(
      here,
      '../../android-studio/app/src/androidTest/assets/shader-parity-histogram.json',
    );
    const canonical = readFileSync(resolve(fixturesDir, 'shader-parity-histogram.json'));
    expect(readFileSync(androidCopy).equals(canonical)).toBe(true);
  });
});
