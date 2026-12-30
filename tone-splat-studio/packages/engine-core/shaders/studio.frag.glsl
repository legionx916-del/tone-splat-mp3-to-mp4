#version 300 es
// Tone-Splat Studio canonical shader (GLSL ES 3.00).
// WebGL2 and Android GLES3 both compile this exact file. All timing comes from
// uTime / uBeatPhase, and all effect strength comes from resolved LayerModulation records.
precision highp float;

uniform sampler2D uSource;
uniform sampler2D uHeight;
uniform sampler2D uNormal;
uniform sampler2D uPinMask;
uniform sampler2D uCamera;
uniform sampler2D uLyrics;
uniform sampler2D uPrev;
uniform sampler2D uClipA;
uniform sampler2D uClipB;
uniform sampler2D uOverlay;

uniform vec2 uResolution;
uniform float uTime;
uniform float uBeatPhase;
uniform float uSourceAspect;
uniform float uCameraAspect;
uniform float uFrameIndex;
uniform float uGlobalSeed;
uniform int uHasCamera;
uniform int uHasLyrics;
uniform int uHasArtwork;

// x=drive, y=flowSpeed, z=seed, w=pinMaskId for each effect.
uniform vec4 uImpasto;
uniform vec4 uImpastoParams;  // strength, lightAngle, ridge, displacement
uniform vec4 uRipple;
uniform vec4 uRippleParams;   // frequency, amplitude, centerX, centerY
uniform vec4 uRippleExtra;    // beatWarp, 0, 0, 0
uniform vec4 uSplat;
uniform vec4 uSplatParams;    // rings, width, amplitude, glow
uniform vec4 uSplatExtra;     // frequency, 0, 0, 0
uniform vec4 uParticles;
uniform vec4 uParticleParams; // density, speed, size, edgeGate
uniform vec4 uFeedback;
uniform vec4 uFeedbackParams; // zoom, swirl, decay, chroma
uniform vec4 uCameraMod;      // drive(or active floor), flow, seed, pin
uniform vec4 uCameraParams;   // blendModeCode, warp, opacity, mirror
uniform vec4 uLyricsMod;      // drive(or active floor), flow, seed, pin
uniform vec4 uLyricParams;    // opacity, highlight, 0, 0
uniform vec4 uEmission;
uniform vec4 uEmissionParams; // hueShift, saturation, contrast, glow
uniform vec4 uEmissionTint;   // rgb tint, a = 0
// Timeline: photo/video clips, stacked beat effects, liquid mirror.
uniform vec4 uClipMix;    // hasA, hasB, transitionCode, progress
uniform vec4 uClipParams; // opacityA, opacityB, scaleA, scaleB
uniform vec2 uClipAspects;
uniform vec4 uBands;      // bass, mids, highs, transient (same analysis preview + export)
uniform vec4 uFxA;        // liquidMirror, drizzle, bubbles, beatPulse
uniform vec4 uFxB;        // shake, glitch, filmGrain, vignette
uniform vec4 uFxC;        // lightLeak, sparkles, kaleidoscope, neonGlow
uniform vec4 uFxD;        // splatBurst, blur, sharpen, 0
uniform vec4 uGrades;     // warm, cold, noir, vivid
uniform vec4 uFxBeat;     // beat envelopes: liquid, drizzle, bubbles, pulse
uniform vec4 uFxBeatB;    // beat envelopes: shake, glitch, splatBurst, sparkles
uniform int uHasOverlay;

out vec4 outColor;
const float PI = 3.141592653589793;
const float TAU = 6.283185307179586;

float hash11(float p) {
  p = fract(p * 0.1031);
  p *= p + 33.33;
  p *= p + p;
  return fract(p);
}

float hash21(vec2 p) {
  vec3 p3 = fract(vec3(p.xyx) * 0.1031);
  p3 += dot(p3, p3.yzx + 33.33);
  return fract((p3.x + p3.y) * p3.z);
}

vec2 hash22(vec2 p) {
  vec3 p3 = fract(vec3(p.xyx) * vec3(0.1031, 0.1030, 0.0973));
  p3 += dot(p3, p3.yzx + 33.33);
  return fract((p3.xx + p3.yz) * p3.zy);
}

vec2 coverUV(vec2 uv, float texAspect, float screenAspect) {
  vec2 p = uv - 0.5;
  // Cover: when the screen is wider than the texture, visible image UVs span
  // only the central 1/ratio of the texture height (and the mirror case for x).
  float ratio = screenAspect / max(texAspect, 0.0001);
  if (ratio > 1.0) {
    p.y /= ratio;
  } else {
    p.x *= ratio;
  }
  return p + 0.5;
}

float pinAt(vec2 baseUV, int id) {
  if (id == 0) return 0.0;
  vec4 m = texture(uPinMask, clamp(baseUV, 0.0, 1.0));
  if (id == 1) return m.r;
  if (id == 2) return m.g;
  if (id == 3) return m.a;
  return m.b;
}

vec3 hueRotate(vec3 color, float angle) {
  vec3 k = vec3(0.57735027);
  float c = cos(angle);
  float s = sin(angle);
  return color * c + cross(k, color) * s + k * dot(k, color) * (1.0 - c);
}


float liquidHeight(vec2 p, float time) {
  // Bass waves roll, mids flow sideways, highs add fine shimmer ripples.
  float h = 0.0;
  h += sin(p.x * 9.0 + time * (1.2 + uBands.y * 2.0)) * (0.35 + uBands.x * 0.9);
  h += sin(p.y * 12.0 - time * (1.6 + uBands.y * 2.6) + p.x * 4.0) * (0.3 + uBands.x * 0.7);
  h += sin((p.x + p.y) * 22.0 + time * (2.4 + uBands.z * 4.0)) * (0.12 + uBands.z * 0.35);
  float rr = length(p - 0.5);
  h += sin(rr * 46.0 - time * 7.0) * exp(-rr * 2.6) * (uBands.w * 1.4 + uFxBeat.x * 0.5);
  return h;
}

vec3 clipSample(sampler2D tex, vec2 uv, float texAspect, float aspect, float scale, vec2 refr) {
  vec2 cuv = (uv - 0.5) / max(scale, 0.05) + 0.5;
  return texture(tex, clamp(coverUV(cuv, texAspect, aspect) + refr, 0.001, 0.999)).rgb;
}

float drizzleLayer(vec2 uv, float scale, float speed, float density, float time) {
  vec2 st = vec2(uv.x * scale * 1.6, uv.y * scale * 0.22);
  vec2 cell = floor(st);
  float rnd = hash21(cell);
  if (rnd > density) return 0.0;
  vec2 cellUv = fract(st);
  float fall = fract(cellUv.y + time * speed * (0.7 + rnd) + rnd * 7.0);
  float xDist = abs(cellUv.x - 0.5 + (rnd - 0.5) * 0.35 + uv.y * 0.06);
  float streak = smoothstep(0.045, 0.0, xDist);
  float head = smoothstep(0.0, 0.05, fall) * smoothstep(0.42, 0.0, fall);
  return streak * head;
}

void main() {
  vec2 uv = gl_FragCoord.xy / uResolution;
  float aspect = uResolution.x / max(uResolution.y, 1.0);
  // Kaleidoscope mirror-fold, beat pulse zoom, shake, glitch slice offset.
  if (uFxC.z > 0.001) {
    vec2 kp = uv - 0.5;
    float ka = atan(kp.y, kp.x);
    float kr = length(kp);
    float seg = TAU / 6.0;
    ka = abs(mod(ka, seg) - seg * 0.5);
    vec2 folded = vec2(cos(ka), sin(ka)) * kr + 0.5;
    uv = mix(uv, folded, clamp(uFxC.z, 0.0, 1.0));
  }
  float pulseZoom = 1.0 - uFxA.w * (0.02 + 0.09 * uFxBeat.w);
  uv = (uv - 0.5) * pulseZoom + 0.5;
  if (uFxB.x > 0.001) {
    float sh = uFxB.x * (0.002 + 0.014 * uFxBeatB.x);
    uv += vec2(hash11(uFrameIndex * 1.37) - 0.5, hash11(uFrameIndex * 2.91 + 4.0) - 0.5) * sh;
  }
  if (uFxB.y > 0.001) {
    float row = floor(uv.y * 28.0);
    float slice = step(1.0 - uFxB.y * (0.12 + 0.5 * uFxBeatB.y), hash11(row + floor(uFrameIndex * 0.5) * 7.0));
    uv.x += slice * (hash11(row * 3.1 + uFrameIndex) - 0.5) * 0.09 * uFxB.y;
  }
  float minDim = min(uResolution.x, uResolution.y);
  vec2 baseUV = clamp(coverUV(uv, uSourceAspect, aspect), 0.001, 0.999);
  float time = uTime;

  // ---- Radial ripples (LayerModulation: ripples) ----
  vec2 rc = uRippleParams.zw;
  vec2 rv = vec2((uv.x - rc.x) * aspect, uv.y - rc.y);
  float r = length(rv);
  vec2 rdir = rv / max(r, 1e-4);
  float rippleGate = smoothstep(0.0, 0.015, uRipple.x);
  float ripplePin = pinAt(baseUV, int(uRipple.w + 0.5));
  float ripplePhase = r * uRippleParams.x - time * uRipple.y * 2.4 - uRipple.x * 3.0
    - uBeatPhase * TAU * uRippleExtra.x * (0.35 + uRipple.x) + uRipple.z * 1.7;
  float rippleWave = sin(ripplePhase);
  float rippleEnv = exp(-r * 0.85) * (0.65 + 0.35 * smoothstep(0.0, 0.18, r));
  float rippleAmp = uRippleParams.y * (0.25 + uRipple.x * 1.05) * rippleEnv * rippleGate * (1.0 - ripplePin * 0.9);
  vec2 disp = vec2(rdir.x / aspect, rdir.y) * (rippleWave * rippleAmp
    + 0.0032 * (0.4 + uRipple.x) * rippleGate * (1.0 - ripplePin * 0.85));
  float rippleGlow = pow(max(0.0, 0.5 + 0.5 * rippleWave), 6.0) * (0.25 + uRipple.x * 0.9) * rippleEnv * rippleGate;

  // ---- Tone-splat shockwaves (LayerModulation: splat) ----
  float splatGate = smoothstep(0.0, 0.012, uSplat.x);
  float splatPin = pinAt(baseUV, int(uSplat.w + 0.5));
  float ringCoord = fract(r * uSplatExtra.x * max(1.0, uSplatParams.x) - time * uSplat.y * 0.95 - uSplat.x * 1.6 + uSplat.z * 0.37);
  float ringW = max(0.02, uSplatParams.y);
  float ringCore = exp(-pow((ringCoord - 0.5) / ringW, 2.0) * 3.0);
  float ringTail = exp(-pow((fract(ringCoord + ringW * 1.8) - 0.5) / (ringW * 1.9), 2.0) * 2.0) * 0.35;
  float ringShape = (ringCore + ringTail * smoothstep(0.0, 0.03, 0.5 - ringCoord)) * splatGate * (0.3 + uSplat.x * 0.9) * exp(-r * 0.75);
  disp += vec2(rdir.x / aspect, rdir.y) * uSplatParams.z * ringCore * splatGate * (0.45 + uSplat.x) * (1.0 - splatPin * 0.9);
  float splatGlow = ringCore * uSplatParams.w * (0.35 + uSplat.x) * splatGate * exp(-r * 0.9);

  // ---- Impasto normal + displacement (LayerModulation: impasto) ----
  float impGate = smoothstep(0.0, 0.015, uImpasto.x);
  float impPin = pinAt(baseUV, int(uImpasto.w + 0.5));
  vec2 nUV = clamp(baseUV + disp * 0.5, 0.001, 0.999);
  vec4 nSample = texture(uNormal, nUV);
  vec3 n = normalize(vec3((nSample.rg - 0.5) * 2.0 * max(0.2, uImpastoParams.z), 1.0));
  float lightAngle = uImpastoParams.y + time * uImpasto.y * 0.16;
  vec3 lightDir = normalize(vec3(cos(lightAngle) * 0.62, sin(lightAngle) * 0.62, 0.58));
  vec3 halfDir = normalize(lightDir + vec3(0.0, 0.0, 1.0));
  float diffuse = max(dot(n, lightDir), 0.0);
  float specular = pow(max(dot(n, halfDir), 0.0), 46.0);
  // Only move pixels by the height normal. The centre/focal/edge pins stay locked.
  disp += n.xy * uImpastoParams.w * (0.35 + uImpasto.x * 1.5) * impGate * (1.0 - impPin * 0.9);

  // ---- Edge-gated particles (LayerModulation: particles) ----
  float particleGate = smoothstep(0.0, 0.01, uParticles.x);
  float particlePin = pinAt(baseUV, int(uParticles.w + 0.5));
  vec3 particleColor = vec3(0.0);
  if (particleGate > 0.0001) {
    vec2 p = vec2(uv.x * aspect, uv.y);
    float density = clamp(uParticleParams.x, 6.0, 64.0);
    for (int layer = 0; layer < 3; layer++) {
      float fl = float(layer);
      float dens = density * (1.0 + fl * 0.32);
      vec2 g = vec2(dens * aspect, dens);
      vec2 cell = floor(p * g);
      vec2 cellUV = (cell + 0.5) / g;
      vec2 jitter = hash22(cell + vec2(uParticles.z * 0.13 + fl * 7.1, fl * 3.7)) - 0.5;
      vec2 spawn = cellUV + jitter / g;
      vec2 radial = normalize(cellUV - vec2(0.5 * aspect, 0.5) + vec2(1e-4, 1e-4));
      float lifeSpeed = (0.07 + uParticles.y * 0.14) * (0.55 + uParticleParams.y * 0.7) * (1.0 + fl * 0.25);
      float life = fract(hash21(cell * 1.71 + vec2(uParticles.z * 0.07, fl + 1.3)) + time * lifeSpeed);
      vec2 pos = spawn + radial * life * (0.035 + 0.02 * fl) * (0.5 + uParticleParams.y)
        + vec2(-radial.y, radial.x) * sin(life * PI * 2.0 + fl) * 0.004;
      float dist = length(p - pos);
      float size = max(0.0008, uParticleParams.z) * (0.5 + 0.9 * hash21(cell + vec2(fl * 9.1, 2.3))) * (1.0 - life * 0.55);
      float core = smoothstep(size, 0.0, dist);
      float halo = exp(-dist / (size * 3.5)) * 0.35;
      vec2 spawnUV = clamp(vec2(spawn.x / aspect, spawn.y), 0.001, 0.999);
      float edgeHere = texture(uPinMask, spawnUV).r;
      float edgeGate = mix(1.0, smoothstep(0.18, 0.58, edgeHere) + 0.1, clamp(uParticleParams.w, 0.0, 1.0));
      float fade = smoothstep(0.0, 0.08, life) * (1.0 - smoothstep(0.72, 1.0, life));
      float strength = particleGate * (0.25 + uParticles.x * 1.3) * edgeGate * fade * (1.0 - particlePin * 0.35);
      vec3 tint = mix(vec3(1.0, 0.52, 0.24), vec3(1.0, 0.9, 0.72), hash21(cell + fl * 5.3));
      particleColor += tint * (core + halo) * strength / float(layer + 1);
    }
  }

  // ---- Liquid mirror: music moves the surface (bass waves, mids flow, highs shimmer) ----
  vec2 liquidGrad = vec2(0.0);
  float liquidH = 0.0;
  if (uFxA.x > 0.001) {
    vec2 lp = vec2(uv.x * aspect, uv.y);
    float e = 0.012;
    liquidH = liquidHeight(lp, time);
    liquidGrad = vec2(liquidHeight(lp + vec2(e, 0.0), time) - liquidH,
                      liquidHeight(lp + vec2(0.0, e), time) - liquidH) / e;
    float liquidAmp = uFxA.x * (0.0016 + 0.005 * uBands.x + 0.0035 * uBands.w + 0.002 * uFxBeat.x);
    disp += liquidGrad * liquidAmp * 0.14;
  }

  // ---- Base artwork sample (read-only source texture) ----
  vec2 finalUV = clamp(baseUV + disp, 0.001, 0.999);
  vec3 col = uHasArtwork == 1 ? texture(uSource, finalUV).rgb : vec3(0.0);

  // Directional raking light and specular paint glints from the derived normal/height maps.
  if (impGate > 0.0001) {
    vec4 nDisp = texture(uNormal, finalUV);
    vec3 nd = normalize(vec3((nDisp.rg - 0.5) * 2.0 * max(0.2, uImpastoParams.z), 1.0));
    float d2 = max(dot(nd, lightDir), 0.0);
    float s2 = pow(max(dot(nd, halfDir), 0.0), 40.0);
    float hC = texture(uHeight, finalUV).r;
    float hL = texture(uHeight, clamp(finalUV + vec2(cos(lightAngle), sin(lightAngle)) * 0.007, 0.0, 1.0)).r;
    float hR = texture(uHeight, clamp(finalUV - vec2(cos(lightAngle), sin(lightAngle)) * 0.007, 0.0, 1.0)).r;
    float slope = hC - hL;
    float cavity = max(0.0, (hL + hR) * 0.5 - hC);
    col *= 1.0 + ((d2 - 0.58) * 0.42 - cavity * 0.9) * uImpastoParams.x * (0.45 + uImpasto.x) * impGate;
    float reliefLight = (slope * 2.4 + s2 * 1.1 * max(0.2, uImpastoParams.z)) * uImpastoParams.x * (0.45 + uImpasto.x * 1.15) * impGate;
    col += reliefLight * vec3(1.0, 0.8, 0.6) * 0.6;
  }

  // Radial ripple light and shockwave ribbons.
  col += vec3(1.0, 0.5, 0.26) * rippleGlow * 0.32;
  col += vec3(1.0, 0.66, 0.34) * splatGlow * 0.55;
  col += vec3(1.0, 0.88, 0.7) * pow(max(ringCore, 0.0), 3.0) * splatGate * (0.2 + uSplat.x * 0.6) * 0.22 * exp(-r * 1.1);
  col += particleColor;

  // ---- Feedback trails from the previous ping-pong frame (LayerModulation: feedback) ----
  float feedbackGate = smoothstep(0.0, 0.02, uFeedback.x);
  if (feedbackGate > 0.0001) {
    vec2 fc = uv - 0.5;
    float swirl = uFeedback.y * time * 0.07 + uFeedback.x * 0.3 + uFeedback.z * 0.11;
    float cs = cos(swirl);
    float sn = sin(swirl);
    float zoom = 1.0 - uFeedbackParams.x * (0.45 + uFeedback.y) - uFeedback.x * 0.006;
    vec2 trailUV = clamp(mat2(cs, -sn, sn, cs) * fc * zoom + 0.5, 0.001, 0.999);
    float chroma = uFeedbackParams.w * 0.006;
    vec3 trail = vec3(
      texture(uPrev, clamp(trailUV + vec2(chroma, 0.0), 0.001, 0.999)).r,
      texture(uPrev, trailUV).g,
      texture(uPrev, clamp(trailUV - vec2(chroma, 0.0), 0.001, 0.999)).b
    );
    float trailAmt = uFeedbackParams.z * (0.25 + uFeedback.x * 0.85) * feedbackGate;
    col += trail * trailAmt * 0.62;
    col = max(col, trail * 0.2 * trailAmt);
  }

  // ---- Live camera / snapshot compositing (LayerModulation: cameraWarp) ----
  if (uHasCamera == 1 && uCameraMod.x > 0.0005) {
    vec2 cuv = uv;
    if (uCameraParams.w > 0.5) cuv.x = 1.0 - cuv.x;
    vec2 camUV = coverUV(cuv, uCameraAspect, aspect);
    float camPin = pinAt(baseUV, int(uCameraMod.w + 0.5));
    vec2 cvec = camUV - 0.5;
    float cr = length(cvec);
    vec2 cdir = cvec / max(cr, 1e-4);
    float camWarpPhase = cr * 26.0 - time * uCameraMod.y * 2.2 - uCameraMod.x * 2.0 + uCameraMod.z;
    float camWarpAmt = uCameraParams.y * (0.35 + uCameraMod.x * 1.2) * (1.0 - camPin * 0.85);
    camUV += cdir * sin(camWarpPhase) * camWarpAmt;
    vec4 cam = texture(uCamera, clamp(camUV, 0.001, 0.999));
    float camOpacity = clamp(uCameraParams.z, 0.0, 1.0) * smoothstep(0.0, 0.02, uCameraMod.x);
    int camMode = int(uCameraParams.x + 0.5);
    if (camMode == 0) {
      col = mix(col, cam.rgb, cam.a * camOpacity);
    } else if (camMode == 1) {
      col += cam.rgb * cam.a * camOpacity * 0.88;
    } else if (camMode == 2) {
      vec3 c3 = cam.rgb * (cam.a * camOpacity);
      col = 1.0 - (1.0 - clamp(col, 0.0, 1.0)) * (1.0 - clamp(c3, 0.0, 1.0));
    } else {
      float mask = smoothstep(0.08, 0.72, cam.a) * camOpacity * (0.45 + 0.55 * smoothstep(0.05, 0.5, cam.a));
      col = mix(col, cam.rgb, clamp(mask, 0.0, 1.0));
    }
  }


  // ---- Timeline photo/video clips (mixed image, video, camera takes) ----
  if (uClipMix.x > 0.5 || uClipMix.y > 0.5) {
    vec2 refr = disp * 0.7;
    vec3 colA = uClipMix.x > 0.5 ? clipSample(uClipA, uv, uClipAspects.x, aspect, uClipParams.z, refr) : col;
    float opA = uClipMix.x > 0.5 ? clamp(uClipParams.x, 0.0, 1.0) : 0.0;
    vec3 clipCol = mix(col, colA, opA);
    if (uClipMix.y > 0.5) {
      int tCode = int(uClipMix.z + 0.5);
      float prog = clamp(uClipMix.w, 0.0, 1.0);
      vec2 uvB = uv;
      float scaleB = uClipParams.w;
      float mask = prog;
      if (tCode == 2) { uvB.x += (1.0 - prog) * 0.85; mask = smoothstep(0.0, 0.25, prog + uv.x * 0.0) * step(uv.x, prog * 1.15); }
      if (tCode == 3) { scaleB *= mix(1.35, 1.0, prog); mask = prog; }
      if (tCode == 4) {
        float n = hash21(floor(uv * vec2(26.0 * aspect, 26.0)));
        float splatR = length((uv - 0.5) * vec2(aspect, 1.0));
        mask = smoothstep(prog * 1.25, prog * 1.25 - 0.22, splatR + (n - 0.5) * 0.34);
      }
      vec3 colB = clipSample(uClipB, uvB, uClipAspects.y, aspect, scaleB, refr);
      clipCol = mix(clipCol, colB, clamp(mask, 0.0, 1.0) * clamp(uClipParams.y, 0.0, 1.0));
    }
    col = clipCol;
    // Liquid specular shimmer over the photo surface, highs sparkle.
    if (uFxA.x > 0.001) {
      float spec = pow(clamp(0.5 + liquidGrad.x * 0.16 + liquidGrad.y * 0.1, 0.0, 1.0), 7.0);
      col += vec3(0.75, 0.88, 1.0) * spec * uFxA.x * (0.05 + 0.22 * uBands.z + 0.12 * uFxBeat.x);
    }
  } else if (uFxA.x > 0.001) {
    float spec = pow(clamp(0.5 + liquidGrad.x * 0.16 + liquidGrad.y * 0.1, 0.0, 1.0), 7.0);
    col += vec3(0.75, 0.88, 1.0) * spec * uFxA.x * (0.04 + 0.18 * uBands.z + 0.1 * uFxBeat.x);
  }

  // ---- Drizzle rain: streak layers + sliding drops, surging on the beat ----
  if (uFxA.y > 0.001) {
    float surge = 0.55 + 0.9 * uFxBeat.y + 0.5 * uBands.w;
    float rain = 0.0;
    rain += drizzleLayer(uv, 64.0, 1.5 * surge, 0.42, time) * 0.3;
    rain += drizzleLayer(uv + 0.13, 42.0, 2.2 * surge, 0.5, time) * 0.5;
    rain += drizzleLayer(uv + 0.31, 26.0, 3.1 * surge, 0.4, time) * 0.75;
    vec2 dropGrid = vec2(uv.x * aspect, uv.y) * 14.0;
    vec2 dropCell = floor(dropGrid);
    vec2 dropJitter = hash22(dropCell + 3.7);
    float slide = fract(time * (0.05 + 0.12 * surge) * (0.5 + dropJitter.y) + dropJitter.x * 9.0);
    vec2 dropPos = (dropCell + vec2(0.25 + dropJitter.x * 0.5, 1.0 - slide)) / 14.0;
    float dropDist = length(vec2(uv.x * aspect, uv.y) - dropPos);
    float drop = smoothstep(0.016, 0.004, dropDist) * step(0.45, dropJitter.y);
    col += vec3(0.72, 0.84, 1.0) * clamp(rain, 0.0, 1.0) * uFxA.y * 0.5;
    col += vec3(0.85, 0.93, 1.0) * drop * uFxA.y * (0.35 + 0.4 * uFxBeat.y);
  }

  // ---- Bubbles: rise, wobble, swell/pop on the bass, fresnel thin-film rim ----
  if (uFxA.z > 0.001) {
    vec2 bp = vec2(uv.x * aspect, uv.y);
    vec3 bubbleCol = vec3(0.0);
    for (int i = 0; i < 22; i++) {
      float fi = float(i);
      float h1 = hash11(fi * 12.9 + 1.0);
      float h2 = hash11(fi * 78.2 + 4.0);
      float h3 = hash11(fi * 37.7 + 9.0);
      float rise = fract(time * (0.03 + 0.05 * h3) * (1.0 + 0.8 * uBands.y) + h2 * 11.0);
      float pop = smoothstep(0.0, 0.08, rise) * (1.0 - smoothstep(0.9, 0.98, rise));
      vec2 centre = vec2((h1 + 0.03 * sin(time * (1.4 + h3) + fi * 2.1)) * aspect, rise * 1.16 - 0.08);
      float radius = (0.014 + 0.045 * h3) * (1.0 + 0.55 * uBands.x + 0.4 * uFxBeat.z) * pop;
      float d = length(bp - centre);
      if (d < radius && radius > 0.001) {
        float ndv = sqrt(max(0.0, 1.0 - (d / radius) * (d / radius)));
        float fresnel = pow(1.0 - ndv, 2.4);
        vec3 film = 0.5 + 0.5 * cos(TAU * (fresnel * 1.6 + time * 0.05 + vec3(0.0, 0.33, 0.67)));
        float rim = smoothstep(radius, radius * 0.82, d) * smoothstep(radius * 0.45, radius, d);
        float shine = smoothstep(radius * 0.34, 0.0, length(bp - centre - vec2(-0.34, 0.36) * radius));
        bubbleCol += (film * (fresnel * 0.85 + rim * 0.5) + vec3(1.0) * shine * 0.8) * pop;
      }
    }
    col += bubbleCol * uFxA.z * 0.75;
  }

  // ---- Sparkles, light leak, neon edges, splat burst ----
  if (uFxC.y > 0.001) {
    vec2 sp = vec2(uv.x * aspect, uv.y) * 34.0;
    vec2 cell = floor(sp);
    vec2 jitter = hash22(cell + 8.1);
    float twinkle = pow(0.5 + 0.5 * sin(time * (2.0 + jitter.x * 4.0) + jitter.y * TAU), 6.0);
    float star = smoothstep(0.09, 0.0, length(fract(sp) - jitter)) * twinkle;
    col += vec3(1.0, 0.92, 0.75) * star * uFxC.y * (0.5 + 0.9 * uFxBeatB.w + 0.6 * uBands.z);
  }
  if (uFxC.x > 0.001) {
    vec2 leakPos = vec2(0.85 + 0.18 * sin(time * 0.23), 0.9);
    float leak = exp(-length((uv - leakPos) * vec2(aspect, 1.0)) * 2.4);
    col += vec3(1.0, 0.52, 0.24) * leak * uFxC.x * (0.35 + 0.3 * uBands.y);
  }
  if (uFxC.w > 0.001) {
    float e0 = texture(uPinMask, clamp(baseUV, 0.0, 1.0)).r;
    float ex = texture(uPinMask, clamp(baseUV + vec2(0.004, 0.0), 0.0, 1.0)).r;
    float ey = texture(uPinMask, clamp(baseUV + vec2(0.0, 0.004), 0.0, 1.0)).r;
    float edge = clamp((abs(ex - e0) + abs(ey - e0)) * 7.0 + e0 * 0.35, 0.0, 1.0);
    vec3 neon = mix(vec3(0.15, 0.9, 1.0), vec3(1.0, 0.25, 0.75), 0.5 + 0.5 * sin(time * 0.7 + uv.y * 4.0));
    col += neon * edge * uFxC.w * (0.35 + 0.55 * uBands.z);
  }
  if (uFxD.x > 0.001) {
    vec2 gp = vec2(uv.x * aspect, uv.y) * 9.0;
    vec2 cell = floor(gp);
    float burst = uFxBeatB.z;
    float dots = 0.0;
    for (int i = 0; i < 4; i++) {
      vec2 jitter = hash22(cell + float(i) * 13.7);
      float rr = length(fract(gp) - jitter);
      dots += smoothstep(0.16 + 0.2 * burst, 0.02, rr) * step(0.55, jitter.x);
    }
    col = mix(col, vec3(1.0, 0.42, 0.18), clamp(dots, 0.0, 1.0) * uFxD.x * burst * 0.75);
  }

  // ---- Blur / sharpen from source neighbours ----
  if (uFxD.y > 0.001 || uFxD.z > 0.001) {
    vec2 px = vec2(1.5 / uResolution.x, 1.5 / uResolution.y);
    vec3 avg = (texture(uSource, clamp(finalUV + vec2(px.x, 0.0), 0.0, 1.0)).rgb
      + texture(uSource, clamp(finalUV - vec2(px.x, 0.0), 0.0, 1.0)).rgb
      + texture(uSource, clamp(finalUV + vec2(0.0, px.y), 0.0, 1.0)).rgb
      + texture(uSource, clamp(finalUV - vec2(0.0, px.y), 0.0, 1.0)).rgb) * 0.25;
    col = mix(col, avg, clamp(uFxD.y, 0.0, 1.0) * 0.65);
    col += (col - avg) * clamp(uFxD.z, 0.0, 1.0) * 1.4;
  }

  // ---- Glitch RGB split ----
  if (uFxB.y > 0.001) {
    float split = 0.004 * uFxB.y * (0.4 + uFxBeatB.y);
    col.r = mix(col.r, texture(uSource, clamp(finalUV + vec2(split, 0.0), 0.0, 1.0)).r, 0.65);
    col.b = mix(col.b, texture(uSource, clamp(finalUV - vec2(split, 0.0), 0.0, 1.0)).b, 0.65);
  }

  // ---- Colour grades ----
  float lumG = dot(col, vec3(0.2126, 0.7152, 0.0722));
  col = mix(col, col * vec3(1.14, 1.0, 0.82) + vec3(0.03, 0.01, 0.0), clamp(uGrades.x, 0.0, 1.0));
  col = mix(col, col * vec3(0.84, 0.96, 1.16) + vec3(0.0, 0.01, 0.04), clamp(uGrades.y, 0.0, 1.0));
  col = mix(col, vec3((lumG - 0.5) * 1.25 + 0.5), clamp(uGrades.z, 0.0, 1.0));
  col = mix(col, mix(vec3(lumG), col, 1.55), clamp(uGrades.w, 0.0, 1.0));

  // ---- Colour emission and grade (LayerModulation: colorEmission) ----
  float emissionGate = smoothstep(0.0, 0.015, uEmission.x);
  float gradeMix = emissionGate * clamp(0.45 + uEmission.x, 0.0, 1.0);
  float lumBefore = dot(col, vec3(0.2126, 0.7152, 0.0722));
  col = mix(vec3(lumBefore), col, mix(1.0, uEmissionParams.y, gradeMix));
  col = (col - 0.5) * mix(1.0, uEmissionParams.z, gradeMix) + 0.5;
  float hueAngle = (uEmissionParams.x * (0.7 + 0.3 * sin(time * uEmission.y * 1.4 + uEmission.z * 2.3)) + uEmission.x * 0.22) * TAU;
  if (abs(uEmissionParams.x) > 0.0005) {
    vec3 rotated = hueRotate(col, hueAngle);
    col = mix(col, rotated, gradeMix);
  }
  float emissionPulse = 0.62 + 0.38 * sin((uv.x + uv.y) * 3.4 + time * uEmission.y * 1.3 + uEmission.z * 1.9);
  col += uEmissionTint.rgb * uEmissionParams.w * emissionPulse * (0.16 + uEmission.x * 0.9) * emissionGate * (0.35 + lumBefore);

  // ---- Burned-in word-level lyric texture (LayerModulation: lyrics) ----
  if (uHasLyrics == 1 && uLyricsMod.x > 0.0005) {
    vec4 ly = texture(uLyrics, uv);
    float lyricGate = smoothstep(0.0, 0.02, uLyricsMod.x);
    float lyricOpacity = clamp(uLyricParams.x, 0.0, 1.0) * lyricGate;
    float lyricGlow = clamp(uLyricParams.y, 0.0, 1.0) * (0.3 + uLyricsMod.x * 0.9) * lyricGate;
    col += ly.rgb * ly.a * lyricGlow * 0.28;
    col = mix(col, ly.rgb, clamp(ly.a * lyricOpacity, 0.0, 1.0));
  }

  // ---- Text / sticker overlays ----
  if (uHasOverlay == 1) {
    vec4 ov = texture(uOverlay, uv);
    col = mix(col, ov.rgb, clamp(ov.a, 0.0, 1.0));
  }

  // Vignette, deterministic grain, soft shoulder, clamp. Never a screen capture.
  float vig = smoothstep(1.25, 0.35, length((uv - 0.5) * vec2(aspect, 1.0)));
  col *= mix(0.93, 1.03, vig);
  col *= 1.0 - clamp(uFxB.w, 0.0, 1.0) * (1.0 - vig) * 0.85;
  float grain = (hash21(gl_FragCoord.xy + vec2(uFrameIndex * 0.37, uGlobalSeed * 0.013)) - 0.5) * 0.014;
  col += grain + (hash21(gl_FragCoord.xy + vec2(uFrameIndex * 0.91, 7.0)) - 0.5) * 0.09 * clamp(uFxB.z, 0.0, 1.0);
  col = max(col, vec3(0.0));
  vec3 over = max(col - 0.75, vec3(0.0));
  col = min(col, vec3(0.75)) + 0.25 * (1.0 - exp(-over / 0.25));
  outColor = vec4(clamp(col, 0.0, 1.0), 1.0);
}
