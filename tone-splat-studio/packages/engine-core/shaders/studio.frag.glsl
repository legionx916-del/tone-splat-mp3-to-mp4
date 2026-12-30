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

void main() {
  vec2 uv = gl_FragCoord.xy / uResolution;
  float aspect = uResolution.x / max(uResolution.y, 1.0);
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

  // Vignette, deterministic grain, soft shoulder, clamp. Never a screen capture.
  float vig = smoothstep(1.25, 0.35, length((uv - 0.5) * vec2(aspect, 1.0)));
  col *= mix(0.93, 1.03, vig);
  float grain = (hash21(gl_FragCoord.xy + vec2(uFrameIndex * 0.37, uGlobalSeed * 0.013)) - 0.5) * 0.014;
  col += grain;
  col = max(col, vec3(0.0));
  vec3 over = max(col - 0.75, vec3(0.0));
  col = min(col, vec3(0.75)) + 0.25 * (1.0 - exp(-over / 0.25));
  outColor = vec4(clamp(col, 0.0, 1.0), 1.0);
}
