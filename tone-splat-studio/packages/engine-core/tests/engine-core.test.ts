import { readFileSync } from 'node:fs';
import { describe, expect, it } from 'vitest';
import golden from '../fixtures/dsp-golden.json';
import {
  activeLyricAt,
  activeWordAt,
  applyPreset,
  auditFrameTimestamps,
  compareHistograms,
  createStudioProject,
  deriveImpastoMaps,
  eventsFromTokens,
  exportLyricsJson,
  extractAudioFeatures,
  formatLrc,
  histogramFromRgba,
  importLyricsJson,
  parseLrc,
  ptsUs,
  reindexEvents,
  resolveLayerModulation,
  savePreset,
  totalFrames,
  validateProject,
  withPlayhead,
  type LyricsTrack,
  type StudioProject,
} from '../src/index';
import { FIXTURE_FPS, FIXTURE_SAMPLE_RATE, generateReferencePcm } from '../scripts/referenceSignal';
import { FIXTURE_LYRICS } from '../scripts/generate-fixtures';

const SHA_A = 'a'.repeat(64);
const SHA_B = 'b'.repeat(64);

function testProject(): StudioProject {
  return createStudioProject({
    title: 'Golden Test',
    fps: 30,
    sampleRate: 48000,
    durationSec: 8,
    sourceArtworkRef: `artwork/${SHA_A}.png`,
    sourceArtworkSha256: SHA_A,
    derivedAssets: {
      heightMapRef: `derived/${SHA_A}.height.png`,
      normalMapRef: `derived/${SHA_A}.normal.png`,
      pinMaskRef: `derived/${SHA_A}.pin.png`,
    },
    audioSidecarRef: `audio/${SHA_B}.wav`,
    audioSha256: SHA_B,
    audioMime: 'audio/wav',
    artworkMime: 'image/png',
  });
}

describe('integer timing contract', () => {
  it('gives exactly 10,800 frames for 180 s at 60 fps', () => {
    expect(totalFrames(180, 60)).toBe(10_800);
    expect(totalFrames(180.0, 60)).toBe(10_800);
    expect(totalFrames(8, 30)).toBe(240);
  });

  it('uses floor(frameIndex * 1_000_000 / fps) for PTS', () => {
    expect(ptsUs(0, 60)).toBe(0);
    expect(ptsUs(1, 60)).toBe(16_666);
    expect(ptsUs(3, 60)).toBe(50_000);
    expect(ptsUs(10_799, 60)).toBe(179_983_333);
    expect(ptsUs(1, 30)).toBe(33_333);
  });

  it('detects dropped, extra, and shifted frames in the mux audit', () => {
    const submitted = Array.from({ length: 10 }, (_, i) => ptsUs(i, 30));
    expect(auditFrameTimestamps(submitted, submitted, 30).ok).toBe(true);
    const shifted = submitted.slice();
    shifted[2] += 1;
    const shiftAudit = auditFrameTimestamps(submitted, shifted, 30);
    expect(shiftAudit.ok).toBe(false);
    expect(shiftAudit.mismatches[0]).toEqual({
      frameIndex: 2,
      submittedPtsUs: submitted[2],
      muxedPtsUs: submitted[2] + 1,
    });
    const dropped = submitted.filter((_, i) => i !== 4);
    const dropAudit = auditFrameTimestamps(submitted, dropped, 30);
    expect(dropAudit.ok).toBe(false);
    expect(dropAudit.message).toContain('failed');
    expect(auditFrameTimestamps(submitted, null, 30).ok).toBe(false);
  });
});

describe('deterministic DSP golden fixture', () => {
  const pcm = generateReferencePcm();
  const analysis = extractAudioFeatures(pcm, FIXTURE_SAMPLE_RATE, FIXTURE_FPS, { lyrics: FIXTURE_LYRICS });

  it('reproduces the same PCM buffer on every run', () => {
    const again = generateReferencePcm();
    expect(again.length).toBe(pcm.length);
    expect(again[12345]).toBe(pcm[12345]);
    expect(again[300000]).toBe(pcm[300000]);
  });

  it('matches every golden AudioFeatureFrame', () => {
    expect(analysis.frameCount).toBe(golden.frameCount);
    expect(analysis.frameCount).toBe(240);
    expect(analysis.bpm).toBeCloseTo(golden.bpm, 5);
    for (let i = 0; i < golden.frames.length; i++) {
      const got = analysis.frames[i];
      const want = golden.frames[i];
      expect(got.frameIndex).toBe(want.frameIndex);
      expect(got.activeWordIndex).toBe(want.activeWordIndex);
      for (const key of ['timeSec', 'bass', 'mids', 'highs', 'rms', 'transient', 'beatPhase'] as const) {
        expect(Math.abs(got[key] - want[key]), `frame ${i} ${key}`).toBeLessThanOrEqual(1e-6);
      }
      for (const key of ['bass', 'mids', 'highs', 'rms', 'transient', 'beatPhase'] as const) {
        expect(got[key]).toBeGreaterThanOrEqual(0);
        expect(got[key]).toBeLessThanOrEqual(1);
      }
    }
  });

  it('tracks word-level activeWordIndex through the shared frame record', () => {
    expect(activeWordAt(FIXTURE_LYRICS, 1100)).toBe(0);
    expect(activeWordAt(FIXTURE_LYRICS, 1700)).toBe(2);
    expect(activeWordAt(FIXTURE_LYRICS, 4000)).toBe(-1);
    expect(analysis.frames[30].activeWordIndex).toBe(0);
    expect(analysis.frames[52].activeWordIndex).toBe(2);
  });

  it('rejects empty PCM and invalid rates', () => {
    expect(() => extractAudioFeatures(new Float32Array(0), 48000, 30)).toThrow(/empty/);
    expect(() => extractAudioFeatures(pcm, 48000, 30.5)).toThrow(/integer/);
  });
});

describe('project contract and modulation', () => {
  it('creates a valid studio-project.v1 record with all required fields', () => {
    const p = testProject();
    expect(validateProject(p).errors).toEqual([]);
    expect(p.format).toBe('studio-project.v1');
    expect(p.fps).toBe(30);
    expect(p.frameCount).toBe(240);
    expect(p.frameIndex).toBe(0);
    expect(p.ptsUs).toBe(0);
    expect(p.lyricsTrack).toMatchObject({ enabled: true, offsetMs: 0, styleId: 'editorial', exportVisible: true });
    expect(new Set(p.layers.map((l) => l.kind)).size).toBe(8);
    for (const layer of p.layers) {
      expect(layer).toHaveProperty('layerId');
      expect(layer).toHaveProperty('blendMode');
      expect(layer).toHaveProperty('bandSource');
      expect(layer).toHaveProperty('intensity');
      expect(layer).toHaveProperty('pinMaskId');
      expect(layer).toHaveProperty('flowSpeed');
      expect(layer).toHaveProperty('seed');
      expect(layer).toHaveProperty('exportVisible');
    }
    const schema = JSON.parse(readFileSync(new URL('../schemas/studio-project.v1.schema.json', import.meta.url), 'utf8'));
    for (const key of schema.required) expect(p).toHaveProperty(key);
  });

  it('updates playhead ptsUs with integer arithmetic', () => {
    const p = withPlayhead(testProject(), 17);
    expect(p.frameIndex).toBe(17);
    expect(p.ptsUs).toBe(566_666);
    expect(validateProject(p).ok).toBe(true);
    const bad = { ...p, ptsUs: 1 };
    expect(validateProject(bad).errors.join(' ')).toContain('ptsUs');
  });

  it('resolves every effect through LayerModulation, honoring exportVisible and bandSource', () => {
    const p = testProject();
    const frame = {
      timeSec: 1,
      frameIndex: 30,
      bass: 0.8,
      mids: 0.4,
      highs: 0.2,
      rms: 0.5,
      transient: 0.9,
      beatPhase: 0.25,
      activeWordIndex: 2,
    };
    for (const layer of p.layers) {
      const live = resolveLayerModulation(layer, frame, false);
      expect(live.drive).toBeGreaterThan(0);
      const exported = resolveLayerModulation({ ...layer, exportVisible: false }, frame, true);
      expect(exported.drive).toBe(0);
      expect(exported.active).toBe(false);
      const preview = resolveLayerModulation({ ...layer, exportVisible: false }, frame, false);
      expect(preview.active).toBe(true);
    }
    const hiddenLayer = { ...p.layers[0], enabled: false };
    expect(resolveLayerModulation(hiddenLayer, frame, false).drive).toBe(0);
  });

  it('switches presets without changing timing, lyrics, or project identity', () => {
    const p = withPlayhead(testProject(), 64);
    p.lyricsTrack = FIXTURE_LYRICS;
    const ion = applyPreset(p, 'ion-splay');
    expect(ion.activePresetId).toBe('ion-splay');
    expect(ion.frameIndex).toBe(64);
    expect(ion.ptsUs).toBe(p.ptsUs);
    expect(ion.lyricsTrack).toEqual(p.lyricsTrack);
    expect(ion.sourceArtworkSha256).toBe(p.sourceArtworkSha256);
    expect(ion.layers.find((l) => l.kind === 'ripples')?.intensity).toBe(0.96);
    expect(p.layers.find((l) => l.kind === 'ripples')?.intensity).toBe(0.85);
    expect(validateProject(ion).ok).toBe(true);
  });

  it('saves a custom preset from the current layer stack', () => {
    const p = testProject();
    const saved = savePreset(p, 'my-look', 'My Look');
    expect(saved.presets.some((x) => x.id === 'my-look' && !x.builtIn)).toBe(true);
    expect(validateProject(saved).ok).toBe(true);
  });

  it('rejects mutated contract fields', () => {
    const p = testProject() as unknown as Record<string, unknown>;
    expect(validateProject({ ...p, fps: 59.94 }).ok).toBe(false);
    expect(validateProject({ ...p, frameCount: 0 }).ok).toBe(false);
    expect(validateProject({ ...p, layers: [] }).ok).toBe(false);
    expect(validateProject({ ...p, sourceArtworkSha256: 'not-a-hash' }).ok).toBe(false);
  });
});

describe('lyrics pipeline types', () => {
  it('round-trips enhanced word-level LRC', () => {
    const lrc = formatLrc(FIXTURE_LYRICS);
    expect(lrc).toContain('<00:01.00>Hold');
    const parsed = parseLrc(lrc);
    expect(parsed.offsetMs).toBe(0);
    expect(parsed.events).toHaveLength(2);
    expect(parsed.events[0].words.map((w) => w.text)).toEqual(['Hold', 'the', 'light']);
    expect(parsed.events[0].words[1]).toMatchObject({ startMs: 1300, endMs: 1650 });
    expect(parsed.events[1].words[2]).toMatchObject({ startMs: 4750, endMs: 5200 });
  });

  it('parses plain LRC and splits words between line timestamps', () => {
    const parsed = parseLrc('[00:01.00]Hello bright world\n[00:04.50]Second line here\n');
    expect(parsed.events).toHaveLength(2);
    expect(parsed.events[0].endMs).toBe(4500);
    expect(parsed.events[0].words.map((w) => w.text)).toEqual(['Hello', 'bright', 'world']);
    expect(parsed.events[0].words[0].startMs).toBe(1000);
    expect(parsed.events[0].words[2].endMs).toBe(4500);
    expect(parsed.events[0].words[0].confidence).toBe(0);
  });

  it('honors offsetMs and emits active event/word/progress', () => {
    const track: LyricsTrack = { ...FIXTURE_LYRICS, offsetMs: 500 };
    const hit = activeLyricAt(track, 1700); // raw 1200 -> "Hold"
    expect(hit.event?.text).toBe('Hold the light');
    expect(hit.word?.text).toBe('Hold');
    expect(hit.progress).toBeCloseTo(0.2, 5);
    expect(activeWordAt(track, 500)).toBe(-1);
  });

  it('groups real ASR-style tokens into lines and sorts overlapping timestamps', () => {
    const events = eventsFromTokens([
      { text: ' We', startMs: 100, endMs: 320 },
      { text: ' rise.', startMs: 300, endMs: 600 },
      { text: ' We', startMs: 900, endMs: 1100 },
      { text: ' fall.', startMs: 1100, endMs: 1500 },
      { text: ' Again', startMs: 1600, endMs: 2100 },
    ]);
    expect(events.map((e) => e.text)).toEqual(['We rise.', 'We fall.', 'Again']);
    expect(events.flatMap((e) => e.words).map((w) => w.index)).toEqual([0, 1, 2, 3, 4]);
    for (const e of events) {
      for (let i = 1; i < e.words.length; i++) expect(e.words[i].startMs).toBeGreaterThanOrEqual(e.words[i - 1].endMs);
    }
  });

  it('round-trips JSON lyric events through validation', () => {
    const json = exportLyricsJson(FIXTURE_LYRICS);
    const back = importLyricsJson(json);
    expect(back.events).toHaveLength(2);
    expect(back.events[1].words[2].text).toBe('splat');
    expect(back.events.flatMap((e) => e.words).map((w) => w.index)).toEqual([0, 1, 2, 3, 4, 5]);
  });

  it('reindexes events deterministically', () => {
    const r = reindexEvents(FIXTURE_LYRICS.events.slice().reverse());
    expect(r[0].text).toBe('Hold the light');
    expect(r[0].words.map((w) => w.index)).toEqual([0, 1, 2]);
  });
});

describe('additive impasto maps', () => {
  function testImage(): { width: number; height: number; data: Uint8ClampedArray } {
    const width = 64;
    const height = 48;
    const data = new Uint8ClampedArray(width * height * 4);
    for (let y = 0; y < height; y++) {
      for (let x = 0; x < width; x++) {
        const p = (y * width + x) * 4;
        const ridge = Math.sin(x * 0.45) * Math.cos(y * 0.36) * 40;
        data[p] = 120 + x * 1.5 + ridge;
        data[p + 1] = 80 + y * 2.2 + ridge * 0.5;
        data[p + 2] = 170 - x + ridge * 0.4;
        data[p + 3] = 255;
      }
    }
    return { width, height, data };
  }

  it('never modifies the source artwork pixels', () => {
    const img = testImage();
    const before = img.data.slice();
    const maps = deriveImpastoMaps(img);
    expect(img.data).toEqual(before);
    expect(maps.heightMap).not.toBe(img.data);
    expect(maps.heightMap.length).toBe(img.data.length);
    expect(maps.normalMap.length).toBe(img.data.length);
    expect(maps.pinMask.length).toBe(img.data.length);
  });

  it('is deterministic and produces real height, normal, and pin structure', () => {
    const img = testImage();
    const a = deriveImpastoMaps(img);
    const b = deriveImpastoMaps(img);
    expect(a.heightMap).toEqual(b.heightMap);
    expect(a.normalMap).toEqual(b.normalMap);
    expect(a.pinMask).toEqual(b.pinMask);
    const heights = new Set<number>();
    for (let i = 0; i < a.heightMap.length; i += 4) heights.add(a.heightMap[i]);
    expect(heights.size).toBeGreaterThan(40);
    for (let i = 0; i < a.normalMap.length; i += 4) {
      expect(a.normalMap[i + 2]).toBeGreaterThanOrEqual(128);
      expect(a.normalMap[i + 3]).toBe(255);
    }
    const center = ((img.height >> 1) * img.width + (img.width >> 1)) * 4;
    const corner = 0;
    // Centre focal pin and border pin are strong, combined mask is non-trivial.
    expect(a.pinMask[center + 1]).toBeGreaterThan(200);
    expect(a.pinMask[corner + 2]).toBeGreaterThan(200);
    expect(a.pinMask[center + 3]).toBeGreaterThan(150);
  });
});

describe('histogram parity helper', () => {
  it('passes identical frames and fails shifted colour frames', () => {
    const a = new Uint8ClampedArray(64 * 4);
    const b = new Uint8ClampedArray(64 * 4);
    for (let i = 0; i < 64; i++) {
      a[i * 4] = i * 4;
      a[i * 4 + 1] = 255 - i * 3;
      a[i * 4 + 2] = 120;
      a[i * 4 + 3] = 255;
      b[i * 4] = i * 4;
      b[i * 4 + 1] = 255 - i * 3;
      b[i * 4 + 2] = 120;
      b[i * 4 + 3] = 255;
    }
    const ha = histogramFromRgba(a, 16);
    const hb = histogramFromRgba(b, 16);
    expect(compareHistograms(ha, hb).ok).toBe(true);
    const c = new Uint8ClampedArray(64 * 4);
    for (let i = 0; i < 64; i++) {
      c[i * 4] = 250;
      c[i * 4 + 1] = 250;
      c[i * 4 + 2] = 250;
      c[i * 4 + 3] = 255;
    }
    expect(compareHistograms(ha, histogramFromRgba(c, 16)).ok).toBe(false);
  });
});

import {
  activeClipsAt, arrangeClipsToBeats, beatEnvelope, createTimelineEffect, defaultTimeline,
  detectBeats, exportDurationSec, placeClipAt, resolveTimelineEffects, splitClip, validateTimeline,
  type TimelineClip,
} from '../src/index';

describe('song-first timeline', () => {
  const clip = (id: string, startSec: number, endSec: number): TimelineClip => ({
    id, assetRef: `clips/${id}.jpg`, name: id, startSec, endSec, layer: 0,
    transition: 'fade', transitionSec: 0.5, opacity: 1, scale: 1, mediaType: 'image',
  });

  it('defaults liquid mirror on and validates', () => {
    const t = defaultTimeline(30);
    expect(t.effects[0].kind).toBe('liquidMirror');
    expect(t.effects[0].enabled).toBe(true);
    expect(validateTimeline(t, 30)).toEqual([]);
    expect(validateTimeline({ ...t, clips: [clip('a', 5, 4)] }, 30).length).toBeGreaterThan(0);
  });

  it('detects beats from beatPhase wraps and arranges clips on bars', () => {
    const frames = Array.from({ length: 240 }, (_, i) => ({
      timeSec: i / 30, frameIndex: i, bass: 0.5, mids: 0.4, highs: 0.3, rms: 0.5,
      transient: i % 15 === 0 ? 0.9 : 0.1, beatPhase: (i % 15) / 15, activeWordIndex: -1,
    }));
    const beats = detectBeats(frames, 30);
    expect(beats.length).toBeGreaterThan(10);
    const arranged = arrangeClipsToBeats([clip('a', 0, 1), clip('b', 0, 1)], beats, 'bar', 8);
    expect(arranged[0].startSec).toBe(0);
    expect(arranged[1].startSec).toBeGreaterThan(0);
    expect(arranged[1].endSec).toBe(8);
  });

  it('places at playhead snapped, splits video with source offset, transitions', () => {
    const beats = [{ id: 'b1', timeSec: 4, source: 'auto' as const, strength: 1 }];
    const placed = placeClipAt(clip('a', 0, 1), 3.95, beats, true, 30);
    expect(placed.startSec).toBe(4);
    const video = { ...clip('v', 2, 10), mediaType: 'video' as const, sourceStartSec: 1 };
    const parts = splitClip(video, 6);
    expect(parts).toHaveLength(2);
    expect(parts[1].sourceStartSec).toBe(5);
    const pair = activeClipsAt([clip('a', 0, 4), clip('b', 4, 8)], 4.25);
    expect(pair.current?.id).toBe('a');
    expect(pair.next?.id).toBe('b');
    expect(pair.progress).toBeCloseTo(0.5);
  });

  it('stacks effects with own beat envelopes and section scaling', () => {
    const t = defaultTimeline(30);
    t.effects.push(createTimelineEffect('drizzle', 0, 30), createTimelineEffect('bubbles', 0, 30));
    const frame = { timeSec: 1, frameIndex: 30, bass: 0.8, mids: 0.5, highs: 0.4, rms: 0.7, transient: 0.9, beatPhase: 0.02, activeWordIndex: -1 };
    const resolved = resolveTimelineEffects(t, 1, frame, 120, 1);
    expect(resolved.values.liquidMirror).toBeGreaterThan(0);
    expect(resolved.values.drizzle).toBeGreaterThan(0);
    expect(resolved.values.bubbles).toBeGreaterThan(0);
    expect(beatEnvelope(0, 0.5, 12)).toBe(1);
    expect(beatEnvelope(0.5, 0.5, 12)).toBeLessThan(beatEnvelope(0.5, 0.5, 2));
    expect(exportDurationSec('15', 90)).toBe(15);
    expect(exportDurationSec('whole', 90)).toBe(90);
  });
});
