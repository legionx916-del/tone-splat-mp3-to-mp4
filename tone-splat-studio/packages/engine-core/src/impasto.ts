/**
 * Additive impasto analysis. Pure CPU code; identical formulas exist in Android ImpastoDeriver.kt.
 * The input pixels are only read. Height, normal, and pin masks go to new buffers.
 */
export interface RgbaImage {
  width: number;
  height: number;
  data: Uint8ClampedArray;
}

export interface DerivedMaps {
  width: number;
  height: number;
  /** RGB = height in all channels, A = 255. */
  heightMap: Uint8ClampedArray;
  /** RGB = tangent-space normal, A = 255. */
  normalMap: Uint8ClampedArray;
  /** R = edge pin, G = focal pin, B = border pin, A = combined pin. */
  pinMask: Uint8ClampedArray;
}

const clamp01 = (v: number): number => (v < 0 ? 0 : v > 1 ? 1 : v);

function luminanceOf(image: RgbaImage): Float32Array {
  const { width, height, data } = image;
  const lum = new Float32Array(width * height);
  for (let i = 0, p = 0; i < lum.length; i++, p += 4) {
    lum[i] = (0.2126 * data[p] + 0.7152 * data[p + 1] + 0.0722 * data[p + 2]) / 255;
  }
  return lum;
}

function gaussianBlur(src: Float32Array, width: number, height: number, radius: number): Float32Array {
  const sigma = Math.max(0.5, radius / 2);
  const kernel = new Float32Array(radius * 2 + 1);
  let sum = 0;
  for (let i = -radius; i <= radius; i++) {
    const v = Math.exp(-(i * i) / (2 * sigma * sigma));
    kernel[i + radius] = v;
    sum += v;
  }
  for (let i = 0; i < kernel.length; i++) kernel[i] /= sum;

  const temp = new Float32Array(width * height);
  const out = new Float32Array(width * height);
  for (let y = 0; y < height; y++) {
    for (let x = 0; x < width; x++) {
      let acc = 0;
      for (let k = -radius; k <= radius; k++) {
        const xx = Math.min(width - 1, Math.max(0, x + k));
        acc += src[y * width + xx] * kernel[k + radius];
      }
      temp[y * width + x] = acc;
    }
  }
  for (let y = 0; y < height; y++) {
    for (let x = 0; x < width; x++) {
      let acc = 0;
      for (let k = -radius; k <= radius; k++) {
        const yy = Math.min(height - 1, Math.max(0, y + k));
        acc += temp[yy * width + x] * kernel[k + radius];
      }
      out[y * width + x] = acc;
    }
  }
  return out;
}

function smoothstep(edge0: number, edge1: number, x: number): number {
  const t = clamp01((x - edge0) / (edge1 - edge0));
  return t * t * (3 - 2 * t);
}

/**
 * Height = luminance base + signed brush-ridge high-pass. Normal = Sobel of height.
 * Pin mask locks edges, the focal centre, and the outer border during displacement.
 */
export function deriveImpastoMaps(source: RgbaImage): DerivedMaps {
  const { width, height } = source;
  if (width <= 0 || height <= 0) throw new Error('Artwork has no pixels');
  if (source.data.length !== width * height * 4) throw new Error('RGBA buffer size does not match artwork dimensions');

  const lum = luminanceOf(source);
  const radius = Math.max(1, Math.round(Math.min(width, height) / 128));
  const blurred = gaussianBlur(lum, width, height, radius);

  const h = new Float32Array(width * height);
  for (let i = 0; i < h.length; i++) {
    const ridge = lum[i] - blurred[i];
    // Ridge energy pushes up bristle peaks; blur valleys sink to make visible paint grooves.
    const detail = Math.abs(ridge) * 1.35 + ridge * 1.15;
    h[i] = clamp01(0.5 + (lum[i] - 0.5) * 0.42 + detail * 1.5);
  }

  const heightMap = new Uint8ClampedArray(width * height * 4);
  const normalMap = new Uint8ClampedArray(width * height * 4);
  const pinMask = new Uint8ClampedArray(width * height * 4);
  const cx = (width - 1) / 2;
  const cy = (height - 1) / 2;
  const focalRx = width * 0.3;
  const focalRy = height * 0.3;
  const borderW = Math.max(2, Math.min(width, height) * 0.045);

  const edgeMag = new Float32Array(width * height);
  // Sobel over luminance for pin edges.
  for (let y = 0; y < height; y++) {
    for (let x = 0; x < width; x++) {
      const xm = Math.max(0, x - 1);
      const xp = Math.min(width - 1, x + 1);
      const ym = Math.max(0, y - 1);
      const yp = Math.min(height - 1, y + 1);
      const gx =
        -lum[ym * width + xm] + lum[ym * width + xp] -
        2 * lum[y * width + xm] + 2 * lum[y * width + xp] -
        lum[yp * width + xm] + lum[yp * width + xp];
      const gy =
        -lum[ym * width + xm] - 2 * lum[ym * width + x] - lum[ym * width + xp] +
        lum[yp * width + xm] + 2 * lum[yp * width + x] + lum[yp * width + xp];
      edgeMag[y * width + x] = Math.sqrt(gx * gx + gy * gy);
    }
  }

  for (let y = 0; y < height; y++) {
    for (let x = 0; x < width; x++) {
      const i = y * width + x;
      const p = i * 4;
      const hv = h[i];
      const hb = Math.round(hv * 255);
      heightMap[p] = hb;
      heightMap[p + 1] = hb;
      heightMap[p + 2] = hb;
      heightMap[p + 3] = 255;

      const xm = Math.max(0, x - 1);
      const xp = Math.min(width - 1, x + 1);
      const ym = Math.max(0, y - 1);
      const yp = Math.min(height - 1, y + 1);
      const dx =
        -h[ym * width + xm] - 2 * h[y * width + xm] - h[yp * width + xm] +
        h[ym * width + xp] + 2 * h[y * width + xp] + h[yp * width + xp];
      const dy =
        -h[ym * width + xm] - 2 * h[ym * width + x] - h[ym * width + xp] +
        h[yp * width + xm] + 2 * h[yp * width + x] + h[yp * width + xp];
      const nx = -dx * 2.2;
      const ny = -dy * 2.2;
      const nz = 1;
      const inv = 1 / Math.sqrt(nx * nx + ny * ny + nz * nz);
      normalMap[p] = Math.round((nx * inv * 0.5 + 0.5) * 255);
      normalMap[p + 1] = Math.round((ny * inv * 0.5 + 0.5) * 255);
      normalMap[p + 2] = Math.round((nz * inv * 0.5 + 0.5) * 255);
      normalMap[p + 3] = 255;

      const edge = clamp01(smoothstep(0.08, 0.5, edgeMag[i]));
      const ndx = (x - cx) / focalRx;
      const ndy = (y - cy) / focalRy;
      const focal = clamp01(Math.exp(-(ndx * ndx + ndy * ndy) * 1.7));
      const edgePx = Math.min(x, y, width - 1 - x, height - 1 - y);
      const border = 1 - smoothstep(0, borderW, edgePx);
      const combined = clamp01(Math.max(edge, focal * 0.82, border));
      pinMask[p] = Math.round(edge * 255);
      pinMask[p + 1] = Math.round(focal * 255);
      pinMask[p + 2] = Math.round(border * 255);
      pinMask[p + 3] = Math.round(combined * 255);
    }
  }

  return { width, height, heightMap, normalMap, pinMask };
}
