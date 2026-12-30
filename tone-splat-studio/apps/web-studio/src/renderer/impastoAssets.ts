import { deriveImpastoMaps } from '@tonesplat/engine-core';
import { sha256Hex } from '../audio/decoder';

export interface PreparedArtwork {
  sourceBitmap: ImageBitmap;
  heightBitmap: ImageBitmap;
  normalBitmap: ImageBitmap;
  pinBitmap: ImageBitmap;
  originalWidth: number;
  originalHeight: number;
  derivedWidth: number;
  derivedHeight: number;
  heightPng: Blob;
  normalPng: Blob;
  pinPng: Blob;
  sha256: string;
  mime: string;
}

const MAX_DERIVED_SIDE = 1024;

function canvasToBlob(canvas: HTMLCanvasElement, type = 'image/png'): Promise<Blob> {
  return new Promise((resolve, reject) => {
    canvas.toBlob((blob) => (blob ? resolve(blob) : reject(new Error('Could not encode derived map'))), type);
  });
}

/**
 * Source artwork is decoded read-only. Height, normal, and pin masks are computed from a
 * downscaled copy and saved as separate PNGs. Source pixels are never written back.
 */
export async function prepareArtwork(artworkBlob: Blob): Promise<PreparedArtwork> {
  const bytes = await artworkBlob.arrayBuffer();
  const sha256 = await sha256Hex(bytes);
  const sourceBitmap = await createImageBitmap(artworkBlob.slice(0, artworkBlob.size, artworkBlob.type));
  const originalWidth = sourceBitmap.width;
  const originalHeight = sourceBitmap.height;
  if (!originalWidth || !originalHeight) throw new Error('Artwork has no dimensions.');

  const scale = Math.min(1, MAX_DERIVED_SIDE / Math.max(originalWidth, originalHeight));
  const width = Math.max(1, Math.round(originalWidth * scale));
  const height = Math.max(1, Math.round(originalHeight * scale));
  const canvas = document.createElement('canvas');
  canvas.width = width;
  canvas.height = height;
  const ctx = canvas.getContext('2d', { willReadFrequently: true });
  if (!ctx) throw new Error('2D canvas is unavailable.');
  ctx.drawImage(sourceBitmap, 0, 0, width, height);
  const imageData = ctx.getImageData(0, 0, width, height);
  const maps = deriveImpastoMaps({ width, height, data: imageData.data });

  const encodeMap = async (pixels: Uint8ClampedArray): Promise<{ png: Blob; bitmap: ImageBitmap }> => {
    const c = document.createElement('canvas');
    c.width = width;
    c.height = height;
    const cctx = c.getContext('2d');
    if (!cctx) throw new Error('2D canvas is unavailable.');
    cctx.putImageData(new ImageData(new Uint8ClampedArray(pixels), width, height), 0, 0);
    const png = await canvasToBlob(c);
    const bitmap = await createImageBitmap(png);
    return { png, bitmap };
  };

  const heightOut = await encodeMap(maps.heightMap);
  const normalOut = await encodeMap(maps.normalMap);
  const pinOut = await encodeMap(maps.pinMask);

  return {
    sourceBitmap,
    heightBitmap: heightOut.bitmap,
    normalBitmap: normalOut.bitmap,
    pinBitmap: pinOut.bitmap,
    originalWidth,
    originalHeight,
    derivedWidth: width,
    derivedHeight: height,
    heightPng: heightOut.png,
    normalPng: normalOut.png,
    pinPng: pinOut.png,
    sha256,
    mime: artworkBlob.type || 'image/png',
  };
}

export interface RuntimeAssets {
  artwork: ImageBitmap;
  height: ImageBitmap;
  normal: ImageBitmap;
  pin: ImageBitmap;
  camera: ImageBitmap | null;
}

export async function loadRuntimeAssets(
  blobs: { artwork: Blob; height: Blob; normal: Blob; pin: Blob; camera?: Blob | null },
): Promise<RuntimeAssets> {
  const [artwork, height, normal, pin, camera] = await Promise.all([
    createImageBitmap(blobs.artwork),
    createImageBitmap(blobs.height),
    createImageBitmap(blobs.normal),
    createImageBitmap(blobs.pin),
    blobs.camera ? createImageBitmap(blobs.camera) : Promise.resolve(null),
  ]);
  return { artwork, height, normal, pin, camera };
}

/** Create a camera snapshot with a real feathered alpha mask for MASKED compositing/export. */
export function cameraSnapshotCanvas(source: CanvasImageSource, sourceWidth: number, sourceHeight: number): HTMLCanvasElement {
  const width = 960;
  const height = Math.round((sourceHeight / Math.max(1, sourceWidth)) * width);
  const canvas = document.createElement('canvas');
  canvas.width = width;
  canvas.height = height;
  const ctx = canvas.getContext('2d');
  if (!ctx) throw new Error('2D canvas is unavailable.');
  ctx.save();
  ctx.beginPath();
  // Rounded portrait ellipse; feathered edges come from a radial alpha gradient.
  const rx = width * 0.44;
  const ry = height * 0.47;
  ctx.ellipse(width / 2, height / 2, rx, ry, 0, 0, Math.PI * 2);
  ctx.clip();
  const grad = ctx.createRadialGradient(width / 2, height / 2, Math.min(rx, ry) * 0.55, width / 2, height / 2, Math.max(rx, ry));
  grad.addColorStop(0, 'rgba(0,0,0,1)');
  grad.addColorStop(0.78, 'rgba(0,0,0,1)');
  grad.addColorStop(1, 'rgba(0,0,0,0)');
  // Draw source, then punch the gradient into the alpha channel with destination-in.
  ctx.drawImage(source, 0, 0, width, height);
  ctx.globalCompositeOperation = 'destination-in';
  ctx.fillStyle = grad;
  ctx.fillRect(0, 0, width, height);
  ctx.restore();
  return canvas;
}
