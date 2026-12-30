Tone-Splat offline speech models (not bundled)
==============================================

Speech recognizer (import through Media -> Import model folder):
  Recommended: sherpa-onnx-whisper-tiny.en (encoder .onnx, decoder .onnx, tokens.txt)
  Also supported: sherpa-onnx transducer models (encoder, decoder, joiner, tokens.txt)
  Download: https://github.com/k2-fsa/sherpa-onnx/releases (asr-models)
  Use the int8 or fp32 ONNX files for Android arm64-v8a.

Forced aligner (import through Media -> Import aligner; optional):
  A sherpa-onnx fa-model folder containing meta.json, final.alimdl, tree,
  lexicon.txt (and lda.mat when the model requires it).
  Download: https://github.com/k2-fsa/sherpa-onnx/releases/tag/fa-models

The app copies selected folders into app-private storage and runs them fully
offline with the bundled sherpa-onnx v2.0.4 arm64-v8a JNI libraries
(Apache-2.0, see SHERPA_ONNX_LICENSE.txt). Models keep their own licenses.
