/** Cross-platform frame histogram used by Web and Android parity tests. */
export interface FrameHistogram {
  bins: number;
  r: number[];
  g: number[];
  b: number[];
  luma: number[];
  meanRgb: [number, number, number];
  meanLuma: number;
  pixels: number;
}

export function histogramFromRgba(rgba: Uint8Array | Uint8ClampedArray, bins = 32): FrameHistogram {
  if (!Number.isInteger(bins) || bins < 2 || bins > 256) throw new Error('bins must be 2..256');
  if (rgba.length % 4 !== 0) throw new Error('RGBA buffer length must be a multiple of 4');
  const r = new Array<number>(bins).fill(0);
  const g = new Array<number>(bins).fill(0);
  const b = new Array<number>(bins).fill(0);
  const luma = new Array<number>(bins).fill(0);
  const pixels = rgba.length / 4;
  let sr = 0;
  let sg = 0;
  let sb = 0;
  let sl = 0;
  const scale = bins / 256;
  for (let p = 0; p < rgba.length; p += 4) {
    const rr = rgba[p];
    const gg = rgba[p + 1];
    const bb = rgba[p + 2];
    const yy = 0.2126 * rr + 0.7152 * gg + 0.0722 * bb;
    r[Math.min(bins - 1, Math.floor(rr * scale))]++;
    g[Math.min(bins - 1, Math.floor(gg * scale))]++;
    b[Math.min(bins - 1, Math.floor(bb * scale))]++;
    luma[Math.min(bins - 1, Math.floor(yy * scale))]++;
    sr += rr;
    sg += gg;
    sb += bb;
    sl += yy;
  }
  const norm = (arr: number[]): number[] => arr.map((v) => v / Math.max(1, pixels));
  return {
    bins,
    r: norm(r),
    g: norm(g),
    b: norm(b),
    luma: norm(luma),
    meanRgb: [sr / Math.max(1, pixels), sg / Math.max(1, pixels), sb / Math.max(1, pixels)],
    meanLuma: sl / Math.max(1, pixels),
    pixels,
  };
}

export interface HistogramComparison {
  ok: boolean;
  /** Mean of per-channel L1 distances. Each channel sums to 1. */
  l1: number;
  maxBinDelta: number;
  meanRgbDelta: number;
  tolerance: number;
  message: string;
}

/** Compare two frame histograms. GPU precision and colour-space rounding need a small tolerance. */
export function compareHistograms(a: FrameHistogram, b: FrameHistogram, tolerance = 0.055): HistogramComparison {
  if (a.bins !== b.bins) {
    return { ok: false, l1: 1, maxBinDelta: 1, meanRgbDelta: 255, tolerance, message: `Histogram bin mismatch: ${a.bins} vs ${b.bins}` };
  }
  let l1 = 0;
  let maxBinDelta = 0;
  for (const channel of ['r', 'g', 'b', 'luma'] as const) {
    let channelL1 = 0;
    for (let i = 0; i < a.bins; i++) {
      const d = Math.abs(a[channel][i] - b[channel][i]);
      channelL1 += d;
      if (d > maxBinDelta) maxBinDelta = d;
    }
    l1 += channelL1;
  }
  l1 /= 4;
  const meanRgbDelta = (Math.abs(a.meanRgb[0] - b.meanRgb[0]) + Math.abs(a.meanRgb[1] - b.meanRgb[1]) + Math.abs(a.meanRgb[2] - b.meanRgb[2])) / 3;
  const ok = l1 <= tolerance && meanRgbDelta <= 8;
  return {
    ok,
    l1,
    maxBinDelta,
    meanRgbDelta,
    tolerance,
    message: ok
      ? `Histogram parity passed (L1 ${l1.toFixed(4)}, mean RGB delta ${meanRgbDelta.toFixed(2)}).`
      : `Histogram parity failed (L1 ${l1.toFixed(4)} > ${tolerance}, mean RGB delta ${meanRgbDelta.toFixed(2)}).`,
  };
}
