/**
 * Generates the deterministic 256x256 artwork used by the cross-platform shader parity fixture.
 * Pure Node: no canvas, no browser. Run with `npx tsx scripts/generate-parity-artwork.ts`.
 */
import { writeFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { dirname, resolve } from 'node:path';
import { zlibSync } from 'fflate';

const SIZE = 256;

function crc32(bytes: Uint8Array): number {
  let crc = 0xffffffff;
  for (let i = 0; i < bytes.length; i++) {
    crc ^= bytes[i];
    for (let k = 0; k < 8; k++) crc = (crc >>> 1) ^ (0xedb88320 & -(crc & 1));
  }
  return (crc ^ 0xffffffff) >>> 0;
}

function chunk(type: string, data: Uint8Array): Uint8Array {
  const out = new Uint8Array(12 + data.length);
  const dv = new DataView(out.buffer);
  dv.setUint32(0, data.length);
  for (let i = 0; i < 4; i++) out[4 + i] = type.charCodeAt(i);
  out.set(data, 8);
  dv.setUint32(8 + data.length, crc32(out.subarray(4, 8 + data.length)));
  return out;
}

function encodePng(width: number, height: number, rgba: Uint8Array): Uint8Array {
  const raw = new Uint8Array((width * 4 + 1) * height);
  for (let y = 0; y < height; y++) {
    raw[y * (width * 4 + 1)] = 0;
    raw.set(rgba.subarray(y * width * 4, (y + 1) * width * 4), y * (width * 4 + 1) + 1);
  }
  const ihdr = new Uint8Array(13);
  const dv = new DataView(ihdr.buffer);
  dv.setUint32(0, width);
  dv.setUint32(4, height);
  ihdr[8] = 8; // bit depth
  ihdr[9] = 6; // RGBA
  const parts = [
    new Uint8Array([137, 80, 78, 71, 13, 10, 26, 10]),
    chunk('IHDR', ihdr),
    chunk('IDAT', zlibSync(raw, { level: 9 })),
    chunk('IEND', new Uint8Array(0)),
  ];
  const total = parts.reduce((n, p) => n + p.length, 0);
  const out = new Uint8Array(total);
  let at = 0;
  for (const p of parts) {
    out.set(p, at);
    at += p.length;
  }
  return out;
}

function smoothstep(a: number, b: number, x: number): number {
  const t = Math.max(0, Math.min(1, (x - a) / (b - a)));
  return t * t * (3 - 2 * t);
}

function mix(a: number, b: number, t: number): number {
  return a + (b - a) * t;
}

function hash(x: number, y: number): number {
  let h = Math.imul(x + 374761393, 668265263) ^ Math.imul(y + 1274126177, 2246822519);
  h = Math.imul(h ^ (h >>> 13), 1274126177);
  return ((h ^ (h >>> 16)) >>> 0) / 4294967295;
}

function paintPixel(px: number, py: number): [number, number, number, number] {
  const u = (px + 0.5) / SIZE;
  const v = (py + 0.5) / SIZE;
  const x = u * 2 - 1;
  const y = v * 2 - 1;
  const r = Math.hypot(x, y);
  const a = Math.atan2(y, x);
  // Paint-like swirl ridges.
  const swirl = 0.5 + 0.5 * Math.sin(a * 5 + r * 16 - 0.6);
  const ridge = Math.pow(swirl, 1.6);
  const band = smoothstep(0.62, 0.9, 0.5 + 0.5 * Math.sin(r * 26 - a * 3));
  let cr = mix(20, 255, ridge);
  let cg = mix(24, 116, ridge * ridge);
  let cb = mix(78, 34, ridge);
  // Cool rim.
  const rim = smoothstep(0.62, 1.25, r);
  cr = mix(cr, 28, rim * 0.65);
  cg = mix(cg, 22, rim * 0.65);
  cb = mix(cb, 66, rim * 0.65);
  // Cream highlights riding the ridges.
  const ridgeLight = smoothstep(0.82, 1.0, Math.abs(Math.sin(a * 9 + r * 21))) * (1 - rim);
  cr = mix(cr, 252, band * 0.82 + ridgeLight * 0.35);
  cg = mix(cg, 230, band * 0.78 + ridgeLight * 0.3);
  cb = mix(cb, 196, band * 0.72 + ridgeLight * 0.25);
  // A cyan focal flashing disc and a lime counterweight.
  const d1 = Math.hypot(x + 0.42, y + 0.36);
  cr = mix(cr, 70, smoothstep(0.22, 0.04, d1) * 0.92);
  cg = mix(cg, 224, smoothstep(0.22, 0.04, d1) * 0.92);
  cb = mix(cb, 250, smoothstep(0.22, 0.04, d1) * 0.92);
  const d2 = Math.hypot(x - 0.46, y - 0.32);
  cr = mix(cr, 224, smoothstep(0.17, 0.03, d2) * 0.9);
  cg = mix(cg, 255, smoothstep(0.17, 0.03, d2) * 0.9);
  cb = mix(cb, 102, smoothstep(0.17, 0.03, d2) * 0.9);
  // Deterministic grain.
  const n = (hash(px, py) - 0.5) * 20;
  return [
    Math.max(0, Math.min(255, Math.round(cr + n))),
    Math.max(0, Math.min(255, Math.round(cg + n))),
    Math.max(0, Math.min(255, Math.round(cb + n))),
    255,
  ];
}

const rgba = new Uint8Array(SIZE * SIZE * 4);
for (let y = 0; y < SIZE; y++) {
  for (let x = 0; x < SIZE; x++) {
    const p = paintPixel(x, y);
    const i = (y * SIZE + x) * 4;
    rgba[i] = p[0];
    rgba[i + 1] = p[1];
    rgba[i + 2] = p[2];
    rgba[i + 3] = 255;
  }
}
const png = encodePng(SIZE, SIZE, rgba);
const here = dirname(fileURLToPath(import.meta.url));
const outPath = resolve(here, '../packages/engine-core/fixtures/shader-parity-artwork.png');
writeFileSync(outPath, png);
console.log(`Wrote ${outPath} (${png.length} bytes, ${SIZE}x${SIZE})`);
