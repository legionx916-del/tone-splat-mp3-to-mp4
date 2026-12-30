import {
  activeLyricAt,
  numParam,
  type AudioFeatureFrame,
  type LayerDefinition,
  type LyricEvent,
  type LyricWord,
  type StudioProject,
} from '@tonesplat/engine-core';

export interface OverlayResult {
  hasContent: boolean;
  key: string;
}

interface WordBox {
  word: LyricWord;
  x: number;
  width: number;
  line: number;
}

interface StyleSpec {
  family: string;
  weight: number;
  upper: boolean;
  sizeFactor: number;
  maxWidthFactor: number;
  lineHeight: number;
  inactive: string;
  active: (drive: number) => string;
  underline: string;
  glow: string;
  scrim: number;
  letterSpacingEm: number;
}

const STYLES: Record<string, StyleSpec> = {
  editorial: {
    family: '"Instrument Serif", Georgia, "Times New Roman", serif',
    weight: 400,
    upper: false,
    sizeFactor: 0.092,
    maxWidthFactor: 0.8,
    lineHeight: 1.04,
    inactive: 'rgba(247,238,223,0.92)',
    active: () => '#ffbe6a',
    underline: '#ff6a3d',
    glow: 'rgba(255,120,58,0.9)',
    scrim: 0.52,
    letterSpacingEm: 0,
  },
  bold: {
    family: '"Manrope Variable", "Manrope", system-ui, sans-serif',
    weight: 800,
    upper: true,
    sizeFactor: 0.062,
    maxWidthFactor: 0.82,
    lineHeight: 1.18,
    inactive: 'rgba(247,238,223,0.88)',
    active: () => '#e9ff66',
    underline: '#ff6a3d',
    glow: 'rgba(233,255,102,0.8)',
    scrim: 0.58,
    letterSpacingEm: -0.02,
  },
  minimal: {
    family: '"Manrope Variable", "Manrope", system-ui, sans-serif',
    weight: 600,
    upper: false,
    sizeFactor: 0.046,
    maxWidthFactor: 0.78,
    lineHeight: 1.32,
    inactive: 'rgba(247,238,223,0.86)',
    active: () => '#ffffff',
    underline: '#ffbe6a',
    glow: 'rgba(255,255,255,0.55)',
    scrim: 0.46,
    letterSpacingEm: 0.005,
  },
  neon: {
    family: '"Manrope Variable", "Manrope", system-ui, sans-serif',
    weight: 800,
    upper: true,
    sizeFactor: 0.058,
    maxWidthFactor: 0.84,
    lineHeight: 1.2,
    inactive: 'rgba(214,238,247,0.9)',
    active: (d) => (d > 0.62 ? '#ff8fbf' : '#66ecff'),
    underline: '#66ecff',
    glow: 'rgba(80,225,255,0.92)',
    scrim: 0.6,
    letterSpacingEm: 0.04,
  },
};

function layoutEvent(
  ctx: CanvasRenderingContext2D,
  event: LyricEvent,
  width: number,
  fontSize: number,
  spec: StyleSpec,
  upper: boolean,
): { boxes: WordBox[]; lineWidths: number[] } {
  const maxWidth = width * spec.maxWidthFactor;
  const space = ctx.measureText(' ').width;
  const lineWidths: number[] = [0];
  const wrapped: Array<{ word: LyricWord; width: number; line: number }> = [];
  for (const word of event.words) {
    const text = upper ? word.text.toUpperCase() : word.text;
    const w = ctx.measureText(text).width;
    let line = wrapped.length ? wrapped[wrapped.length - 1].line : 0;
    const current = lineWidths[line];
    const extra = current > 0 ? space + w : w;
    if (current > 0 && current + extra > maxWidth) {
      line += 1;
      lineWidths[line] = 0;
    }
    lineWidths[line] = (lineWidths[line] || 0) + (lineWidths[line] > 0 ? space + w : w);
    wrapped.push({ word, width: w, line });
  }
  const boxes: WordBox[] = [];
  for (let line = 0; line < lineWidths.length; line++) {
    let x = (width - lineWidths[line]) / 2;
    for (const item of wrapped.filter((it) => it.line === line)) {
      boxes.push({ word: item.word, x, width: item.width, line });
      x += item.width + space;
    }
  }
  return { boxes, lineWidths };
}

/**
 * Canvas2D karaoke overlay. It is uploaded as a texture so preview and offline export burn
 * the same pixels. Opacity and word pulse come from the lyrics LayerModulation record.
 */
export function drawLyricOverlay(
  canvas: HTMLCanvasElement,
  ctx: CanvasRenderingContext2D,
  project: StudioProject,
  frame: AudioFeatureFrame,
  drive: number,
  exported: boolean,
): OverlayResult {
  const width = canvas.width;
  const height = canvas.height;
  ctx.clearRect(0, 0, width, height);
  const track = project.lyricsTrack;
  const layer = project.layers.find((l) => l.kind === 'lyrics') as LayerDefinition | undefined;
  const layerActive = !!layer && layer.enabled && (!exported || (layer.exportVisible && track.exportVisible));
  if (!track.enabled || !layerActive || !track.events.length || drive <= 0.0005) {
    return { hasContent: false, key: '' };
  }
  const timeMs = frame.timeSec * 1000;
  const active = activeLyricAt(track, timeMs);
  if (!active.event || !active.word) return { hasContent: false, key: '' };

  const styleId = String(layer.params.style ?? track.styleId ?? 'editorial');
  const spec = STYLES[styleId] ?? STYLES.editorial;
  const rawScale = numParam(layer, 'scale', 1);
  const opacity = Math.max(0, Math.min(1, numParam(layer, 'opacity', 0.96)));
  const highlight = Math.max(0, Math.min(1, numParam(layer, 'highlight', 0.82)));
  const quantizedPulse = Math.round(drive * 32) / 32;
  const key = `${active.event.id}|${active.word.index}|${quantizedPulse}|${width}x${height}|${styleId}|${opacity}|${rawScale}|${exported}`;
  if ((canvas as HTMLCanvasElement & { __overlayKey?: string }).__overlayKey === key) {
    return { hasContent: true, key };
  }
  (canvas as HTMLCanvasElement & { __overlayKey?: string }).__overlayKey = key;

  const event = active.event;
  const maxChars = Math.max(14, ...event.words.map((w) => w.text.length));
  const scaleDown = Math.min(1, 38 / maxChars);
  const size = Math.max(22, height * spec.sizeFactor * rawScale * scaleDown);
  const weight = spec.weight;
  const family = spec.family;
  const setFont = (px: number) => {
    ctx.font = `${weight} ${px}px ${family}`;
    if ('letterSpacing' in ctx) (ctx as CanvasRenderingContext2D & { letterSpacing: string }).letterSpacing = `${spec.letterSpacingEm * px}px`;
  };
  setFont(size);
  let layout = layoutEvent(ctx, event, width, size, spec, spec.upper);
  if (layout.lineWidths.length > 2) {
    const shrunk = size * 0.78;
    setFont(shrunk);
    layout = layoutEvent(ctx, event, width, shrunk, spec, spec.upper);
  }
  const fontSize = Math.max(22, size * (layout.lineWidths.length > 2 ? 0.78 : 1));
  const lineHeight = fontSize * spec.lineHeight;
  const lines = layout.lineWidths.length;
  const portrait = height > width;
  const centerY = height * (portrait ? 0.7 : styleId === 'minimal' ? 0.8 : 0.815);
  const topLineY = centerY - ((lines - 1) * lineHeight) / 2;

  // Readability scrim under the lyric block: stronger near the text, soft at the top edge.
  const scrimTop = Math.max(0, centerY - lines * lineHeight * 1.3 - height * 0.14);
  const grad = ctx.createLinearGradient(0, scrimTop, 0, height);
  grad.addColorStop(0, 'rgba(6,5,10,0)');
  grad.addColorStop(0.32, `rgba(6,5,10,${spec.scrim * 0.78})`);
  grad.addColorStop(0.68, `rgba(6,5,10,${spec.scrim * 0.96})`);
  grad.addColorStop(1, `rgba(6,5,10,${spec.scrim})`);
  ctx.fillStyle = grad;
  ctx.fillRect(0, scrimTop, width, height - scrimTop);

  ctx.textBaseline = 'middle';
  ctx.textAlign = 'left';
  ctx.globalAlpha = opacity;
  const accent = spec.active(quantizedPulse);

  for (const box of layout.boxes) {
    const isActive = box.word.index === active.word.index;
    const text = spec.upper ? box.word.text.toUpperCase() : box.word.text;
    const y = topLineY + box.line * lineHeight;
    ctx.save();
    // Dark keyline keeps every word readable over bright paint.
    ctx.lineJoin = 'round';
    ctx.lineWidth = Math.max(3, fontSize * 0.085);
    ctx.strokeStyle = 'rgba(4,3,8,0.66)';
    ctx.shadowColor = 'rgba(0,0,0,0.55)';
    ctx.shadowBlur = fontSize * 0.14;
    ctx.shadowOffsetY = fontSize * 0.035;
    ctx.strokeText(text, box.x, y);
    ctx.restore();
    ctx.save();
    if (isActive) {
      ctx.fillStyle = accent;
      ctx.shadowColor = spec.glow;
      ctx.shadowBlur = fontSize * (0.16 + highlight * 0.42 * (0.45 + quantizedPulse * 1.25));
      ctx.fillText(text, box.x, y);
    } else {
      ctx.shadowColor = 'rgba(0,0,0,0.55)';
      ctx.shadowBlur = fontSize * 0.12;
      ctx.shadowOffsetY = fontSize * 0.03;
      ctx.fillStyle = spec.inactive;
      ctx.fillText(text, box.x, y);
    }
    ctx.restore();
  }

  // Active word underline grows with word progress and pulses with the lyric layer drive.
  const activeBox = layout.boxes.find((b) => b.word.index === active.word!.index);
  if (activeBox) {
    const word = activeBox.word;
    const wordProgress = Math.max(0, Math.min(1, (timeMs - word.startMs - track.offsetMs) / Math.max(1, word.endMs - word.startMs)));
    const y = topLineY + activeBox.line * lineHeight + fontSize * 0.58;
    const thickness = Math.max(2, fontSize * 0.036 * (0.82 + quantizedPulse * 0.42));
    ctx.save();
    ctx.globalAlpha = opacity;
    ctx.fillStyle = 'rgba(255,255,255,0.16)';
    ctx.fillRect(activeBox.x, y, activeBox.width, thickness);
    ctx.fillStyle = spec.underline;
    ctx.shadowColor = spec.glow;
    ctx.shadowBlur = fontSize * 0.2 * (0.3 + quantizedPulse);
    ctx.fillRect(activeBox.x, y, Math.max(thickness, activeBox.width * wordProgress), thickness);
    ctx.restore();
  }

  // A small progress rule under the whole line ties the karaoke block together.
  ctx.save();
  ctx.globalAlpha = opacity * 0.55;
  ctx.fillStyle = 'rgba(255,255,255,0.36)';
  const ruleWidth = Math.min(width * 0.2, 260 * (width / 1280));
  const ruleY = centerY + lines * lineHeight * 0.74;
  ctx.fillRect((width - ruleWidth) / 2, ruleY, ruleWidth, 2);
  ctx.fillStyle = accent;
  ctx.fillRect((width - ruleWidth) / 2, ruleY, ruleWidth * active.progress, 2);
  ctx.restore();

  return { hasContent: true, key };
}
