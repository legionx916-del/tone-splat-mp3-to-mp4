/** Integer frame timing shared by Web and Android. */

/** 180 s at 60 fps -> exactly 10,800 frames. */
export function totalFrames(durationSec: number, fps: number): number {
  if (!Number.isFinite(durationSec) || durationSec <= 0) return 1;
  if (!Number.isInteger(fps) || fps <= 0) throw new Error(`fps must be a positive integer, got ${fps}`);
  return Math.max(1, Math.ceil(durationSec * fps - 1e-9));
}

/** Presentation timestamp in microseconds. Integer division, never float time. */
export function ptsUs(frameIndex: number, fps: number): number {
  if (!Number.isInteger(frameIndex) || frameIndex < 0) {
    throw new Error(`frameIndex must be a non-negative integer, got ${frameIndex}`);
  }
  if (!Number.isInteger(fps) || fps <= 0) throw new Error(`fps must be a positive integer, got ${fps}`);
  return Math.floor((frameIndex * 1_000_000) / fps);
}

/** Duration of one frame in microseconds, for encoder metadata. */
export function frameDurationUs(frameIndex: number, total: number, fps: number): number {
  return Math.max(1, ptsUs(frameIndex + 1, fps) - ptsUs(frameIndex, fps));
}

export function frameAtTime(timeSec: number, fps: number): number {
  return Math.max(0, Math.floor(timeSec * fps + 1e-9));
}

export function timeSecForFrame(frameIndex: number, fps: number): number {
  return frameIndex / fps;
}

/** Verifies the muxer's timestamps and frame count against what we submitted. */
export interface TimestampAudit {
  ok: boolean;
  submittedFrameCount: number;
  muxedFrameCount: number | null;
  mismatches: Array<{ frameIndex: number; submittedPtsUs: number; muxedPtsUs: number }>;
  message: string;
}

export function auditFrameTimestamps(
  submitted: readonly number[],
  muxed: readonly number[] | null,
  fps: number,
): TimestampAudit {
  if (muxed === null) {
    return {
      ok: false,
      submittedFrameCount: submitted.length,
      muxedFrameCount: null,
      mismatches: [],
      message: 'The muxed track could not be read back for timestamp verification.',
    };
  }
  const mismatches: TimestampAudit['mismatches'] = [];
  const count = Math.min(submitted.length, muxed.length);
  for (let i = 0; i < count; i++) {
    const expected = submitted[i];
    const actual = muxed[i];
    if (expected !== actual) mismatches.push({ frameIndex: i, submittedPtsUs: expected, muxedPtsUs: actual });
  }
  const ok = submitted.length === muxed.length && mismatches.length === 0;
  return {
    ok,
    submittedFrameCount: submitted.length,
    muxedFrameCount: muxed.length,
    mismatches,
    message: ok
      ? `All ${submitted.length} frames kept their submitted PTS at ${fps} fps.`
      : `A/V timestamp audit failed: submitted ${submitted.length}, muxed ${muxed.length}, ${mismatches.length} mismatched PTS values.`,
  };
}
