/// <reference lib="webworker" />
import { eventsFromTokens, type LyricEvent, type TimedToken } from '@tonesplat/engine-core';

interface TranscribeRequest {
  id: number;
  type: 'transcribe';
  pcm16k: Float32Array;
  modelId: string;
  language?: string;
  durationSec: number;
}

const ctx = self as unknown as DedicatedWorkerGlobalScope;

type AsrPipeline = (audio: Float32Array, options: Record<string, unknown>) => Promise<{
  text?: string;
  chunks?: Array<{ text: string; timestamp?: [number | null, number | null] }>;
}>;

let cachedModel = '';
let cachedPipeline: AsrPipeline | null = null;

ctx.onmessage = async (event: MessageEvent<TranscribeRequest>) => {
  const req = event.data;
  if (!req || req.type !== 'transcribe') return;
  try {
    ctx.postMessage({ id: req.id, type: 'progress', stage: 'loading-model', progress: 0, message: 'Loading local speech model…' });
    const { pipeline, env } = await import('@huggingface/transformers');
    env.allowLocalModels = false;
    env.useBrowserCache = true;
    // Use the self-hosted plain SIMD pair emitted at /ort/ (14.8 MB). The default
    // asyncify WASM is 28.7 MB and does not fit the 25 MiB static-host file limit.
    // eslint-disable-next-line @typescript-eslint/no-explicit-any
    const onnx = (env.backends as any).onnx;
    if (onnx?.wasm) {
      onnx.wasm.wasmPaths = {
        wasm: new URL('/ort/ort-wasm-simd-threaded.wasm', ctx.location.origin).href,
        mjs: new URL('/ort/ort-wasm-simd-threaded.mjs', ctx.location.origin).href,
      };
    }

    if (!cachedPipeline || cachedModel !== req.modelId) {
      cachedPipeline = null;
      // eslint-disable-next-line @typescript-eslint/no-explicit-any
      const pipe = await (pipeline as any)('automatic-speech-recognition', req.modelId, {
        dtype: 'q8',
        device: 'wasm',
        progress_callback: (p: { status?: string; file?: string; progress?: number; loaded?: number; total?: number }) => {
          const pct = typeof p.progress === 'number' ? p.progress : p.total ? (p.loaded ?? 0) / p.total * 100 : 0;
          ctx.postMessage({
            id: req.id,
            type: 'progress',
            stage: p.status === 'progress' && p.file ? `download:${p.file}` : p.status || 'loading-model',
            progress: Math.max(0, Math.min(1, pct / 100)),
            message: p.file ? `Fetching ${p.file}` : 'Loading local speech model…',
          });
        },
      });
      cachedPipeline = pipe as AsrPipeline;
      cachedModel = req.modelId;
    }

    ctx.postMessage({ id: req.id, type: 'progress', stage: 'transcribing', progress: 0, message: 'Transcribing vocals locally with word timestamps…' });
    const englishOnly = req.modelId.endsWith('.en');
    const options: Record<string, unknown> = {
      return_timestamps: 'word',
      chunk_length_s: 30,
      stride_length_s: 5,
    };
    // Transformers.js rejects task/language on English-only Whisper checkpoints; they are
    // fixed to transcription/English. Multilingual checkpoints accept both explicitly.
    if (!englishOnly) {
      options.task = 'transcribe';
      if (req.language && req.language !== 'auto') options.language = req.language;
    }
    const output = await cachedPipeline(req.pcm16k, options);
    const rawChunks = Array.isArray(output.chunks) ? output.chunks : [];
    if (!rawChunks.length) {
      throw new Error('The local model returned no timestamped words. Use a model with word timestamps, or import LRC.');
    }

    // Whisper returns word/text pieces with [start,end] seconds. Enforce monotonic, finite times.
    const lastFallback = Math.max(0, req.durationSec - 0.05);
    const tokens: TimedToken[] = [];
    let cursor = 0;
    for (const chunk of rawChunks) {
      const text = String(chunk.text ?? '').trim();
      if (!text) continue;
      let start = typeof chunk.timestamp?.[0] === 'number' ? chunk.timestamp[0] : cursor;
      let end = typeof chunk.timestamp?.[1] === 'number' ? chunk.timestamp[1] : Math.min(lastFallback, start + 0.35);
      start = Math.max(cursor, Math.max(0, start));
      end = Math.max(start + 0.02, end);
      if (start > req.durationSec) break;
      tokens.push({ text, startMs: start * 1000, endMs: Math.min(req.durationSec, end) * 1000, confidence: chunk.timestamp?.[0] != null && chunk.timestamp?.[1] != null ? 0.92 : 0.55 });
      cursor = end;
    }
    if (!tokens.length) throw new Error('The local model returned no usable words.');
    const events: LyricEvent[] = eventsFromTokens(tokens, { maxWordsPerLine: 7, maxLineMs: 5000, gapBreakMs: 750 });
    ctx.postMessage({ id: req.id, type: 'result', text: output.text ?? tokens.map((t) => t.text).join(' '), events, tokenCount: tokens.length });
  } catch (err) {
    ctx.postMessage({ id: req.id, type: 'error', error: err instanceof Error ? err.message : String(err), recoverable: true });
  }
};
