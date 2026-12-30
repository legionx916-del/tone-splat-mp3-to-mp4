import { activeOverlaysAt, type TimelineOverlay } from '@tonesplat/engine-core';

/** Draw text/sticker overlays active at timeSec. Returns cache key + hasContent. */
export function drawOverlays(
  canvas: HTMLCanvasElement, ctx: CanvasRenderingContext2D,
  overlays: TimelineOverlay[], timeSec: number,
): { key: string; hasContent: boolean } {
  const active = activeOverlaysAt(overlays, timeSec);
  const key = active.map((o) => `${o.id}:${o.text}:${o.x}:${o.y}:${o.size}:${o.color}`).join('|') + `@${canvas.width}x${canvas.height}`;
  ctx.clearRect(0, 0, canvas.width, canvas.height);
  if (!active.length) return { key, hasContent: false };
  const minDim = Math.min(canvas.width, canvas.height);
  for (const o of active) {
    const x = o.x * canvas.width;
    const y = o.y * canvas.height;
    const size = Math.max(14, o.size * minDim);
    ctx.save();
    ctx.fillStyle = o.color || '#ffffff';
    ctx.strokeStyle = o.color || '#ffffff';
    ctx.shadowColor = 'rgba(0,0,0,0.55)';
    ctx.shadowBlur = size * 0.12;
    if (o.kind === 'text') {
      ctx.font = `800 ${size}px Manrope, system-ui, sans-serif`;
      ctx.textAlign = 'center';
      ctx.textBaseline = 'middle';
      ctx.lineWidth = Math.max(2, size * 0.08);
      ctx.strokeStyle = 'rgba(0,0,0,0.65)';
      ctx.strokeText(o.text, x, y);
      ctx.fillText(o.text, x, y);
    } else if (o.kind === 'star') {
      ctx.beginPath();
      for (let i = 0; i < 10; i++) {
        const r = i % 2 === 0 ? size * 0.55 : size * 0.24;
        const a = (i / 10) * Math.PI * 2 - Math.PI / 2;
        const px = x + Math.cos(a) * r;
        const py = y + Math.sin(a) * r;
        if (i === 0) ctx.moveTo(px, py); else ctx.lineTo(px, py);
      }
      ctx.closePath(); ctx.fill();
    } else if (o.kind === 'bolt') {
      ctx.beginPath();
      const pts: Array<[number, number]> = [[0.12, -0.55], [-0.28, 0.08], [-0.02, 0.08], [-0.14, 0.55], [0.3, -0.1], [0.02, -0.1]];
      pts.forEach(([px, py], i) => { if (i === 0) ctx.moveTo(x + px * size, y + py * size); else ctx.lineTo(x + px * size, y + py * size); });
      ctx.closePath(); ctx.fill();
    } else if (o.kind === 'ring') {
      ctx.lineWidth = Math.max(3, size * 0.1);
      ctx.beginPath(); ctx.arc(x, y, size * 0.42, 0, Math.PI * 2); ctx.stroke();
    } else {
      // splat: blob with droplets
      ctx.beginPath(); ctx.arc(x, y, size * 0.34, 0, Math.PI * 2); ctx.fill();
      for (let i = 0; i < 7; i++) {
        const a = (i / 7) * Math.PI * 2 + 0.4;
        const d = size * (0.48 + (i % 3) * 0.1);
        ctx.beginPath(); ctx.arc(x + Math.cos(a) * d, y + Math.sin(a) * d, size * 0.09, 0, Math.PI * 2); ctx.fill();
      }
    }
    ctx.restore();
  }
  return { key, hasContent: true };
}
