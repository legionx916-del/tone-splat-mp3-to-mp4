# Tone-Splat Studio — Android

Native Kotlin + Jetpack Compose studio for **Tone-Splat MP3 to MP4**, package `com.tonesplat.studio`.
Calibrated for the Samsung Galaxy S24 Ultra (arm64-v8a, GLES 3.0, hardware MediaCodec H.264/AAC).

This is not a wrapper and not a screen recorder. The app compiles the canonical shader from
`packages/engine-core/shaders` and renders the same frame graph for preview and for offline MP4 export.

## What is implemented

- **Shared contract** (`engine/Contracts.kt`): `studio-project.v1` data classes, `AudioFeatureFrame`,
  `LayerModulation`, integer `ptsUs = frameIndex * 1_000_000 / fps`, timestamp audit, JSON validation.
- **Portable `.tsplat` bundle** (`engine/ProjectBundle.kt`): ZIP with `studio-project.v1.json` and the exact
  referenced assets. The same bundle opens in Web Studio.
- **Deterministic DSP** (`engine/Fft.kt`, `engine/Dsp.kt`): exact port of the TypeScript FFT and envelope
  extractor; verified frame-by-frame against `packages/engine-core/fixtures/dsp-golden.json`
  (240 frames, worst absolute delta ≈ 5e-8).
- **Lyrics** (`engine/Lyrics.kt`): enhanced LRC with closing end tags, plain LRC, word-level JSON,
  ASR token grouping, active-word lookup, and energy-snapped alignment fallback for untimed tokens.
- **Impasto derivation** (`engine/ImpastoDeriver.kt`): source Bitmap is only read; separate height, normal
  and RGBA pin-mask bitmaps (edge / focal / border / combined).
- **GLES 3.0 renderer** (`gl/StudioRenderer.kt`, `gl/StudioPreviewView.kt`): canonical shader compiled
  unchanged, FBO ping-pong feedback, `GLSurfaceView` preview, offscreen EGL pbuffer for parity tests,
  resolved modulation for all eight effects (impasto, ripples, splat, particles, feedback, camera warp,
  lyrics, colour emission). Bitmap textures are flipped on upload (top-left rows to bottom-left GL
  rows) so the canonical shader's `gl_FragCoord` UVs show artwork, camera, and lyrics upright, matching
  WebGL2's `UNPACK_FLIP_Y_WEBGL` upload.
- **Karaoke overlay** (`gl/LyricOverlay.kt`): word-level highlight and pulse drawn into a GPU texture,
  toggleable and removable from export via the lyrics layer / `lyricsTrack.exportVisible`.
- **CameraX compositor** (`camera/CameraController.kt`): RGBA_8888 `ImageAnalysis` frames feed the live
  preview; snapshots carry real feathered alpha (radial DST_IN mask) for MASKED exports.
- **sherpa-onnx offline speech** (`lyrics/SherpaLyricsEngine.kt` + vendored Apache-2.0 Kotlin API and
  arm64-v8a JNI libs v2.0.4): imports model folders through SAF, runs `OfflineRecognizer` locally, then
  `ForcedAligner` when an fa-model is installed. No network and no fake transcripts.
- **Deterministic exporter** (`media/VideoExporter.kt`): decodes full audio to PCM → precomputes
  `AudioFeatureFrame[]` → renders frames `0..N-1` into a MediaCodec H.264 input surface via EGL with
  exact `ptsUs` → encodes AAC → muxes with `MediaMuxer` → reads the MP4 back with `MediaExtractor` and
  audits muxed video PTS and frame count, plus audio start at 0 µs. Typed `ExportException` stages drive
  the recovery UI. No MediaProjection or screen capture exists in the codebase.
- **Compose UI** (`ui/StudioScreen.kt`, `ui/StudioViewModel.kt`): onboarding, real RMS waveform timeline,
  transport with AudioTrack play-along, five tabs (Media, Presets, Layers, Lyrics, Export), camera/permission
  flow, model import, project save/open, export progress, audit report, save to shared Movies and share.

## Build

Requirements: JDK 17, Android SDK platform 35 + build-tools 35.0.0, network for the first Gradle sync.

```bash
cd apps/android-studio
./gradlew testDebugUnitTest       # 17 JVM tests
./gradlew assembleDebug           # app/build/outputs/apk/debug/app-debug.apk
./gradlew assembleDebugAndroidTest
./gradlew connectedDebugAndroidTest   # needs a device/emulator with GLES3
```

Gradle properties use a small heap (1 GB Gradle / 640 MB Kotlin daemon) so the build also works on
low-memory machines. Raise them on a workstation if you like.

## Local speech models

Models are not bundled. In the app: **Media → local speech models → import folder**.

- Speech recognizer: a sherpa-onnx Whisper or transducer model folder, for example
  `sherpa-onnx-whisper-tiny.en` from <https://github.com/k2-fsa/sherpa-onnx/releases> (`asr-models`).
  Needs `*encoder*.onnx`, `*decoder*.onnx`, `*tokens.txt` (+ `*joiner*.onnx` for transducers).
- Forced aligner (optional): a folder from <https://github.com/k2-fsa/sherpa-onnx/releases/tag/fa-models>
  containing `meta.json`, `final.alimdl`, `tree`, `lexicon.txt` (+ `lda.mat` if the model needs it).

Without an aligner, word timestamps come from the offline recognizer's token timestamps. The UI states
which path was used.

## Tests

JVM tests (`app/src/test`):

- `DspGoldenTest`: regenerates the reference PCM and checks BPM + every field of all 240 golden frames;
  checks the `AudioFeatureFrame` field contract.
- `EngineContractTest`: 10,800 frames for 180 s @ 60 fps; PTS formula; dropped/shifted PTS audits; project
  validation and JSON round-trip; modulation resolution and export gating; preset switching without timing
  changes; enhanced/plain LRC round-trips with closing end tag; token grouping; energy-snap fallback;
  impasto immutability/determinism; bundle round-trip; histogram helper; canonical shader equality with
  the Gradle-synced assets.

Instrumented test (`app/src/androidTest`):

- `ShaderParityTest` renders the canonical shader offscreen at 640×360 frame 137 and compares the
  RGBA histogram with WebGL2's golden histogram (tolerance: L1 ≤ 0.055, mean RGB delta ≤ 8). The fixture
  is installed at `app/src/androidTest/assets/shader-parity-histogram.json` (byte-identical to
  `packages/engine-core/fixtures/shader-parity-histogram.json`; a Web test enforces this). It was
  rendered from the real WebGL2 renderer via the dev tool `apps/web-studio/parity.html`.
  Fixture shape:
  `{ fixture, width, height, artworkBase64, seed, layers[], frame{}, histogram{bins,r[],g[],b[],luma[],meanRgb[3],meanLuma,pixels}, tolerance }`.
  Run on a GLES3 device with `./gradlew connectedDebugAndroidTest`; it has been compiled
  (`compileDebugAndroidTestKotlin`) but not executed here because no device/emulator is available.

## Not verified in this environment

- No physical Android device or emulator was available. `connectedDebugAndroidTest`, camera permission
  and live compositing, sherpa-onnx native inference with downloaded models, and a real on-device
  MediaCodec export/audit have not been executed here. The project compiles (`assembleDebug` succeeds)
  and all 17 JVM tests pass.
- MediaCodec encoders differ by vendor. The exporter demands exact muxed PTS equality with the submitted
  PTS list; if a device muxer rounds timestamps to a coarse track timescale, the audit will fail loudly
  by design. Validate on the S24 Ultra before release.
- `VideoExporter` uses one AAC packet per 1024 mono PCM samples and stores encoded audio in memory until
  muxing (about 4–5 MB for 3 minutes at 192 kbps).
