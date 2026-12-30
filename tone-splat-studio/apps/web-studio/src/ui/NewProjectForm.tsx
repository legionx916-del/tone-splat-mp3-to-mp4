import { useId, useRef, useState, type DragEvent } from 'react';
import { Icon } from './icons';

export interface NewProjectInput {
  audio: File;
  artwork: File;
}

interface Props {
  busy: boolean;
  compact?: boolean;
  initialTitle?: string;
  initialFps?: number;
  onCreate: (files: NewProjectInput, title: string, fps: number) => void;
  onCancel?: () => void;
}

function isAudioFile(file: File): boolean {
  return file.type.startsWith('audio/') || /\.(mp3|wav|m4a|aac|flac|ogg|oga|opus)$/i.test(file.name);
}
function isImageFile(file: File): boolean {
  return file.type.startsWith('image/') || /\.(jpe?g|png|webp|avif|gif)$/i.test(file.name);
}
function baseName(name: string): string {
  return name.replace(/\.[^.]+$/, '').replace(/[_-]+/g, ' ').replace(/\s+/g, ' ').trim();
}

export function NewProjectForm({ busy, compact = false, initialTitle = '', initialFps = 60, onCreate, onCancel }: Props) {
  const id = useId();
  const audioInput = useRef<HTMLInputElement>(null);
  const artInput = useRef<HTMLInputElement>(null);
  const [audio, setAudio] = useState<File | null>(null);
  const [artwork, setArtwork] = useState<File | null>(null);
  const [title, setTitle] = useState(initialTitle);
  const [fps, setFps] = useState(initialFps);
  const [dragOver, setDragOver] = useState(false);
  const [error, setError] = useState('');

  const acceptFiles = (files: File[]) => {
    let nextAudio = audio;
    let nextArt = artwork;
    for (const f of files) {
      if (isAudioFile(f)) nextAudio = f;
      else if (isImageFile(f)) nextArt = f;
    }
    if (nextAudio !== audio) {
      setAudio(nextAudio);
      if (!title.trim() && nextAudio) setTitle(baseName(nextAudio.name));
    }
    if (nextArt !== artwork) setArtwork(nextArt);
    if (nextAudio && nextArt) setError('');
  };

  const onDrop = (e: DragEvent<HTMLDivElement>) => {
    e.preventDefault();
    setDragOver(false);
    acceptFiles(Array.from(e.dataTransfer.files));
  };

  const submit = () => {
    if (busy) return;
    if (!audio || !artwork) {
      setError(!audio && !artwork ? 'Add an MP3 (or WAV) and one artwork image.' : !audio ? 'Add your audio track.' : 'Add the artwork image that the renderer will animate.');
      return;
    }
    if (!isAudioFile(audio)) {
      setError('That file is not audio. Use MP3, WAV, M4A, AAC, FLAC, or OGG.');
      return;
    }
    if (!isImageFile(artwork)) {
      setError('That artwork is not an image. Use JPG, PNG, WebP, or AVIF.');
      return;
    }
    onCreate({ audio, artwork }, title.trim() || baseName(audio.name), fps);
  };

  return (
    <div
      className={`np-form ${dragOver ? 'is-dragover' : ''} ${compact ? 'is-compact' : ''}`}
      onDragOver={(e) => { e.preventDefault(); setDragOver(true); }}
      onDragLeave={() => setDragOver(false)}
      onDrop={onDrop}
    >
      <input
        ref={audioInput}
        id={`${id}-audio`}
        type="file"
        accept="audio/*,.mp3,.wav,.m4a,.flac,.ogg,.aac"
        hidden
        onChange={(e) => { const f = e.target.files?.[0]; if (f) acceptFiles([f]); e.target.value = ''; }}
      />
      <input
        ref={artInput}
        id={`${id}-art`}
        type="file"
        accept="image/*,.jpg,.jpeg,.png,.webp,.avif"
        hidden
        onChange={(e) => { const f = e.target.files?.[0]; if (f) acceptFiles([f]); e.target.value = ''; }}
      />
      <div className="np-slots">
        <button type="button" className={`file-slot ${audio ? 'has-file' : ''}`} onClick={() => audioInput.current?.click()} disabled={busy}>
          <span className="file-slot-icon"><Icon name="music" size={20} /></span>
          <span className="file-slot-copy">
            <span className="file-slot-kicker">Audio track</span>
            <span className="file-slot-name">{audio ? audio.name : 'Drop MP3 or WAV'}</span>
            <span className="file-slot-meta">{audio ? `${(audio.size / 1048576).toFixed(1)} MB · tap to replace` : 'MP3 · WAV · M4A · FLAC · OGG'}</span>
          </span>
          <Icon name={audio ? 'check' : 'plus'} size={18} />
        </button>
        <button type="button" className={`file-slot ${artwork ? 'has-file' : ''}`} onClick={() => artInput.current?.click()} disabled={busy}>
          <span className="file-slot-icon file-slot-icon--art"><Icon name="image" size={20} /></span>
          <span className="file-slot-copy">
            <span className="file-slot-kicker">Source artwork</span>
            <span className="file-slot-name">{artwork ? artwork.name : 'Drop JPG or PNG'}</span>
            <span className="file-slot-meta">{artwork ? `${(artwork.size / 1048576).toFixed(1)} MB · read-only original` : 'JPG · PNG · WebP · AVIF'}</span>
          </span>
          <Icon name={artwork ? 'check' : 'plus'} size={18} />
        </button>
      </div>

      <div className="np-fields">
        <label className="field">
          <span className="field-label">Project title</span>
          <input
            className="text-input"
            value={title}
            onChange={(e) => setTitle(e.target.value)}
            placeholder="Name this music video"
            maxLength={80}
            disabled={busy}
          />
        </label>
        <div className="field">
          <span className="field-label">Timeline</span>
          <div className="segmented" role="group" aria-label="Timeline frame rate">
            <button type="button" className={fps === 60 ? 'is-active' : ''} onClick={() => setFps(60)} disabled={busy} aria-pressed={fps === 60}>60 fps</button>
            <button type="button" className={fps === 30 ? 'is-active' : ''} onClick={() => setFps(30)} disabled={busy} aria-pressed={fps === 30}>30 fps</button>
          </div>
        </div>
      </div>

      {error && <p className="form-error" role="alert">{error}</p>}
      <div className="np-actions">
        {onCancel && <button type="button" className="btn btn-ghost" onClick={onCancel} disabled={busy}>Cancel</button>}
        <button type="button" className="btn btn-primary np-submit" onClick={submit} disabled={busy}>
          {busy ? 'Building your studio…' : 'Create project'}
          {!busy && <span aria-hidden="true">→</span>}
        </button>
      </div>
      <p className="np-foot">Files stay on this device. The original artwork stays read-only; every motion layer is additive.</p>
    </div>
  );
}
