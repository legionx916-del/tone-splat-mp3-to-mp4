import { useRef, useState, type PointerEvent as ReactPointerEvent } from 'react';
import {
  EFFECT_LIBRARY, EXPORT_PRESETS, TRANSITION_KINDS, createTimelineEffect, moveClip,
  reorderClip, splitClip, timelineId, trimClip,
  type CutMode, type LengthMode, type TimelineClip, type TimelineEffectKind,
  type TimelineOverlay, type TimelineState, type TransitionKind,
} from '@tonesplat/engine-core';
import { Icon } from './icons';
import { formatTime } from './Waveform';

interface Props {
  timeline: TimelineState;
  durationSec: number;
  playheadSec: number;
  isPlaying: boolean;
  thumbs: Record<string, string>;
  onChange: (next: TimelineState) => void;
  onSeek: (sec: number) => void;
  onAddPhotos: (files: File[]) => void;
  onAddVideos: (files: File[]) => void;
  onDetectBeats: () => void;
  onArrangeToBeats: () => void;
  onExportPreset: (presetId: string) => void;
  camera: {
    live: boolean;
    facing: 'user' | 'environment';
    recording: boolean;
    countdown: number;
    error: string | null;
    onStart: () => void;
    onStop: () => void;
    onFlip: () => void;
    onRecordSection: () => void;
    onStopRecording: () => void;
    onRetake: (clip: TimelineClip) => void;
  };
}

export function TimelinePanel(props: Props) {
  const { timeline, durationSec, playheadSec, onChange } = props;
  const photoInput = useRef<HTMLInputElement>(null);
  const videoInput = useRef<HTMLInputElement>(null);
  const stripRef = useRef<HTMLDivElement>(null);
  const [selectedClipId, setSelectedClipId] = useState<string | null>(null);
  const [overlayText, setOverlayText] = useState('');
  const dragRef = useRef<{ clipId: string; mode: 'move' | 'start' | 'end'; startX: number; orig: TimelineClip } | null>(null);

  const selected = timeline.clips.find((c) => c.id === selectedClipId) ?? null;
  const set = (patch: Partial<TimelineState>) => onChange({ ...timeline, ...patch });
  const setClip = (clip: TimelineClip) => set({ clips: timeline.clips.map((c) => (c.id === clip.id ? clip : c)) });

  const secFromClientX = (clientX: number) => {
    const rect = stripRef.current?.getBoundingClientRect();
    if (!rect) return 0;
    return Math.max(0, Math.min(durationSec, ((clientX - rect.left) / rect.width) * durationSec));
  };

  const onClipPointerDown = (e: ReactPointerEvent, clip: TimelineClip, mode: 'move' | 'start' | 'end') => {
    e.stopPropagation();
    setSelectedClipId(clip.id);
    dragRef.current = { clipId: clip.id, mode, startX: e.clientX, orig: clip };
    (e.target as HTMLElement).setPointerCapture(e.pointerId);
  };
  const onClipPointerMove = (e: ReactPointerEvent) => {
    const drag = dragRef.current;
    const rect = stripRef.current?.getBoundingClientRect();
    if (!drag || !rect) return;
    const deltaSec = ((e.clientX - drag.startX) / rect.width) * durationSec;
    let next: TimelineClip;
    if (drag.mode === 'move') next = moveClip(drag.orig, drag.orig.startSec + deltaSec, durationSec);
    else next = trimClip(drag.orig, drag.mode, (drag.mode === 'start' ? drag.orig.startSec : drag.orig.endSec) + deltaSec, durationSec);
    if (timeline.snapToBeats && timeline.beats.length) {
      const snap = (t: number) => {
        let best = t; let dist = 0.18;
        for (const b of timeline.beats) { const d = Math.abs(b.timeSec - t); if (d < dist) { dist = d; best = b.timeSec; } }
        return best;
      };
      if (drag.mode === 'move') next = moveClip(next, snap(next.startSec), durationSec);
      else next = trimClip(next, drag.mode, snap(drag.mode === 'start' ? next.startSec : next.endSec), durationSec);
    }
    setClip(next);
  };
  const endDrag = () => { dragRef.current = null; };

  const addEffect = (kind: TimelineEffectKind) => {
    const fx = createTimelineEffect(kind, 0, durationSec);
    set({ effects: [...timeline.effects, fx] });
  };
  const addOverlay = (kind: TimelineOverlay['kind']) => {
    const text = kind === 'text' ? overlayText.trim() : '';
    if (kind === 'text' && !text) return;
    const start = Math.min(playheadSec, Math.max(0, durationSec - 0.5));
    const overlay: TimelineOverlay = {
      id: timelineId('overlay'), kind, text,
      startSec: start, endSec: Math.min(durationSec, start + 4),
      x: 0.5, y: kind === 'text' ? 0.16 : 0.3, size: kind === 'text' ? 0.07 : 0.16, color: '#ffffff',
    };
    set({ overlays: [...timeline.overlays, overlay] });
    setOverlayText('');
  };

  const moveToSection = (clip: TimelineClip, direction: -1 | 1) => {
    const points = [0, ...timeline.beats.map((b) => b.timeSec)];
    const target = direction === 1
      ? points.find((t) => t > clip.startSec + 0.05)
      : [...points].reverse().find((t) => t < clip.startSec - 0.05);
    if (target !== undefined) setClip(moveClip(clip, target, durationSec));
  };

  return (
    <div className="left-stack timeline-panel">
      <section className="sub-card">
        <div className="section-heading"><span className="eyebrow">ADD TO THE SONG</span><span className="pill">{formatTime(playheadSec)} / {formatTime(durationSec)}</span></div>
        <p className="section-note">Pause and place a photo at the playhead, or add while the song plays — it lands in that section. Drag clips to move them, drag edges to trim.</p>
        <div className="big-add-row">
          <button type="button" className="btn btn-primary big-add" onClick={() => photoInput.current?.click()}><Icon name="plus" size={18} /> Add Photo</button>
          <button type="button" className="btn btn-secondary big-add" onClick={() => videoInput.current?.click()}><Icon name="film" size={18} /> Add Video</button>
        </div>
        <input ref={photoInput} type="file" accept="image/*" multiple hidden onChange={(e) => { const f = [...(e.target.files ?? [])]; e.target.value = ''; if (f.length) props.onAddPhotos(f); }} />
        <input ref={videoInput} type="file" accept="video/*" multiple hidden onChange={(e) => { const f = [...(e.target.files ?? [])]; e.target.value = ''; if (f.length) props.onAddVideos(f); }} />

        <div
          ref={stripRef}
          className="clip-strip"
          role="slider"
          aria-label="Song timeline, tap to seek"
          onPointerDown={(e) => props.onSeek(secFromClientX(e.clientX))}
        >
          {timeline.beats.map((beat) => (
            <span key={beat.id} className="beat-tick" style={{ left: `${(beat.timeSec / durationSec) * 100}%`, opacity: 0.25 + beat.strength * 0.6 }} />
          ))}
          {[...timeline.clips].sort((a, b) => a.layer - b.layer).map((clip) => (
            <div
              key={clip.id}
              className={`clip-block ${clip.id === selectedClipId ? 'is-selected' : ''} ${clip.mediaType === 'video' ? 'is-video' : ''}`}
              style={{
                left: `${(clip.startSec / durationSec) * 100}%`,
                width: `${Math.max(2.5, ((clip.endSec - clip.startSec) / durationSec) * 100)}%`,
                backgroundImage: props.thumbs[clip.assetRef] ? `url("${props.thumbs[clip.assetRef]}")` : undefined,
              }}
              onPointerDown={(e) => onClipPointerDown(e, clip, 'move')}
              onPointerMove={onClipPointerMove}
              onPointerUp={endDrag}
              title={`${clip.name} ${formatTime(clip.startSec)}–${formatTime(clip.endSec)}`}
            >
              <span className="clip-edge clip-edge--start" onPointerDown={(e) => onClipPointerDown(e, clip, 'start')} onPointerMove={onClipPointerMove} onPointerUp={endDrag} />
              <span className="clip-name">{clip.mediaType === 'video' ? '▶ ' : ''}{clip.name}</span>
              <span className="clip-edge clip-edge--end" onPointerDown={(e) => onClipPointerDown(e, clip, 'end')} onPointerMove={onClipPointerMove} onPointerUp={endDrag} />
            </div>
          ))}
          <span className="strip-playhead" style={{ left: `${(playheadSec / durationSec) * 100}%` }} />
        </div>
        {timeline.clips.length === 0 && <p className="section-note">No photos or video yet — the artwork and liquid mirror carry the song. Add a photo at any section.</p>}

        {selected && (
          <div className="clip-controls">
            <strong>{selected.name}</strong>
            <span>{formatTime(selected.startSec)} – {formatTime(selected.endSec)}</span>
            <div className="btn-row">
              <button type="button" className="btn btn-secondary btn-small" onClick={() => { const parts = splitClip(selected, playheadSec); if (parts.length === 2) { set({ clips: timeline.clips.flatMap((c) => (c.id === selected.id ? parts : [c])) }); setSelectedClipId(parts[1].id); } }}>Split at playhead</button>
              <button type="button" className="btn btn-ghost btn-small" onClick={() => moveToSection(selected, -1)}>← Section</button>
              <button type="button" className="btn btn-ghost btn-small" onClick={() => moveToSection(selected, 1)}>Section →</button>
              <button type="button" className="btn btn-ghost btn-small" onClick={() => set({ clips: reorderClip(timeline.clips, selected.id, 1) })}>Bring forward</button>
              <button type="button" className="btn btn-ghost btn-small" onClick={() => set({ clips: reorderClip(timeline.clips, selected.id, -1) })}>Send back</button>
              {selected.mediaType === 'video' && <button type="button" className="btn btn-secondary btn-small" onClick={() => props.camera.onRetake(selected)}>Retake section</button>}
              <button type="button" className="btn btn-ghost btn-small" onClick={() => { set({ clips: timeline.clips.filter((c) => c.id !== selected.id) }); setSelectedClipId(null); }}><Icon name="trash" size={14} /> Delete</button>
            </div>
            <div className="control-grid control-grid--two">
              <label className="field"><span className="field-label">Transition in</span>
                <select className="select" value={selected.transition} onChange={(e) => setClip({ ...selected, transition: e.target.value as TransitionKind, transitionSec: e.target.value === 'cut' ? 0 : Math.max(0.3, selected.transitionSec || 0.6) })}>
                  {TRANSITION_KINDS.map((t) => <option key={t} value={t}>{t === 'splatWipe' ? 'Splat wipe' : t[0].toUpperCase() + t.slice(1)}</option>)}
                </select>
              </label>
              <label className="field"><span className="field-label">Opacity</span>
                <input type="range" min={0.1} max={1} step={0.05} value={selected.opacity} onChange={(e) => setClip({ ...selected, opacity: Number(e.target.value) })} />
              </label>
              <label className="field"><span className="field-label">Zoom</span>
                <input type="range" min={0.6} max={1.8} step={0.05} value={selected.scale} onChange={(e) => setClip({ ...selected, scale: Number(e.target.value) })} />
              </label>
              <label className="field"><span className="field-label">Trim to playhead</span>
                <span className="btn-row">
                  <button type="button" className="mini-btn" onClick={() => setClip(trimClip(selected, 'start', playheadSec, durationSec))}>Start here</button>
                  <button type="button" className="mini-btn" onClick={() => setClip(trimClip(selected, 'end', playheadSec, durationSec))}>End here</button>
                </span>
              </label>
            </div>
          </div>
        )}
      </section>

      <section className="sub-card">
        <div className="section-heading"><span className="eyebrow">CAMERA MUSIC VIDEO</span><span className={`pill ${props.camera.recording ? 'pill--lime' : ''}`}>{props.camera.recording ? 'RECORDING' : props.camera.live ? 'LIVE' : 'OFF'}</span></div>
        <p className="section-note">Perform to the song with liquid and effects live on you. Countdown, then the take lands on the timeline at this section. Retake any section without losing the rest.</p>
        {props.camera.error && <p className="form-error" role="alert">{props.camera.error}</p>}
        {props.camera.countdown > 0 && <p className="countdown-readout">{props.camera.countdown}</p>}
        <div className="btn-row">
          {props.camera.live
            ? <button type="button" className="btn btn-secondary btn-small" onClick={props.camera.onStop} disabled={props.camera.recording}><Icon name="camera" size={15} /> Stop camera</button>
            : <button type="button" className="btn btn-secondary btn-small" onClick={props.camera.onStart}><Icon name="camera" size={15} /> Start camera</button>}
          <button type="button" className="btn btn-ghost btn-small" onClick={props.camera.onFlip} disabled={props.camera.recording}>{props.camera.facing === 'user' ? 'Back camera' : 'Front camera'}</button>
          {props.camera.recording
            ? <button type="button" className="btn btn-primary btn-small" onClick={props.camera.onStopRecording}>Stop take</button>
            : <button type="button" className="btn btn-primary btn-small" onClick={props.camera.onRecordSection} disabled={!props.camera.live || props.camera.countdown > 0}>Record this section</button>}
        </div>
      </section>

      <section className="sub-card">
        <div className="section-heading"><span className="eyebrow">ADD EFFECT — STACK THEM</span><span className="pill">{timeline.effects.filter((f) => f.enabled).length} on</span></div>
        <p className="section-note">Every effect does its own thing in the beat. Stack drizzle + bubbles + liquid + pulse, all at once.</p>
        <div className="effect-grid">
          {EFFECT_LIBRARY.map((entry) => (
            <button type="button" key={entry.kind} className="effect-add" title={entry.hint} onClick={() => addEffect(entry.kind)}>
              <Icon name="plus" size={14} /> {entry.label}
            </button>
          ))}
        </div>
        <div className="effect-list">
          {timeline.effects.map((fx) => (
            <div key={fx.id} className="effect-row">
              <label className="check-line">
                <input type="checkbox" checked={fx.enabled} onChange={(e) => set({ effects: timeline.effects.map((f) => (f.id === fx.id ? { ...f, enabled: e.target.checked } : f)) })} />
                <span>{EFFECT_LIBRARY.find((e) => e.kind === fx.kind)?.label ?? fx.kind}</span>
              </label>
              <input type="range" min={0} max={1} step={0.05} value={fx.intensity} aria-label={`${fx.kind} intensity`}
                onChange={(e) => set({ effects: timeline.effects.map((f) => (f.id === fx.id ? { ...f, intensity: Number(e.target.value) } : f)) })} />
              <button type="button" className="mini-btn" title="Only from playhead to end of section"
                onClick={() => set({ effects: timeline.effects.map((f) => (f.id === fx.id ? { ...f, startSec: Math.min(playheadSec, durationSec - 0.2), endSec: durationSec } : f)) })}>From here</button>
              <button type="button" className="mini-btn" title="Whole song"
                onClick={() => set({ effects: timeline.effects.map((f) => (f.id === fx.id ? { ...f, startSec: 0, endSec: durationSec } : f)) })}>Whole song</button>
              <button type="button" className="icon-close" aria-label={`Remove ${fx.kind}`}
                onClick={() => set({ effects: timeline.effects.filter((f) => f.id !== fx.id) })}><Icon name="trash" size={14} /></button>
            </div>
          ))}
        </div>
      </section>

      <section className="sub-card">
        <div className="section-heading"><span className="eyebrow">TEXT &amp; STICKERS</span><span className="pill">{timeline.overlays.length}</span></div>
        <div className="save-preset-row">
          <input className="text-input" placeholder="Words on screen…" value={overlayText} maxLength={60}
            onChange={(e) => setOverlayText(e.target.value)} onKeyDown={(e) => { if (e.key === 'Enter') addOverlay('text'); }} />
          <button type="button" className="btn btn-primary btn-small" onClick={() => addOverlay('text')} disabled={!overlayText.trim()}>Add text</button>
        </div>
        <div className="btn-row">
          {(['star', 'bolt', 'splat', 'ring'] as const).map((kind) => (
            <button type="button" key={kind} className="btn btn-ghost btn-small" onClick={() => addOverlay(kind)}>+ {kind[0].toUpperCase() + kind.slice(1)}</button>
          ))}
        </div>
        {timeline.overlays.map((o) => (
          <div key={o.id} className="effect-row">
            <span>{o.kind === 'text' ? o.text : o.kind} · {formatTime(o.startSec)}</span>
            <input type="color" value={o.color} aria-label="Overlay colour"
              onChange={(e) => set({ overlays: timeline.overlays.map((x) => (x.id === o.id ? { ...x, color: e.target.value } : x)) })} />
            <button type="button" className="icon-close" aria-label="Remove overlay"
              onClick={() => set({ overlays: timeline.overlays.filter((x) => x.id !== o.id) })}><Icon name="trash" size={14} /></button>
          </div>
        ))}
      </section>

      <section className="sub-card">
        <div className="section-heading"><span className="eyebrow">BEATS &amp; SECTIONS</span><span className="pill">{timeline.beats.length} beats</span></div>
        <div className="btn-row">
          <button type="button" className="btn btn-secondary btn-small" onClick={props.onDetectBeats}>Find beats</button>
          <button type="button" className="btn btn-ghost btn-small" onClick={() => set({ beats: [...timeline.beats, { id: timelineId('beat'), timeSec: playheadSec, source: 'manual' as const, strength: 1 }].sort((a, b) => a.timeSec - b.timeSec) })}>Add beat here</button>
          <button type="button" className="btn btn-secondary btn-small" onClick={props.onArrangeToBeats} disabled={!timeline.clips.length}>Arrange clips to beats</button>
        </div>
        <div className="control-grid control-grid--two">
          <label className="field"><span className="field-label">Cuts</span>
            <select className="select" value={timeline.cutMode} onChange={(e) => set({ cutMode: e.target.value as CutMode })}>
              <option value="beat">Every beat</option>
              <option value="twoBeats">Every 2 beats</option>
              <option value="bar">Every bar</option>
              <option value="bigMoments">Big moments</option>
            </select>
          </label>
          <label className="field"><span className="field-label">Length</span>
            <select className="select" value={timeline.lengthMode} onChange={(e) => set({ lengthMode: e.target.value as LengthMode })}>
              <option value="15">15 seconds</option>
              <option value="30">30 seconds</option>
              <option value="60">60 seconds</option>
              <option value="whole">Whole song</option>
            </select>
          </label>
        </div>
        <div className="toggle-grid">
          <label className="check-line"><input type="checkbox" checked={timeline.snapToBeats} onChange={(e) => set({ snapToBeats: e.target.checked })} /><span>Snap cuts to beats</span></label>
          <label className="check-line"><input type="checkbox" checked={timeline.sectionIntensity} onChange={(e) => set({ sectionIntensity: e.target.checked })} /><span>Calm verse, big chorus</span></label>
        </div>
        <label className="field"><span className="field-label">Export shape</span>
          <select className="select" value={timeline.exportPresetId} onChange={(e) => props.onExportPreset(e.target.value)}>
            {EXPORT_PRESETS.map((preset) => <option key={preset.id} value={preset.id}>{preset.label}</option>)}
          </select>
        </label>
        <p className="section-note">Captions stay clear of the bottom platform buttons on vertical exports. {props.isPlaying ? 'Playing — add photos live, they land at the playhead.' : 'Paused — place photos section by section.'}</p>
      </section>
    </div>
  );
}
