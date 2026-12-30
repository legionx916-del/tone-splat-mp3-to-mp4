# Tone-Splat Studio — Effects & Beat-Sync Research

Research gathered before building the timeline effects stack. It records what
mainstream beat-sync editors do, the shader techniques behind the drizzle /
bubbles / liquid-mirror looks, how beat-reactive modulation is wired, and the
design applied in Tone-Splat. Honest gaps are listed at the end — nothing here
claims a feature is live on a device until it is verified there.

## 1. What beat-sync editors do (product research)

- **CapCut beat sync** — auto beat markers on the audio track, then clips are
  trimmed/snapped so cuts land on markers; a manual "add beat" pass lets the
  user fix markers the detector missed. This is the reference flow for
  Tone-Splat's beat markers + snap-to-beat + arrange-clips-to-beats.
  <https://www.capcut.com/resource/how-to-sync-music-to-video-beats-in-capcut>
- **Beat-sync maker guides (Clipalio)** — the standard recipe: detect beats,
  choose a cut density (every beat / every bar / half-beat for high-energy
  sections), drop photos/clips in order, let the tool assign durations from
  the beat grid instead of the user trimming by hand.
  <https://clipalio.com/en/guides/beat-sync-video-maker/>
- **OnsetEngine music-video editor** — onset detection (not just tempo) drives
  cut points and effect hits, so a snare or vocal stab can trigger a visual
  event even off the metronome grid.
  <https://onsetengine.com/use-cases/music-video-editor/>
- **Effects libraries (CapCut / Beat.ly / YouCut)** — the common catalog is a
  stackable list, not one filter at a time: beat pulse/zoom, shake, glitch,
  film grain, vignette, light leak, sparkles, kaleidoscope, neon glow, blur /
  sharpen, and color grades, each with an intensity slider and an on/off
  toggle, applied over the whole timeline or a range. Tone-Splat's stack
  mirrors that catalog and adds drizzle rain, bubbles, splat burst, and the
  liquid mirror as signature effects.
- **Aspect-ratio presets** — 9:16 vertical (1080×1920), 16:9 wide
  (1920×1080), 1:1 square (1080×1080), 4:5 portrait (1080×1350), chosen
  before export with cover-crop reframing rather than letterboxing.
  <https://editlogic.io/change-video-aspect-ratio-capcut/>

### Applied: pause-to-place photos

Editing flow taken from the beat-sync recipe above: playback pauses at the
playhead, the user drops a photo in, and the photo holds until the next cut
point on the beat grid (cut mode decides every beat / two beats / bar / two
bars / half-beat). The user never trims durations by hand unless they switch
to manual cut mode. Length modes (full song / 15 s / 30 s / 60 s / custom)
bound the timeline the same way short-form editors bound a clip.

## 2. Drizzle rain (shader research)

- **Falling streaks** — multi-layer cell streaks: several grid layers at
  different scales/speeds give parallax; density and fall speed are uniforms,
  so both can surge on the beat.
  <https://moonjump.com/forum/shaders-glsl/rain-and-puddle-reflections-a-complete-glsl-shader-breakdown-d1259e>
- **Drops on glass** — drops live on a grid, stick then slide with a sawtooth
  motion, leave a trail, and refract the background through a normal computed
  by finite difference of the drop height; rim light + specular sell the
  droplet surface.
  <https://raw.githubusercontent.com/jeantimex/raindrop/main/README.md>
- **Drop as lens** — the drop's offset from its cell center encodes the
  refraction direction (lens offset encoding), a cheap way to bend the sample
  UV without a full normal solve.
  <https://www.radiant-shaders.com/learn/rain-on-glass>
- **Height-to-normal** — a paraboloid drop profile gives an analytic height
  field whose gradient is the normal, for cleaner refraction and highlights.
  <https://jinsong.dev/blog/weather-window>

### Applied: drizzle design

Two systems stacked: (1) parallax streak layers for falling drizzle, density
and speed driven by the effect drive so rain thickens and quickens on beat
envelopes and in high-energy sections; (2) sliding drops on the "glass" over
the artwork/photo, stick-slide sawtooth, finite-difference refraction into
the underlying image, rim + specular highlight. Existing radial ripples stay
as their own layer — drizzle is additive, not a replacement.

## 3. Bubbles (shader research)

- **Fresnel rim** — `pow(1 - abs(dot(n, rd)), 3)` makes bubble edges glow
  while centers stay clear; a thin-film cosine palette with per-channel phase
  offsets gives the soap-film rainbow; each bubble runs a life cycle that
  ends in a pop.
  <https://www.akshaypachouri.com/shaders/fresnel-bubble-raft/>
- **Thin-film interference** — film thickness drives interference
  (`2nd = mλ`), fresnel `pow(1 - NdotV, 1.8)`, plus vertex/UV wobble so the
  bubble deforms as it rises.
  <https://ef-map.com/blog/jump-bubble-thin-film-shader>
- **Thin-film GLSL reference** — palette/phase formulation for the film color.
  <https://glslop.com/glsl/thin-film>

### Applied: bubbles design

Bubbles rise with wobble, fresnel rim + thin-film color, and a life/pop
cycle. On the beat envelope each bubble's radius swells (pop/swell on the
hit, then relaxes at the effect's own decay rate), so a kick visibly fattens
the bubbles without restarting their rise.

## 4. Liquid mirror (shader research)

- **Kick ripples** — a two-buffer wave equation propagates ripples across a
  height field; refraction uses the height-field normal from finite
  differences, caustics come from surface curvature, and a specular term
  gives the wet highlight. Kicks inject energy into the field.
  <https://glint.restokin.co.uk/examples/kick-ripples>
- **Liquid neon** — fbm domain warp for flowing liquid color, kick ripple
  rings with exponential decay, and derivative-based specular
  (`dFdx`/`dFdy` of the height) for sharp glints.
  <https://glint.restokin.co.uk/examples/dj-liquid-neon>
- **Rising bubbles** — bass fattens rising bubbles, mids drive light shafts;
  separate bands own separate visual jobs.
  <https://glint.restokin.co.uk/examples/rising-bubbles>
- **One analysis driving everything** — a single DSP analysis (FFT bands,
  onsets, tempo, beat phase) drives multiple visual styles; presence / hits /
  intensity operate on different timescales, and frame-by-frame rendering
  reuses the same signals so export matches preview exactly.
  <https://sonoravisuals.com/>

### Applied: liquid-mirror design

- **One precomputed analysis**: the existing `AudioFeatureFrame` track (bass,
  mids, highs, rms, transient, beatPhase per frame) drives preview **and**
  export identically — no live-only analysis path, so what the user sees is
  what renders.
- **Height field composition**: bass → radial waves across the surface;
  mids → flow warp (fbm-style domain warp); highs → shimmer specular;
  transient → droplet surge rings with exponential decay.
- **Refraction**: the height-field normal (finite difference) offsets the
  artwork/photo sample UV, so the image itself bends under the liquid;
  curvature feeds caustics, derivative specular feeds glints.
- **Stack position**: `liquidMirror` is a normal stackable effect, **default
  on**, with an intensity slider like every other effect. Turning it off
  leaves the rest of the stack untouched.

## 5. Beat-reactive modulation (how effects move)

- **Beat envelope** — sharp attack on the beat, exponential release
  `exp(-beatTime * k)`; each visual element gets its own decay constant `k`,
  and bass/mid/treble bands are separate modulators.
  <https://glint.restokin.co.uk/learn/audio>
- **Onset/energy detection** — spectral-flux onset detection and an energy
  beat rule (`E > mean * 1.3`) are the standard cheap detectors feeding the
  envelope.
  <https://github.com/swayamsgit/beat-to-shader>
- **Envelope modulators per effect** — attack/release envelopes assigned per
  effect parameter, not one global pulse.
  <https://360hextile.com/release-notes/v1-3-1-alpha>

### Applied: per-effect envelopes + section energy

Every stacked effect carries its own `beatSensitivity` and `beatDecay`, so
they each do their own thing inside the beat: glitch/shake snap fast and die,
drizzle/bubbles surge and settle, light leak / liquid mirror breathe slowly.
Drive resolves as
`clamp01((intensity + beatSensitivity * envelope) * (0.55 + 0.45 * sectionEnergy))`
so choruses (high section energy) hit harder than verses with the same
settings. Downbeats accent at full marker strength, off-beats at 0.75.

## 6. Effect stack (applied catalog)

`liquidMirror` (default on), `drizzleRain`, `bubbles`, `beatPulse`, `shake`,
`glitch`, `grain`, `vignette`, `lightLeak`, `sparkles`, `kaleidoscope`,
`neon`, `splatBurst`, `blurSharpen` (negative amount = blur, positive =
sharpen), `grade` (none/warm/cool/vivid/mono/vintage/tealOrange/pastel).
Each is stackable, toggleable, range-limited (`startSec`/`durationSec`), and
seeded for deterministic export. The Android twin of this model is
`Timeline.kt` in the Android engine package (pure Kotlin, same names); the
canonical GLSL shader is shared, so both platforms render the same effects
from the same resolved drives.

## 7. Honest gaps

- **Android renderer wiring not yet connected.** `Timeline.kt` resolves the
  stack to per-effect drives, but `StudioRenderer.drawFrame` does not consume
  them yet — that needs a signature change plus UI/export caller updates.
  Until then the timeline effects are modeled and testable on Android, not
  visible there. The header of `Timeline.kt` says the same.
- **Shader uniforms are the contract, not yet proof.** Effects only appear
  where the canonical shader implements them and a renderer sets their
  uniforms; a resolved drive value alone renders nothing.
- **Beat detection quality is unverified on real songs.** Marker strength,
  downbeat assignment, and section-energy estimates need checking against
  actual tracks on device; the envelope math assumes markers are right.
- **Two-buffer wave equation cost.** A true ping-pong height field for the
  liquid mirror costs an extra render target pass per frame; on low-end
  phones the analytic radial-wave approximation may be needed instead.
  Not yet measured on the target phone.
- **No device verification in this doc.** Preview/export parity, frame rate
  with the full stack on, and export preset reframing all still need an
  on-phone check before being claimed done.

## Editing workflow, camera recording, video cuts — research (2026-12-30)

- Mobile editor workflow (CapCut): import clips/photos, thumbnails under preview with playhead line, drag clip edges to trim, playhead + Split to cut out a middle section, press-hold drag to reorder, context toolbar changes when a clip is selected, ratio before titles, export last. Non-destructive: trims change project use, not source files. https://www.capcut.com/resource/how-to-edit-a-video-on-your-phone , https://pcnmobile.com/how-to-use-capcut-video-editor-on-smartphones/ , https://howtos.video/how-to/trim-a-video-in-the-capcut-app-on-iphone-or-android
- Lip-sync / performance recording: bring your own song, 1 or 3 second countdown (or none), headphones, words near lens, retake one line/section and keep footage either side, undo last take. https://apps.apple.com/ke/app/lipalong-lip-sync-video-maker/id6846641493
- Count-in keeps takes in time; record each part while earlier parts play; timeline cuts/layout/titles/picture-in-picture; retake only the marked part, old take kept. https://musaic.likwest.com/ , https://apps.apple.com/sl/app/duetmot-harmony-video-maker/id6808557206

## Brainstorm (Michael's direction, researched then built)

1. Song is the timeline. Everything — photos, video takes, effects, text — is placed on the song, snapped to beats, sections calm/chorus drive intensity.
2. Music affects the video like a liquid mirror: bass = waves/displacement, mids = flow, highs = shimmer/sparkle, transients = droplet surge. One precomputed analysis drives preview and export identically, so what you see is what exports.
3. Easy first: big Add Photo / Add Video / Add Effect / Record buttons, working defaults, pause-to-place at the playhead, add live while playing, every button wired, no dead toggles.
4. Stack effects into the beat: ripples stay, drizzle rain and bubbles join, each effect has its own beat-envelope decay so they each do their own thing in the beat; stack as many as you want.
5. Camera performance: front/back camera, countdown, song plays, liquid/effects live on you, take lands on the timeline at that section, retake a section without losing the rest.
6. Edit throughout the song: split at playhead/beat, trim edges, move clips to sections, transitions between image/video/camera clips mixed on one timeline.
7. Export presets for where it posts (9:16 / 16:9 / 1:1 / 4:5), captions clear of platform UI, lengths 15/30/60/whole song, frame-accurate deterministic MP4 with the song.
