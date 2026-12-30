import { writeFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { dirname, join } from 'node:path';
import { extractAudioFeatures, reindexEvents, type AudioFeatureFrame, type LyricsTrack } from '../src/index';
import { FIXTURE_FPS, FIXTURE_KICK_TIMES, FIXTURE_SAMPLE_RATE, FIXTURE_SECONDS, generateReferencePcm } from './referenceSignal';

const here = dirname(fileURLToPath(import.meta.url));
const fixtures = join(here, '..', 'fixtures');

export const FIXTURE_LYRICS: LyricsTrack = {
  enabled: true,
  offsetMs: 0,
  styleId: 'editorial',
  exportVisible: true,
  events: reindexEvents([
    {
      id: 'line-1',
      startMs: 1000,
      endMs: 2000,
      text: 'Hold the light',
      words: [
        { index: 0, text: 'Hold', startMs: 1000, endMs: 1300, confidence: 1 },
        { index: 0, text: 'the', startMs: 1300, endMs: 1650, confidence: 1 },
        { index: 0, text: 'light', startMs: 1650, endMs: 2000, confidence: 1 },
      ],
    },
    {
      id: 'line-2',
      startMs: 4250,
      endMs: 5200,
      text: 'Let it splat',
      words: [
        { index: 0, text: 'Let', startMs: 4250, endMs: 4550, confidence: 1 },
        { index: 0, text: 'it', startMs: 4550, endMs: 4750, confidence: 1 },
        { index: 0, text: 'splat', startMs: 4750, endMs: 5200, confidence: 1 },
      ],
    },
  ]),
};

export function roundFrame(f: AudioFeatureFrame): AudioFeatureFrame {
  const r = (v: number) => Math.round(v * 1e7) / 1e7;
  return {
    timeSec: r(f.timeSec),
    frameIndex: f.frameIndex,
    bass: r(f.bass),
    mids: r(f.mids),
    highs: r(f.highs),
    rms: r(f.rms),
    transient: r(f.transient),
    beatPhase: r(f.beatPhase),
    activeWordIndex: f.activeWordIndex,
  };
}

const pcm = generateReferencePcm();
const analysis = extractAudioFeatures(pcm, FIXTURE_SAMPLE_RATE, FIXTURE_FPS, { lyrics: FIXTURE_LYRICS });
const golden = {
  fixture: 'dsp-golden.v1',
  note: 'Generated from referenceSignal.ts. Android DspGoldenTest regenerates the same PCM and must match within 1.5e-3.',
  sampleRate: FIXTURE_SAMPLE_RATE,
  fps: FIXTURE_FPS,
  durationSec: FIXTURE_SECONDS,
  frameCount: analysis.frameCount,
  bpm: Math.round(analysis.bpm * 1e6) / 1e6,
  kickTimes: FIXTURE_KICK_TIMES,
  lyrics: FIXTURE_LYRICS,
  frames: analysis.frames.map(roundFrame),
};
writeFileSync(join(fixtures, 'dsp-golden.json'), JSON.stringify(golden, null, 2) + '\n');
console.log(`Wrote dsp-golden.json: ${golden.frameCount} frames, bpm ${golden.bpm}`);
