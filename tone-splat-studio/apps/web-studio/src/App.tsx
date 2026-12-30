import { useEffect, useMemo, useRef, useState, type ChangeEvent } from 'react';
import {
  activeWordAt,
  applyPreset,
  arrangeClipsToBeats,
  cloneProject,
  detectBeats,
  ensureTimeline,
  EXPORT_PRESETS,
  placeClipAt,
  sectionEnergyAt,
  timelineId,
  createStudioProject,
  exportLyricsJson,
  formatLrc,
  importLyricsJson,
  parseLrc,
  ptsUs,
  reindexEvents,
  savePreset,
  splitLineTiming,
  totalFrames,
  updateLayer,
  validateProject,
  withPlayhead,
  type AudioFeatureFrame,
  type ExportSettings,
  type LayerDefinition,
  type LayerParamValue,
  type LyricEvent,
  type LyricsTrack,
  type StudioProject,
  type StudioPreset,
  type TimelineClip,
  type TimelineState,
} from '@tonesplat/engine-core';
import { AnalysisClient, refreshActiveWords } from './audio/analysis';
import {
  PROJECT_SAMPLE_RATE,
  decodeAudioBlob,
  downmixAudioBuffer,
  extensionForAudioMime,
  extensionForImageMime,
  getPlaybackContext,
  resumePlaybackContext,
  sha256Hex,
} from './audio/decoder';
import { ExportError, exportProjectToMp4, type ExportProgress, type ExportResult } from './export/exporter';
import { applyTranscription, TRANSCRIPTION_MODELS, TranscriptionClient, type TranscriptionProgress } from './lyrics/transcription';
import { cameraSnapshotCanvas, loadRuntimeAssets, prepareArtwork, type RuntimeAssets } from './renderer/impastoAssets';
import { StudioRenderer, type ClipSource } from './renderer/StudioRenderer';
import { exportProjectBundle, hasAllAssets, importProjectBundle, loadAssetBlobMap, loadProjectLocal, persistImportedBundle, saveProjectLocal } from './storage/bundle';
import { getAsset, kvGet, kvSet, putAsset, putImmutableAsset } from './storage/db';
import { BrandMark, Icon } from './ui/icons';
import { LayerInspector } from './ui/LayerInspector';
import { NewProjectForm, type NewProjectInput } from './ui/NewProjectForm';
import { TimelinePanel } from './ui/TimelinePanel';
import { Waveform, formatTime } from './ui/Waveform';

type LeftTab = 'media' | 'timeline' | 'lyrics' | 'looks';
type RightTab = 'layers' | 'export';
type MobileView = 'stage' | 'source' | 'timeline' | 'lyrics' | 'looks' | 'layers' | 'export';

interface AnalysisCache {
  audioRef: string;
  fps: number;
  frameCount: number;
  bpm: number;
  frames: AudioFeatureFrame[];
}

interface ToastState {
  kind: 'info' | 'success' | 'error';
  message: string;
  recovery?: string;
}

interface BusyState {
  label: string;
}

interface ExportErrorState {
  code: string;
  message: string;
  recovery: string;
}

const OUTPUT_FORMATS = [
  { id: 'landscape-1080', label: '16:9 · 1920×1080', width: 1920, height: 1080, aspect: '16:9' as const },
  { id: 'landscape-4k', label: '16:9 · 3840×2160', width: 3840, height: 2160, aspect: '16:9' as const },
  { id: 'portrait-1080', label: '9:16 · 1080×1920', width: 1080, height: 1920, aspect: '9:16' as const },
  { id: 'square-1080', label: '1:1 · 1080×1080', width: 1080, height: 1080, aspect: '1:1' as const },
  { id: 'classic-43', label: '4:3 · 1440×1080', width: 1440, height: 1080, aspect: '4:3' as const },
  { id: 'feed-45', label: '4:5 · 1080×1350', width: 1080, height: 1350, aspect: '4:5' as const },
];

const MAX_PREVIEW_SIDE = 1280;

function previewSizeFor(project: StudioProject): { w: number; h: number } {
  const { width, height } = project.resolution;
  const scale = Math.min(1, MAX_PREVIEW_SIDE / Math.max(width, height));
  const w = Math.max(16, Math.round((width * scale) / 2) * 2);
  const h = Math.max(16, Math.round((height * scale) / 2) * 2);
  return { w, h };
}

function formatForProject(project: StudioProject): string {
  const exact = OUTPUT_FORMATS.find((f) => f.width === project.resolution.width && f.height === project.resolution.height);
  return exact?.id ?? OUTPUT_FORMATS[0].id;
}

function computePeaks(buffer: AudioBuffer, buckets = 520): Float32Array {
  const mono = downmixAudioBuffer(buffer);
  const out = new Float32Array(buckets);
  const step = Math.max(1, Math.floor(mono.length / buckets));
  let maxPeak = 1e-6;
  for (let b = 0; b < buckets; b++) {
    let peak = 0;
    const start = b * step;
    const end = Math.min(mono.length, start + step);
    for (let i = start; i < end; i += 2) {
      const v = Math.abs(mono[i]);
      if (v > peak) peak = v;
    }
    out[b] = peak;
    if (peak > maxPeak) maxPeak = peak;
  }
  for (let b = 0; b < buckets; b++) out[b] = Math.min(1, out[b] / maxPeak);
  return out;
}

function downloadBlob(blob: Blob, fileName: string): void {
  const url = URL.createObjectURL(blob);
  const a = document.createElement('a');
  a.href = url;
  a.download = fileName;
  document.body.appendChild(a);
  a.click();
  a.remove();
  setTimeout(() => URL.revokeObjectURL(url), 30_000);
}

function safeBaseName(title: string): string {
  return title.trim().replace(/[^a-zA-Z0-9._ -]+/g, '').replace(/\s+/g, '-').replace(/-+/g, '-').slice(0, 64) || 'tone-splat';
}

function canvasPngBlob(canvas: HTMLCanvasElement): Promise<Blob> {
  return new Promise((resolve, reject) => {
    canvas.toBlob((blob) => (blob ? resolve(blob) : reject(new Error('Could not encode camera snapshot.'))), 'image/png');
  });
}

function presetSwatch(preset: StudioPreset): string {
  const em = preset.layers.find((l) => l.kind === 'colorEmission')?.params ?? {};
  const r = Math.round(Number(em.tintR ?? 1) * 255);
  const g = Math.round(Number(em.tintG ?? 0.46) * 255);
  const b = Math.round(Number(em.tintB ?? 0.24) * 255);
  return `radial-gradient(circle at 34% 30%, rgba(255,246,230,0.92) 0%, rgba(${r},${g},${b},0.92) 24%, rgba(45,22,42,0.96) 60%, #09080d 100%)`;
}

const PHASE_LABEL: Record<ExportProgress['phase'], string> = {
  decoding: 'Decoding audio',
  analyzing: 'Precomputing envelopes',
  preparing: 'Preparing renderer',
  rendering: 'Rendering frames',
  'encoding-audio': 'Encoding audio',
  finalizing: 'Finalizing MP4',
  auditing: 'Auditing PTS',
  done: 'Export verified',
};

function newPresetId(): string {
  return `custom-${Date.now().toString(36)}`;
}

function Stat({ label, value, sub }: { label: string; value: string; sub?: string }) {
  return (
    <div className="stat">
      <span className="stat-label">{label}</span>
      <span className="stat-value">{value}</span>
      {sub && <span className="stat-sub">{sub}</span>}
    </div>
  );
}

function LineEditor({
  event,
  offsetMs,
  playheadMs,
  onApply,
  onDelete,
}: {
  event: LyricEvent;
  offsetMs: number;
  playheadMs: number;
  onApply: (eventId: string, text: string, startMs: number, endMs: number) => void;
  onDelete: (eventId: string) => void;
}) {
  const [text, setText] = useState(event.text);
  const [start, setStart] = useState(Math.round(event.startMs));
  const [end, setEnd] = useState(Math.round(event.endMs));
  const [error, setError] = useState('');
  const commit = () => {
    if (end <= start + 40) {
      setError('Line end must be at least 40 ms after the start.');
      return;
    }
    if (!text.trim()) {
      setError('Line text cannot be empty.');
      return;
    }
    setError('');
    onApply(event.id, text.trim(), Math.round(start), Math.round(end));
  };
  return (
    <div className="line-editor">
      <label className="field">
        <span className="field-label">Line text</span>
        <input className="text-input" value={text} onChange={(e) => setText(e.target.value)} maxLength={160} />
      </label>
      <div className="line-time-grid">
        <label className="field">
          <span className="field-label">Start (ms)</span>
          <input className="text-input text-input--num" type="number" step={10} value={start} onChange={(e) => setStart(Number(e.target.value))} />
        </label>
        <label className="field">
          <span className="field-label">End (ms)</span>
          <input className="text-input text-input--num" type="number" step={10} value={end} onChange={(e) => setEnd(Number(e.target.value))} />
        </label>
      </div>
      <div className="line-quick-row">
        <button type="button" className="mini-btn" onClick={() => setStart(Math.max(0, Math.round(playheadMs - offsetMs)))}>Start = playhead</button>
        <button type="button" className="mini-btn" onClick={() => setEnd(Math.max(0, Math.round(playheadMs - offsetMs)))}>End = playhead</button>
      </div>
      {error && <p className="form-error">{error}</p>}
      <div className="line-editor-actions">
        <button type="button" className="btn btn-primary btn-small" onClick={commit}>Apply line</button>
        <button type="button" className="btn btn-ghost btn-small" onClick={() => onDelete(event.id)}><Icon name="trash" size={15} /> Delete</button>
      </div>
    </div>
  );
}

export default function App() {
  const previewCanvasRef = useRef<HTMLCanvasElement>(null);
  const cameraVideoRef = useRef<HTMLVideoElement>(null);
  const bundleInputRef = useRef<HTMLInputElement>(null);
  const lrcInputRef = useRef<HTMLInputElement>(null);

  const rendererRef = useRef<StudioRenderer | null>(null);
  const projectRef = useRef<StudioProject | null>(null);
  const assetsRef = useRef<RuntimeAssets | null>(null);
  const framesRef = useRef<AudioFeatureFrame[]>([]);
  const audioBufferRef = useRef<AudioBuffer | null>(null);
  const audioBlobRef = useRef<Blob | null>(null);
  const currentFrameRef = useRef(0);
  const isPlayingRef = useRef(false);
  const cameraOnRef = useRef(false);
  const cameraStreamRef = useRef<MediaStream | null>(null);
  const cameraUploadDirtyRef = useRef(true);
  const lastCameraLiveRef = useRef(false);
  const audioSourceRef = useRef<AudioBufferSourceNode | null>(null);
  const rafRef = useRef(0);
  const playStartCtxTimeRef = useRef(0);
  const playStartFrameRef = useRef(0);
  const analysisClientRef = useRef<AnalysisClient | null>(null);
  const transcriptionClientRef = useRef<TranscriptionClient | null>(null);
  const exportAbortRef = useRef<AbortController | null>(null);
  const clipSourcesRef = useRef(new Map<string, ClipSource>());
  const clipVideosRef = useRef(new Map<string, HTMLVideoElement>());
  const recorderRef = useRef<MediaRecorder | null>(null);
  const recordChunksRef = useRef<Blob[]>([]);
  const recordSectionRef = useRef<{ startSec: number; endSec: number; replaceClipId: string | null } | null>(null);
  const bootedRef = useRef(false);

  const [project, setProject] = useState<StudioProject | null>(null);
  const [assets, setAssets] = useState<RuntimeAssets | null>(null);
  const [frames, setFrames] = useState<AudioFeatureFrame[]>([]);
  const [audioBuffer, setAudioBuffer] = useState<AudioBuffer | null>(null);
  const [audioBlob, setAudioBlob] = useState<Blob | null>(null);
  const [analysisMeta, setAnalysisMeta] = useState<{ bpm: number } | null>(null);
  const analysisMetaRef = useRef<{ bpm: number } | null>(null);
  analysisMetaRef.current = analysisMeta;
  const [artworkUrl, setArtworkUrl] = useState('');
  const [snapshotUrl, setSnapshotUrl] = useState('');
  const [snapshotVersion, setSnapshotVersion] = useState(0);
  const [currentFrame, setCurrentFrame] = useState(0);
  const [isPlaying, setIsPlaying] = useState(false);

  const [activeLeftTab, setActiveLeftTab] = useState<LeftTab>('media');
  const [activeRightTab, setActiveRightTab] = useState<RightTab>('layers');
  const [mobileView, setMobileView] = useState<MobileView>('stage');
  const [selectedLayerId, setSelectedLayerId] = useState('ripples');
  const [newDialogOpen, setNewDialogOpen] = useState(false);
  const [presetName, setPresetName] = useState('');
  const [selectedEventId, setSelectedEventId] = useState<string | null>(null);
  const [modelId, setModelId] = useState(TRANSCRIPTION_MODELS[0].id);

  const [busy, setBusy] = useState<BusyState | null>(null);
  const [toast, setToast] = useState<ToastState | null>(null);
  const [rendererError, setRendererError] = useState<string | null>(null);
  const [cameraError, setCameraError] = useState<string | null>(null);
  const [lyricsProgress, setLyricsProgress] = useState<TranscriptionProgress | null>(null);
  const [isExporting, setIsExporting] = useState(false);
  const [exportProgress, setExportProgress] = useState<ExportProgress | null>(null);
  const [exportResult, setExportResult] = useState<ExportResult | null>(null);
  const [exportError, setExportError] = useState<ExportErrorState | null>(null);
  const [clipThumbs, setClipThumbs] = useState<Record<string, string>>({});
  const [cameraFacing, setCameraFacing] = useState<'user' | 'environment'>('user');
  const [isRecording, setIsRecording] = useState(false);
  const [countdown, setCountdown] = useState(0);

  // Refs must always point at the newest committed state before effects or rAF callbacks run.
  projectRef.current = project;
  assetsRef.current = assets;
  framesRef.current = frames;
  audioBufferRef.current = audioBuffer;
  audioBlobRef.current = audioBlob;
  currentFrameRef.current = currentFrame;

  const peaks = useMemo(() => (audioBuffer ? computePeaks(audioBuffer) : new Float32Array(0)), [audioBuffer]);
  const currentFeature = frames[currentFrame] ?? null;
  const lyricsLayer = project?.layers.find((l) => l.kind === 'lyrics');
  const cameraLayer = project?.layers.find((l) => l.kind === 'cameraWarp');
  const activePreset = project?.presets.find((p) => p.id === project.activePresetId);
  const hasProject = project !== null;

  // ---- toast auto-dismiss ----
  useEffect(() => {
    if (!toast) return;
    const ms = toast.kind === 'error' ? 11000 : 6000;
    const timer = window.setTimeout(() => setToast(null), ms);
    return () => window.clearTimeout(timer);
  }, [toast]);

  // ---- local autosave (layers, lyrics, title, settings) ----
  useEffect(() => {
    if (!project) return;
    const timer = window.setTimeout(() => {
      saveProjectLocal(project).catch((err) => console.warn('Autosave failed', err));
    }, 500);
    return () => window.clearTimeout(timer);
  }, [project]);

  // ---- playback helpers ----
  function haltAudio(): void {
    const src = audioSourceRef.current;
    if (src) {
      src.onended = null;
      try { src.stop(); } catch { /* already stopped */ }
      try { src.disconnect(); } catch { /* ignore */ }
      audioSourceRef.current = null;
    }
  }

  function haltPlayback(): void {
    cancelAnimationFrame(rafRef.current);
    haltAudio();
    isPlayingRef.current = false;
    setIsPlaying(false);
  }

  function persistPlayhead(index: number): void {
    const p = projectRef.current;
    if (!p) return;
    const next = withPlayhead(p, index);
    projectRef.current = next;
    setProject(next);
  }

  function drawFrame(index: number): void {
    const r = rendererRef.current;
    const p = projectRef.current;
    const f = framesRef.current[index];
    if (!r || !p || !f) return;
    const video = cameraVideoRef.current;
    const live = cameraOnRef.current && video && video.readyState >= 2 && video.videoWidth > 0;
    if (live && video) {
      r.setCamera(video, video.videoWidth / video.videoHeight);
      lastCameraLiveRef.current = true;
      cameraUploadDirtyRef.current = false;
    } else if (lastCameraLiveRef.current || cameraUploadDirtyRef.current) {
      const snap = assetsRef.current?.camera ?? null;
      r.setCamera(snap, snap ? snap.width / snap.height : 4 / 3);
      lastCameraLiveRef.current = false;
      cameraUploadDirtyRef.current = false;
    }
    syncClipVideos(f.timeSec);
    r.renderFrame(f, p, { exported: false, bpm: analysisMetaRef.current?.bpm ?? 120, energy: sectionEnergyAt(framesRef.current, p.fps, f.timeSec) });
  }

  async function startPlayback(fromFrame: number): Promise<void> {
    const p = projectRef.current;
    const buf = audioBufferRef.current;
    if (!p || !buf) return;
    try {
      const ctx = await resumePlaybackContext();
      haltAudio();
      cancelAnimationFrame(rafRef.current);
      const idx = Math.max(0, Math.min(p.frameCount - 1, Math.round(fromFrame)));
      const offset = Math.min(Math.max(0, buf.duration - 0.002), idx / p.fps);
      const src = ctx.createBufferSource();
      src.buffer = buf;
      src.connect(ctx.destination);
      const startAt = ctx.currentTime + 0.05;
      src.start(startAt, offset);
      audioSourceRef.current = src;
      playStartCtxTimeRef.current = startAt;
      playStartFrameRef.current = idx;
      currentFrameRef.current = idx;
      setCurrentFrame(idx);
      rendererRef.current?.resetFeedback();
      drawFrame(idx);
      isPlayingRef.current = true;
      setIsPlaying(true);

      const tick = () => {
        if (!isPlayingRef.current) return;
        const p2 = projectRef.current;
        if (!p2) return;
        const total = Math.min(p2.frameCount, framesRef.current.length);
        const elapsed = Math.max(0, ctx.currentTime - playStartCtxTimeRef.current);
        const next = playStartFrameRef.current + Math.floor(elapsed * p2.fps + 1e-6);
        if (next >= total) {
          haltAudio();
          isPlayingRef.current = false;
          setIsPlaying(false);
          const last = Math.max(0, total - 1);
          currentFrameRef.current = last;
          setCurrentFrame(last);
          persistPlayhead(last);
          return;
        }
        if (next !== currentFrameRef.current) {
          currentFrameRef.current = next;
          setCurrentFrame(next);
          drawFrame(next);
        }
        rafRef.current = requestAnimationFrame(tick);
      };
      rafRef.current = requestAnimationFrame(tick);
    } catch (err) {
      setToast({ kind: 'error', message: 'Playback could not start.', recovery: err instanceof Error ? err.message : 'Tap play again or reload the page.' });
    }
  }

  function pausePlayback(): void {
    haltPlayback();
    const idx = Math.max(0, Math.min((projectRef.current?.frameCount ?? 1) - 1, currentFrameRef.current));
    persistPlayhead(idx);
    rendererRef.current?.resetFeedback();
    drawFrame(idx);
  }

  function seekTo(index: number): void {
    const p = projectRef.current;
    if (!p) return;
    const wasPlaying = isPlayingRef.current;
    haltPlayback();
    const idx = Math.max(0, Math.min(p.frameCount - 1, Math.round(index)));
    currentFrameRef.current = idx;
    setCurrentFrame(idx);
    persistPlayhead(idx);
    rendererRef.current?.resetFeedback();
    drawFrame(idx);
    if (wasPlaying) void startPlayback(idx);
  }

  function togglePlay(): void {
    if (isPlayingRef.current) pausePlayback();
    else void startPlayback(currentFrameRef.current);
  }

  // Space toggles play unless a control is focused.
  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      if (e.code !== 'Space') return;
      const target = e.target as HTMLElement | null;
      if (target && (target.closest('input, textarea, select, button, [contenteditable="true"]') || target.isContentEditable)) return;
      if (!projectRef.current) return;
      e.preventDefault();
      togglePlay();
    };
    window.addEventListener('keydown', onKey);
    return () => window.removeEventListener('keydown', onKey);
  }, []);

  // ---- camera helpers ----
  function haltCamera(): void {
    const stream = cameraStreamRef.current;
    if (stream) for (const track of stream.getTracks()) track.stop();
    cameraStreamRef.current = null;
    const video = cameraVideoRef.current;
    if (video) {
      video.pause();
      video.srcObject = null;
    }
    cameraOnRef.current = false;
    lastCameraLiveRef.current = false;
    cameraUploadDirtyRef.current = true;
  }

  // Camera live state mirrors the ref for UI badges.
  const [cameraLiveUi, setCameraLiveUi] = useState(false);

  async function startCamera(facing: 'user' | 'environment' = cameraFacing): Promise<void> {
    setCameraError(null);
    if (!navigator.mediaDevices?.getUserMedia) {
      setCameraError('This browser cannot access a camera here. Use HTTPS or localhost and allow camera permission.');
      return;
    }
    try {
      haltCamera();
      const stream = await navigator.mediaDevices.getUserMedia({
        video: { facingMode: facing, width: { ideal: 1280 }, height: { ideal: 720 }, frameRate: { ideal: 30 } },
        audio: false,
      });
      cameraStreamRef.current = stream;
      const video = cameraVideoRef.current;
      if (!video) throw new Error('Camera video element is not mounted.');
      video.srcObject = stream;
      await video.play();
      cameraOnRef.current = true;
      lastCameraLiveRef.current = true;
      cameraUploadDirtyRef.current = true;
      setCameraLiveUi(true);
      drawFrame(currentFrameRef.current);
    } catch (err) {
      haltCamera();
      setCameraLiveUi(false);
      const name = err instanceof DOMException ? err.name : '';
      const reason = name === 'NotAllowedError'
        ? 'Camera permission was denied. Allow camera access in the browser address bar, then try again.'
        : name === 'NotFoundError'
          ? 'No camera was found on this device.'
          : err instanceof Error ? err.message : 'Camera access failed.';
      setCameraError(reason);
    }
  }

  function stopCamera(): void {
    haltCamera();
    setCameraLiveUi(false);
    const snap = assetsRef.current?.camera ?? null;
    rendererRef.current?.setCamera(snap, snap ? snap.width / snap.height : 4 / 3);
    drawFrame(currentFrameRef.current);
  }

  async function captureCameraSnapshot(): Promise<void> {
    const video = cameraVideoRef.current;
    if (!cameraOnRef.current || !video || video.readyState < 2 || !video.videoWidth) {
      setCameraError('Start the camera first. A snapshot is taken from the live camera frame.');
      return;
    }
    if (!projectRef.current) return;
    try {
      haltPlayback();
      const canvas = cameraSnapshotCanvas(video, video.videoWidth, video.videoHeight);
      const blob = await canvasPngBlob(canvas);
      const ref = `camera/snapshot-${Date.now().toString(36)}.png`;
      await putAsset({
        ref,
        blob,
        mime: 'image/png',
        size: blob.size,
        createdAt: new Date().toISOString(),
        immutable: true,
        kind: 'camera',
      });
      const bitmap = await createImageBitmap(blob);
      const prev = assetsRef.current;
      if (prev) {
        const nextAssets: RuntimeAssets = { ...prev, camera: bitmap };
        assetsRef.current = nextAssets;
        setAssets(nextAssets);
      }
      const newUrl = URL.createObjectURL(blob);
      setSnapshotUrl((old) => { if (old) URL.revokeObjectURL(old); return newUrl; });
      const now = new Date().toISOString();
      const next = { ...cloneProject(projectRef.current), cameraSnapshotRef: ref, updatedAt: now };
      projectRef.current = next;
      setProject(next);
      cameraUploadDirtyRef.current = true;
      setSnapshotVersion((v) => v + 1);
      if (!cameraOnRef.current) drawFrame(currentFrameRef.current);
      setToast({ kind: 'success', message: 'Camera snapshot saved with a feathered alpha mask.', recovery: 'Preview keeps using the live camera while it runs. Offline export bakes this snapshot deterministically.' });
    } catch (err) {
      setCameraError(err instanceof Error ? err.message : 'Could not save the camera snapshot.');
    }
  }

  // ---- renderer lifecycle ----
  useEffect(() => {
    if (!hasProject) return;
    const canvas = previewCanvasRef.current;
    if (!canvas) return;
    let renderer: StudioRenderer;
    try {
      renderer = new StudioRenderer(canvas);
      setRendererError(null);
    } catch (err) {
      setRendererError(err instanceof Error ? err.message : 'WebGL2 renderer failed to start.');
      return;
    }
    rendererRef.current = renderer;
    const p = projectRef.current;
    const a = assetsRef.current;
    if (p && a) {
      const size = previewSizeFor(p);
      renderer.setSize(size.w, size.h);
      renderer.setArtwork({ artwork: a.artwork, height: a.height, normal: a.normal, pin: a.pin, artworkAspect: a.artwork.width / a.artwork.height });
      renderer.setTimelineClips(clipSourcesRef.current);
      cameraUploadDirtyRef.current = true;
      lastCameraLiveRef.current = false;
      renderer.resetFeedback();
      drawFrame(currentFrameRef.current);
    }
    return () => {
      cancelAnimationFrame(rafRef.current);
      renderer.dispose();
      if (rendererRef.current === renderer) rendererRef.current = null;
    };
  }, [hasProject]);

  // Upload artwork-derived textures and resize targets only when the artwork or output geometry changes.
  useEffect(() => {
    const renderer = rendererRef.current;
    if (!renderer || !project || !assets) return;
    const size = previewSizeFor(project);
    renderer.setSize(size.w, size.h);
    renderer.setArtwork({ artwork: assets.artwork, height: assets.height, normal: assets.normal, pin: assets.pin, artworkAspect: assets.artwork.width / assets.artwork.height });
    cameraUploadDirtyRef.current = true;
    renderer.resetFeedback();
    drawFrame(currentFrameRef.current);
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [assets, project?.sourceArtworkSha256, project?.resolution.width, project?.resolution.height, project?.frameCount]);

  // Repaint while paused whenever the project, lyrics, layers, or playhead change.
  useEffect(() => {
    if (!project || !assets || !frames.length) return;
    if (!isPlayingRef.current) drawFrame(currentFrameRef.current);
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [project, frames, assets, currentFrame, cameraLiveUi, snapshotVersion]);

  // Global shortcut: Escape cancels export or closes the new-project dialog.
  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      if (e.key !== 'Escape') return;
      if (newDialogOpen) setNewDialogOpen(false);
      else if (exportAbortRef.current) exportAbortRef.current.abort();
    };
    window.addEventListener('keydown', onKey);
    return () => window.removeEventListener('keydown', onKey);
  }, [newDialogOpen]);

  // ---- hydration & boot ----
  async function hydrateProject(nextProject: StudioProject, opts: { forceAnalyze?: boolean } = {}): Promise<void> {
    const valid = validateProject(nextProject);
    if (!valid.ok) throw new Error(`Project validation failed:\n${valid.errors.join('\n')}`);
    const blobs = await loadAssetBlobMap(nextProject);
    const loadedAudio = blobs[nextProject.audioSidecarRef];
    const buffer = await decodeAudioBlob(loadedAudio, nextProject.sampleRate);
    const cameraRef = nextProject.cameraSnapshotRef;
    const runtime = await loadRuntimeAssets({
      artwork: blobs[nextProject.sourceArtworkRef],
      height: blobs[nextProject.derivedAssets.heightMapRef],
      normal: blobs[nextProject.derivedAssets.normalMapRef],
      pin: blobs[nextProject.derivedAssets.pinMaskRef],
      camera: cameraRef ? blobs[cameraRef] ?? null : null,
    });
    let loadedFrames: AudioFeatureFrame[];
    let bpm: number;
    const cache = await kvGet<AnalysisCache>('analysis.v1');
    if (
      !opts.forceAnalyze &&
      cache &&
      cache.audioRef === nextProject.audioSidecarRef &&
      cache.fps === nextProject.fps &&
      cache.frameCount === nextProject.frameCount &&
      cache.frames.length === nextProject.frameCount
    ) {
      bpm = cache.bpm;
      loadedFrames = refreshActiveWords(cache.frames, nextProject.fps, nextProject.lyricsTrack);
    } else {
      analysisClientRef.current ??= new AnalysisClient();
      const mono = downmixAudioBuffer(buffer);
      const analysis = await analysisClientRef.current.analyze(mono, buffer.sampleRate, nextProject.fps, nextProject.lyricsTrack);
      bpm = analysis.bpm;
      loadedFrames = analysis.frames;
      await kvSet<AnalysisCache>('analysis.v1', {
        audioRef: nextProject.audioSidecarRef,
        fps: nextProject.fps,
        frameCount: nextProject.frameCount,
        bpm,
        frames: loadedFrames,
      });
    }
    haltPlayback();
    haltCamera();
    cancelAnimationFrame(rafRef.current);
    setRendererError(null);
    setCameraError(null);
    const idx = Math.max(0, Math.min(nextProject.frameCount - 1, nextProject.frameIndex));
    const ready = withPlayhead(nextProject, idx);
    const artUrl = URL.createObjectURL(blobs[nextProject.sourceArtworkRef]);
    setArtworkUrl((old) => { if (old) URL.revokeObjectURL(old); return artUrl; });
    const camUrl = cameraRef && blobs[cameraRef] ? URL.createObjectURL(blobs[cameraRef]) : '';
    setSnapshotUrl((old) => { if (old) URL.revokeObjectURL(old); return camUrl; });
    assetsRef.current = runtime;
    setAssets(runtime);
    framesRef.current = loadedFrames;
    setFrames(loadedFrames);
    audioBufferRef.current = buffer;
    setAudioBuffer(buffer);
    audioBlobRef.current = loadedAudio;
    setAudioBlob(loadedAudio);
    setAnalysisMeta({ bpm });
    currentFrameRef.current = idx;
    setCurrentFrame(idx);
    const readyTimeline = ensureTimeline(ready.timeline, ready.durationSec);
    if (!readyTimeline.beats.length) readyTimeline.beats = detectBeats(loadedFrames, ready.fps);
    ready.timeline = readyTimeline;
    projectRef.current = ready;
    setProject(ready);
    void loadTimelineClipSources(ready);
    setCameraLiveUi(false);
    cameraUploadDirtyRef.current = true;
    lastCameraLiveRef.current = false;
    setExportResult(null);
    setExportError(null);
    setExportProgress(null);
    setSelectedLayerId('ripples');
    setSelectedEventId(null);
    setActiveLeftTab('media');
    setActiveRightTab('layers');
    setMobileView('stage');
    await saveProjectLocal(ready);
  }

  useEffect(() => {
    if (bootedRef.current) return;
    bootedRef.current = true;
    analysisClientRef.current = new AnalysisClient();
    transcriptionClientRef.current = new TranscriptionClient();
    let cancelled = false;
    (async () => {
      try {
        const local = await loadProjectLocal();
        if (cancelled || !local) return;
        if (!(await hasAllAssets(local))) return;
        setBusy({ label: 'Restoring your last session…' });
        await hydrateProject(local);
      } catch (err) {
        console.warn('Could not restore local project:', err);
        if (!cancelled) setToast({ kind: 'error', message: 'The saved session could not be restored.', recovery: err instanceof Error ? err.message : 'Create a new project or open a .tsplat file.' });
      } finally {
        if (!cancelled) setBusy(null);
      }
    })();
    return () => {
      cancelled = true;
      cancelAnimationFrame(rafRef.current);
      haltAudio();
      haltCamera();
      analysisClientRef.current?.dispose();
      transcriptionClientRef.current?.dispose();
      analysisClientRef.current = null;
      transcriptionClientRef.current = null;
      exportAbortRef.current?.abort();
    };
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, []);

  // ---- project creation ----
  async function handleCreateProject(files: NewProjectInput, title: string, chosenFps: number): Promise<void> {
    if (busy) return;
    haltPlayback();
    haltCamera();
    setBusy({ label: 'Reading artwork and deriving height, normal, and pin maps…' });
    setToast(null);
    try {
      const prepared = await prepareArtwork(files.artwork);
      const imgExt = extensionForImageMime(files.artwork.type, files.artwork.name);
      const audioBytes = await files.audio.arrayBuffer();
      const audioSha = await sha256Hex(audioBytes);
      const audioExt = extensionForAudioMime(files.audio.type, files.audio.name);
      const audioMime = files.audio.type || (audioExt === 'mp3' ? 'audio/mpeg' : 'application/octet-stream');
      const sidecar = new Blob([audioBytes], { type: audioMime });

      setBusy({ label: 'Decoding the full audio file to PCM at 48 kHz…' });
      const buffer = await decodeAudioBlob(sidecar, PROJECT_SAMPLE_RATE);

      const artRef = `artwork/${prepared.sha256}.${imgExt}`;
      const derivedRefs = {
        heightMapRef: `derived/${prepared.sha256}.height.png`,
        normalMapRef: `derived/${prepared.sha256}.normal.png`,
        pinMaskRef: `derived/${prepared.sha256}.pin.png`,
      };
      const audioRef = `audio/${audioSha}.${audioExt}`;
      const now = new Date().toISOString();
      await putImmutableAsset({ ref: artRef, blob: files.artwork, mime: files.artwork.type || prepared.mime, size: files.artwork.size, sha256: prepared.sha256, createdAt: now, immutable: true, kind: 'artwork' });
      await putImmutableAsset({ ref: derivedRefs.heightMapRef, blob: prepared.heightPng, mime: 'image/png', size: prepared.heightPng.size, createdAt: now, immutable: true, kind: 'derived' });
      await putImmutableAsset({ ref: derivedRefs.normalMapRef, blob: prepared.normalPng, mime: 'image/png', size: prepared.normalPng.size, createdAt: now, immutable: true, kind: 'derived' });
      await putImmutableAsset({ ref: derivedRefs.pinMaskRef, blob: prepared.pinPng, mime: 'image/png', size: prepared.pinPng.size, createdAt: now, immutable: true, kind: 'derived' });
      await putImmutableAsset({ ref: audioRef, blob: sidecar, mime: audioMime, size: sidecar.size, sha256: audioSha, createdAt: now, immutable: true, kind: 'audio' });

      let nextProject = createStudioProject({
        title: title || files.audio.name.replace(/\.[^.]+$/, ''),
        fps: chosenFps,
        sampleRate: buffer.sampleRate,
        durationSec: buffer.duration,
        resolution: { width: 1920, height: 1080 },
        sourceArtworkRef: artRef,
        sourceArtworkSha256: prepared.sha256,
        derivedAssets: derivedRefs,
        audioSidecarRef: audioRef,
        audioSha256: audioSha,
        audioMime,
        artworkMime: files.artwork.type || prepared.mime,
      });
      const valid = validateProject(nextProject);
      if (!valid.ok) throw new Error(valid.errors.join('\n'));

      setBusy({ label: `Analyzing ${nextProject.frameCount.toLocaleString()} frames at ${chosenFps} fps — DSP runs in a worker…` });
      await yieldTick();
      analysisClientRef.current ??= new AnalysisClient();
      const mono = downmixAudioBuffer(buffer);
      const analysis = await analysisClientRef.current.analyze(mono, buffer.sampleRate, chosenFps, nextProject.lyricsTrack);
      if (analysis.frameCount !== nextProject.frameCount) {
        nextProject = {
          ...nextProject,
          frameCount: analysis.frameCount,
          durationSec: analysis.frameCount / chosenFps,
          ptsUs: ptsUs(0, chosenFps),
        };
      }
      if (!validateProject(nextProject).ok) throw new Error(validateProject(nextProject).errors.join('\n'));
      await kvSet<AnalysisCache>('analysis.v1', { audioRef, fps: chosenFps, frameCount: nextProject.frameCount, bpm: analysis.bpm, frames: analysis.frames });
      await saveProjectLocal(nextProject);

      const runtime: RuntimeAssets = {
        artwork: prepared.sourceBitmap,
        height: prepared.heightBitmap,
        normal: prepared.normalBitmap,
        pin: prepared.pinBitmap,
        camera: null,
      };
      haltPlayback();
      haltCamera();
      assetsRef.current = runtime;
      setAssets(runtime);
      framesRef.current = analysis.frames;
      setFrames(analysis.frames);
      audioBufferRef.current = buffer;
      setAudioBuffer(buffer);
      audioBlobRef.current = sidecar;
      setAudioBlob(sidecar);
      setAnalysisMeta({ bpm: analysis.bpm });
      currentFrameRef.current = 0;
      setCurrentFrame(0);
      nextProject.timeline = { ...ensureTimeline(nextProject.timeline, nextProject.durationSec), beats: detectBeats(analysis.frames, chosenFps) };
      projectRef.current = nextProject;
      setProject(nextProject);
      const artUrl = URL.createObjectURL(files.artwork);
      setArtworkUrl((old) => { if (old) URL.revokeObjectURL(old); return artUrl; });
      setSnapshotUrl((old) => { if (old) URL.revokeObjectURL(old); return ''; });
      cameraUploadDirtyRef.current = true;
      lastCameraLiveRef.current = false;
      setCameraLiveUi(false);
      setCameraError(null);
      setRendererError(null);
      setExportResult(null);
      setExportError(null);
      setExportProgress(null);
      setSelectedLayerId('ripples');
      setSelectedEventId(null);
      setActiveLeftTab('media');
      setActiveRightTab('layers');
      setMobileView('stage');
      setNewDialogOpen(false);
      setToast({ kind: 'success', message: `Project ready: ${nextProject.frameCount.toLocaleString()} frames at ${chosenFps} fps.`, recovery: analysis.bpm ? `Estimated tempo ${Math.round(analysis.bpm)} BPM. Add lyrics from the Lyrics tab or press play.` : undefined });
    } catch (err) {
      setToast({ kind: 'error', message: 'The project could not be created.', recovery: err instanceof Error ? err.message : 'Check that the audio and artwork files are valid, then try again.' });
    } finally {
      setBusy(null);
    }
  }

  async function yieldTick(): Promise<void> {
    await new Promise<void>((resolve) => setTimeout(resolve, 0));
  }

  // ---- project setting mutations ----
  function updateProject(mutator: (draft: StudioProject) => StudioProject | void): void {
    const p = projectRef.current;
    if (!p) return;
    const draft = cloneProject(p);
    const result = mutator(draft) ?? draft;
    result.updatedAt = new Date().toISOString();
    projectRef.current = result;
    setProject(result);
  }

  function handleLayerUpdate(layerId: string, patch: Partial<LayerDefinition>, paramsPatch?: Record<string, LayerParamValue>): void {
    updateProject((p) => updateLayer(p, layerId, patch, paramsPatch));
  }

  function handleApplyPreset(presetId: string): void {
    updateProject((p) => applyPreset(p, presetId));
  }

  function handleSavePreset(): void {
    const name = presetName.trim();
    if (!name) {
      setToast({ kind: 'info', message: 'Name this look first, then save it.' });
      return;
    }
    const id = newPresetId();
    updateProject((p) => savePreset(p, id, name));
    setPresetName('');
    setToast({ kind: 'success', message: `Saved “${name}” as a reusable look.`, recovery: 'The preset is stored in studio-project.v1.json and travels inside .tsplat bundles.' });
  }

  // ---- lyrics ----
  function updateLyrics(nextTrack: LyricsTrack): void {
    const p = projectRef.current;
    if (!p) return;
    const events = reindexEvents(nextTrack.events);
    const track: LyricsTrack = { ...nextTrack, events };
    const next = { ...cloneProject(p), lyricsTrack: track, updatedAt: new Date().toISOString() };
    const updatedFrames = refreshActiveWords(framesRef.current, next.fps, track);
    framesRef.current = updatedFrames;
    setFrames(updatedFrames);
    projectRef.current = next;
    setProject(next);
  }

  async function handleTranscribe(): Promise<void> {
    const p = projectRef.current;
    const buf = audioBufferRef.current;
    if (!p || !buf || lyricsProgress) return;
    haltPlayback();
    const model = TRANSCRIPTION_MODELS.find((m) => m.id === modelId) ?? TRANSCRIPTION_MODELS[0];
    setLyricsProgress({ stage: 'starting', progress: 0, message: 'Preparing local speech worker…' });
    try {
      transcriptionClientRef.current ??= new TranscriptionClient();
      const mono = downmixAudioBuffer(buf);
      const events = await transcriptionClientRef.current.transcribe(mono, buf.sampleRate, buf.duration, model.id, model.language, (progress) => setLyricsProgress(progress));
      const current = projectRef.current?.lyricsTrack ?? p.lyricsTrack;
      updateLyrics({ ...current, enabled: true, exportVisible: true, events });
      setSelectedEventId(events[0]?.id ?? null);
      const words = events.reduce((n, e) => n + e.words.length, 0);
      setToast({ kind: 'success', message: `Local transcription aligned ${words} words across ${events.length} lines.`, recovery: 'Word times come from Whisper word timestamps. Review and edit any line in the list below.' });
    } catch (err) {
      setToast({
        kind: 'error',
        message: 'Local transcription did not finish.',
        recovery: `${err instanceof Error ? err.message : String(err)} — If the model download failed, check your connection. After it downloads once, transcription runs offline. You can also import an LRC or JSON file.`,
      });
    } finally {
      setLyricsProgress(null);
    }
  }

  async function handleImportLyricsFile(file: File): Promise<void> {
    if (!projectRef.current) return;
    try {
      const text = await file.text();
      const isJson = /\.json$/i.test(file.name) || file.type.includes('json');
      if (isJson) {
        const track = importLyricsJson(text);
        updateLyrics(track);
        setSelectedEventId(track.events[0]?.id ?? null);
        setToast({ kind: 'success', message: `Imported ${track.events.length} lyric lines from JSON with word-level timings.` });
      } else {
        const parsed = parseLrc(text);
        const track: LyricsTrack = { ...projectRef.current.lyricsTrack, enabled: true, exportVisible: true, offsetMs: parsed.offsetMs, events: parsed.events };
        updateLyrics(track);
        setSelectedEventId(parsed.events[0]?.id ?? null);
        const hasPlain = parsed.events.some((e) => e.words.some((w) => w.confidence === 0));
        setToast({
          kind: 'success',
          message: `Imported ${parsed.events.length} LRC lines${parsed.offsetMs ? ` with ${parsed.offsetMs} ms offset` : ''}.`,
          recovery: hasPlain ? 'Plain LRC lines had no word tags, so word times were split between line timestamps. Import enhanced LRC or use local transcription for word-level timing.' : undefined,
        });
      }
    } catch (err) {
      setToast({ kind: 'error', message: 'Lyrics file could not be imported.', recovery: err instanceof Error ? err.message : 'Check that the file is valid LRC or Tone-Splat lyrics JSON.' });
    }
  }

  function handleExportLyrics(kind: 'lrc' | 'json'): void {
    const p = projectRef.current;
    if (!p) return;
    const base = safeBaseName(p.title);
    if (!p.lyricsTrack.events.length) {
      setToast({ kind: 'info', message: 'There are no lyric events to export yet.' });
      return;
    }
    if (kind === 'lrc') downloadBlob(new Blob([formatLrc(p.lyricsTrack)], { type: 'text/plain;charset=utf-8' }), `${base}.lrc`);
    else downloadBlob(new Blob([exportLyricsJson(p.lyricsTrack)], { type: 'application/json' }), `${base}.lyrics.json`);
    setToast({ kind: 'success', message: `Lyrics exported as ${kind.toUpperCase()}.` });
  }

  function handleEditLyricEvent(eventId: string, text: string, startMs: number, endMs: number): void {
    const p = projectRef.current;
    if (!p) return;
    const existing = p.lyricsTrack.events.find((e) => e.id === eventId);
    const sameText = existing?.text === text;
    const events = p.lyricsTrack.events.map((event) => {
      if (event.id !== eventId) return event;
      const oldDuration = Math.max(1, event.endMs - event.startMs);
      const newDuration = Math.max(40, endMs - startMs);
      const words = sameText && event.words.length
        ? event.words.map((w) => ({
            ...w,
            startMs: Math.round(startMs + ((w.startMs - event.startMs) / oldDuration) * newDuration),
            endMs: Math.round(startMs + ((w.endMs - event.startMs) / oldDuration) * newDuration),
          }))
        : splitLineTiming(text, startMs, endMs).map((w) => ({ ...w, index: 0, confidence: 0 }));
      return { ...event, text, startMs, endMs: Math.max(endMs, words[words.length - 1]?.endMs ?? endMs), words };
    });
    updateLyrics({ ...p.lyricsTrack, events });
    setToast({ kind: 'success', message: 'Lyric line updated.', recovery: sameText ? 'Existing word timings were scaled into the new line window.' : 'New words were split across the line window; use enhanced LRC or transcription for tighter word times.' });
  }

  function handleDeleteLyricEvent(eventId: string): void {
    const p = projectRef.current;
    if (!p) return;
    updateLyrics({ ...p.lyricsTrack, events: p.lyricsTrack.events.filter((e) => e.id !== eventId) });
    if (selectedEventId === eventId) setSelectedEventId(null);
  }

  // ---- export settings ----
  function applyOutputGeometry(p: StudioProject, formatId: string, nextFps: number, bitratePatch?: Partial<ExportSettings>): StudioProject {
    const fmt = OUTPUT_FORMATS.find((f) => f.id === formatId) ?? OUTPUT_FORMATS[0];
    return {
      ...p,
      fps: nextFps,
      resolution: { width: fmt.width, height: fmt.height },
      aspectRatio: fmt.aspect,
      exportSettings: {
        ...p.exportSettings,
        width: fmt.width,
        height: fmt.height,
        ...bitratePatch,
      },
    };
  }

  function handleFormatChange(formatId: string): void {
    updateProject((p) => applyOutputGeometry(p, formatId, p.fps));
  }

  function handleBitrateChange(patch: Partial<ExportSettings>): void {
    updateProject((p) => ({ ...p, exportSettings: { ...p.exportSettings, ...patch } }));
  }

  async function handleFpsChange(nextFps: number): Promise<void> {
    const p = projectRef.current;
    const buf = audioBufferRef.current;
    if (!p || !buf || nextFps === p.fps || busy) return;
    haltPlayback();
    setBusy({ label: `Reframing the timeline to ${nextFps} fps and re-running the DSP worker…` });
    try {
      analysisClientRef.current ??= new AnalysisClient();
      const mono = downmixAudioBuffer(buf);
      const analysis = await analysisClientRef.current.analyze(mono, buf.sampleRate, nextFps, p.lyricsTrack);
      const newCount = analysis.frameCount;
      const scaled = Math.max(0, Math.min(newCount - 1, Math.round((currentFrameRef.current * nextFps) / p.fps)));
      let next = applyOutputGeometry(cloneProject(p), formatForProject(p), nextFps);
      next = {
        ...next,
        frameCount: newCount,
        durationSec: newCount / nextFps,
        frameIndex: scaled,
        ptsUs: ptsUs(scaled, nextFps),
        updatedAt: new Date().toISOString(),
      };
      await kvSet<AnalysisCache>('analysis.v1', { audioRef: next.audioSidecarRef, fps: nextFps, frameCount: newCount, bpm: analysis.bpm, frames: analysis.frames });
      framesRef.current = analysis.frames;
      setFrames(analysis.frames);
      currentFrameRef.current = scaled;
      setCurrentFrame(scaled);
      projectRef.current = next;
      setProject(next);
      setAnalysisMeta({ bpm: analysis.bpm });
      rendererRef.current?.resetFeedback();
      drawFrame(scaled);
      setToast({ kind: 'success', message: `Timeline is now ${newCount.toLocaleString()} frames at ${nextFps} fps.`, recovery: `Frame count = ceil(duration × ${nextFps}). Every frame is still stepped at fixed dt = 1/${nextFps} s.` });
    } catch (err) {
      setToast({ kind: 'error', message: 'The frame rate could not be changed.', recovery: err instanceof Error ? err.message : 'Try again after the current operation finishes.' });
    } finally {
      setBusy(null);
    }
  }


  // ---- timeline: photos, video, camera takes, effects ----
  function currentTimeline(): TimelineState {
    const p = projectRef.current;
    return ensureTimeline(p?.timeline, p?.durationSec ?? 1);
  }

  function setTimeline(next: TimelineState): void {
    updateProject((draft) => { draft.timeline = next; });
  }

  function syncClipVideos(timeSec: number): void {
    const p = projectRef.current;
    if (!p) return;
    const timeline = ensureTimeline(p.timeline, p.durationSec);
    for (const clip of timeline.clips) {
      if (clip.mediaType !== 'video') continue;
      const video = clipVideosRef.current.get(clip.assetRef);
      if (!video) continue;
      const active = timeSec >= clip.startSec && timeSec < clip.endSec;
      if (active) {
        const target = (clip.sourceStartSec ?? 0) + (timeSec - clip.startSec);
        if (Math.abs(video.currentTime - target) > 0.35) video.currentTime = Math.min(target, Math.max(0, video.duration - 0.01));
        if (isPlayingRef.current && video.paused) void video.play().catch(() => undefined);
        if (!isPlayingRef.current && !video.paused) video.pause();
      } else if (!video.paused) video.pause();
    }
  }

  async function registerClipSource(ref: string, blob: Blob, mediaType: 'image' | 'video'): Promise<void> {
    if (clipSourcesRef.current.has(ref)) return;
    if (mediaType === 'video') {
      const video = document.createElement('video');
      video.muted = true; video.playsInline = true; video.preload = 'auto';
      video.src = URL.createObjectURL(blob);
      await new Promise<void>((resolve, reject) => {
        video.onloadedmetadata = () => resolve();
        video.onerror = () => reject(new Error('That video could not be decoded in this browser.'));
      });
      clipVideosRef.current.set(ref, video);
      clipSourcesRef.current.set(ref, { source: video, aspect: video.videoWidth / Math.max(1, video.videoHeight), isVideo: true });
    } else {
      const bitmap = await createImageBitmap(blob);
      clipSourcesRef.current.set(ref, { source: bitmap, aspect: bitmap.width / Math.max(1, bitmap.height) });
      const url = URL.createObjectURL(blob);
      setClipThumbs((old) => ({ ...old, [ref]: url }));
    }
    rendererRef.current?.setTimelineClips(clipSourcesRef.current);
  }

  async function loadTimelineClipSources(project: StudioProject): Promise<void> {
    const timeline = ensureTimeline(project.timeline, project.durationSec);
    for (const clip of timeline.clips) {
      if (clipSourcesRef.current.has(clip.assetRef)) continue;
      try {
        const record = await getAsset(clip.assetRef);
        if (record) await registerClipSource(clip.assetRef, record.blob, clip.mediaType ?? 'image');
      } catch (err) { console.warn('Clip source failed to load', clip.assetRef, err); }
    }
    rendererRef.current?.setTimelineClips(clipSourcesRef.current);
  }

  async function addClipFiles(files: File[], mediaType: 'image' | 'video'): Promise<void> {
    const p = projectRef.current;
    if (!p) return;
    try {
      const timeline = currentTimeline();
      const playheadSec = currentFrameRef.current / p.fps;
      let cursor = playheadSec;
      const newClips: TimelineClip[] = [];
      for (const file of files) {
        const bytes = await file.arrayBuffer();
        const sha = await sha256Hex(bytes);
        const ext = mediaType === 'video'
          ? (file.type.includes('mp4') ? 'mp4' : 'webm')
          : extensionForImageMime(file.type, file.name);
        const ref = `clips/${sha}.${ext}`;
        await putImmutableAsset({ ref, blob: file, mime: file.type || (mediaType === 'video' ? 'video/webm' : 'image/jpeg'), size: file.size, sha256: sha, createdAt: new Date().toISOString(), immutable: true, kind: 'clip' });
        await registerClipSource(ref, file, mediaType);
        let clip: TimelineClip = {
          id: timelineId('clip'), assetRef: ref, name: file.name.replace(/\.[^.]+$/, '').slice(0, 40) || (mediaType === 'video' ? 'Video' : 'Photo'),
          startSec: cursor, endSec: Math.min(p.durationSec, cursor + 4),
          layer: timeline.clips.length + newClips.length,
          transition: 'fade', transitionSec: 0.6, opacity: 1, scale: 1, mediaType, sourceStartSec: 0,
        };
        if (mediaType === 'video') {
          const video = clipVideosRef.current.get(ref);
          const len = video && Number.isFinite(video.duration) ? Math.min(video.duration, p.durationSec - cursor) : 4;
          clip = { ...clip, endSec: Math.min(p.durationSec, cursor + Math.max(0.5, len)) };
        } else {
          clip = placeClipAt(clip, cursor, timeline.beats, timeline.snapToBeats, p.durationSec);
        }
        newClips.push(clip);
        cursor = clip.endSec;
        if (cursor >= p.durationSec - 0.1) break;
      }
      setTimeline({ ...timeline, clips: [...timeline.clips, ...newClips] });
      setToast({ kind: 'success', message: `Added ${newClips.length} ${mediaType === 'video' ? 'video clip' : 'photo'}${newClips.length > 1 ? 's' : ''} at ${formatTime(playheadSec)}.`, recovery: isPlayingRef.current ? 'Added live while the song plays. Drag it on the timeline to move it.' : 'Placed at the playhead section. Drag to move, drag edges to trim.' });
      drawFrame(currentFrameRef.current);
    } catch (err) {
      setToast({ kind: 'error', message: 'That file could not be added.', recovery: err instanceof Error ? err.message : 'Try a JPG/PNG photo or MP4/WebM video.' });
    }
  }

  function flipCamera(): void {
    const next = cameraFacing === 'user' ? 'environment' : 'user';
    setCameraFacing(next);
    if (cameraOnRef.current) void startCamera(next);
  }

  async function recordSection(replaceClip: TimelineClip | null): Promise<void> {
    const p = projectRef.current;
    const canvas = previewCanvasRef.current;
    if (!p || !canvas) return;
    if (!cameraOnRef.current) { setCameraError('Start the camera first, then record this section.'); return; }
    if (typeof MediaRecorder === 'undefined' || !canvas.captureStream) {
      setCameraError('This browser cannot record the preview canvas. Use recent Chrome or Edge on Android/desktop.');
      return;
    }
    const timeline = currentTimeline();
    const startSec = replaceClip ? replaceClip.startSec : currentFrameRef.current / p.fps;
    const nextCut = timeline.beats.find((b) => b.timeSec > startSec + 2)?.timeSec;
    const endSec = replaceClip ? replaceClip.endSec : Math.min(p.durationSec, nextCut ?? startSec + 15);
    haltPlayback();
    seekTo(Math.round(startSec * p.fps));
    for (let n = 3; n >= 1; n--) {
      setCountdown(n);
      await new Promise((r) => setTimeout(r, 700));
    }
    setCountdown(0);
    try {
      const stream = canvas.captureStream(30);
      const mime = ['video/webm;codecs=vp9', 'video/webm', 'video/mp4'].find((m) => MediaRecorder.isTypeSupported(m)) ?? '';
      const recorder = new MediaRecorder(stream, mime ? { mimeType: mime, videoBitsPerSecond: 8_000_000 } : undefined);
      recordChunksRef.current = [];
      recorder.ondataavailable = (e) => { if (e.data.size) recordChunksRef.current.push(e.data); };
      recorder.onstop = () => { void finishRecording(); };
      recorderRef.current = recorder;
      recordSectionRef.current = { startSec, endSec, replaceClipId: replaceClip?.id ?? null };
      recorder.start(250);
      setIsRecording(true);
      await startPlayback(Math.round(startSec * p.fps));
      const stopCheck = window.setInterval(() => {
        const current = projectRef.current;
        if (!current || !recorderRef.current) { window.clearInterval(stopCheck); return; }
        if (currentFrameRef.current / current.fps >= endSec || !isPlayingRef.current) {
          window.clearInterval(stopCheck);
          stopRecording();
        }
      }, 200);
    } catch (err) {
      setCameraError(err instanceof Error ? err.message : 'Recording could not start.');
      setIsRecording(false);
    }
  }

  function stopRecording(): void {
    haltPlayback();
    const recorder = recorderRef.current;
    if (recorder && recorder.state !== 'inactive') recorder.stop();
    recorderRef.current = null;
    setIsRecording(false);
  }

  async function finishRecording(): Promise<void> {
    const p = projectRef.current;
    const section = recordSectionRef.current;
    recordSectionRef.current = null;
    if (!p || !section || !recordChunksRef.current.length) return;
    try {
      const type = recordChunksRef.current[0].type || 'video/webm';
      const blob = new Blob(recordChunksRef.current, { type });
      recordChunksRef.current = [];
      const sha = await sha256Hex(await blob.arrayBuffer());
      const ref = `clips/${sha}.${type.includes('mp4') ? 'mp4' : 'webm'}`;
      await putImmutableAsset({ ref, blob, mime: type, size: blob.size, sha256: sha, createdAt: new Date().toISOString(), immutable: true, kind: 'clip' });
      await registerClipSource(ref, blob, 'video');
      const timeline = currentTimeline();
      const take: TimelineClip = {
        id: timelineId('clip'), assetRef: ref, name: `Camera take ${formatTime(section.startSec)}`,
        startSec: section.startSec, endSec: section.endSec,
        layer: timeline.clips.length, transition: 'fade', transitionSec: 0.4,
        opacity: 1, scale: 1, mediaType: 'video', sourceStartSec: 0,
      };
      const clips = section.replaceClipId
        ? timeline.clips.map((c) => (c.id === section.replaceClipId ? { ...take, id: c.id, layer: c.layer } : c))
        : [...timeline.clips, take];
      setTimeline({ ...timeline, clips });
      setToast({ kind: 'success', message: section.replaceClipId ? 'Section retaken — the rest of your video is untouched.' : 'Take landed on the timeline at that section.', recovery: 'Export MP4 bakes the take with the song, liquid, and effects.' });
      seekTo(Math.round(section.startSec * p.fps));
    } catch (err) {
      setToast({ kind: 'error', message: 'The take could not be saved.', recovery: err instanceof Error ? err.message : 'Try recording the section again.' });
    }
  }

  function handleExportPreset(presetId: string): void {
    const preset = EXPORT_PRESETS.find((x) => x.id === presetId);
    if (!preset) return;
    const formatId = preset.id === 'tiktok-reels-shorts' ? 'portrait-1080'
      : preset.id === 'youtube' ? 'landscape-1080'
      : preset.id === 'square' ? 'square-1080' : 'feed-45';
    updateProject((draft) => {
      const next = applyOutputGeometry(draft, formatId, draft.fps);
      next.timeline = { ...ensureTimeline(draft.timeline, draft.durationSec), exportPresetId: presetId };
      return next;
    });
  }

  // ---- project bundles ----
  async function handleSaveBundle(): Promise<void> {
    const p = projectRef.current;
    if (!p || busy) return;
    setBusy({ label: 'Packing studio-project.v1.json and all referenced assets into a .tsplat bundle…' });
    try {
      const blob = await exportProjectBundle(p);
      downloadBlob(blob, `${safeBaseName(p.title)}.tsplat`);
      setToast({ kind: 'success', message: 'Bundle saved.', recovery: 'Open the .tsplat file in Tone-Splat on web or Android to continue with the same project, layers, lyrics, and assets.' });
    } catch (err) {
      setToast({ kind: 'error', message: 'The project bundle could not be saved.', recovery: err instanceof Error ? err.message : 'Check local storage and try again.' });
    } finally {
      setBusy(null);
    }
  }

  async function handleOpenBundleFile(file: File): Promise<void> {
    if (busy) return;
    haltPlayback();
    setBusy({ label: 'Opening the .tsplat bundle and checking artwork/audio hashes…' });
    try {
      const imported = await importProjectBundle(await file.arrayBuffer());
      const saved = await persistImportedBundle(imported);
      await hydrateProject(saved, { forceAnalyze: false });
      setToast({ kind: 'success', message: `Opened “${saved.title}”.`, recovery: 'Assets were hash-checked. The original artwork and audio were written to local storage as immutable records.' });
    } catch (err) {
      setToast({ kind: 'error', message: 'The project bundle could not be opened.', recovery: err instanceof Error ? err.message : 'Make sure the file is a complete .tsplat archive.' });
    } finally {
      setBusy(null);
    }
  }

  function handleBundleInput(e: ChangeEvent<HTMLInputElement>): void {
    const file = e.target.files?.[0];
    e.target.value = '';
    if (file) void handleOpenBundleFile(file);
  }

  // ---- deterministic export ----
  async function handleExport(): Promise<void> {
    const p = projectRef.current;
    if (!p || !audioBlobRef.current) {
      setToast({ kind: 'info', message: 'Create a project with audio before exporting.' });
      return;
    }
    if (isExporting) return;
    haltPlayback();
    setActiveRightTab('export');
    setMobileView('export');
    setExportResult(null);
    setExportError(null);
    setIsExporting(true);
    const controller = new AbortController();
    exportAbortRef.current = controller;
    const snapshotProject = cloneProject(p);
    setExportProgress({ phase: 'decoding', frameIndex: 0, frameCount: snapshotProject.frameCount, progress: 0, message: 'Starting offline export…' });
    try {
      let cameraBlob: Blob | null = null;
      if (snapshotProject.cameraSnapshotRef) {
        const record = await getAsset(snapshotProject.cameraSnapshotRef);
        cameraBlob = record?.blob ?? null;
      }
      const result = await exportProjectToMp4(snapshotProject, {
        audioBlob: audioBlobRef.current,
        cameraBlob,
        signal: controller.signal,
        onProgress: (progress) => setExportProgress(progress),
      });
      setExportResult(result);
      downloadBlob(result.blob, result.fileName);
      setToast({
        kind: 'success',
        message: `MP4 verified: ${result.audit.submittedFrameCount.toLocaleString()} frames at ${result.audit.fps} fps, all submitted PTS matched.`,
        recovery: `The download “${result.fileName}” includes the original song encoded as AAC. It is not a screen recording.`,
      });
    } catch (err) {
      if (err instanceof ExportError) {
        if (err.code === 'CANCELLED') {
          setToast({ kind: 'info', message: 'Export cancelled. No file was saved.' });
        } else {
          setExportError({ code: err.code, message: err.message, recovery: err.recovery });
          setToast({ kind: 'error', message: 'Export failed and was stopped.', recovery: err.recovery });
        }
      } else {
        const message = err instanceof Error ? err.message : String(err);
        setExportError({ code: 'UNKNOWN', message, recovery: 'The export stopped unexpectedly. Keep this tab in front and try again.' });
        setToast({ kind: 'error', message: 'Export failed and was stopped.', recovery: message });
      }
    } finally {
      exportAbortRef.current = null;
      setIsExporting(false);
      setExportProgress(null);
    }
  }

  function startNewProject(): void {
    haltPlayback();
    haltCamera();
    setCameraLiveUi(false);
    setNewDialogOpen(true);
  }

  // ---- shared UI snippets ----
  const bundleInput = (
    <input ref={bundleInputRef} type="file" accept=".tsplat,application/zip,application/x-zip-compressed" hidden onChange={handleBundleInput} />
  );

  const toastView = toast ? (
    <div className={`toast toast--${toast.kind}`} role={toast.kind === 'error' ? 'alert' : 'status'}>
      <span className="toast-mark"><Icon name={toast.kind === 'error' ? 'x' : toast.kind === 'success' ? 'check' : 'sparkles'} size={16} /></span>
      <div className="toast-copy">
        <strong>{toast.message}</strong>
        {toast.recovery && <span>{toast.recovery}</span>}
      </div>
      <button type="button" className="toast-close" aria-label="Dismiss message" onClick={() => setToast(null)}><Icon name="x" size={15} /></button>
    </div>
  ) : null;

  const busyView = busy ? (
    <div className="busy-overlay" role="status" aria-live="polite">
      <div className="busy-card">
        <div className="busy-ripple" aria-hidden="true"><span /><span /><span /></div>
        <div>
          <strong>{busy.label}</strong>
          <span>Local processing · keep this tab open</span>
        </div>
      </div>
    </div>
  ) : null;

  // ================= WELCOME =================
  if (!project) {
    return (
      <div className="app app--welcome">
        <header className="topbar topbar--welcome">
          <div className="brand">
            <BrandMark size={38} />
            <div>
              <div className="brand-name">TONE-SPLAT</div>
              <div className="brand-sub">MP3 → MP4 STUDIO</div>
            </div>
          </div>
          <div className="top-actions">
            <button type="button" className="btn btn-secondary" onClick={() => bundleInputRef.current?.click()} disabled={!!busy}>
              <Icon name="folder" size={16} /><span>Open .tsplat</span>
            </button>
          </div>
        </header>
        <main className="welcome">
          <div className="hero-orb" aria-hidden="true" />
          <section className="hero-copy">
            <span className="eyebrow hero-eyebrow"><span className="pulse-dot" /> MUSIC → MOTION · LOCAL-FIRST</span>
            <h1>Make your sound<br /><em>leave a mark.</em></h1>
            <p className="hero-lede">
              Tone-Splat turns one MP3 and one piece of artwork into a moving, lyric-synced music video.
              Paint ridges catch raking light, ripples answer the bass, and your camera steps into the mix.
            </p>
            <div className="hero-features">
              <div className="hero-feature">
                <span className="feature-num">01</span>
                <div><strong>Impasto that moves</strong><span>Read-only base art + derived height, normal, and pin masks.</span></div>
              </div>
              <div className="hero-feature">
                <span className="feature-num">02</span>
                <div><strong>Lyrics that keep up</strong><span>Local Whisper transcription, word timestamps, karaoke burn-in.</span></div>
              </div>
              <div className="hero-feature">
                <span className="feature-num">03</span>
                <div><strong>Camera in the mix</strong><span>NORMAL, ADD, SCREEN, or MASKED live compositing.</span></div>
              </div>
              <div className="hero-feature">
                <span className="feature-num">04</span>
                <div><strong>A real MP4 export</strong><span>Fixed-timestep WebGL2 frames, H.264 + AAC, PTS audit.</span></div>
              </div>
            </div>
            <div className="hero-tech">
              <span>WebGL2</span><i /> <span>WebCodecs + Mediabunny</span><i /> <span>No screen recording</span><i /> <span>Android twin included</span>
            </div>
          </section>
          <section className="start-card" aria-label="Start a new project">
            <div className="start-card-head">
              <div>
                <span className="eyebrow">START A PROJECT</span>
                <h2>Two files. One new world.</h2>
              </div>
              <span className="start-badge"><Icon name="lock" size={14} /> on-device</span>
            </div>
            <NewProjectForm busy={!!busy} onCreate={(files, title, fps) => void handleCreateProject(files, title, fps)} />
          </section>
        </main>
        {bundleInput}
        {busyView}
        {toastView}
      </div>
    );
  }

  // ================= STUDIO =================
  const p = project;
  const track = p.lyricsTrack;
  const lyricsLayerForPanel = lyricsLayer;
  const currentTimeMs = (currentFrame / p.fps) * 1000;
  const bpmLabel = analysisMeta?.bpm ? `${Math.round(analysisMeta.bpm)} BPM` : '—';
  const durationLabel = formatTime(p.durationSec);
  const totalWords = track.events.reduce((n, e) => n + e.words.length, 0);
  const currentFormat = formatForProject(p);
  const selectedModel = TRANSCRIPTION_MODELS.find((m) => m.id === modelId) ?? TRANSCRIPTION_MODELS[0];

  return (
    <div className="app">
      <header className="topbar">
        <div className="brand brand--studio">
          <BrandMark size={36} />
          <div>
            <div className="brand-name">TONE-SPLAT</div>
            <div className="brand-sub">MP3 → MP4 STUDIO</div>
          </div>
        </div>
        <div className="project-id">
          <input
            className="project-title-input"
            value={p.title}
            onChange={(e) => updateProject((draft) => { draft.title = e.target.value; })}
            aria-label="Project title"
            maxLength={80}
            disabled={isExporting}
          />
          <span className="project-meta">{p.fps} fps · {p.frameCount.toLocaleString()} frames · {p.resolution.width}×{p.resolution.height} · {bpmLabel}</span>
        </div>
        <div className="top-actions">
          <button type="button" className="btn btn-ghost top-icon-btn" onClick={() => bundleInputRef.current?.click()} disabled={!!busy || isExporting} title="Open .tsplat project">
            <Icon name="folder" size={17} /><span className="btn-label">Open</span>
          </button>
          <button type="button" className="btn btn-ghost top-icon-btn" onClick={() => void handleSaveBundle()} disabled={!!busy || isExporting} title="Save .tsplat bundle">
            <Icon name="save" size={17} /><span className="btn-label">Save bundle</span>
          </button>
          <button type="button" className="btn btn-primary top-export-btn" onClick={() => void handleExport()} disabled={isExporting || !!busy || !frames.length}>
            <Icon name={isExporting ? 'film' : 'sparkles'} size={17} />
            <span>{isExporting ? `Exporting ${exportProgress ? Math.round(exportProgress.progress * 100) : 0}%` : 'Export MP4'}</span>
          </button>
        </div>
      </header>

      <div className="workspace" data-mobile={mobileView}>
        <aside className="panel left-panel">
          <div className="panel-tabs" role="tablist" aria-label="Source panels">
            <button type="button" role="tab" aria-selected={activeLeftTab === 'media'} className={activeLeftTab === 'media' ? 'is-active' : ''} onClick={() => { setActiveLeftTab('media'); setMobileView('source'); }}>Source</button>
            <button type="button" role="tab" aria-selected={activeLeftTab === 'timeline'} className={activeLeftTab === 'timeline' ? 'is-active' : ''} onClick={() => { setActiveLeftTab('timeline'); setMobileView('timeline'); }}>Timeline</button>
            <button type="button" role="tab" aria-selected={activeLeftTab === 'lyrics'} className={activeLeftTab === 'lyrics' ? 'is-active' : ''} onClick={() => { setActiveLeftTab('lyrics'); setMobileView('lyrics'); }}>Lyrics {track.events.length > 0 && <span className="tab-count">{track.events.length}</span>}</button>
            <button type="button" role="tab" aria-selected={activeLeftTab === 'looks'} className={activeLeftTab === 'looks' ? 'is-active' : ''} onClick={() => { setActiveLeftTab('looks'); setMobileView('looks'); }}>Looks</button>
          </div>
          <div className="panel-body">
            {activeLeftTab === 'media' && (
              <div className="left-stack">
                <section className="sub-card">
                  <div className="art-thumb" style={{ backgroundImage: artworkUrl ? `url("${artworkUrl}")` : undefined }}>
                    <span className="art-badge"><Icon name="lock" size={12} /> READ-ONLY SOURCE</span>
                  </div>
                  <div className="hash-row"><span>Artwork SHA-256</span><code>{p.sourceArtworkSha256.slice(0, 16)}…</code></div>
                  <p className="section-note">The base pixels are never overwritten. Height, normal, and pin mask maps are separate derived assets referenced by the project.</p>
                </section>

                <section className="sub-card">
                  <div className="section-heading"><span className="eyebrow">TRACK</span><span className="pill">{p.audioMime.includes('mpeg') ? 'MP3' : p.audioMime.split('/')[1]?.toUpperCase() || 'AUDIO'}</span></div>
                  <div className="stat-grid">
                    <Stat label="Duration" value={durationLabel} />
                    <Stat label="Tempo" value={analysisMeta?.bpm ? `${Math.round(analysisMeta.bpm)}` : '—'} sub="BPM" />
                    <Stat label="Frames" value={p.frameCount.toLocaleString()} sub={`@ ${p.fps} fps`} />
                    <Stat label="Sample rate" value={`${(p.sampleRate / 1000).toFixed(1)} kHz`} />
                    <Stat label="PCM decode" value={`${p.sampleRate} Hz`} sub="full sidecar" />
                    <Stat label="Audio hash" value={`${p.audioSha256.slice(0, 8)}…`} sub="immutable" />
                  </div>
                </section>

                <section className="sub-card">
                  <div className="section-heading"><span className="eyebrow">CAMERA LAYER</span><span className={`pill ${cameraLiveUi ? 'pill--lime' : ''}`}>{cameraLiveUi ? 'LIVE' : p.cameraSnapshotRef ? 'SNAPSHOT SAVED' : 'OFF'}</span></div>
                  <p className="section-note">Live camera stacks into the preview through the same shader graph. Offline export bakes the latest snapshot with its feathered alpha mask, because a live feed has no deterministic timeline.</p>
                  {cameraLayer && !cameraLayer.enabled && <p className="inline-warn">The Camera warp layer is currently disabled in Layers. Enable it to see the camera.</p>}
                  {snapshotUrl && (
                    <div className="snapshot-row">
                      <div className="snapshot-thumb" style={{ backgroundImage: `url("${snapshotUrl}")` }} />
                      <div><strong>Alpha snapshot ready</strong><span>Referenced by <code>{p.cameraSnapshotRef}</code></span></div>
                    </div>
                  )}
                  {cameraError && <p className="form-error" role="alert">{cameraError}</p>}
                  <div className="btn-row">
                    {cameraLiveUi ? (
                      <button type="button" className="btn btn-secondary btn-small" onClick={stopCamera} disabled={!!busy}><Icon name="camera" size={15} /> Stop camera</button>
                    ) : (
                      <button type="button" className="btn btn-secondary btn-small" onClick={() => void startCamera()} disabled={!!busy || isExporting}><Icon name="camera" size={15} /> Start camera</button>
                    )}
                    <button type="button" className="btn btn-secondary btn-small" onClick={() => void captureCameraSnapshot()} disabled={!cameraLiveUi || !!busy || isExporting}><Icon name="snapshot" size={15} /> Capture snapshot</button>
                  </div>
                </section>

                <section className="sub-card">
                  <div className="section-heading"><span className="eyebrow">PROJECT FILE</span><span className="pill">.tsplat</span></div>
                  <p className="section-note">The bundle carries <code>studio-project.v1.json</code> plus the audio, read-only artwork, derived maps, camera snapshot, lyrics, layer stack, and presets. Open it on the Android studio to continue.</p>
                  <div className="btn-row">
                    <button type="button" className="btn btn-secondary btn-small" onClick={() => void handleSaveBundle()} disabled={!!busy || isExporting}><Icon name="save" size={15} /> Save bundle</button>
                    <button type="button" className="btn btn-secondary btn-small" onClick={() => bundleInputRef.current?.click()} disabled={!!busy || isExporting}><Icon name="folder" size={15} /> Open bundle</button>
                    <button type="button" className="btn btn-ghost btn-small" onClick={startNewProject} disabled={!!busy || isExporting}><Icon name="plus" size={15} /> New project</button>
                  </div>
                </section>
              </div>
            )}

            {activeLeftTab === 'timeline' && (
              <TimelinePanel
                timeline={ensureTimeline(p.timeline, p.durationSec)}
                durationSec={p.durationSec}
                playheadSec={currentFrame / p.fps}
                isPlaying={isPlaying}
                thumbs={clipThumbs}
                onChange={setTimeline}
                onSeek={(sec) => seekTo(Math.round(sec * p.fps))}
                onAddPhotos={(files) => void addClipFiles(files, 'image')}
                onAddVideos={(files) => void addClipFiles(files, 'video')}
                onDetectBeats={() => { const t = currentTimeline(); setTimeline({ ...t, beats: detectBeats(framesRef.current, p.fps) }); }}
                onArrangeToBeats={() => { const t = currentTimeline(); setTimeline({ ...t, clips: arrangeClipsToBeats(t.clips, t.beats, t.cutMode, p.durationSec) }); }}
                onExportPreset={handleExportPreset}
                camera={{
                  live: cameraLiveUi, facing: cameraFacing, recording: isRecording, countdown, error: cameraError,
                  onStart: () => void startCamera(), onStop: stopCamera, onFlip: flipCamera,
                  onRecordSection: () => void recordSection(null), onStopRecording: stopRecording,
                  onRetake: (clip) => void recordSection(clip),
                }}
              />
            )}

            {activeLeftTab === 'lyrics' && (
              <div className="left-stack lyrics-stack">
                <section className="sub-card">
                  <div className="section-heading"><span className="eyebrow">LOCAL TRANSCRIPTION</span><span className="pill pill--lime">on-device</span></div>
                  <p className="section-note">Whisper runs in a web worker, returns word timestamps, and builds word-level lyric events. After the model downloads once, it runs offline. Audio never leaves this device.</p>
                  <label className="field">
                    <span className="field-label">Speech model</span>
                    <select className="select" value={modelId} onChange={(e) => setModelId(e.target.value)} disabled={!!lyricsProgress}>
                      {TRANSCRIPTION_MODELS.map((m) => <option key={m.id} value={m.id}>{m.label}</option>)}
                    </select>
                  </label>
                  <p className="model-note">{selectedModel.note}</p>
                  {lyricsProgress ? (
                    <div className="lyric-progress" role="status" aria-live="polite">
                      <div className="progress-label"><span>{lyricsProgress.message}</span><span>{Math.round(lyricsProgress.progress * 100)}%</span></div>
                      <div className="progress-bar"><span style={{ width: `${Math.max(3, lyricsProgress.progress * 100)}%` }} /></div>
                      <span className="progress-sub">Stage: {lyricsProgress.stage}. Keep this tab open while the model loads and transcribes.</span>
                    </div>
                  ) : (
                    <button type="button" className="btn btn-primary btn-block" onClick={() => void handleTranscribe()} disabled={!audioBuffer || !!busy || isExporting}>
                      <Icon name="sparkles" size={16} /> Transcribe &amp; align locally
                    </button>
                  )}
                </section>

                <section className="sub-card">
                  <div className="section-heading"><span className="eyebrow">PLAY-ALONG OVERLAY</span><span className="pill">{totalWords} words</span></div>
                  <div className="toggle-grid">
                    <label className="check-line">
                      <input type="checkbox" checked={track.enabled} onChange={(e) => updateLyrics({ ...track, enabled: e.target.checked })} />
                      <span>Show lyric overlay</span>
                    </label>
                    <label className="check-line">
                      <input type="checkbox" checked={track.exportVisible} onChange={(e) => updateLyrics({ ...track, exportVisible: e.target.checked })} />
                      <span>Burn into MP4 export</span>
                    </label>
                  </div>
                  <div className="control-grid control-grid--two">
                    <label className="field">
                      <span className="field-label">Karaoke style</span>
                      <select className="select" value={String(lyricsLayerForPanel?.params.style ?? track.styleId ?? 'editorial')} onChange={(e) => updateProject((draft) => { const layer = draft.layers.find((l) => l.kind === 'lyrics'); if (layer) { layer.params.style = e.target.value; draft.lyricsTrack.styleId = e.target.value; } })}>
                        <option value="editorial">Editorial</option>
                        <option value="bold">Bold</option>
                        <option value="minimal">Minimal</option>
                        <option value="neon">Neon</option>
                      </select>
                    </label>
                    <label className="field">
                      <span className="field-label">Lyric offset <em>ms</em></span>
                      <input className="text-input text-input--num" type="number" step={10} value={track.offsetMs} onChange={(e) => updateLyrics({ ...track, offsetMs: Math.round(Number(e.target.value) || 0) })} />
                    </label>
                  </div>
                  <div className="btn-row">
                    <button type="button" className="btn btn-secondary btn-small" onClick={() => lrcInputRef.current?.click()} disabled={!!busy}><Icon name="upload" size={15} /> Import LRC / JSON</button>
                    <button type="button" className="btn btn-ghost btn-small" onClick={() => handleExportLyrics('lrc')}>Export LRC</button>
                    <button type="button" className="btn btn-ghost btn-small" onClick={() => handleExportLyrics('json')}>Export JSON</button>
                  </div>

                  {track.events.length === 0 ? (
                    <div className="empty-note">
                      <Icon name="mic" size={18} />
                      <div><strong>No lyric events yet.</strong><span>Transcribe locally, import an LRC/JSON file, or paste enhanced LRC. The overlay stays optional and removable.</span></div>
                    </div>
                  ) : (
                    <div className="lyric-list">
                      {track.events.map((event) => {
                        const active = currentTimeMs - track.offsetMs >= event.startMs && currentTimeMs - track.offsetMs < event.endMs;
                        const selected = selectedEventId === event.id;
                        return (
                          <div key={event.id} className={`lyric-row-wrap ${selected ? 'is-selected' : ''} ${active ? 'is-active' : ''}`}>
                            <button
                              type="button"
                              className="lyric-row"
                              onClick={() => {
                                setSelectedEventId(selected ? null : event.id);
                                seekTo(Math.round(((event.startMs + track.offsetMs) / 1000) * p.fps));
                              }}
                              title="Select line and seek to it"
                            >
                              <span className="lyric-time">{formatTime(event.startMs / 1000)}</span>
                              <span className="lyric-text">{event.text}</span>
                              <span className="lyric-wordcount">{event.words.length}w</span>
                            </button>
                            {selected && (
                              <LineEditor
                                key={`${event.id}-${event.startMs}-${event.endMs}-${event.text}`}
                                event={event}
                                offsetMs={track.offsetMs}
                                playheadMs={currentTimeMs}
                                onApply={handleEditLyricEvent}
                                onDelete={handleDeleteLyricEvent}
                              />
                            )}
                          </div>
                        );
                      })}
                    </div>
                  )}
                  {track.events.length > 0 && (
                    <button type="button" className="link-danger" onClick={() => { updateLyrics({ ...track, events: [] }); setSelectedEventId(null); }}>
                      <Icon name="trash" size={14} /> Remove all lyric events &amp; overlay
                    </button>
                  )}
                </section>
                <input
                  ref={lrcInputRef}
                  type="file"
                  accept=".lrc,.json,text/plain,application/json"
                  hidden
                  onChange={(e) => { const f = e.target.files?.[0]; e.target.value = ''; if (f) void handleImportLyricsFile(f); }}
                />
              </div>
            )}

            {activeLeftTab === 'looks' && (
              <div className="left-stack">
                <section className="sub-card">
                  <div className="section-heading"><span className="eyebrow">PRESET LIBRARY</span><span className="pill">{p.presets.length} looks</span></div>
                  <p className="section-note">Switching a look swaps only <code>LayerModulation</code> records. The renderer, textures, and feedback buffers stay alive, so playback does not reset.</p>
                  <div className="preset-grid">
                    {p.presets.map((preset) => (
                      <button
                        type="button"
                        key={preset.id}
                        className={`preset-card ${preset.id === p.activePresetId ? 'is-active' : ''}`}
                        onClick={() => handleApplyPreset(preset.id)}
                        disabled={isExporting}
                        aria-pressed={preset.id === p.activePresetId}
                      >
                        <span className="preset-swatch" style={{ background: presetSwatch(preset) }}><span className="preset-rings" /></span>
                        <span className="preset-info">
                          <strong>{preset.name}</strong>
                          <span>{preset.builtIn ? 'Built-in look' : 'Saved look'}{preset.id === p.activePresetId ? ' · active' : ''}</span>
                        </span>
                      </button>
                    ))}
                  </div>
                </section>
                <section className="sub-card">
                  <div className="section-heading"><span className="eyebrow">SAVE CURRENT LOOK</span><span className="pill">custom</span></div>
                  <p className="section-note">Store the current layer stack as a reusable preset inside this project and its .tsplat bundle.</p>
                  <div className="save-preset-row">
                    <input className="text-input" placeholder="e.g. Midnight Kiln" value={presetName} onChange={(e) => setPresetName(e.target.value)} maxLength={40} onKeyDown={(e) => { if (e.key === 'Enter') handleSavePreset(); }} />
                    <button type="button" className="btn btn-primary btn-small" onClick={handleSavePreset} disabled={!presetName.trim() || isExporting}><Icon name="plus" size={15} /> Save</button>
                  </div>
                </section>
                <section className="sub-card muted-card">
                  <div className="section-heading"><span className="eyebrow">ACTIVE LOOK</span><span className="kind-tag">{activePreset?.id ?? 'custom'}</span></div>
                  <p className="section-note">{activePreset?.name ?? 'Custom layer state'} drives all eight effects through the shared modulation contract. Fine-tune each layer in the Layers panel.</p>
                </section>
              </div>
            )}
          </div>
        </aside>

        <main className="stage-column">
          <div className="preview-stage">
            <canvas ref={previewCanvasRef} className="preview-canvas" aria-label="Live video preview" />
            <div className="preview-chips">
              <span className="chip chip--live"><span className="chip-dot" /> LIVE PREVIEW</span>
              {cameraLiveUi && <span className="chip chip--camera"><Icon name="camera" size={12} /> CAMERA LIVE</span>}
              <span className="chip chip--muted">{p.fps} fps · {p.resolution.width}×{p.resolution.height}</span>
            </div>
            <div className="preview-chips preview-chips--right">
              <span className="chip chip--preset">{activePreset?.name ?? 'Custom look'}</span>
            </div>
            {rendererError && (
              <div className="renderer-error" role="alert">
                <strong>WebGL2 could not start</strong>
                <span>{rendererError}</span>
                <span>Recovery: enable hardware acceleration, close other GPU-heavy tabs, and reload. Export needs WebGL2 and WebCodecs.</span>
              </div>
            )}
            {!isPlaying && !rendererError && (
              <button type="button" className="preview-bigplay" aria-label="Play preview" onClick={togglePlay}><Icon name="play" size={26} /></button>
            )}
          </div>

          <div className="transport">
            <div className="transport-left">
              <button type="button" className="transport-btn" aria-label="Back to start" title="Back to start" onClick={() => seekTo(0)}><Icon name="restart" size={18} /></button>
              <button type="button" className="play-btn" aria-label={isPlaying ? 'Pause' : 'Play'} onClick={togglePlay}>
                <Icon name={isPlaying ? 'pause' : 'play'} size={20} />
              </button>
              <div className="time-readout">
                <strong>{formatTime(currentFrame / p.fps)}</strong>
                <span>/ {durationLabel}</span>
              </div>
            </div>
            <div className="transport-meters" aria-label="Current frame audio bands">
              {(['bass', 'mids', 'highs', 'transient'] as const).map((band) => (
                <div className="meter" key={band}>
                  <span className="meter-label">{band === 'transient' ? 'splat' : band}</span>
                  <span className="meter-track"><span className={`meter-fill meter-fill--${band}`} style={{ width: `${Math.round((currentFeature?.[band] ?? 0) * 100)}%` }} /></span>
                </div>
              ))}
            </div>
            <div className="transport-right">
              <span className="frame-readout">FRAME <strong>{String(currentFrame + 1).padStart(4, '0')}</strong> / {p.frameCount.toLocaleString()}</span>
              <span className="beat-dot" title="Beat phase" style={{ opacity: 0.35 + (currentFeature ? (1 - currentFeature.beatPhase) * 0.65 : 0) }} />
            </div>
          </div>

          <Waveform
            peaks={peaks}
            frameCount={p.frameCount}
            currentFrame={currentFrame}
            durationSec={p.durationSec}
            fps={p.fps}
            events={track.events}
            offsetMs={track.offsetMs}
            onSeek={seekTo}
          />
        </main>

        <aside className="panel right-panel">
          <div className="panel-tabs" role="tablist" aria-label="Inspector panels">
            <button type="button" role="tab" aria-selected={activeRightTab === 'layers'} className={activeRightTab === 'layers' ? 'is-active' : ''} onClick={() => { setActiveRightTab('layers'); setMobileView('layers'); }}>Layers</button>
            <button type="button" role="tab" aria-selected={activeRightTab === 'export'} className={activeRightTab === 'export' ? 'is-active' : ''} onClick={() => { setActiveRightTab('export'); setMobileView('export'); }}>Export</button>
          </div>
          <div className="panel-body">
            {activeRightTab === 'layers' && (
              <LayerInspector project={p} selectedLayerId={selectedLayerId} onSelect={setSelectedLayerId} onUpdate={handleLayerUpdate} />
            )}

            {activeRightTab === 'export' && (
              <div className="left-stack export-stack">
                <section className="sub-card">
                  <div className="section-heading"><span className="eyebrow">OUTPUT FORMAT</span><span className="pill">H.264 + AAC</span></div>
                  <div className="control-grid control-grid--two">
                    <label className="field">
                      <span className="field-label">Frame size</span>
                      <select className="select" value={currentFormat} onChange={(e) => handleFormatChange(e.target.value)} disabled={isExporting || !!busy}>
                        {OUTPUT_FORMATS.map((f) => <option key={f.id} value={f.id}>{f.label}</option>)}
                      </select>
                    </label>
                    <div className="field">
                      <span className="field-label">Timeline frame rate</span>
                      <div className="segmented" role="group" aria-label="Export frame rate">
                        <button type="button" className={p.fps === 30 ? 'is-active' : ''} onClick={() => void handleFpsChange(30)} disabled={isExporting || !!busy || p.fps === 30}>30 fps</button>
                        <button type="button" className={p.fps === 60 ? 'is-active' : ''} onClick={() => void handleFpsChange(60)} disabled={isExporting || !!busy || p.fps === 60}>60 fps</button>
                      </div>
                    </div>
                  </div>
                  <label className="field">
                    <span className="field-label">Video bitrate <em>{Math.round(p.exportSettings.videoBitrate / 1_000_000)} Mbps</em></span>
                    <div className="slider-wrap">
                      <input type="range" min={4} max={24} step={1} value={Math.round(p.exportSettings.videoBitrate / 1_000_000)} onChange={(e) => handleBitrateChange({ videoBitrate: Number(e.target.value) * 1_000_000 })} disabled={isExporting} />
                      <output>{Math.round(p.exportSettings.videoBitrate / 1_000_000)}</output>
                    </div>
                  </label>
                  <label className="field">
                    <span className="field-label">Audio bitrate</span>
                    <select className="select" value={p.exportSettings.audioBitrate} onChange={(e) => handleBitrateChange({ audioBitrate: Number(e.target.value) })} disabled={isExporting}>
                      <option value={128000}>128 kbps AAC</option>
                      <option value={192000}>192 kbps AAC</option>
                      <option value={256000}>256 kbps AAC</option>
                    </select>
                  </label>
                  <div className="export-summary">
                    <span><strong>{p.frameCount.toLocaleString()}</strong> frames</span>
                    <span><strong>dt {(1 / p.fps).toFixed(6)} s</strong></span>
                    <span><strong>~{((p.exportSettings.videoBitrate + p.exportSettings.audioBitrate) * p.durationSec / 8 / 1_048_576).toFixed(1)} MB</strong> est.</span>
                  </div>
                  <p className="section-note">Changing frame rate rebuilds the timeline with the shared DSP worker. Lyric times stay in milliseconds and word active indexes are recomputed.</p>
                </section>

                <section className="sub-card export-action-card">
                  <div className="section-heading"><span className="eyebrow">OFFLINE RENDER</span><span className="pill pill--lime">deterministic</span></div>
                  <p className="section-note">One fixed-timestep pass over frameIndex 0…N−1. The final MP4 is re-opened and every video PTS is checked before it is offered.</p>

                  {isExporting && exportProgress ? (
                    <div className="export-progress" role="status" aria-live="polite">
                      <div className="progress-label"><span>{PHASE_LABEL[exportProgress.phase]}</span><span>{Math.round(exportProgress.progress * 100)}%</span></div>
                      <div className="progress-bar progress-bar--large"><span style={{ width: `${Math.max(2, exportProgress.progress * 100)}%` }} /></div>
                      <p className="progress-message">{exportProgress.message}</p>
                      <div className="progress-foot">
                        <span>Frame {Math.min(exportProgress.frameIndex + 1, exportProgress.frameCount).toLocaleString()} of {exportProgress.frameCount.toLocaleString()}</span>
                        <button type="button" className="btn btn-ghost btn-small" onClick={() => exportAbortRef.current?.abort()}>Cancel export</button>
                      </div>
                    </div>
                  ) : (
                    <button type="button" className="btn btn-primary btn-block btn-export" onClick={() => void handleExport()} disabled={!!busy || !frames.length}>
                      <Icon name="download" size={17} /> Render MP4 with audio
                    </button>
                  )}

                  {exportError && (
                    <div className="alert-card alert-card--error" role="alert">
                      <div className="alert-head"><Icon name="x" size={15} /><strong>Export stopped · {exportError.code}</strong></div>
                      <p>{exportError.message}</p>
                      <p className="alert-recovery"><strong>Recovery:</strong> {exportError.recovery}</p>
                      <button type="button" className="btn btn-secondary btn-small" onClick={() => { setExportError(null); void handleExport(); }}>Retry export</button>
                    </div>
                  )}

                  {exportResult && (
                    <div className="alert-card alert-card--success" role="status">
                      <div className="alert-head"><Icon name="check" size={15} /><strong>Audit passed · {exportResult.audit.submittedFrameCount.toLocaleString()} frames</strong></div>
                      <div className="audit-grid">
                        <Stat label="Muxed frames" value={String(exportResult.audit.muxedFrameCount ?? 0)} sub={`submitted ${exportResult.audit.submittedFrameCount}`} />
                        <Stat label="First PTS" value={`${exportResult.audit.submittedPtsUs[0] ?? 0} µs`} />
                        <Stat label="Last PTS" value={`${exportResult.audit.submittedPtsUs[exportResult.audit.submittedFrameCount - 1] ?? 0} µs`} sub="submitted" />
                        <Stat label="Mismatches" value={String(exportResult.audit.mismatches.length)} />
                        <Stat label="Video codec" value={exportResult.audit.videoCodec.toUpperCase()} />
                        <Stat label="Audio codec" value={exportResult.audit.audioCodec.toUpperCase()} />
                        <Stat label="File size" value={`${(exportResult.audit.fileSizeBytes / 1_048_576).toFixed(1)} MB`} />
                        <Stat label="Render time" value={`${(exportResult.elapsedMs / 1000).toFixed(1)} s`} />
                      </div>
                      <p className="audit-message">{exportResult.audit.message} Audio track: {exportResult.audit.audioTrackPresent ? 'present' : 'missing'}. Dropped frames: {exportResult.audit.missingFrames}.</p>
                      <button type="button" className="btn btn-primary btn-small" onClick={() => downloadBlob(exportResult.blob, exportResult.fileName)}><Icon name="download" size={15} /> Download {exportResult.fileName}</button>
                    </div>
                  )}
                </section>

                <section className="sub-card muted-card">
                  <div className="section-heading"><span className="eyebrow">WHAT GETS WRITTEN</span><span className="pill">audited</span></div>
                  <ul className="check-list">
                    <li><Icon name="check" size={14} /> H.264 video rendered by WebGL2 from frameIndex 0 to N−1</li>
                    <li><Icon name="check" size={14} /> Full audio decoded to PCM, analyzed, encoded to AAC, and muxed</li>
                    <li><Icon name="check" size={14} /> Active camera snapshot (if any) baked with its alpha mask</li>
                    <li><Icon name="check" size={14} /> Frame count and submitted µs PTS verified against the finished MP4</li>
                  </ul>
                  <p className="section-note">No MediaRecorder, no screen recording, no cloud render. Invalid audits withhold the file and show recovery steps.</p>
                </section>
              </div>
            )}
          </div>
        </aside>
      </div>

      <nav className="mobile-nav" aria-label="Studio panels">
        {([
          ['stage', 'Stage', 'film'],
          ['source', 'Source', 'music'],
          ['timeline', 'Timeline', 'film'],
          ['lyrics', 'Lyrics', 'mic'],
          ['looks', 'Looks', 'sparkles'],
          ['layers', 'Layers', 'sliders'],
          ['export', 'Export', 'download'],
        ] as const).map(([view, label, icon]) => (
          <button
            type="button"
            key={view}
            className={mobileView === view ? 'is-active' : ''}
            aria-current={mobileView === view ? 'page' : undefined}
            onClick={() => {
              setMobileView(view);
              if (view === 'source') setActiveLeftTab('media');
              else if (view === 'timeline') setActiveLeftTab('timeline');
              else if (view === 'lyrics' || view === 'looks') setActiveLeftTab(view);
              if (view === 'layers' || view === 'export') setActiveRightTab(view);
            }}
          >
            <Icon name={icon} size={18} />
            <span>{label}</span>
          </button>
        ))}
      </nav>

      {newDialogOpen && (
        <div className="modal-backdrop" role="presentation" onMouseDown={(e) => { if (e.target === e.currentTarget && !busy) setNewDialogOpen(false); }}>
          <div className="modal-card" role="dialog" aria-modal="true" aria-label="Create a new project">
            <div className="start-card-head">
              <div>
                <span className="eyebrow">NEW PROJECT</span>
                <h2>Start a fresh world.</h2>
              </div>
              <button type="button" className="icon-close" aria-label="Close" onClick={() => setNewDialogOpen(false)} disabled={!!busy}><Icon name="x" size={18} /></button>
            </div>
            <p className="modal-note">Creating a project replaces the open studio. Save the current project as a .tsplat bundle first if you want to keep it.</p>
            <NewProjectForm busy={!!busy} compact initialFps={p.fps} onCreate={(files, title, fps) => void handleCreateProject(files, title, fps)} onCancel={() => setNewDialogOpen(false)} />
          </div>
        </div>
      )}

      <video ref={cameraVideoRef} className="camera-video" muted playsInline autoPlay aria-hidden="true" />
      {bundleInput}
      {busyView}
      {toastView}
    </div>
  );
}
