/// <reference lib="webworker" />
import { extractAudioFeatures, type AudioAnalysis, type LyricsTrack } from '@tonesplat/engine-core';

interface AnalyzeRequest {
  id: number;
  type: 'analyze';
  pcm: Float32Array;
  sampleRate: number;
  fps: number;
  lyrics?: LyricsTrack;
}

const ctx = self as unknown as DedicatedWorkerGlobalScope;

ctx.onmessage = (event: MessageEvent<AnalyzeRequest>) => {
  const req = event.data;
  if (!req || req.type !== 'analyze') return;
  try {
    const analysis: AudioAnalysis = extractAudioFeatures(req.pcm, req.sampleRate, req.fps, { lyrics: req.lyrics });
    ctx.postMessage({ id: req.id, ok: true, analysis });
  } catch (err) {
    ctx.postMessage({ id: req.id, ok: false, error: err instanceof Error ? err.message : String(err) });
  }
};
