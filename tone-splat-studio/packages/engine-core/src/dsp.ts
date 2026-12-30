import { fft } from './fft';
import { totalFrames } from './timing';
import type { AudioAnalysis, AudioFeatureFrame, LyricsTrack } from './types';

/**
 * Deterministic PCM envelope extractor.
 * The same constants and order of operations are used by the Kotlin port.
 */
export const FFT_SIZE = 2048;
export const FFT_HALF = FFT_SIZE / 2;
export const BAND_RANGES: Record<'bass' | 'mids' | 'highs', readonly [number, number]> = {
  bass: [20, 250],
  mids: [250, 2000],
  highs: [2000, 16000],
};
export const BAND_GAINS = { bass: 8, mids: 18, highs: 40 } as const;
export const RMS_GAIN = 4;
export const TRANSIENT_GAIN = 2.5;
export const ATTACK = 0.7;
export const RELEASE = 0.18;
export const FLUX_EMA = 0.1;
export const FLUX_THRESHOLD_GAIN = 1.35;
export const MIN_BPM = 70;
export const MAX_BPM = 180;
export const FALLBACK_BPM = 120;

const clamp01 = (v: number): number => (v < 0 ? 0 : v > 1 ? 1 : v);

let cachedHann: Float64Array | null = null;
function hannWindow(): Float64Array {
  if (cachedHann) return cachedHann;
  const w = new Float64Array(FFT_SIZE);
  for (let k = 0; k < FFT_SIZE; k++) {
    w[k] = 0.5 - 0.5 * Math.cos((2 * Math.PI * k) / (FFT_SIZE - 1));
  }
  cachedHann = w;
  return w;
}

function bandBins(sampleRate: number, loHz: number, hiHz: number): [number, number] {
  const binHz = sampleRate / FFT_SIZE;
  let lo = Math.ceil(loHz / binHz);
  let hi = Math.floor(hiHz / binHz);
  if (lo < 1) lo = 1;
  if (hi > FFT_HALF - 1) hi = FFT_HALF - 1;
  if (hi < lo) hi = lo;
  return [lo, hi];
}

interface FluxPass {
  frames: AudioFeatureFrame[];
  flux: Float64Array;
}

function runPass(
  pcm: Float32Array,
  sampleRate: number,
  fps: number,
  frameCount: number,
  activeWords: Int32Array,
): FluxPass {
  const window = hannWindow();
  const re = new Float64Array(FFT_SIZE);
  const im = new Float64Array(FFT_SIZE);
  const mag = new Float64Array(FFT_HALF);
  const prevMag = new Float64Array(FFT_HALF);
  const flux = new Float64Array(frameCount);
  const frames: AudioFeatureFrame[] = new Array(frameCount);
  const [bassLo, bassHi] = bandBins(sampleRate, ...BAND_RANGES.bass);
  const [midLo, midHi] = bandBins(sampleRate, ...BAND_RANGES.mids);
  const [highLo, highHi] = bandBins(sampleRate, ...BAND_RANGES.highs);
  let prevBass = 0;
  let prevMids = 0;
  let prevHighs = 0;
  let prevRms = 0;
  let meanFlux = 0;

  for (let frameIndex = 0; frameIndex < frameCount; frameIndex++) {
    // Window starts at the frame's time. Partly padded frames near the end keep zeros.
    const start = Math.floor((frameIndex * sampleRate) / fps);
    let sumSquares = 0;
    for (let k = 0; k < FFT_SIZE; k++) {
      const idx = start + k;
      const s = idx < pcm.length ? pcm[idx] : 0;
      sumSquares += s * s;
      re[k] = s * window[k];
      im[k] = 0;
    }
    fft(re, im);
    for (let k = 0; k < FFT_HALF; k++) {
      mag[k] = Math.sqrt(re[k] * re[k] + im[k] * im[k]) / FFT_HALF;
    }

    const bandRms = (lo: number, hi: number): number => {
      let sum = 0;
      for (let k = lo; k <= hi; k++) sum += mag[k] * mag[k];
      return Math.sqrt(sum / (hi - lo + 1));
    };

    const smooth = (prev: number, cur: number): number =>
      prev + (cur > prev ? ATTACK : RELEASE) * (cur - prev);

    prevBass = smooth(prevBass, bandRms(bassLo, bassHi));
    prevMids = smooth(prevMids, bandRms(midLo, midHi));
    prevHighs = smooth(prevHighs, bandRms(highLo, highHi));

    const rmsRaw = Math.sqrt(sumSquares / FFT_SIZE);
    prevRms = smooth(prevRms, rmsRaw);

    let fluxSum = 0;
    for (let k = 0; k < FFT_HALF; k++) {
      const diff = mag[k] - prevMag[k];
      if (diff > 0) fluxSum += diff;
      prevMag[k] = mag[k];
    }
    flux[frameIndex] = fluxSum;
    const threshold = 0.001 + meanFlux * FLUX_THRESHOLD_GAIN;
    const transient = 1 - Math.exp(-Math.max(0, fluxSum - threshold) * TRANSIENT_GAIN);
    meanFlux = meanFlux * (1 - FLUX_EMA) + fluxSum * FLUX_EMA;

    frames[frameIndex] = {
      timeSec: frameIndex / fps,
      frameIndex,
      bass: clamp01(1 - Math.exp(-prevBass * BAND_GAINS.bass)),
      mids: clamp01(1 - Math.exp(-prevMids * BAND_GAINS.mids)),
      highs: clamp01(1 - Math.exp(-prevHighs * BAND_GAINS.highs)),
      rms: clamp01(1 - Math.exp(-prevRms * RMS_GAIN)),
      transient: clamp01(transient),
      beatPhase: 0,
      activeWordIndex: activeWords[frameIndex],
    };
  }
  return { frames, flux };
}

/** Estimate tempo and phase from the onset envelope. Exported for tests. */
export function estimateBeat(
  flux: Float64Array,
  fps: number,
): { bpm: number; periodFrames: number; offsetFrames: number } {
  const n = flux.length;
  let maxFlux = 0;
  let fluxMean = 0;
  for (let i = 0; i < n; i++) {
    if (flux[i] > maxFlux) maxFlux = flux[i];
    fluxMean += flux[i];
  }
  fluxMean = n > 0 ? fluxMean / n : 0;
  const minLag = Math.max(1, Math.round((60 * fps) / MAX_BPM));
  const maxLag = Math.max(minLag, Math.round((60 * fps) / MIN_BPM));

  if (n < minLag * 2 || maxFlux < 1e-6) {
    const periodFrames = Math.max(1, Math.round((60 * fps) / FALLBACK_BPM));
    return { bpm: FALLBACK_BPM, periodFrames, offsetFrames: 0 };
  }

  let bestLag = -1;
  let bestCorr = 0;
  for (let lag = minLag; lag <= maxLag; lag++) {
    if (lag >= n) break;
    let corr = 0;
    for (let i = lag; i < n; i++) {
      corr += (flux[i] - fluxMean) * (flux[i - lag] - fluxMean);
    }
    if (corr > bestCorr) {
      bestCorr = corr;
      bestLag = lag;
    }
  }
  if (bestLag < 0) {
    const periodFrames = Math.max(1, Math.round((60 * fps) / FALLBACK_BPM));
    return { bpm: FALLBACK_BPM, periodFrames, offsetFrames: 0 };
  }

  let offsetFrames = 0;
  let bestScore = -1;
  for (let offset = 0; offset < bestLag; offset++) {
    let score = 0;
    for (let i = offset; i < n; i += bestLag) score += flux[i];
    if (score > bestScore) {
      bestScore = score;
      offsetFrames = offset;
    }
  }
  return { bpm: (60 * fps) / bestLag, periodFrames: bestLag, offsetFrames };
}

function activeWordsPerFrame(frameCount: number, fps: number, lyrics?: LyricsTrack): Int32Array {
  const out = new Int32Array(frameCount).fill(-1);
  if (!lyrics || !lyrics.events.length) return out;
  const words = lyrics.events
    .flatMap((e) => e.words)
    .filter((w) => w.endMs > w.startMs)
    .slice()
    .sort((a, b) => a.startMs - b.startMs);
  if (!words.length) return out;
  const offset = lyrics.offsetMs;
  let wi = 0;
  for (let f = 0; f < frameCount; f++) {
    const tMs = (f * 1000) / fps;
    while (wi < words.length && words[wi].startMs + offset + (words[wi].endMs - words[wi].startMs) <= tMs) wi++;
    if (wi < words.length) {
      const w = words[wi];
      if (tMs >= w.startMs + offset && tMs < w.endMs + offset) out[f] = w.index;
    }
  }
  return out;
}

export interface ExtractOptions {
  lyrics?: LyricsTrack;
  /** Test hook. Never used by the studio. */
  maxFrames?: number;
}

/**
 * Decode full audio -> deterministic AudioFeatureFrame[] for frameIndex 0..N-1.
 * N = ceil(durationSec * fps). 180 s at 60 fps gives exactly 10,800 frames.
 */
export function extractAudioFeatures(
  pcm: Float32Array,
  sampleRate: number,
  fps: number,
  options: ExtractOptions = {},
): AudioAnalysis {
  if (!Number.isInteger(sampleRate) || sampleRate <= 0) throw new Error('sampleRate must be a positive integer');
  if (!Number.isInteger(fps) || fps <= 0) throw new Error('fps must be a positive integer');
  if (pcm.length === 0) throw new Error('PCM buffer is empty');
  const durationSec = pcm.length / sampleRate;
  const frameCount = Math.min(totalFrames(durationSec, fps), options.maxFrames ?? Number.MAX_SAFE_INTEGER);
  const activeWords = activeWordsPerFrame(frameCount, fps, options.lyrics);
  const { frames, flux } = runPass(pcm, sampleRate, fps, frameCount, activeWords);
  const beat = estimateBeat(flux, fps);
  for (let i = 0; i < frameCount; i++) {
    const shifted = i - beat.offsetFrames;
    const mod = ((shifted % beat.periodFrames) + beat.periodFrames) % beat.periodFrames;
    frames[i].beatPhase = mod / beat.periodFrames;
  }
  return { frames, bpm: beat.bpm, frameCount, durationSec, fps, sampleRate };
}

/** 16 kHz mono resample used by local speech models. Linear interpolation, deterministic. */
export function resampleLinear(pcm: Float32Array, fromRate: number, toRate: number): Float32Array {
  if (fromRate === toRate) return pcm.slice();
  const outLength = Math.max(1, Math.round((pcm.length * toRate) / fromRate));
  const out = new Float32Array(outLength);
  const ratio = fromRate / toRate;
  for (let i = 0; i < outLength; i++) {
    const pos = i * ratio;
    const i0 = Math.floor(pos);
    const i1 = Math.min(pcm.length - 1, i0 + 1);
    const frac = pos - i0;
    out[i] = pcm[Math.min(i0, pcm.length - 1)] * (1 - frac) + pcm[i1] * frac;
  }
  return out;
}

/** Downmix an AudioBuffer-like channel list to mono. */
export function downmixToMono(channels: readonly Float32Array[]): Float32Array {
  if (channels.length === 1) return channels[0].slice();
  const length = channels[0].length;
  const out = new Float32Array(length);
  for (const ch of channels) {
    for (let i = 0; i < length; i++) out[i] += ch[i];
  }
  for (let i = 0; i < length; i++) out[i] /= channels.length;
  return out;
}
