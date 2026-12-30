package com.tonesplat.studio.lyrics

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.ForcedAligner
import com.k2fsa.sherpa.onnx.ForcedAlignerConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineTransducerModelConfig
import com.k2fsa.sherpa.onnx.OfflineWhisperModelConfig
import com.tonesplat.studio.engine.Dsp
import com.tonesplat.studio.engine.LyricsBuildResult
import com.tonesplat.studio.engine.TimedToken
import com.tonesplat.studio.engine.buildLyricsTrack
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

enum class ModelKind(val folder: String, val label: String) {
    ASR("asr", "Speech recognizer"),
    ALIGNER("aligner", "Forced aligner"),
}

data class LocalModelStatus(
    val kind: ModelKind,
    val installed: Boolean,
    val files: Int,
    val summary: String,
    val missing: List<String> = emptyList(),
)

data class TranscriptionOutcome(
    val result: LyricsBuildResult,
    val transcript: String,
    val alignerUsed: Boolean,
    val tokenCount: Int,
    val note: String,
)

class LyricsEngineException(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * Local sherpa-onnx speech pipeline. Model files are imported by the user through SAF, kept in
 * app-private storage, and run fully offline. No mock transcripts and no network calls.
 *
 * Supported ASR layouts (arm64-v8a sherpa-onnx v2.0.4):
 *  - Whisper: *encoder*.onnx + *decoder*.onnx + *tokens.txt
 *  - Transducer: *encoder*.onnx + *decoder*.onnx + *joiner*.onnx + *tokens.txt
 * Supported aligner layout (sherpa-onnx fa-models):
 *  - meta.json, final.alimdl, tree, lexicon.txt (+ lda.mat when the model needs it)
 */
class SherpaLyricsEngine(private val context: Context) {
    private val root: File get() = File(context.filesDir, "sherpa").apply { mkdirs() }
    private fun dir(kind: ModelKind): File = File(root, kind.folder)

    suspend fun importModel(treeUri: Uri, kind: ModelKind): LocalModelStatus = withContext(Dispatchers.IO) {
        val tree = DocumentFile.fromTreeUri(context, treeUri) ?: throw LyricsEngineException("Cannot open the selected model folder.")
        if (!tree.exists() || !tree.isDirectory) throw LyricsEngineException("The selected item is not a folder.")
        val target = dir(kind)
        val staging = File(root, "${kind.folder}.staging")
        staging.deleteRecursively()
        staging.mkdirs()
        var copied = 0
        var bytes = 0L
        fun copyDir(source: DocumentFile, dest: File, depth: Int) {
            if (depth > 3) return
            for (child in source.listFiles()) {
                val name = child.name ?: continue
                if (name.startsWith(".") || name == "__MACOSX") continue
                if (child.isDirectory) {
                    val sub = File(dest, name)
                    sub.mkdirs()
                    copyDir(child, sub, depth + 1)
                } else if (child.isFile) {
                    val out = File(dest, name)
                    context.contentResolver.openInputStream(child.uri)?.use { input ->
                        out.outputStream().buffered().use { output -> input.copyTo(output) }
                    } ?: throw LyricsEngineException("Cannot read $name from the selected folder.")
                    copied++
                    bytes += out.length()
                }
            }
        }
        try {
            copyDir(tree, staging, 0)
            if (copied == 0) throw LyricsEngineException("The selected folder has no model files.")
            val missing = missingFiles(kind, staging)
            if (missing.isNotEmpty()) {
                throw LyricsEngineException("This folder is not a valid ${kind.label.lowercase()}. Missing: ${missing.joinToString(", ")}. " +
                    if (kind == ModelKind.ASR) "Use a sherpa-onnx Whisper or transducer model folder." else "Use a sherpa-onnx fa-model folder containing meta.json, final.alimdl, tree and lexicon.txt.")
            }
            target.deleteRecursively()
            if (!staging.renameTo(target)) {
                staging.copyRecursively(target, overwrite = true)
                staging.deleteRecursively()
            }
            status(kind)
        } catch (e: Exception) {
            staging.deleteRecursively()
            if (e is LyricsEngineException) throw e
            throw LyricsEngineException("Model import failed: ${e.message}", e)
        }
    }

    fun status(kind: ModelKind): LocalModelStatus {
        val d = dir(kind)
        if (!d.exists()) return LocalModelStatus(kind, false, 0, "No model installed", requiredFiles(kind))
        val files = d.walkTopDown().filter { it.isFile }.toList()
        val missing = missingFiles(kind, d)
        val installed = missing.isEmpty()
        val summary = when {
            !installed -> "Incomplete model folder (${files.size} files)"
            kind == ModelKind.ASR -> describeAsr(d)
            else -> "Forced aligner ready (${files.size} files)"
        }
        return LocalModelStatus(kind, installed, files.size, summary, missing)
    }

    private fun requiredFiles(kind: ModelKind): List<String> = when (kind) {
        ModelKind.ASR -> listOf("Whisper transducer files (encoder/decoder/tokens)")
        ModelKind.ALIGNER -> listOf("meta.json", "final.alimdl", "tree", "lexicon.txt")
    }

    private fun findFile(d: File, predicate: (String) -> Boolean): File? =
        d.walkTopDown().filter { it.isFile }.firstOrNull { predicate(it.name.lowercase()) }

    private fun missingFiles(kind: ModelKind, d: File): List<String> {
        if (!d.exists()) return requiredFiles(kind)
        return when (kind) {
            ModelKind.ALIGNER -> buildList {
                if (findFile(d) { it == "meta.json" } == null) add("meta.json")
                if (findFile(d) { it == "final.alimdl" } == null) add("final.alimdl")
                if (findFile(d) { it == "tree" } == null) add("tree")
                if (findFile(d) { it.endsWith("lexicon.txt") || it == "lexicon" } == null) add("lexicon.txt")
            }
            ModelKind.ASR -> {
                val tokens = findFile(d) { it.endsWith("tokens.txt") || it == "tokens" }
                val encoder = findFile(d) { it.contains("encoder") && it.endsWith(".onnx") }
                val decoder = findFile(d) { it.contains("decoder") && it.endsWith(".onnx") }
                val paraformer = findFile(d) { it.contains("paraformer") && it.endsWith(".onnx") }
                val transducerOther = findFile(d) { it.endsWith(".onnx") && (it.contains("model") || it.contains("ctc")) }
                buildList {
                    if ((encoder == null || decoder == null) && paraformer == null && transducerOther == null) add("encoder/decoder .onnx files")
                    if (tokens == null) add("tokens.txt")
                }
            }
        }
    }

    private fun describeAsr(d: File): String {
        val joiner = findFile(d) { it.contains("joiner") && it.endsWith(".onnx") }
        val encoder = findFile(d) { it.contains("encoder") && it.endsWith(".onnx") }
        return when {
            joiner != null -> "Transducer ready (${encoder?.name ?: "encoder"} + joiner)"
            encoder != null -> "Whisper ready (${encoder.name})"
            else -> "Offline recognizer ready"
        }
    }

    private fun buildRecognizer(): OfflineRecognizer {
        val d = dir(ModelKind.ASR)
        val missing = missingFiles(ModelKind.ASR, d)
        if (missing.isNotEmpty()) throw LyricsEngineException("Install a local speech model first. Missing: ${missing.joinToString(", ")}.")
        val tokens = findFile(d) { it.endsWith("tokens.txt") || it == "tokens" } ?: throw LyricsEngineException("tokens.txt is missing.")
        val encoder = findFile(d) { it.contains("encoder") && it.endsWith(".onnx") }
        val decoder = findFile(d) { it.contains("decoder") && it.endsWith(".onnx") }
        val joiner = findFile(d) { it.contains("joiner") && it.endsWith(".onnx") }
        val model = OfflineModelConfig(
            tokens = tokens.absolutePath,
            numThreads = 4,
            provider = "cpu",
            debug = false,
        )
        if (encoder != null && decoder != null && joiner != null) {
            model.transducer = OfflineTransducerModelConfig(encoder.absolutePath, decoder.absolutePath, joiner.absolutePath)
            model.modelType = "transducer"
        } else if (encoder != null && decoder != null) {
            model.whisper = OfflineWhisperModelConfig(
                encoder = encoder.absolutePath,
                decoder = decoder.absolutePath,
                language = "en",
                task = "transcribe",
                enableTokenTimestamps = true,
                enableSegmentTimestamps = false,
            )
            model.modelType = "whisper"
        } else {
            val single = findFile(d) { it.endsWith(".onnx") } ?: throw LyricsEngineException("No .onnx model file found in the ASR folder.")
            model.paraformer = com.k2fsa.sherpa.onnx.OfflineParaformerModelConfig(single.absolutePath)
            model.modelType = "paraformer"
        }
        val config = OfflineRecognizerConfig(
            featConfig = FeatureConfig(sampleRate = 16000, featureDim = if (model.modelType == "whisper") 80 else 80),
            modelConfig = model,
            decodingMethod = "greedy_search",
        )
        return try {
            OfflineRecognizer(config = config)
        } catch (e: Exception) {
            throw LyricsEngineException("sherpa-onnx could not load the ASR model: ${e.message}", e)
        }
    }

    private fun tokensToTimedWords(tokens: Array<String>, timestamps: FloatArray, durations: FloatArray): List<TimedToken> {
        if (tokens.isEmpty()) return emptyList()
        val hasTimes = timestamps.size == tokens.size && timestamps.any { it > 0f }
        data class Acc(var text: String, val start: Double, var end: Double)
        val words = ArrayList<Acc>()
        for (i in tokens.indices) {
            val raw = tokens[i]
            if (raw.isBlank()) continue
            val bpeStart = raw.startsWith("▁") || raw.startsWith("Ġ")
            val clean = raw.replace("▁", " ").replace("Ġ", " ").trim()
            if (clean.isEmpty()) continue
            val start = if (hasTimes) maxOf(0f, timestamps[i]) * 1000.0 else -1.0
            val end = if (hasTimes) (maxOf(0f, timestamps[i]) + maxOf(0f, durations.getOrElse(i) { 0.08f })) * 1000.0 else -1.0
            val punctuation = clean.all { !it.isLetterOrDigit() }
            if (words.isEmpty() || bpeStart) {
                if (words.isNotEmpty() && punctuation) {
                    words[words.lastIndex].text += clean
                    words[words.lastIndex].end = maxOf(words[words.lastIndex].end, end)
                } else {
                    words.add(Acc(clean, start, end))
                }
            } else {
                words[words.lastIndex].text += clean
                words[words.lastIndex].end = maxOf(words[words.lastIndex].end, end)
            }
        }
        return words.filter { it.text.isNotBlank() }.map { TimedToken(it.text, it.start, it.end, 1.0) }
    }

    /**
     * Transcribe the decoded PCM with sherpa-onnx, then run the local forced aligner when installed.
     * Returns word-level lyric events; fails loudly when the model or call fails.
     */
    suspend fun transcribeAndAlign(
        pcm: FloatArray,
        sampleRate: Int,
        offsetMs: Double = 0.0,
        progress: (String) -> Unit = {},
    ): TranscriptionOutcome = withContext(Dispatchers.Default) {
        val pcm16k = Dsp.resampleLinear(pcm, sampleRate, 16000)
        progress("Loading local speech model...")
        val recognizer = buildRecognizer()
        val recognized: Pair<String, List<TimedToken>> = try {
            val stream = recognizer.createStream()
            try {
                stream.acceptWaveform(pcm16k, 16000)
                progress("Transcribing ${"%.1f".format(pcm16k.size / 16000.0)} s of audio locally...")
                recognizer.decode(stream)
                val result = recognizer.getResult(stream)
                result.text.trim() to tokensToTimedWords(result.tokens, result.timestamps, result.durations)
            } finally {
                stream.release()
            }
        } catch (e: Exception) {
            throw LyricsEngineException("Offline transcription failed: ${e.message}", e)
        } finally {
            try { recognizer.release() } catch (_: Exception) {}
        }
        val text = recognized.first
        val timedTokens = recognized.second
        if (text.isEmpty()) throw LyricsEngineException("No vocals were recognized in this audio. Try a cleaner vocal mix.")

        // Local forced alignment when an fa-model is installed.
        var alignerIntervals: List<Pair<String, Pair<Double, Double>>>? = null
        var alignerUsed = false
        var note = ""
        val alignerStatus = status(ModelKind.ALIGNER)
        if (alignerStatus.installed) {
            progress("Forced-aligning ${timedTokens.size} words locally...")
            try {
                alignerIntervals = runForcedAligner(pcm16k, text)
                alignerUsed = alignerIntervals.isNotEmpty()
                if (!alignerUsed) note = "Forced aligner returned no word boundaries; using recognizer timestamps."
            } catch (e: Exception) {
                note = "Forced aligner failed (${e.message}); using recognizer timestamps."
            }
        } else {
            note = "No forced-aligner model installed; using word timestamps from the offline recognizer."
        }

        val result = buildLyricsTrack(text, alignerIntervals, timedTokens, pcm, sampleRate, offsetMs)
        TranscriptionOutcome(result, text, alignerUsed, timedTokens.size, note)
    }

    private fun runForcedAligner(pcm16k: FloatArray, text: String): List<Pair<String, Pair<Double, Double>>> {
        val d = dir(ModelKind.ALIGNER)
        val lexicon = findFile(d) { it.endsWith("lexicon.txt") || it == "lexicon" }?.absolutePath ?: ""
        val modelDir = findFile(d) { it == "meta.json" }?.parentFile ?: d
        val config = ForcedAlignerConfig(modelDir = modelDir.absolutePath, lexicon = lexicon, debug = false)
        val aligner = ForcedAligner(config = config)
        try {
            val stream = aligner.createStream()
            val result = try {
                stream.acceptWaveform(pcm16k, 16000)
                aligner.compute(stream, text)
            } finally {
                stream.release()
            }
            val wordsTier = result.tiers.firstOrNull { it.name.equals("words", ignoreCase = true) } ?: result.tiers.lastOrNull()
            return wordsTier?.intervals?.map { interval ->
                interval.text to Pair(interval.start * 1000.0, interval.end * 1000.0)
            } ?: emptyList()
        } finally {
            try { aligner.release() } catch (_: Exception) {}
        }
    }
}
