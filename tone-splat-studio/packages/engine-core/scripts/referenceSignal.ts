/** Deterministic reference signal for golden DSP tests. Mirrored in Android DspGoldenTest.kt. */
export const FIXTURE_SAMPLE_RATE = 48000;
export const FIXTURE_FPS = 30;
export const FIXTURE_SECONDS = 8;
export const FIXTURE_KICK_TIMES = [0.25, 0.75, 1.25, 1.75, 2.25, 2.75, 3.25, 3.75, 4.25, 4.75, 5.25, 5.75, 6.25, 6.75, 7.25, 7.75];
export const FIXTURE_HAT_OFFSETS = [0.1, 0.35, 0.6, 0.85];
export const FIXTURE_CHORDS = [277.18, 369.99, 554.37];

export function generateReferencePcm(): Float32Array {
  const sr = FIXTURE_SAMPLE_RATE;
  const length = sr * FIXTURE_SECONDS;
  const pcm = new Float32Array(length);
  const twoPi = 2 * Math.PI;
  for (let n = 0; n < length; n++) {
    const t = n / sr;
    let s = 0;
    for (const tk of FIXTURE_KICK_TIMES) {
      const dt = t - tk;
      if (dt >= 0 && dt < 0.24) {
        const phase = twoPi * (48 * dt + (90 * (1 - Math.exp(-dt * 24))) / 24);
        s += 0.82 * Math.exp(-dt * 16) * Math.sin(phase);
        s += 0.14 * Math.exp(-dt * 5) * Math.sin(twoPi * 65 * t);
      }
    }
    const chordEnv = 0.55 + 0.45 * Math.sin(twoPi * 0.6 * t);
    for (const f of FIXTURE_CHORDS) s += 0.06 * Math.sin(twoPi * f * t) * chordEnv;
    // A sustained airy tone gives the highs band a deterministic peak.
    s += 0.022 * Math.sin(twoPi * 3520 * t) * (0.6 + 0.4 * Math.sin(twoPi * 2.0 * t));
    const beatIndex = Math.floor((t - 0.25) / 0.5);
    const beatStart = 0.25 + beatIndex * 0.5;
    for (let h = 0; h < FIXTURE_HAT_OFFSETS.length; h++) {
      const dt = t - (beatStart + FIXTURE_HAT_OFFSETS[h]);
      if (dt >= 0 && dt < 0.05) {
        let seed = (n * 1664525 + 1013904223) >>> 0;
        for (let j = 0; j < h + 1; j++) seed = (Math.imul(seed, 1664525) + 1013904223) >>> 0;
        const noise = (seed >>> 8) / 8388608 - 1;
        s += 0.13 * Math.exp(-dt * 70) * noise;
      }
    }
    pcm[n] = s > 1 ? 1 : s < -1 ? -1 : s;
  }
  return pcm;
}
