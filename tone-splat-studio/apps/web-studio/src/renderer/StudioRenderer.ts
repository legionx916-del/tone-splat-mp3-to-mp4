import {
  activeClipsAt,
  BLEND_MODE_CODES,
  ensureTimeline,
  resolveTimelineEffects,
  TRANSITION_CODES,
  histogramFromRgba,
  numParam,
  resolveLayerModulation,
  type AudioFeatureFrame,
  type EffectKind,
  type FrameHistogram,
  type LayerDefinition,
  type ResolvedModulation,
  type StudioProject,
} from '@tonesplat/engine-core';
import { STUDIO_FRAGMENT_SHADER, STUDIO_VERTEX_SHADER } from './shaders';
import { drawLyricOverlay } from './lyricOverlay';
import { drawOverlays } from './overlay';

export interface RendererArtwork {
  artwork: TexImageSource;
  height: TexImageSource;
  normal: TexImageSource;
  pin: TexImageSource;
  artworkAspect: number;
}

export interface ClipSource { source: TexImageSource; aspect: number; isVideo?: boolean }

export interface RenderOptions {
  exported?: boolean;
  bpm?: number;
  energy?: number;
  /** Extra preview frames can skip re-uploading static camera snapshots. */
  updateCamera?: { source: TexImageSource | null; aspect: number };
}

const UNIFORM_NAMES = [
  'uSource', 'uHeight', 'uNormal', 'uPinMask', 'uCamera', 'uLyrics', 'uPrev',
  'uResolution', 'uTime', 'uBeatPhase', 'uSourceAspect', 'uCameraAspect', 'uFrameIndex', 'uGlobalSeed',
  'uHasCamera', 'uHasLyrics', 'uHasArtwork',
  'uImpasto', 'uImpastoParams', 'uRipple', 'uRippleParams', 'uRippleExtra',
  'uSplat', 'uSplatParams', 'uSplatExtra', 'uParticles', 'uParticleParams',
  'uFeedback', 'uFeedbackParams', 'uCameraMod', 'uCameraParams',
  'uLyricsMod', 'uLyricParams', 'uEmission', 'uEmissionParams', 'uEmissionTint',
  'uClipA', 'uClipB', 'uOverlay', 'uClipMix', 'uClipParams', 'uClipAspects', 'uBands',
  'uFxA', 'uFxB', 'uFxC', 'uFxD', 'uGrades', 'uFxBeat', 'uFxBeatB', 'uHasOverlay',
] as const;

type UniformName = (typeof UNIFORM_NAMES)[number];

function compileShader(gl: WebGL2RenderingContext, type: number, source: string): WebGLShader {
  const shader = gl.createShader(type);
  if (!shader) throw new Error('Could not allocate WebGL shader');
  gl.shaderSource(shader, source);
  gl.compileShader(shader);
  if (!gl.getShaderParameter(shader, gl.COMPILE_STATUS)) {
    const log = gl.getShaderInfoLog(shader) ?? 'unknown shader error';
    gl.deleteShader(shader);
    throw new Error(`Shader compile failed: ${log}`);
  }
  return shader;
}

/**
 * Live preview and offline export use this one WebGL2 renderer and the canonical shader.
 * Frame timing is supplied by the caller; this class never reads performance.now().
 */
export class StudioRenderer {
  readonly canvas: HTMLCanvasElement;
  readonly gl: WebGL2RenderingContext;
  private program: WebGLProgram;
  private vao: WebGLVertexArrayObject;
  private uniforms = new Map<UniformName, WebGLUniformLocation | null>();

  private sourceTex: WebGLTexture;
  private heightTex: WebGLTexture;
  private normalTex: WebGLTexture;
  private pinTex: WebGLTexture;
  private cameraTex: WebGLTexture;
  private lyricsTex: WebGLTexture;
  private clipATex: WebGLTexture;
  private clipBTex: WebGLTexture;
  private overlayTex: WebGLTexture;
  private clipSources = new Map<string, ClipSource>();
  private uploadedClipA = '';
  private uploadedClipB = '';
  private overlayCanvas: HTMLCanvasElement;
  private overlayCtx: CanvasRenderingContext2D;
  private overlayKey = '';
  private hasOverlay = false;
  private targets: Array<{ fbo: WebGLFramebuffer; tex: WebGLTexture }> = [];
  private writeIndex = 0;

  private width = 1;
  private height = 1;
  private artworkAspect = 1;
  private cameraAspect = 4 / 3;
  private hasArtwork = false;
  private hasCamera = false;
  private hasLyrics = false;

  private lyricCanvas: HTMLCanvasElement;
  private lyricCtx: CanvasRenderingContext2D;
  private lyricKey = '';

  private disposed = false;

  constructor(canvas: HTMLCanvasElement) {
    this.canvas = canvas;
    this.lyricCanvas = document.createElement('canvas');
    const lctx = this.lyricCanvas.getContext('2d');
    if (!lctx) throw new Error('2D canvas is unavailable for lyric burn-in.');
    this.lyricCtx = lctx;
    this.overlayCanvas = document.createElement('canvas');
    const octx = this.overlayCanvas.getContext('2d');
    if (!octx) throw new Error('2D canvas is unavailable for overlays.');
    this.overlayCtx = octx;

    const gl = canvas.getContext('webgl2', {
      alpha: false,
      antialias: false,
      depth: false,
      stencil: false,
      preserveDrawingBuffer: true,
      powerPreference: 'high-performance',
    });
    if (!gl) throw new Error('WebGL2 is not available in this browser. Use a recent Chrome, Edge, or Android Chrome.');
    this.gl = gl;

    const vs = compileShader(gl, gl.VERTEX_SHADER, STUDIO_VERTEX_SHADER);
    const fs = compileShader(gl, gl.FRAGMENT_SHADER, STUDIO_FRAGMENT_SHADER);
    const program = gl.createProgram();
    if (!program) throw new Error('Could not allocate WebGL program');
    gl.attachShader(program, vs);
    gl.attachShader(program, fs);
    gl.linkProgram(program);
    gl.deleteShader(vs);
    gl.deleteShader(fs);
    if (!gl.getProgramParameter(program, gl.LINK_STATUS)) {
      const log = gl.getProgramInfoLog(program) ?? 'unknown link error';
      gl.deleteProgram(program);
      throw new Error(`Shader link failed: ${log}`);
    }
    this.program = program;
    for (const name of UNIFORM_NAMES) this.uniforms.set(name, gl.getUniformLocation(program, name));

    const vao = gl.createVertexArray();
    if (!vao) throw new Error('Could not allocate vertex array');
    this.vao = vao;
    gl.bindVertexArray(vao);
    const buffer = gl.createBuffer();
    gl.bindBuffer(gl.ARRAY_BUFFER, buffer);
    gl.bufferData(gl.ARRAY_BUFFER, new Float32Array([-1, -1, 1, -1, -1, 1, 1, 1]), gl.STATIC_DRAW);
    gl.enableVertexAttribArray(0);
    gl.vertexAttribPointer(0, 2, gl.FLOAT, false, 0, 0);
    gl.bindVertexArray(null);

    this.sourceTex = this.createTexture();
    this.heightTex = this.createTexture();
    this.normalTex = this.createTexture();
    this.pinTex = this.createTexture();
    this.cameraTex = this.createTexture();
    this.lyricsTex = this.createTexture();
    this.clipATex = this.createTexture();
    this.clipBTex = this.createTexture();
    this.overlayTex = this.createTexture();
    // Default 1x1 transparent/black textures keep sampler bindings complete before assets load.
    for (const tex of [this.cameraTex, this.lyricsTex, this.clipATex, this.clipBTex, this.overlayTex]) {
      gl.bindTexture(gl.TEXTURE_2D, tex);
      gl.texImage2D(gl.TEXTURE_2D, 0, gl.RGBA, 1, 1, 0, gl.RGBA, gl.UNSIGNED_BYTE, new Uint8Array([0, 0, 0, 0]));
    }
    for (const tex of [this.sourceTex, this.heightTex, this.normalTex, this.pinTex]) {
      gl.bindTexture(gl.TEXTURE_2D, tex);
      gl.texImage2D(gl.TEXTURE_2D, 0, gl.RGBA, 1, 1, 0, gl.RGBA, gl.UNSIGNED_BYTE, new Uint8Array([0, 0, 0, 255]));
    }

    gl.useProgram(program);
    gl.uniform1i(this.uniforms.get('uSource') ?? null, 0);
    gl.uniform1i(this.uniforms.get('uHeight') ?? null, 1);
    gl.uniform1i(this.uniforms.get('uNormal') ?? null, 2);
    gl.uniform1i(this.uniforms.get('uPinMask') ?? null, 3);
    gl.uniform1i(this.uniforms.get('uCamera') ?? null, 4);
    gl.uniform1i(this.uniforms.get('uLyrics') ?? null, 5);
    gl.uniform1i(this.uniforms.get('uPrev') ?? null, 6);
    gl.uniform1i(this.uniforms.get('uClipA') ?? null, 7);
    gl.uniform1i(this.uniforms.get('uClipB') ?? null, 8);
    gl.uniform1i(this.uniforms.get('uOverlay') ?? null, 9);
    gl.disable(gl.DEPTH_TEST);
    gl.disable(gl.BLEND);
    this.setSize(1280, 720);
  }

  private createTexture(): WebGLTexture {
    const gl = this.gl;
    const tex = gl.createTexture();
    if (!tex) throw new Error('Could not allocate WebGL texture');
    gl.bindTexture(gl.TEXTURE_2D, tex);
    gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MIN_FILTER, gl.LINEAR);
    gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MAG_FILTER, gl.LINEAR);
    gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_WRAP_S, gl.CLAMP_TO_EDGE);
    gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_WRAP_T, gl.CLAMP_TO_EDGE);
    return tex;
  }

  private uploadTexture(tex: WebGLTexture, source: TexImageSource, flipY = true): void {
    const gl = this.gl;
    gl.bindTexture(gl.TEXTURE_2D, tex);
    gl.pixelStorei(gl.UNPACK_FLIP_Y_WEBGL, flipY);
    gl.pixelStorei(gl.UNPACK_PREMULTIPLY_ALPHA_WEBGL, false);
    gl.texImage2D(gl.TEXTURE_2D, 0, gl.RGBA, gl.RGBA, gl.UNSIGNED_BYTE, source);
    gl.pixelStorei(gl.UNPACK_FLIP_Y_WEBGL, false);
  }

  private createTarget(width: number, height: number): { fbo: WebGLFramebuffer; tex: WebGLTexture } {
    const gl = this.gl;
    const tex = this.createTexture();
    gl.bindTexture(gl.TEXTURE_2D, tex);
    gl.texImage2D(gl.TEXTURE_2D, 0, gl.RGBA8, width, height, 0, gl.RGBA, gl.UNSIGNED_BYTE, null);
    const fbo = gl.createFramebuffer();
    if (!fbo) throw new Error('Could not allocate feedback framebuffer');
    gl.bindFramebuffer(gl.FRAMEBUFFER, fbo);
    gl.framebufferTexture2D(gl.FRAMEBUFFER, gl.COLOR_ATTACHMENT0, gl.TEXTURE_2D, tex, 0);
    const status = gl.checkFramebufferStatus(gl.FRAMEBUFFER);
    if (status !== gl.FRAMEBUFFER_COMPLETE) throw new Error(`Feedback framebuffer is incomplete (0x${status.toString(16)})`);
    gl.clearColor(0, 0, 0, 0);
    gl.clear(gl.COLOR_BUFFER_BIT);
    gl.bindFramebuffer(gl.FRAMEBUFFER, null);
    return { fbo, tex };
  }

  setSize(width: number, height: number): void {
    const w = Math.max(16, Math.floor(width));
    const h = Math.max(16, Math.floor(height));
    if (this.disposed) return;
    if (this.targets.length && w === this.width && h === this.height) return;
    this.width = w;
    this.height = h;
    this.canvas.width = w;
    this.canvas.height = h;
    this.lyricCanvas.width = w;
    this.lyricCanvas.height = h;
    this.lyricKey = '';
    this.overlayCanvas.width = w;
    this.overlayCanvas.height = h;
    this.overlayKey = '';
    const gl = this.gl;
    for (const target of this.targets) {
      gl.deleteFramebuffer(target.fbo);
      gl.deleteTexture(target.tex);
    }
    this.targets = [this.createTarget(w, h), this.createTarget(w, h)];
    this.writeIndex = 0;
    gl.viewport(0, 0, w, h);
  }

  /** Source artwork and derived maps are uploaded once. Source pixels are never written back. */
  setArtwork(art: RendererArtwork): void {
    this.uploadTexture(this.sourceTex, art.artwork);
    this.uploadTexture(this.heightTex, art.height);
    this.uploadTexture(this.normalTex, art.normal);
    this.uploadTexture(this.pinTex, art.pin);
    this.artworkAspect = art.artworkAspect;
    this.hasArtwork = true;
  }

  setCamera(source: TexImageSource | null, aspect = 4 / 3): void {
    if (!source) {
      this.hasCamera = false;
      return;
    }
    this.uploadTexture(this.cameraTex, source);
    this.cameraAspect = aspect;
    this.hasCamera = true;
  }

  /** Photo/video clip sources by assetRef, shared by preview and export. */
  setTimelineClips(sources: Map<string, ClipSource>): void {
    this.clipSources = sources;
    this.uploadedClipA = '';
    this.uploadedClipB = '';
  }

  hasCameraSource(): boolean {
    return this.hasCamera;
  }

  resetFeedback(): void {
    const gl = this.gl;
    for (const target of this.targets) {
      gl.bindFramebuffer(gl.FRAMEBUFFER, target.fbo);
      gl.viewport(0, 0, this.width, this.height);
      gl.clearColor(0, 0, 0, 0);
      gl.clear(gl.COLOR_BUFFER_BIT);
    }
    gl.bindFramebuffer(gl.FRAMEBUFFER, null);
    this.writeIndex = 0;
  }

  private vec4(name: UniformName, a: number, b: number, c: number, d = 0): void {
    const loc = this.uniforms.get(name);
    if (loc) this.gl.uniform4f(loc, a, b, c, d);
  }

  private float(name: UniformName, value: number): void {
    const loc = this.uniforms.get(name);
    if (loc) this.gl.uniform1f(loc, value);
  }

  private int(name: UniformName, value: number): void {
    const loc = this.uniforms.get(name);
    if (loc) this.gl.uniform1i(loc, value);
  }

  private syncLyricTexture(project: StudioProject, frame: AudioFeatureFrame, drive: number, exported: boolean): void {
    if (drive <= 0.0005) {
      this.hasLyrics = false;
      return;
    }
    const result = drawLyricOverlay(this.lyricCanvas, this.lyricCtx, project, frame, drive, exported);
    if (!result.hasContent) {
      this.hasLyrics = false;
      this.lyricKey = '';
      return;
    }
    this.hasLyrics = true;
    if (result.key !== this.lyricKey) {
      this.lyricKey = result.key;
      this.uploadTexture(this.lyricsTex, this.lyricCanvas);
    }
  }

  /**
   * Render one deterministic frame. frame.frameIndex selects the time, and every effect reads
   * only its resolved LayerModulation record. Feedback uses the previous ping-pong target.
   */
  renderFrame(frame: AudioFeatureFrame, project: StudioProject, options: RenderOptions = {}): void {
    if (this.disposed) return;
    const gl = this.gl;
    const exported = options.exported === true;
    if (options.updateCamera) this.setCamera(options.updateCamera.source, options.updateCamera.aspect);

    const mods = new Map<EffectKind, ResolvedModulation>();
    const defs = new Map<EffectKind, LayerDefinition>();
    for (const layer of project.layers) {
      defs.set(layer.kind, layer);
      mods.set(layer.kind, resolveLayerModulation(layer, frame, exported));
    }
    const def = (kind: EffectKind): LayerDefinition | undefined => defs.get(kind);
    const mod = (kind: EffectKind): ResolvedModulation => mods.get(kind) ?? resolveLayerModulation({
      layerId: kind, blendMode: 'NORMAL', bandSource: 'rms', intensity: 0, pinMaskId: 'none', flowSpeed: 0, seed: 0, exportVisible: false, enabled: false,
    }, frame, exported);
    const seedPin = (kind: EffectKind): [number, number, number, number] => {
      const m = mod(kind);
      return [m.drive, m.flowSpeed, m.seed, m.pinMaskCode];
    };
    // Camera and lyrics stay visible while their layer is active; audio drives their motion/pulse.
    const floor = (kind: EffectKind): number => {
      const m = mod(kind);
      const layer = def(kind);
      return m.active && layer && layer.intensity > 0.0005 ? Math.max(0.06, m.drive) : 0;
    };

    // Lyrics
    const lyricsDrive = floor('lyrics');
    this.syncLyricTexture(project, frame, lyricsDrive, exported);
    const lyricsLayer = def('lyrics');
    const lyricParams = lyricsLayer?.params ?? {};

    // Camera
    const cameraLayer = def('cameraWarp');
    const cameraDrive = floor('cameraWarp');
    const camParams = cameraLayer?.params ?? {};
    const camMode = cameraLayer ? (BLEND_MODE_CODES[cameraLayer.blendMode] ?? 0) : 0;
    const camFloor = this.hasCamera && cameraDrive > 0.0005 ? cameraDrive : 0;

    // Write target and previous texture for feedback.
    const write = this.targets[this.writeIndex];
    const prev = this.targets[1 - this.writeIndex];
    gl.bindFramebuffer(gl.FRAMEBUFFER, write.fbo);
    gl.viewport(0, 0, this.width, this.height);
    gl.useProgram(this.program);
    gl.bindVertexArray(this.vao);

    // Sampler units
    gl.activeTexture(gl.TEXTURE0);
    gl.bindTexture(gl.TEXTURE_2D, this.sourceTex);
    gl.activeTexture(gl.TEXTURE1);
    gl.bindTexture(gl.TEXTURE_2D, this.heightTex);
    gl.activeTexture(gl.TEXTURE2);
    gl.bindTexture(gl.TEXTURE_2D, this.normalTex);
    gl.activeTexture(gl.TEXTURE3);
    gl.bindTexture(gl.TEXTURE_2D, this.pinTex);
    gl.activeTexture(gl.TEXTURE4);
    gl.bindTexture(gl.TEXTURE_2D, this.cameraTex);
    gl.activeTexture(gl.TEXTURE5);
    gl.bindTexture(gl.TEXTURE_2D, this.lyricsTex);
    gl.activeTexture(gl.TEXTURE6);
    gl.bindTexture(gl.TEXTURE_2D, prev.tex);
    gl.activeTexture(gl.TEXTURE7);
    gl.bindTexture(gl.TEXTURE_2D, this.clipATex);
    gl.activeTexture(gl.TEXTURE8);
    gl.bindTexture(gl.TEXTURE_2D, this.clipBTex);
    gl.activeTexture(gl.TEXTURE9);
    gl.bindTexture(gl.TEXTURE_2D, this.overlayTex);

    const locRes = this.uniforms.get('uResolution');
    if (locRes) gl.uniform2f(locRes, this.width, this.height);
    this.float('uTime', frame.timeSec);
    this.float('uBeatPhase', frame.beatPhase);
    this.float('uSourceAspect', this.artworkAspect);
    this.float('uCameraAspect', this.cameraAspect);
    this.float('uFrameIndex', frame.frameIndex);
    this.float('uGlobalSeed', project.seed);
    this.int('uHasCamera', camFloor > 0.0005 ? 1 : 0);
    this.int('uHasLyrics', this.hasLyrics ? 1 : 0);
    this.int('uHasArtwork', this.hasArtwork ? 1 : 0);

    // Impasto
    this.vec4('uImpasto', ...seedPin('impasto'));
    const imp = def('impasto')?.params ?? {};
    this.vec4('uImpastoParams', numParam({ params: imp } as unknown as LayerDefinition, 'strength', 0.72), numParam({ params: imp } as unknown as LayerDefinition, 'lightAngle', 0.82), numParam({ params: imp } as unknown as LayerDefinition, 'ridge', 0.9), numParam({ params: imp } as unknown as LayerDefinition, 'displacement', 0.017));

    // Ripples
    this.vec4('uRipple', ...seedPin('ripples'));
    const rip = def('ripples')?.params ?? {};
    const asDef = (params: Record<string, unknown>) => ({ params } as unknown as LayerDefinition);
    this.vec4('uRippleParams', numParam(asDef(rip), 'frequency', 34), numParam(asDef(rip), 'amplitude', 0.021), numParam(asDef(rip), 'centerX', 0.5), numParam(asDef(rip), 'centerY', 0.52));
    this.vec4('uRippleExtra', numParam(asDef(rip), 'beatWarp', 0.55), 0, 0, 0);

    // Splat shockwaves
    this.vec4('uSplat', ...seedPin('splat'));
    const spl = def('splat')?.params ?? {};
    this.vec4('uSplatParams', numParam(asDef(spl), 'rings', 3), numParam(asDef(spl), 'width', 0.075), numParam(asDef(spl), 'amplitude', 0.028), numParam(asDef(spl), 'glow', 0.62));
    this.vec4('uSplatExtra', numParam(asDef(spl), 'frequency', 7.5), 0, 0, 0);

    // Particles
    this.vec4('uParticles', ...seedPin('particles'));
    const part = def('particles')?.params ?? {};
    this.vec4('uParticleParams', numParam(asDef(part), 'density', 26), numParam(asDef(part), 'speed', 0.55), numParam(asDef(part), 'size', 0.0036), numParam(asDef(part), 'edgeGate', 0.7));

    // Feedback
    this.vec4('uFeedback', ...seedPin('feedback'));
    const fb = def('feedback')?.params ?? {};
    this.vec4('uFeedbackParams', numParam(asDef(fb), 'zoom', 0.012), numParam(asDef(fb), 'swirl', 0.09), numParam(asDef(fb), 'decay', 0.8), numParam(asDef(fb), 'chroma', 0.1));

    // Camera warp and blend
    const camMod = seedPin('cameraWarp');
    camMod[0] = camFloor;
    this.vec4('uCameraMod', ...camMod);
    this.vec4('uCameraParams', camMode, numParam(asDef(camParams), 'warp', 0.02), numParam(asDef(camParams), 'opacity', 0.9), numParam(asDef(camParams), 'mirror', 1));

    // Lyrics overlay modulation
    const lyrMod = seedPin('lyrics');
    lyrMod[0] = lyricsDrive;
    this.vec4('uLyricsMod', ...lyrMod);
    this.vec4('uLyricParams', numParam(asDef(lyricParams), 'opacity', 0.96), numParam(asDef(lyricParams), 'highlight', 0.82), 0, 0);

    // Colour emission
    this.vec4('uEmission', ...seedPin('colorEmission'));
    const em = def('colorEmission')?.params ?? {};
    this.vec4('uEmissionParams', numParam(asDef(em), 'hueShift', 0.05), numParam(asDef(em), 'saturation', 1.08), numParam(asDef(em), 'contrast', 1.06), numParam(asDef(em), 'glow', 0.42));
    this.vec4('uEmissionTint', numParam(asDef(em), 'tintR', 1), numParam(asDef(em), 'tintG', 0.46), numParam(asDef(em), 'tintB', 0.24), 0);

    // ---- Timeline clips, stacked effects, liquid mirror ----
    const timeline = ensureTimeline(project.timeline, project.durationSec);
    const pair = activeClipsAt(timeline.clips, frame.timeSec);
    const srcA = pair.current ? this.clipSources.get(pair.current.assetRef) : undefined;
    const srcB = pair.next ? this.clipSources.get(pair.next.assetRef) : undefined;
    const uploadClip = (tex: WebGLTexture, clip: typeof pair.current, src: ClipSource | undefined, slot: 'A' | 'B') => {
      if (!clip || !src) return;
      const videoTime = src.isVideo && src.source instanceof HTMLVideoElement ? src.source.currentTime.toFixed(3) : '';
      const key = `${clip.assetRef}@${videoTime}`;
      if (slot === 'A' && key !== this.uploadedClipA) { this.uploadTexture(tex, src.source); this.uploadedClipA = key; }
      if (slot === 'B' && key !== this.uploadedClipB) { this.uploadTexture(tex, src.source); this.uploadedClipB = key; }
    };
    uploadClip(this.clipATex, pair.current, srcA, 'A');
    uploadClip(this.clipBTex, pair.next, srcB, 'B');
    this.vec4('uClipMix', srcA ? 1 : 0, srcB ? 1 : 0, TRANSITION_CODES[pair.transition], pair.progress);
    this.vec4('uClipParams', pair.current?.opacity ?? 1, pair.next?.opacity ?? 1, pair.current?.scale ?? 1, pair.next?.scale ?? 1);
    const locAspects = this.uniforms.get('uClipAspects');
    if (locAspects) gl.uniform2f(locAspects, srcA?.aspect ?? 1, srcB?.aspect ?? 1);
    this.vec4('uBands', frame.bass, frame.mids, frame.highs, frame.transient);
    const energy = options.energy ?? Math.min(1, frame.rms * 0.7 + frame.bass * 0.3);
    const fx = resolveTimelineEffects(timeline, frame.timeSec, frame, options.bpm ?? 120, energy);
    const v = fx.values; const b = fx.beat;
    this.vec4('uFxA', v.liquidMirror ?? 0, v.drizzle ?? 0, v.bubbles ?? 0, v.beatPulse ?? 0);
    this.vec4('uFxB', v.shake ?? 0, v.glitch ?? 0, v.filmGrain ?? 0, v.vignette ?? 0);
    this.vec4('uFxC', v.lightLeak ?? 0, v.sparkles ?? 0, v.kaleidoscope ?? 0, v.neonGlow ?? 0);
    this.vec4('uFxD', v.splatBurst ?? 0, v.blur ?? 0, v.sharpen ?? 0, 0);
    this.vec4('uGrades', v.gradeWarm ?? 0, v.gradeCold ?? 0, v.gradeNoir ?? 0, v.gradeVivid ?? 0);
    this.vec4('uFxBeat', b.liquidMirror ?? 0, b.drizzle ?? 0, b.bubbles ?? 0, b.beatPulse ?? 0);
    this.vec4('uFxBeatB', b.shake ?? 0, b.glitch ?? 0, b.splatBurst ?? 0, b.sparkles ?? 0);
    const overlayResult = drawOverlays(this.overlayCanvas, this.overlayCtx, timeline.overlays, frame.timeSec);
    this.hasOverlay = overlayResult.hasContent;
    if (this.hasOverlay && overlayResult.key !== this.overlayKey) {
      this.overlayKey = overlayResult.key;
      this.uploadTexture(this.overlayTex, this.overlayCanvas);
    }
    this.int('uHasOverlay', this.hasOverlay ? 1 : 0);

    gl.drawArrays(gl.TRIANGLE_STRIP, 0, 4);

    // Present the written target to the canvas (visible preview or CanvasSource capture).
    gl.bindFramebuffer(gl.READ_FRAMEBUFFER, write.fbo);
    gl.bindFramebuffer(gl.DRAW_FRAMEBUFFER, null);
    gl.blitFramebuffer(0, 0, this.width, this.height, 0, 0, this.width, this.height, gl.COLOR_BUFFER_BIT, gl.NEAREST);
    gl.bindFramebuffer(gl.FRAMEBUFFER, null);
    gl.flush();

    this.writeIndex = 1 - this.writeIndex;
  }

  /** Read the current presented frame (RGBA, bottom-up like glReadPixels on Android). */
  readPixels(): Uint8Array {
    const gl = this.gl;
    gl.bindFramebuffer(gl.FRAMEBUFFER, null);
    const pixels = new Uint8Array(this.width * this.height * 4);
    gl.readPixels(0, 0, this.width, this.height, gl.RGBA, gl.UNSIGNED_BYTE, pixels);
    return pixels;
  }

  readHistogram(bins = 32): FrameHistogram {
    return histogramFromRgba(this.readPixels(), bins);
  }

  dispose(): void {
    if (this.disposed) return;
    this.disposed = true;
    const gl = this.gl;
    for (const target of this.targets) {
      gl.deleteFramebuffer(target.fbo);
      gl.deleteTexture(target.tex);
    }
    for (const tex of [this.sourceTex, this.heightTex, this.normalTex, this.pinTex, this.cameraTex, this.lyricsTex, this.clipATex, this.clipBTex, this.overlayTex]) gl.deleteTexture(tex);
    gl.deleteProgram(this.program);
    gl.deleteVertexArray(this.vao);
  }
}
