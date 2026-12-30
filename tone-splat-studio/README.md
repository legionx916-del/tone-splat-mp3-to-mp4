# Tone-Splat MP3 to MP4

**Tone-Splat** turns one audio track and one piece of artwork into a deterministic, lyric-synced music video MP4. Additive impasto relief, radial ripples, tone-splat shockwaves, edge-gated particles, ping-pong feedback, camera compositing, karaoke lyrics, and colour emission all read the same audio feature frame and the same modulation contract.

The repository is a monorepo with two applications that share one project format, one set of canonical GLSL shaders, and the same timing contract:

| Path | What it is |
| --- | --- |
| `packages/engine-core` | TypeScript contracts, JSON schema, deterministic DSP envelope extractor, impasto map derivation, LRC/JSON lyric alignment, histogram helper, canonical GLSL ES 3.00 shaders, and golden fixtures. |
| `apps/web-studio` | Vite + React + TypeScript PWA. WebGL2 renderer, Web Audio decoder, DSP and Whisper web workers, live browser camera compositor, and a WebCodecs + Mediabunny MP4 exporter. Installable; the service worker registers in production builds. |
| `apps/android-studio` | Native Kotlin + Jetpack Compose app (`com.tonesplat.studio`, arm64-v8a, calibrated for Galaxy S24 Ultra). GLES 3.0 renderer with the canonical shader, CameraX compositor, vendored sherpa-onnx offline speech/alignment API + JNI libs, and a MediaCodec + MediaMuxer exporter. |
| `scripts` | Deterministic fixture generation scripts. |

Nothing in either app uses MediaRecorder, MediaProjection, screen capture, mock waveforms, mock transcripts, or placeholder image assets. The exporter renders every frame offline through the same shader graph as live playback.

## Quick start (web)

Requirements: Node.js 20+ and a Chromium browser with WebGL2 and H.264 WebCodecs (current Chrome or Edge). AAC uses the bundled libavcodec WASM encoder, so Linux Chromium works without a native AAC encoder.

```bash
cd tone-splat-studio
npm install
npm run dev          # http://localhost:3000
npm run build        # production bundle in apps/web-studio/dist
npm test             # engine-core (22) + web-studio (6)
npm run typecheck
```

In the studio:

1. Drop an MP3/WAV (or M4A/FLAC/OGG/AAC) and JPG/PNG/WebP/AVIF artwork on the start card. The default timeline is 60 fps at 1920×1080.
2. The source artwork is stored read-only. Its SHA-256, height map, normal map, and pin mask are saved as separate assets; editing effects never writes source pixels.
3. **Looks** switches presets by replacing only `LayerModulation` records. Renderer, textures, and feedback buffers stay alive, so playback does not reset.
4. **Lyrics** runs Whisper locally in a web worker (`Xenova/whisper-tiny.en` or `Xenova/whisper-base`, word timestamps), or imports plain/enhanced LRC or Tone-Splat JSON. The overlay is optional and can be kept out of the MP4. The first transcription downloads the model once; audio never leaves the device.
5. **Layers** edits each effect: band source, blend mode (NORMAL, ADD, SCREEN, MASKED), intensity, pin mask, flow speed, seed, export visibility, and effect parameters. Every effect reads its resolved `LayerModulation`; no effect invents timing.
6. **Source → Camera** starts the browser camera for live preview. **Capture snapshot** stores a feathered-alpha camera frame. Offline export bakes the latest snapshot, not a live feed, so the export has no hidden clock. (A live feed cannot be deterministic; the UI states this.)
7. **Export MP4** renders frames `0..N-1` at a fixed timestep, encodes H.264 + AAC, muxes, re-opens the MP4, and audits every video PTS before offering the file. Failures stop the export and show a typed recovery state.

`.tsplat` files are ZIP bundles containing `studio-project.v1.json` plus every referenced asset; they open in Web Studio and Android Studio. Local projects and assets live in IndexedDB (`tonesplat-studio`).

## Deploy (Freebuff Sites)

The web studio is live at <https://tone-splat-mp3-to-mp4-j98nwe.freebuff.site>. `deploy.json` and `deploy/worker.mjs` serve the built SPA from `env.ASSETS`, with an `index.html` fallback for non-asset paths. To redeploy from `tone-splat-studio`:

```bash
npm run build -w apps/web-studio
# deploy with the manifest tone-splat-studio/deploy.json from the Sites panel or Sites tool
```

A static site file must be at most 25 MiB. The default onnxruntime-web asyncify WASM is 28.7 MB, so the Vite config emits the plain SIMD pair (14.8 MB WASM + 24.7 KB loader) at `/ort/` from `node_modules` at build time, and the lyric worker sets `wasmPaths` to those files. The build removes the unused asyncify asset. Nothing in `public/` carries either binary. The debug APK (about 40 MB) is not hosted on the static site because it exceeds the 25 MiB file limit.

## Shared non-negotiable contracts

`packages/engine-core/schemas/studio-project.v1.schema.json` is the project schema. `packages/engine-core/src/types.ts` and Android `engine/Contracts.kt` mirror it.

- **Project**: `studio-project.v1.json` with integer `fps`, integer `sampleRate`, `frameIndex`, and `ptsUs = floor(frameIndex * 1_000_000 / fps)` (180 s at 60 fps = exactly 10,800 frames). It contains `sourceArtworkRef` + immutable `sourceArtworkSha256`, derived `heightMapRef` / `normalMapRef` / `pinMaskRef`, `audioSidecarRef`, `layers[]`, and `lyricsTrack { enabled, offsetMs, styleId, exportVisible, events[] }`.
- **AudioFeatureFrame**: `{ timeSec, frameIndex, bass, mids, highs, rms, transient, beatPhase, activeWordIndex }`. One record per video frame, computed deterministically from decoded PCM.
- **LayerModulation**: `{ layerId, blendMode, bandSource, intensity, pinMaskId, flowSpeed, seed, exportVisible }`. All eight effects — impasto relief, radial ripples, splat shockwaves, particles, feedback trails, camera warp, lyrics, and colour emission — consume the resolved record. Android and Web resolve it in the same way, including export visibility and the active floor for camera/lyrics.

The identical `packages/engine-core/shaders/studio.vert.glsl` and `studio.frag.glsl` compile unmodified in WebGL2 and Android GLES 3.0. Gradle copies them into the Android build; a JVM test checks they match the canonical files.

### Effect pipeline

- Source textures are uploaded once and never modified. Height comes from luminance plus signed ridge high-pass; normals from Sobel gradients over height; the pin mask packs edge, focal, border, and combined pins.
- Impasto applies directional raking light, slope/specular relief, and normal-driven displacement with pin masks holding pixels in place.
- Ripples are bass/band-modulated radial waves that shift sampling and add ring light; splat shockwaves are transient-gated expanding rings; particles spawn from pin-mask edges and fade over deterministic lifetimes.
- Feedback copies the previous ping-pong framebuffer with zoom, swirl, chroma split, and decay. Both platforms clear both feedback targets before export and on seek.
- Camera uses NORMAL, ADD, SCREEN, or MASKED compositing with a feathered alpha mask; live camera warp displacement comes from the camera layer modulation. Export uses the saved snapshot only.
- Lyrics render from word-timed events into a canvas/Bitmap texture, uploaded and composited through the lyrics layer. The karaoke overlay is removable in preview and export. Style, offset, and track visibility are part of the project.

## Deterministic offline export

Both exporters follow the same steps:

1. Decode the full audio sidecar to PCM, downmix for analysis, and precompute `AudioFeatureFrame[]` for every frame using the final lyric track.
2. Reset ping-pong feedback to black and create a fresh renderer at the selected output resolution.
3. For `frameIndex = 0..N-1`, render with fixed `dt = 1/fps` through the same shader graph as live playback and submit exactly `ptsUs(frameIndex, fps)`.
4. Encode video: WebCodecs H.264 through Mediabunny `CanvasSource`; Android MediaCodec H.264 into an encoder input surface via EGL.
5. Encode and mux audio: AAC-LC through `@mediabunny/aac-encoder` (libavcodec WASM, loaded only on first export) on Web; MediaCodec AAC + MediaMuxer on Android.
6. Re-open the finished MP4, read back every muxed video timestamp and the frame count, and compare them with the submitted timeline (`auditFrameTimestamps`). Android additionally checks the audio track starts within 1 ms of zero. Any mismatch, missing audio, encoder error, permission loss, or renderer failure throws a typed export error with recovery guidance and withholds the file.

On web, the export runs in the foreground tab and yields to the UI between frames so progress and cancel stay responsive. In the software-GL cloud browser used for verification, a 480-frame 1920×1080 export took about 204 s; that number reflects software rasterisation, not hardware GPU speed (no hardware-GPU timing was measured).

## Lyric pipeline

- **Web**: `src/workers/lyrics.worker.ts` runs Transformers.js Whisper with `return_timestamps: 'word'` in a worker; `eventsFromTokens` groups word tokens into lines, and enhanced LRC/JSON are also supported. onnxruntime-web loads the self-hosted plain SIMD WASM pair from `/ort/` (14.8 MB, emitted at build), and the service worker caches it after first use. Audio stays on-device; only the model files are fetched from Hugging Face on first use.
- **Android**: `lyrics/SherpaLyricsEngine.kt` imports a sherpa-onnx ASR model folder (Whisper or transducer) and an optional forced-aligner folder through SAF, copies them to app-private storage, and runs `OfflineRecognizer` / `ForcedAligner` fully offline using the vendored v2.0.4 arm64-v8a JNI libraries. No models are bundled. See `apps/android-studio/README.md` and `app/src/main/assets/models/README.txt`.
- Shared word timestamps become `LyricEvent { id, startMs, endMs, text, words[] }`. `activeWordIndex` is written into every `AudioFeatureFrame`.

## Android build and run

Requirements: JDK 17, Android SDK platform 35 and build-tools 35.0.0, a device or emulator with GLES 3.0 for runtime/instrumented tests (arm64-v8a).

```bash
cd apps/android-studio
./gradlew testDebugUnitTest        # 17 JVM tests
./gradlew assembleDebug            # app/build/outputs/apk/debug/app-debug.apk
./gradlew compileDebugAndroidTestKotlin
./gradlew connectedDebugAndroidTest  # needs a GLES3 device/emulator
```

`sdk.dir` comes from your environment or `local.properties` (not committed). Open the debug APK on a Galaxy S24 Ultra to run live camera, sherpa-onnx inference, and the on-device MediaCodec export. Import speech/aligner models inside the app; JNI `.so` files are vendored under `app/src/main/jniLibs/arm64-v8a` (Apache-2.0 sherpa-onnx + ONNX Runtime).

## Acceptance tests and verification

Run from `tone-splat-studio`:

| Command | Covers | Result |
| --- | --- | --- |
| `npm run test:core` | Timing contract (10,800 frames at 180 s @ 60 fps; integer PTS), dropped/shifted/extra frame audit, DSP golden fixture (240 frames, BPM 120), project schema/validation, modulation resolution for all effects, preset switching, enhanced/plain LRC round-trips, lyric token grouping, impasto source immutability + determinism, histogram helper. | 22 passed |
| `npm test -w @tonesplat/web-studio` | `.tsplat` asset manifest, 180 s @ 60 fps project rehydration, parity fixture completeness for all eight effects through `LayerModulation`, artwork byte/hash identity, histogram self-parity and shifted-frame rejection, Android fixture byte identity. | 6 passed |
| `./gradlew testDebugUnitTest` (in `apps/android-studio`) | DSP parity against the TypeScript golden fixture, integer timing and PTS audit, project JSON, modulation/export gating, presets, LRC, impasto immutability, bundle round-trip, histogram, canonical shader equality. | 17 passed |
| `./gradlew compileDebugAndroidTestKotlin` | Compiles `ShaderParityTest` (offscreen EGL + GLES3 render + histogram compare against the WebGL2 fixture). | Compiled; **not executed** (no device/emulator/GLES3 runtime in this environment) |

Browser verification performed manually with Playwright against the real dev server, using a synthetic 8 s / 120 BPM MP3 and a 2.5 s cut of it plus generated impasto artwork:

- Onboarding, project creation, asset hashing, height/normal/pin generation, waveform, BPM estimation, playback, seeking, timeline scrubbing, layer panel, and project persistence in IndexedDB were exercised in the browser at 1440×900 and in the responsive layout. Preset switching while playback was running changed the active look from Ember Bloom to Ion Splay without resetting playback.
- Enhanced LRC import produced word-level events, and the karaoke overlay rendered and burned into exported frames. A `.tsplat` bundle saved from the UI contained `studio-project.v1.json` plus artwork, audio, and three derived maps; the artwork and audio hashes matched the project, and re-opening the bundle in the UI reported that assets were hash-checked and restored the project (480 frames, 3 lyric lines, active preset Ion Splay).
- A full **1920×1080, 60 fps, 480-frame** export passed the in-app audit: 480 submitted frames, 480 muxed frames, 0 mismatches, first PTS 0 µs, last PTS 7,983,333 µs, video `avc`, audio `aac`, 13,093,732 bytes. Independent `ffprobe` on the downloaded file reported H.264 High 1920×1080 at 60/1, 480 packets with PTS exactly `i/60` s (last 7.983333 s), and AAC-LC 48 kHz mono 8.0 s; `ffmpeg -f null` decoded the whole file without errors. Extracted frames showed upright artwork with the burned-in lyric overlay and word highlight.
- A second export through the UI buttons on the 2.5 s / 30 fps project passed the audit (75 frames, 0 mismatches, last PTS 2,466,666 µs) and downloaded `testshort-30fps.mp4`; `ffprobe` confirmed 75 H.264 packets, 2.500 s video, AAC-LC 48 kHz audio, and clean full decode. A 640×360 / 30 fps / 90-frame smoke export was also checked with `ffprobe` (H.264 + AAC-LC, 90 packets, exact 30 fps PTS, clean decode).
- Local transcription with `Xenova/whisper-tiny.en` ran in the browser on an 11 s speech sample (`jfk.wav`, 0:00–0:11). It downloaded the model once and produced 22 word-timed tokens grouped into 4 lyric lines in about 11 s, matching the spoken sentence; the result was shown in the lyric list and saved into the project. After moving onnxruntime-web to the self-hosted plain SIMD pair, the same transcription was re-run: the browser fetched `/ort/ort-wasm-simd-threaded.mjs` and `/ort/ort-wasm-simd-threaded.wasm` with HTTP 200, returned 22 words in 4 lines, and logged no console errors.
- The lyric overlay was inspected visually before and after adding a readability scrim and dark keyline.

Not verified here:

- **Android runtime**: no device or emulator was available. Live CameraX compositing, CameraX-to-GLES upload, real sherpa-onnx inference with downloaded models, the Compose UI at runtime, Android shared-storage save/share, and on-device MediaCodec export/audit were not executed. The debug APK and androidTest APK compile and all JVM tests pass. Validate these on a Galaxy S24 Ultra.
- **Web camera**: the headless browser had no camera device, so live `getUserMedia` compositing and snapshot capture were not exercised; the camera shader blend modes and snapshot export path share the same shader and texture upload code as the tested artwork path.
- **Web transcription options**: only `Xenova/whisper-tiny.en` was exercised end-to-end; the multilingual `Xenova/whisper-base` and the Android sherpa-onnx engines were not run here.

## Regenerating the cross-platform parity fixture

`packages/engine-core/fixtures/shader-parity-histogram.json` is rendered by WebGL2 at a fixed frame (137, 640×360) using the real `StudioRenderer`, the canonical shader, the shipped layers, and a procedural 256×256 artwork. The Android instrumentation test renders the identical fixture through GLES3 and requires histogram L1 ≤ 0.055 and mean RGB delta ≤ 8.

```bash
cd tone-splat-studio
npm run fixture:artwork      # rewrites packages/engine-core/fixtures/shader-parity-artwork.png
npm run dev
# open http://localhost:3000/parity.html and download shader-parity-histogram.json
cp <download>/shader-parity-histogram.json packages/engine-core/fixtures/shader-parity-histogram.json
cp packages/engine-core/fixtures/shader-parity-histogram.json apps/android-studio/app/src/androidTest/assets/shader-parity-histogram.json
npm test -w @tonesplat/web-studio
```

`/parity.html` is a dev-only tool page and is not part of the production build. The web test fails if the canonical fixture and the Android androidTest copy differ.

## Known limits

- `.tsplat` bundle export on web includes the full source artwork and derived PNG maps and uses ZIP level 0 for assets, so bundles are roughly the size of their assets.
- Web export needs H.264 WebCodecs at the selected resolution. 4K export requires a browser/device that supports 3840×2160 H.264 encoding; unsupported configurations fail before rendering with a clear message.
- Web export runs in one tab, holds the in-memory MP4 until audit passes, and cannot continue if the tab is closed.
- Android export encodes mono AAC (the shared PCM analysis is mono) and holds encoded AAC samples in memory until muxing.
- The Android exporter requires exact muxed PTS equality. Some vendor muxers round timestamps to a coarse track timescale; if that happens the audit fails loudly by design rather than shipping an unverified file.
- Built-in web speech models are `Xenova/whisper-tiny.en` (English) and `Xenova/whisper-base` (multilingual); they are fetched from Hugging Face on first use. Android model support depends on the sherpa-onnx model folder you import.
- Freebuff Sites serves files up to 25 MiB each, so the 40 MB Android debug APK cannot be attached to the web site; build it locally or use a release asset.

## Licenses

Project code is MIT-licensed (see `LICENSE`). Dependencies and vendored binaries keep their own licenses; see `THIRD_PARTY_NOTICES.md`.
