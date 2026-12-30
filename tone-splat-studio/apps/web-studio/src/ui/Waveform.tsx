import { useEffect, useRef, useState } from 'react';
import type { LyricEvent } from '@tonesplat/engine-core';

interface Props {
  peaks: Float32Array;
  frameCount: number;
  currentFrame: number;
  durationSec: number;
  fps: number;
  events: LyricEvent[];
  offsetMs: number;
  onSeek: (frameIndex: number) => void;
}

export function Waveform({ peaks, frameCount, currentFrame, durationSec, fps, events, offsetMs, onSeek }: Props) {
  const wrapRef = useRef<HTMLDivElement>(null);
  const baseRef = useRef<HTMLCanvasElement>(null);
  const playedRef = useRef<HTMLCanvasElement>(null);
  const [width, setWidth] = useState(600);

  useEffect(() => {
    const el = wrapRef.current;
    if (!el) return;
    const ro = new ResizeObserver((entries) => {
      const w = Math.max(160, Math.round(entries[0].contentRect.width));
      setWidth(w);
    });
    ro.observe(el);
    setWidth(Math.max(160, Math.round(el.getBoundingClientRect().width)));
    return () => ro.disconnect();
  }, []);

  useEffect(() => {
    const height = 58;
    const dpr = Math.min(2, window.devicePixelRatio || 1);
    const draw = (canvas: HTMLCanvasElement | null, color: string, fill: boolean) => {
      if (!canvas) return;
      canvas.width = Math.round(width * dpr);
      canvas.height = Math.round(height * dpr);
      const ctx = canvas.getContext('2d');
      if (!ctx) return;
      ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
      ctx.clearRect(0, 0, width, height);
      const n = Math.max(1, peaks.length);
      const barW = width / n;
      ctx.fillStyle = color;
      for (let i = 0; i < n; i++) {
        const p = Math.max(0.04, Math.min(1, peaks[i] ?? 0));
        const h = Math.max(2, p * (height - 8));
        const x = i * barW;
        const w = Math.max(1, barW * 0.62);
        if (fill) ctx.fillRect(x, (height - h) / 2, w, h);
        else {
          ctx.globalAlpha = 0.24 + p * 0.5;
          ctx.fillRect(x, (height - h) / 2, w, h);
        }
      }
      ctx.globalAlpha = 1;
    };
    draw(baseRef.current, '#f5ecdd', false);
    draw(playedRef.current, '#ff7a45', true);
  }, [peaks, width]);

  const fraction = frameCount > 1 ? currentFrame / (frameCount - 1) : 0;
  const seekFromEvent = (clientX: number) => {
    const el = wrapRef.current;
    if (!el) return;
    const rect = el.getBoundingClientRect();
    const f = Math.max(0, Math.min(1, (clientX - rect.left) / Math.max(1, rect.width)));
    onSeek(Math.round(f * (frameCount - 1)));
  };

  return (
    <div className="timeline-card">
      <div className="timeline-head">
        <div className="timeline-label"><span className="dot" /> TIMELINE</div>
        <div className="timeline-meta">{events.length ? `${events.length} lyric lines` : 'No lyrics yet'} · {durationSec.toFixed(2)} s</div>
      </div>
      <div
        ref={wrapRef}
        className="timeline-track"
        role="slider"
        tabIndex={0}
        aria-label="Seek timeline"
        aria-valuemin={0}
        aria-valuemax={frameCount - 1}
        aria-valuenow={currentFrame}
        onPointerDown={(e) => {
          e.currentTarget.setPointerCapture(e.pointerId);
          seekFromEvent(e.clientX);
        }}
        onPointerMove={(e) => {
          if (e.currentTarget.hasPointerCapture(e.pointerId)) seekFromEvent(e.clientX);
        }}
        onKeyDown={(e) => {
          if (e.key === 'ArrowLeft') onSeek(Math.max(0, currentFrame - Math.max(1, Math.round(fps / 10))));
          if (e.key === 'ArrowRight') onSeek(Math.min(frameCount - 1, currentFrame + Math.max(1, Math.round(fps / 10))));
          if (e.key === 'Home') onSeek(0);
          if (e.key === 'End') onSeek(frameCount - 1);
        }}
      >
        <canvas ref={baseRef} className="timeline-canvas" />
        <div className="timeline-played" style={{ width: `${fraction * 100}%` }}>
          <canvas ref={playedRef} className="timeline-canvas" style={{ width }} />
        </div>
        {events.map((event) => {
          const ms = event.startMs + offsetMs;
          const p = Math.max(0, Math.min(1, ms / 1000 / Math.max(0.001, durationSec)));
          return <span key={event.id} className="timeline-marker" style={{ left: `${p * 100}%` }} title={event.text} />;
        })}
        <span className="timeline-playhead" style={{ left: `${fraction * 100}%` }} />
      </div>
      <div className="timeline-foot">
        <span>{formatTime(currentFrame / fps)}</span>
        <span className="timeline-hint">Click or drag to scrub · audio restarts on the exact frame</span>
        <span>{formatTime(durationSec)}</span>
      </div>
    </div>
  );
}

export function formatTime(sec: number): string {
  const s = Math.max(0, sec);
  const m = Math.floor(s / 60);
  const rest = s - m * 60;
  return `${String(m).padStart(2, '0')}:${rest.toFixed(1).padStart(4, '0')}`;
}
