import {
  ALL_FORMATS,
  AudioBufferSource,
  BlobSource,
  BufferTarget,
  CanvasSource,
  EncodedPacketSink,
  Input,
  Mp4OutputFormat,
  Output,
  Quality,
  canEncodeAudio,
  canEncodeVideo,
} from 'mediabunny';
import {
  activeClipsAt,
  activeWordAt,
  auditFrameTimestamps,
  ensureTimeline,
  exportDurationSec,
  ptsUs,
  sectionEnergyAt,
  type AudioFeatureFrame,
  type LyricsTrack,
  type StudioProject,
  type TimestampAudit,
} from '@tonesplat/engine-core';
import { AnalysisClient } from '../audio/analysis';
import { decodeAudioBlob, downmixAudioBuffer } from '../audio/decoder';
import { loadAssetBlobMap } from '../storage/bundle';
import { loadRuntimeAssets } from '../renderer/impastoAssets';
import { StudioRenderer, type ClipSource } from '../renderer/StudioRenderer';

export type ExportPhase =
  | 'decoding'
  | 'analyzing'
  | 'preparing'
  | 'rendering'
  | 'encoding-audio'
  | 'finalizing'
  | 'auditing'
  | 'done';

export interface ExportProgress {
  phase: ExportPhase;
  frameIndex: number;
  frameCount: number;
  progress: number;
  message: string;
}

export type ExportErrorCode =
  | 'UNSUPPORTED'
  | 'AUDIO_DECODE'
  | 'ANALYSIS'
  | 'RENDERER'
  | 'ENCODE'
  | 'MUX'
  | 'AUDIT'
  | 'CANCELLED';

export class ExportError extends Error {
  readonly code: ExportErrorCode;
  readonly recovery: string;

  constructor(code: ExportErrorCode, message: string, recovery: string) {
    super(message);
    this.name = 'ExportError';
    this.code = code;
    this.recovery = recovery;
  }
}

export interface ExportAudit extends TimestampAudit {
  submittedFrameCount: number;
  muxedFrameCount: number | null;
  videoCodec: string;
  audioCodec: string;
  audioTrackPresent: boolean;
  missingFrames: number;
  firstMismatchFrame: number | null;
  submittedPtsUs: number[];
  muxedPtsUs: number[];
  fileSizeBytes: number;
  fps: number;
}

export interface ExportOptions {
  audioBlob: Blob;
  cameraBlob?: Blob | null;
  signal?: AbortSignal;
  onProgress?: (progress: ExportProgress) => void;
}

export interface ExportResult {
  blob: Blob;
  fileName: string;
  audit: ExportAudit;
  project: StudioProject;
  elapsedMs: number;
}

function safeFileName(title: string, fps: number): string {
  const base = title.trim().replace(/[^a-zA-Z0-9._ -]+/g, '').replace(/\s+/g, '-').replace(/-+/g, '-').slice(0, 64) || 'tone-splat';
  return `${base}-${fps}fps.mp4`;
}

function yieldToUi(): Promise<void> {
  return new Promise((resolve) => setTimeout(resolve, 0));
}

let aacEncoderPromise: Promise<void> | null = null;
/**
 * AAC-LC through libavcodec WASM. The extension is loaded on first export only, and takes
 * precedence over native AAC so the result is the same on browsers with quirky/no AAC support
 * (for example Linux Chromium, which reports support but throws at configure time).
 */
function ensureAacEncoder(): Promise<void> {
  if (!aacEncoderPromise) {
    aacEncoderPromise = import('@mediabunny/aac-encoder').then(({ registerAacEncoder }) => {
      registerAacEncoder();
    });
  }
  return aacEncoderPromise;
}

function fittedFrames(raw: AudioFeatureFrame[], project: StudioProject, lyrics: LyricsTrack): { frames: AudioFeatureFrame[]; adjusted: boolean } {
  const N = project.frameCount;
  if (raw.length === N) return { frames: raw, adjusted: false };
  const frames = raw.slice(0, N);
  while (frames.length < N) {
    const i = frames.length;
    frames.push({
      timeSec: i / project.fps,
      frameIndex: i,
      bass: 0,
      mids: 0,
      highs: 0,
      rms: 0,
      transient: 0,
      beatPhase: 0,
      activeWordIndex: activeWordAt(lyrics, (i * 1000) / project.fps),
    });
  }
  return { frames, adjusted: true };
}

/**
 * Deterministic offline MP4 export.
 * 1. Decode the full sidecar audio to PCM.
 * 2. Precompute AudioFeatureFrame[] for 0..N-1 with the final lyrics.
 * 3. Render every frameIndex with the exact live shader graph at fixed dt = 1/fps.
 * 4. Encode H.264 + AAC with WebCodecs (through Mediabunny) and mux into MP4.
 * 5. Re-open the MP4, read back every video PTS, and fail if count or PTS differ.
 * No MediaRecorder, MediaProjection, or screen capture is used anywhere in this path.
 */
export async function exportProjectToMp4(project: StudioProject, options: ExportOptions): Promise<ExportResult> {
  const started = performance.now();
  const { signal, onProgress } = options;
  const fps = project.fps;
  const timeline = ensureTimeline(project.timeline, project.durationSec);
  const N = Math.min(project.frameCount, Math.max(1, Math.round(exportDurationSec(timeline.lengthMode, project.durationSec) * fps)));
  const width = project.exportSettings.width;
  const height = project.exportSettings.height;
  const assetBlobs: Record<string, Blob> = {};

  const report = (phase: ExportPhase, frameIndex: number, progress: number, message: string) => {
    onProgress?.({ phase, frameIndex, frameCount: N, progress: Math.max(0, Math.min(1, progress)), message });
  };
  const checkAbort = () => {
    if (signal?.aborted) {
      throw new ExportError('CANCELLED', 'Export was cancelled.', 'No file was saved. Start the export again when ready.');
    }
  };

  if (typeof VideoEncoder === 'undefined' || typeof AudioEncoder === 'undefined') {
    throw new ExportError(
      'UNSUPPORTED',
      'This browser has no WebCodecs encoders, so offline MP4 export is unavailable.',
      'Open Tone-Splat in a recent Chrome or Edge browser (desktop or Android). No screen-recording fallback is used.',
    );
  }
  await ensureAacEncoder();
  const [avcOk, aacOk] = await Promise.all([
    canEncodeVideo('avc', { width, height, bitrate: project.exportSettings.videoBitrate }),
    canEncodeAudio('aac', { numberOfChannels: 2, sampleRate: project.sampleRate }),
  ]);
  if (!avcOk || !aacOk) {
    throw new ExportError(
      'UNSUPPORTED',
      `The browser cannot encode ${!avcOk ? 'H.264 video' : 'AAC audio'} in ${width}x${height} at ${fps} fps.`,
      'Use Chrome or Edge on a device with H.264 encoding, or lower the export resolution. AAC audio uses the bundled WASM encoder when native AAC is missing.',
    );
  }

  let renderer: StudioRenderer | null = null;
  let analysisClient: AnalysisClient | null = null;
  let ownedBitmaps: ImageBitmap[] = [];
  let videoSource: CanvasSource | null = null;
  let audioSource: AudioBufferSource | null = null;
  let output: Output<Mp4OutputFormat, BufferTarget> | null = null;

  try {
    report('decoding', 0, 0.01, 'Decoding the full audio sidecar to PCM…');
    await yieldToUi();
    assetBlobs[project.audioSidecarRef] = options.audioBlob;
    let audioBuffer: AudioBuffer;
    try {
      audioBuffer = await decodeAudioBlob(options.audioBlob, project.sampleRate);
    } catch (err) {
      throw new ExportError('AUDIO_DECODE', err instanceof Error ? err.message : 'Audio decode failed.', 'The audio could not be decoded. Re-import the MP3/WAV, then export again.');
    }
    checkAbort();

    report('analyzing', 0, 0.05, 'Precomputing AudioFeatureFrame[] for every frame…');
    const mono = downmixAudioBuffer(audioBuffer);
    analysisClient = new AnalysisClient();
    let analysis;
    try {
      analysis = await analysisClient.analyze(mono, audioBuffer.sampleRate, fps, project.lyricsTrack);
    } catch (err) {
      throw new ExportError('ANALYSIS', err instanceof Error ? err.message : 'Audio analysis failed.', 'Audio analysis did not finish. Reload the studio and try again.');
    }
    analysisClient.dispose();
    analysisClient = null;
    const { frames, adjusted } = fittedFrames(analysis.frames, project, project.lyricsTrack);
    if (adjusted) {
      console.warn(`Feature timeline adjusted from ${analysis.frameCount} to project frameCount ${N}.`);
    }
    checkAbort();

    report('preparing', 0, 0.08, 'Preparing read-only artwork textures and the offline WebGL2 renderer…');
    // Asset blobs are read from IndexedDB; caller-supplied audio/camera take precedence.
    const loaded = await loadAssetBlobMap(project);
    Object.assign(assetBlobs, loaded);
    assetBlobs[project.audioSidecarRef] = options.audioBlob;
    if (options.cameraBlob) assetBlobs[project.cameraSnapshotRef ?? 'camera/snapshot.png'] = options.cameraBlob;
    const cameraKey = project.cameraSnapshotRef ?? '';
    const runtime = await loadRuntimeAssets({
      artwork: assetBlobs[project.sourceArtworkRef],
      height: assetBlobs[project.derivedAssets.heightMapRef],
      normal: assetBlobs[project.derivedAssets.normalMapRef],
      pin: assetBlobs[project.derivedAssets.pinMaskRef],
      camera: cameraKey ? assetBlobs[cameraKey] ?? null : null,
    });
    ownedBitmaps = [runtime.artwork, runtime.height, runtime.normal, runtime.pin, ...(runtime.camera ? [runtime.camera] : [])];

    const exportCanvas = document.createElement('canvas');
    try {
      renderer = new StudioRenderer(exportCanvas);
    } catch (err) {
      throw new ExportError('RENDERER', err instanceof Error ? err.message : 'WebGL2 renderer failed.', 'The shader renderer could not start. Close other GPU-heavy tabs, confirm WebGL2 is enabled, and retry.');
    }
    renderer.setSize(width, height);
    renderer.setArtwork({ artwork: runtime.artwork, height: runtime.height, normal: runtime.normal, pin: runtime.pin, artworkAspect: runtime.artwork.width / runtime.artwork.height });
    renderer.setCamera(runtime.camera, runtime.camera ? runtime.camera.width / runtime.camera.height : 4 / 3);
    const clipSources = new Map<string, ClipSource>();
    const clipVideos = new Map<string, HTMLVideoElement>();
    for (const clip of timeline.clips) {
      if (clipSources.has(clip.assetRef)) continue;
      const blob = assetBlobs[clip.assetRef];
      if (!blob) throw new ExportError('RENDERER', `Timeline clip asset is missing: ${clip.name}`, 'Re-add the photo or video clip, then export again.');
      if (clip.mediaType === 'video') {
        const video = document.createElement('video');
        video.muted = true;
        video.playsInline = true;
        video.preload = 'auto';
        video.src = URL.createObjectURL(blob);
        await new Promise<void>((resolve, reject) => {
          video.onloadedmetadata = () => resolve();
          video.onerror = () => reject(new ExportError('RENDERER', `Video clip could not be decoded: ${clip.name}`, 'Re-import the video clip in MP4 or WebM, then export again.'));
        });
        clipVideos.set(clip.assetRef, video);
        clipSources.set(clip.assetRef, { source: video, aspect: video.videoWidth / Math.max(1, video.videoHeight), isVideo: true });
      } else {
        const bitmap = await createImageBitmap(blob);
        ownedBitmaps.push(bitmap);
        clipSources.set(clip.assetRef, { source: bitmap, aspect: bitmap.width / Math.max(1, bitmap.height) });
      }
    }
    renderer.setTimelineClips(clipSources);
    renderer.resetFeedback();

    const target = new BufferTarget();
    output = new Output({ format: new Mp4OutputFormat({ fastStart: 'in-memory' }), target });
    videoSource = new CanvasSource(exportCanvas, {
      codec: 'avc',
      quality: new Quality({ bitrate: project.exportSettings.videoBitrate, bitrateMode: 'variable' }),
      keyFrameInterval: project.exportSettings.keyFrameIntervalSec,
    });
    audioSource = new AudioBufferSource({
      codec: 'aac',
      quality: new Quality({ bitrate: project.exportSettings.audioBitrate }),
    });
    output.addVideoTrack(videoSource, { frameRate: fps, name: 'Tone-Splat video' });
    output.addAudioTrack(audioSource, { name: 'Original audio', languageCode: 'und' });
    try {
      await output.start();
    } catch (err) {
      throw new ExportError('ENCODE', err instanceof Error ? err.message : 'MP4 muxer failed to start.', 'The encoder could not initialize. Close other tabs and retry, or lower resolution/bitrate.');
    }

    report('encoding-audio', 0, 0.1, 'Encoding the decoded audio track to AAC at its original timing…');
    try {
      const exportSec = N / fps;
      let audioToEncode = audioBuffer;
      if (exportSec < audioBuffer.duration - 0.01) {
        const ctx = new OfflineAudioContext(audioBuffer.numberOfChannels, Math.ceil(exportSec * audioBuffer.sampleRate), audioBuffer.sampleRate);
        const trimmed = ctx.createBuffer(audioBuffer.numberOfChannels, Math.ceil(exportSec * audioBuffer.sampleRate), audioBuffer.sampleRate);
        for (let ch = 0; ch < audioBuffer.numberOfChannels; ch++) {
          trimmed.copyToChannel(audioBuffer.getChannelData(ch).subarray(0, trimmed.length), ch);
        }
        audioToEncode = trimmed;
      }
      await audioSource.add(audioToEncode);
      await audioSource.close();
      audioSource = null;
    } catch (err) {
      throw new ExportError('ENCODE', err instanceof Error ? err.message : 'AAC audio encoding failed.', 'Audio encoding stopped. Free memory, keep this tab active, and retry. No partial file was returned.');
    }
    checkAbort();

    const submittedPtsUs: number[] = new Array(N);
    for (let i = 0; i < N; i++) {
      checkAbort();
      const frame = frames[i];
      const pts = ptsUs(i, fps);
      submittedPtsUs[i] = pts;
      try {
        const pair = activeClipsAt(timeline.clips, frame.timeSec);
        for (const clip of [pair.current, pair.next]) {
          if (!clip || clip.mediaType !== 'video') continue;
          const video = clipVideos.get(clip.assetRef);
          if (!video) continue;
          const target = (clip.sourceStartSec ?? 0) + Math.max(0, frame.timeSec - clip.startSec);
          if (Math.abs(video.currentTime - target) > 0.001) {
            await new Promise<void>((resolve) => {
              const done = () => { video.removeEventListener('seeked', done); resolve(); };
              video.addEventListener('seeked', done);
              video.currentTime = Math.min(target, Math.max(0, video.duration - 0.001));
              setTimeout(done, 250);
            });
          }
        }
        renderer.renderFrame(frame, project, { exported: true, bpm: analysis.bpm, energy: sectionEnergyAt(frames, fps, frame.timeSec) });
        await videoSource.add(pts / 1_000_000, 1 / fps);
      } catch (err) {
        throw new ExportError('ENCODE', `Encoder stopped at frame ${i} (${pts} µs): ${err instanceof Error ? err.message : String(err)}`, 'The encoder failed mid-render. Free memory, keep the tab in front, lower the resolution, and run export again.');
      }
      if (i % 6 === 0 || i === N - 1) {
        report('rendering', i, 0.1 + 0.82 * ((i + 1) / N), `Rendering frame ${i + 1} of ${N} at ${fps} fps (fixed dt = ${(1 / fps).toFixed(6)} s)…`);
      }
      if (i % 2 === 1) await yieldToUi();
    }
    await videoSource.close();
    videoSource = null;
    checkAbort();

    report('finalizing', N, 0.94, 'Finalizing the MP4 container and flushing the encoder…');
    try {
      await output.finalize();
    } catch (err) {
      throw new ExportError('MUX', err instanceof Error ? err.message : 'MP4 finalization failed.', 'The MP4 could not be finalized. Retry the export; if it repeats, lower the bitrate or resolution.');
    }
    const buffer = target.buffer;
    if (!buffer) throw new ExportError('MUX', 'MP4 finalization produced no data.', 'Retry the export. No file was returned.');
    const blob = new Blob([buffer], { type: 'video/mp4' });
    output = null;

    report('auditing', N, 0.96, 'Re-opening the MP4 and checking every video PTS against the submitted timeline…');
    let muxedPtsUs: number[] | null = null;
    let videoCodec = 'unknown';
    let audioCodec = 'unknown';
    let audioTrackPresent = false;
    try {
      const input = new Input({ source: new BlobSource(blob), formats: ALL_FORMATS });
      const videoTrack = await input.getPrimaryVideoTrack();
      const audioTrack = await input.getPrimaryAudioTrack();
      audioTrackPresent = audioTrack !== null;
      if (videoTrack) {
        videoCodec = (await videoTrack.getCodec()) ?? 'unknown';
        audioCodec = audioTrack ? (await audioTrack.getCodec()) ?? 'unknown' : 'none';
        const raw: number[] = [];
        const sink = new EncodedPacketSink(videoTrack);
        for await (const packet of sink.packets(undefined, undefined, { metadataOnly: true })) {
          raw.push(Math.floor(packet.timestamp * 1_000_000 + 1e-4));
        }
        // Decode order can differ from presentation order when B-frames are present.
        raw.sort((a, b) => a - b);
        muxedPtsUs = raw;
        const videoSamples = await videoTrack.computePacketStats();
        if (muxedPtsUs.length !== videoSamples.packetCount) {
          throw new Error(`Read ${muxedPtsUs.length} timestamps but packet stats report ${videoSamples.packetCount}.`);
        }
      }
    } catch (err) {
      throw new ExportError('AUDIT', `Could not read back the MP4 for verification: ${err instanceof Error ? err.message : String(err)}`, 'Do not share the unverified file. Export again; if the audit keeps failing, the browser encoder or muxer is faulty.');
    }
    const baseAudit = auditFrameTimestamps(submittedPtsUs, muxedPtsUs, fps);
    const muxed = muxedPtsUs ?? [];
    const audit: ExportAudit = {
      ...baseAudit,
      videoCodec,
      audioCodec,
      audioTrackPresent,
      missingFrames: Math.max(0, N - muxed.length),
      firstMismatchFrame: baseAudit.mismatches.length ? baseAudit.mismatches[0].frameIndex : null,
      submittedPtsUs,
      muxedPtsUs: muxed,
      fileSizeBytes: blob.size,
      fps,
    };
    if (!audit.ok || !audioTrackPresent || muxed.length !== N) {
      throw new ExportError(
        'AUDIT',
        `${audit.message}${audioTrackPresent ? '' : ' Audio track is missing.'} Submitted ${N} frames, muxed ${muxed.length}.`,
        'The MP4 failed its drop-frame/A-V audit and was withheld. Retry the export, keep the tab active, and try a shorter clip or lower resolution.',
      );
    }
    report('done', N, 1, 'Export verified: frame count, PTS timeline, and audio track match.');
    return { blob, fileName: safeFileName(project.title, fps), audit, project, elapsedMs: performance.now() - started };
  } finally {
    try { videoSource?.close(); } catch { /* already closed */ }
    try { audioSource?.close(); } catch { /* already closed */ }
    try { renderer?.dispose(); } catch { /* ignore disposal errors */ }
    try { analysisClient?.dispose(); } catch { /* ignore */ }
    for (const bitmap of ownedBitmaps) {
      try { bitmap.close(); } catch { /* ignore */ }
    }
    void output;
  }
}
