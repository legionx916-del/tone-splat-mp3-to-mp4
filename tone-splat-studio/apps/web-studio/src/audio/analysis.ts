import { activeWordAt, type AudioAnalysis, type AudioFeatureFrame, type LyricsTrack } from '@tonesplat/engine-core';

interface Pending {
  resolve: (analysis: AudioAnalysis) => void;
  reject: (err: Error) => void;
}

/** Runs the shared deterministic DSP in a worker so a 3-minute track never freezes the UI. */
export class AnalysisClient {
  private worker: Worker;
  private seq = 1;
  private pending = new Map<number, Pending>();

  constructor() {
    this.worker = new Worker(new URL('../workers/dsp.worker.ts', import.meta.url), { type: 'module' });
    this.worker.onmessage = (event: MessageEvent) => {
      const msg = event.data as { id: number; ok: boolean; analysis?: AudioAnalysis; error?: string };
      const job = this.pending.get(msg.id);
      if (!job) return;
      this.pending.delete(msg.id);
      if (msg.ok && msg.analysis) job.resolve(msg.analysis);
      else job.reject(new Error(msg.error || 'Audio analysis failed'));
    };
    this.worker.onerror = (event) => {
      const error = new Error(event.message || 'Audio analysis worker crashed');
      for (const job of this.pending.values()) job.reject(error);
      this.pending.clear();
    };
  }

  analyze(pcm: Float32Array, sampleRate: number, fps: number, lyrics?: LyricsTrack): Promise<AudioAnalysis> {
    const id = this.seq++;
    return new Promise<AudioAnalysis>((resolve, reject) => {
      this.pending.set(id, { resolve, reject });
      // Copy before transfer so callers can keep using the PCM buffer.
      const copy = pcm.slice();
      this.worker.postMessage({ id, type: 'analyze', pcm: copy, sampleRate, fps, lyrics }, [copy.buffer]);
    });
  }

  dispose(): void {
    this.worker.terminate();
    this.pending.clear();
  }
}

/**
 * Update activeWordIndex on existing preview frames after a lyric edit.
 * Export never relies on this: it recomputes full features with the final LyricsTrack.
 */
export function refreshActiveWords(frames: AudioFeatureFrame[], fps: number, lyrics: LyricsTrack): AudioFeatureFrame[] {
  return frames.map((f) => ({ ...f, activeWordIndex: activeWordAt(lyrics, (f.frameIndex * 1000) / fps) }));
}
