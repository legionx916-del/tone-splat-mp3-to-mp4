export const PROJECT_SAMPLE_RATE = 48000;

/** Shared playback context, created lazily and resumed inside a user gesture. */
let playbackContext: AudioContext | null = null;

export function getPlaybackContext(): AudioContext {
  if (!playbackContext) {
    const Ctor = window.AudioContext ?? (window as unknown as { webkitAudioContext?: typeof AudioContext }).webkitAudioContext;
    if (!Ctor) throw new Error('This browser does not support the Web Audio API.');
    try {
      playbackContext = new Ctor({ sampleRate: PROJECT_SAMPLE_RATE, latencyHint: 'playback' });
    } catch {
      playbackContext = new Ctor();
    }
  }
  return playbackContext;
}

export async function resumePlaybackContext(): Promise<AudioContext> {
  const ctx = getPlaybackContext();
  if (ctx.state === 'suspended') await ctx.resume();
  return ctx;
}

/**
 * Decode the entire compressed file to PCM with the browser's native codec.
 * An OfflineAudioContext at 48 kHz makes the decode deterministic and gesture-free.
 */
export async function decodeAudioBlob(blob: Blob, sampleRate = PROJECT_SAMPLE_RATE): Promise<AudioBuffer> {
  const bytes = await blob.arrayBuffer();
  const OfflineCtor =
    window.OfflineAudioContext ??
    (window as unknown as { webkitOfflineAudioContext?: typeof OfflineAudioContext }).webkitOfflineAudioContext;
  if (!OfflineCtor) throw new Error('This browser cannot decode audio offline.');
  let ctx: OfflineAudioContext;
  try {
    ctx = new OfflineCtor(2, 1, sampleRate);
  } catch {
    ctx = new OfflineCtor(2, 1, 44100);
  }
  try {
    const buffer = await ctx.decodeAudioData(bytes.slice(0));
    if (!buffer.length) throw new Error('Decoded audio has zero samples.');
    return buffer;
  } catch (err) {
    throw new Error(`Audio decode failed: ${err instanceof Error ? err.message : String(err)}`);
  }
}

export function downmixAudioBuffer(buffer: AudioBuffer): Float32Array {
  const out = new Float32Array(buffer.length);
  const channels = buffer.numberOfChannels;
  for (let ch = 0; ch < channels; ch++) {
    const data = buffer.getChannelData(ch);
    for (let i = 0; i < buffer.length; i++) out[i] += data[i];
  }
  const inv = 1 / Math.max(1, channels);
  for (let i = 0; i < buffer.length; i++) out[i] *= inv;
  return out;
}

export async function sha256Hex(bytes: ArrayBuffer | Uint8Array): Promise<string> {
  const source = bytes instanceof Uint8Array ? bytes : new Uint8Array(bytes);
  // crypto.subtle requires an ArrayBuffer-backed view; slice copies into a fresh buffer.
  const copy = source.buffer.slice(source.byteOffset, source.byteOffset + source.byteLength) as ArrayBuffer;
  const digest = await crypto.subtle.digest('SHA-256', copy);
  return [...new Uint8Array(digest)].map((b) => b.toString(16).padStart(2, '0')).join('');
}

export function extensionForAudioMime(mime: string, fileName = ''): string {
  const lower = (mime || '').toLowerCase();
  const fromName = /\.([a-z0-9]{2,5})$/i.exec(fileName)?.[1]?.toLowerCase();
  if (fromName && ['mp3', 'wav', 'm4a', 'aac', 'flac', 'ogg', 'oga', 'opus', 'webm'].includes(fromName)) return fromName;
  if (lower.includes('mpeg') || lower.includes('mp3')) return 'mp3';
  if (lower.includes('wav')) return 'wav';
  if (lower.includes('mp4') || lower.includes('m4a') || lower.includes('aac')) return 'm4a';
  if (lower.includes('flac')) return 'flac';
  if (lower.includes('ogg')) return 'ogg';
  if (lower.includes('webm')) return 'webm';
  return 'audio';
}

export function extensionForImageMime(mime: string, fileName = ''): string {
  const lower = (mime || '').toLowerCase();
  const fromName = /\.([a-z0-9]{2,5})$/i.exec(fileName)?.[1]?.toLowerCase();
  if (fromName && ['jpg', 'jpeg', 'png', 'webp', 'gif', 'avif'].includes(fromName)) return fromName === 'jpeg' ? 'jpg' : fromName;
  if (lower.includes('jpeg')) return 'jpg';
  if (lower.includes('png')) return 'png';
  if (lower.includes('webp')) return 'webp';
  if (lower.includes('gif')) return 'gif';
  if (lower.includes('avif')) return 'avif';
  return 'img';
}
