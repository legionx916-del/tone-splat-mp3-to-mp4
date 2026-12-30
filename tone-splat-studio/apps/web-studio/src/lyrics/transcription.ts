import { resampleLinear, type LyricEvent, type LyricsTrack } from '@tonesplat/engine-core';

export interface TranscriptionModel {
  id: string;
  label: string;
  note: string;
  language: string;
}

export const TRANSCRIPTION_MODELS: TranscriptionModel[] = [
  {
    // Xenova ONNX exports keep the decoder cross-attention outputs required for word timestamps.
    id: 'Xenova/whisper-tiny.en',
    label: 'English · Whisper Tiny',
    note: 'Fastest local model. Word timestamps. Downloads once, then runs offline.',
    language: 'en',
  },
  {
    id: 'Xenova/whisper-base',
    label: 'Multilingual · Whisper Base',
    note: 'Better accuracy for non-English vocals. Larger one-time download.',
    language: 'auto',
  },
];

export interface TranscriptionProgress {
  stage: string;
  progress: number;
  message: string;
}

/**
 * Local-only speech pipeline: PCM -> 16 kHz -> Whisper word timestamps in a worker ->
 * deterministic LRC/JSON word events. Audio never leaves the device.
 */
export class TranscriptionClient {
  private worker: Worker;
  private seq = 1;
  private pending = new Map<number, { resolve: (events: LyricEvent[]) => void; reject: (err: Error) => void; onProgress?: (p: TranscriptionProgress) => void }>();

  constructor() {
    this.worker = new Worker(new URL('../workers/lyrics.worker.ts', import.meta.url), { type: 'module' });
    this.worker.onmessage = (event: MessageEvent) => {
      const msg = event.data as { id: number; type: string; events?: LyricEvent[]; error?: string; stage?: string; progress?: number; message?: string };
      const job = this.pending.get(msg.id);
      if (!job) return;
      if (msg.type === 'progress') {
        job.onProgress?.({ stage: msg.stage ?? 'working', progress: msg.progress ?? 0, message: msg.message ?? '' });
        return;
      }
      this.pending.delete(msg.id);
      if (msg.type === 'result' && msg.events) job.resolve(msg.events);
      else job.reject(new Error(msg.error || 'Local transcription failed'));
    };
    this.worker.onerror = (event) => {
      const err = new Error(event.message || 'Lyric worker crashed');
      for (const job of this.pending.values()) job.reject(err);
      this.pending.clear();
    };
  }

  transcribe(
    pcm: Float32Array,
    sampleRate: number,
    durationSec: number,
    modelId: string,
    language: string | undefined,
    onProgress?: (p: TranscriptionProgress) => void,
  ): Promise<LyricEvent[]> {
    const id = this.seq++;
    const pcm16k = resampleLinear(pcm, sampleRate, 16000);
    return new Promise<LyricEvent[]>((resolve, reject) => {
      this.pending.set(id, { resolve, reject, onProgress });
      this.worker.postMessage({ id, type: 'transcribe', pcm16k, modelId, language, durationSec }, [pcm16k.buffer]);
    });
  }

  dispose(): void {
    this.worker.terminate();
    this.pending.clear();
  }
}

export function applyTranscription(track: LyricsTrack, events: LyricEvent[]): LyricsTrack {
  return { ...track, enabled: true, exportVisible: true, events };
}
