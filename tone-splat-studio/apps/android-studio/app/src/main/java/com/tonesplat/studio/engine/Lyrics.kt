package com.tonesplat.studio.engine

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlin.math.floor
import kotlin.math.max

data class TimedToken(
    val text: String,
    val startMs: Double,
    val endMs: Double,
    val confidence: Double = 1.0,
)

data class ActiveLyric(
    val event: LyricEvent?,
    val word: LyricWord?,
    val eventIndex: Int,
    val progress: Double,
)

object Lyrics {
    private val wordRe = Regex("""[\p{L}\p{N}]+(?:['’\-][\p{L}\p{N}]+)*|[^\s\p{L}\p{N}]""")
    private val vowelRe = Regex("""[aeiouy]+""")
    private val lineRe = Regex("""^((?:\[[^\]]+\])+)(.*)$""")
    private val stampRe = Regex("""\[([^\]]+)\]""")
    private val wordTagRe = Regex("""<(\d+:\d{1,2}(?:[.:]\d{1,3})?)>""")
    private val tsRe = Regex("""^(\d+):(\d{1,2})(?:[.:](\d{1,3}))?$""")
    private val offsetRe = Regex("""^\[offset:([+-]?\d+)]$""", RegexOption.IGNORE_CASE)

    fun splitWords(text: String): List<String> {
        val raw = wordRe.findAll(text.trim()).map { it.value }.toList()
        val words = ArrayList<String>()
        var i = 0
        while (i < raw.size) {
            val token = raw[i]
            val alnum = token.any { it.isLetterOrDigit() }
            if (alnum) {
                var w = token
                if (i + 1 < raw.size && raw[i + 1].none { it.isLetterOrDigit() }) {
                    w += raw[i + 1]
                    i++
                }
                words.add(w)
            } else if (words.isNotEmpty()) {
                words[words.lastIndex] = words.last() + token
            } else {
                words.add(token)
            }
            i++
        }
        return words
    }

    private fun wordWeight(word: String): Double {
        val letters = word.count { it.isLetterOrDigit() }
        val vowelGroups = vowelRe.findAll(word.lowercase()).count()
        return max(1.0, letters * 0.55 + vowelGroups * 0.8)
    }

    /** Deterministic split for a single line. Real timings come from sherpa-onnx, never from this fallback unless the input has no word tags. */
    fun splitLineTiming(text: String, startMs: Double, endMs: Double): List<TimedToken> {
        val parts = splitWords(text)
        if (parts.isEmpty()) return emptyList()
        val total = max(parts.size * 40.0, endMs - startMs)
        val weights = parts.map { wordWeight(it) }
        val weightSum = weights.sum()
        var cursor = max(0.0, Math.round(startMs).toDouble())
        val end = Math.round(startMs) + Math.round(total)
        return parts.mapIndexed { i, part ->
            val dur = if (i == parts.lastIndex) end - cursor else max(40.0, Math.round(total * weights[i] / weightSum).toDouble())
            val w = TimedToken(part, cursor, cursor + dur, 0.0)
            cursor = w.endMs
            w
        }
    }

    fun reindexEvents(events: List<LyricEvent>): List<LyricEvent> {
        var index = 0
        return events.sortedBy { it.startMs }.mapIndexed { ei, event ->
            val words = event.words.sortedBy { it.startMs }.map { it.copy(index = index++) }
            val startMs = if (words.isNotEmpty()) minOf(event.startMs, words.first().startMs) else event.startMs
            val endMs = if (words.isNotEmpty()) maxOf(event.endMs, words.last().endMs) else event.endMs
            val joined = if (words.isNotEmpty()) words.joinToString(" ") { it.text }.replace(Regex("""\s+([,.!?;:])"""), "$1") else event.text
            LyricEvent(
                id = event.id.ifEmpty { "line-${ei + 1}" },
                startMs = startMs,
                endMs = max(endMs, startMs + 1.0),
                text = joined,
                words = words,
            )
        }
    }

    /** Group ASR tokens into readable lyric lines. Tokens come from sherpa-onnx, never from a mock generator. */
    fun eventsFromTokens(
        tokens: List<TimedToken>,
        maxWordsPerLine: Int = 7,
        maxLineMs: Double = 5000.0,
        gapBreakMs: Double = 700.0,
    ): List<LyricEvent> {
        val clean = tokens
            .map { it.copy(text = it.text.replace(Regex("""\s+"""), " ").trim()) }
            .filter { it.text.isNotEmpty() && it.startMs.isFinite() && it.endMs.isFinite() }
            .map { it.copy(startMs = max(0.0, Math.round(it.startMs).toDouble()), endMs = max(0.0, Math.round(it.endMs).toDouble())) }
            .sortedWith(compareBy<TimedToken> { it.startMs }.thenBy { it.endMs })

        val lines = ArrayList<MutableList<TimedToken>>()
        var current = ArrayList<TimedToken>()
        fun flush() {
            if (current.isNotEmpty()) lines.add(current)
            current = ArrayList()
        }
        val sentenceEnd = Regex("""[.!?…]["')\]]*$""")
        for (token in clean) {
            if (current.isNotEmpty()) {
                val prev = current.last()
                val first = current.first()
                val gap = token.startMs - prev.endMs
                val endsSentence = sentenceEnd.containsMatchIn(prev.text)
                val tooLong = token.endMs - first.startMs > maxLineMs
                val tooMany = current.size >= maxWordsPerLine
                val commaBreak = prev.text.endsWith(",") && current.size >= 3
                if (gap > gapBreakMs || endsSentence || tooLong || tooMany || commaBreak) flush()
            }
            current.add(token)
        }
        flush()

        val events = ArrayList<LyricEvent>()
        for ((li, line) in lines.withIndex()) {
            val words = ArrayList<LyricWord>()
            for ((wi, t) in line.withIndex()) {
                val startMs = max(t.startMs, if (wi > 0) line[wi - 1].endMs else t.startMs)
                var endMs = max(t.endMs, startMs + 20.0)
                if (wi < line.lastIndex) {
                    val nextStart = line[wi + 1].startMs
                    endMs = if (nextStart > startMs) minOf(max(endMs, startMs + 20.0), nextStart) else startMs + 20.0
                }
                words.add(LyricWord(0, t.text, startMs, endMs, t.confidence))
            }
            for (i in 1 until words.size) {
                if (words[i].startMs < words[i - 1].endMs) {
                    var w = words[i]
                    w = w.copy(startMs = words[i - 1].endMs)
                    if (w.endMs <= w.startMs) w = w.copy(endMs = w.startMs + 20.0)
                    words[i] = w
                }
            }
            val text = line.joinToString(" ") { it.text }.replace(Regex("""\s+([,.!?;:])"""), "$1")
            events.add(LyricEvent("line-${li + 1}", words.first().startMs, words.last().endMs, text, words))
        }
        return reindexEvents(events)
    }

    fun activeLyricAt(track: LyricsTrack, timeMs: Double): ActiveLyric {
        if (!track.enabled || track.events.isEmpty()) return ActiveLyric(null, null, -1, 0.0)
        val t = timeMs - track.offsetMs
        val eventIndex = track.events.indexOfFirst { t >= it.startMs && t < it.endMs }
        if (eventIndex < 0) return ActiveLyric(null, null, -1, 0.0)
        val event = track.events[eventIndex]
        val word = event.words.firstOrNull { t >= it.startMs && t < it.endMs }
        val progress = ((t - event.startMs) / max(1.0, event.endMs - event.startMs)).coerceIn(0.0, 1.0)
        return ActiveLyric(event, word, eventIndex, progress)
    }

    fun activeWordAt(track: LyricsTrack, timeMs: Double): Int = activeLyricAt(track, timeMs).word?.index ?: -1

    fun ts(ms: Double): String {
        val safe = max(0L, Math.round(ms))
        val minutes = safe / 60000
        val seconds = (safe % 60000) / 1000
        val centis = (safe % 1000) / 10
        return "%02d:%02d.%02d".format(minutes, seconds, centis)
    }

    fun parseTs(text: String): Double {
        val m = tsRe.matchEntire(text.trim()) ?: return Double.NaN
        val minutes = m.groupValues[1].toDouble()
        val seconds = m.groupValues[2].toDouble()
        val fracRaw = m.groupValues[3]
        val frac = if (fracRaw.isEmpty()) 0.0 else fracRaw.padEnd(3, '0').toDouble()
        return minutes * 60000.0 + seconds * 1000.0 + frac
    }

    /** Word-level enhanced LRC: [mm:ss.xx]<mm:ss.xx>Word <mm:ss.xx>next<mm:ss.xx end> */
    fun formatLrc(track: LyricsTrack): String {
        val lines = ArrayList<String>()
        if (track.offsetMs != 0.0) lines.add("[offset:${Math.round(-track.offsetMs)}]")
        for (event in track.events) {
            val body = if (event.words.isNotEmpty()) {
                event.words.joinToString(" ") { "<${ts(it.startMs)}>${it.text}" } + "<${ts(event.endMs)}>"
            } else event.text
            lines.add("[${ts(event.startMs)}]$body")
        }
        return lines.joinToString("\n") + "\n"
    }

    private data class Pending(val startMs: Double, val body: String)

    /** Parse plain or enhanced LRC. Word tags give true word times; plain lines get deterministic splits marked confidence 0. */
    fun parseLrc(lrc: String): Pair<Double, List<LyricEvent>> {
        var offsetMs = 0.0
        val pending = ArrayList<Pending>()
        for (raw in lrc.replace("\r\n", "\n").replace('\r', '\n').split('\n')) {
            val line = raw.trim()
            if (line.isEmpty()) continue
            offsetRe.matchEntire(line)?.let {
                offsetMs = -it.groupValues[1].toDouble()
                return@let
            }
            if (offsetRe.matches(line)) continue
            val lm = lineRe.matchEntire(line) ?: continue
            val stamps = stampRe.findAll(lm.groupValues[1]).map { parseTs(it.groupValues[1]) }.filter { it.isFinite() }
            for (s in stamps) pending.add(Pending(s, lm.groupValues[2].trim()))
        }
        pending.sortWith(compareBy<Pending> { it.startMs }.thenBy { it.body })

        val events = ArrayList<LyricEvent>()
        for (i in pending.indices) {
            val (startMs, body) = pending[i]
            val nextStart = if (i + 1 < pending.size) pending[i + 1].startMs else startMs + max(2500.0, splitWords(body).size * 420.0)
            var eventEnd = max(startMs + 1.0, nextStart)
            val tags = wordTagRe.findAll(body).toList()
            if (tags.isNotEmpty()) {
                val last = tags.last()
                val trailing = body.substring(last.range.last + 1).trim()
                if (trailing.isEmpty()) {
                    val closeMs = parseTs(last.groupValues[1])
                    if (closeMs > startMs) eventEnd = closeMs
                }
            }
            val words = ArrayList<LyricWord>()
            var text: String
            if (tags.isNotEmpty()) {
                for (t in tags.indices) {
                    val tag = tags[t]
                    val from = tag.range.last + 1
                    val to = if (t + 1 < tags.size) tags[t + 1].range.first else body.length
                    val wordText = body.substring(from, max(from, to)).trim()
                    if (wordText.isEmpty()) continue
                    val s = parseTs(tag.groupValues[1])
                    val e = if (t + 1 < tags.size) max(s + 20.0, parseTs(tags[t + 1].groupValues[1]))
                    else max(s + 20.0, minOf(eventEnd, s + 600.0))
                    words.add(LyricWord(0, wordText, s, e, 1.0))
                }
                text = words.joinToString(" ") { it.text }.replace(Regex("""\s+([,.!?;:])"""), "$1")
            } else {
                text = body.replace(Regex("""<[^>]+>"""), "").trim()
                for (w in splitLineTiming(text, startMs, eventEnd)) {
                    words.add(LyricWord(0, w.text, w.startMs, w.endMs, 0.0))
                }
            }
            val end = if (text.isNotEmpty()) max(eventEnd, words.lastOrNull()?.endMs ?: eventEnd) else eventEnd
            events.add(LyricEvent("line-${events.size + 1}", startMs, end, text, words))
        }
        return offsetMs to reindexEvents(events)
    }

    @Serializable
    private data class LyricsJsonEnvelope(
        val format: String = "tone-splat-lyrics.v1",
        val enabled: Boolean,
        val offsetMs: Double,
        val styleId: String,
        val exportVisible: Boolean,
        val events: List<LyricEvent>,
    )

    fun exportLyricsJson(track: LyricsTrack): String = Json { prettyPrint = true; encodeDefaults = true }.encodeToString(
        LyricsJsonEnvelope(enabled = track.enabled, offsetMs = track.offsetMs, styleId = track.styleId, exportVisible = track.exportVisible, events = track.events)
    )

    fun importLyricsJson(text: String): LyricsTrack {
        val env = Json { ignoreUnknownKeys = true }.decodeFromString<LyricsJsonEnvelope>(text)
        return LyricsTrack(env.enabled, env.offsetMs, env.styleId, env.exportVisible, reindexEvents(env.events))
    }

    /**
     * Energy-aware alignment used only when ASR gives tokens without usable timestamps.
     * It never invents words; it maps the recognized tokens onto the actual vocal RMS envelope.
     */
    fun alignTokensByEnergy(tokens: List<TimedToken>, pcm: FloatArray, sampleRate: Int): List<LyricEvent> {
        if (tokens.isEmpty()) return emptyList()
        if (tokens.all { it.endMs > it.startMs + 20.0 && it.startMs.isFinite() }) return eventsFromTokens(tokens)
        // Build a coarse 10 ms RMS envelope.
        val hop = max(1, sampleRate / 100)
        val env = FloatArray(max(1, pcm.size / hop))
        for (i in env.indices) {
            var sum = 0.0
            val from = i * hop
            val to = minOf(pcm.size, from + hop)
            for (j in from until to) sum += pcm[j] * pcm[j].toDouble()
            env[i] = kotlin.math.sqrt(sum / max(1, to - from)).toFloat()
        }
        val totalMs = pcm.size * 1000.0 / sampleRate
        var cursor = 0.0
        val aligned = tokens.map { token ->
            val estimated = token.text.length * 70.0
            val dur = if (token.endMs > token.startMs + 20.0) token.endMs - token.startMs else estimated
            val start = if (token.startMs.isFinite() && token.startMs > 0.0) token.startMs else cursor
            cursor = (start + dur).coerceAtMost(totalMs)
            // Snap the start to the nearest local RMS peak inside a +/- 80 ms window.
            val centerFrame = (start / 10.0).toInt().coerceIn(0, env.lastIndex)
            var best = centerFrame
            var bestVal = env[centerFrame]
            for (k in max(0, centerFrame - 8)..minOf(env.lastIndex, centerFrame + 8)) {
                if (env[k] > bestVal) { bestVal = env[k]; best = k }
            }
            val snapped = if (bestVal > 0.005f) best * 10.0 else start
            TimedToken(token.text, snapped.coerceAtMost(max(0.0, totalMs - 60.0)), (snapped + dur).coerceAtMost(totalMs), token.confidence)
        }
        return eventsFromTokens(aligned)
    }
}

data class LyricsBuildResult(
    val track: LyricsTrack,
    val asrWords: Int,
    val alignerWords: Int,
    val usedEnergySnap: Boolean,
)

/** Merge recognized transcript tokens with sherpa-onnx ForcedAligner word intervals. */
fun buildLyricsTrack(
    recognizedText: String,
    alignerIntervals: List<Pair<String, Pair<Double, Double>>>?,
    fallbackTokens: List<TimedToken>,
    pcm: FloatArray,
    sampleRate: Int,
    offsetMs: Double = 0.0,
): LyricsBuildResult {
    alignerIntervals?.let { intervals ->
        val words = intervals
            .filter { it.first.isNotBlank() && !it.first.startsWith("<") && it.second.second > it.second.first }
            .map { TimedToken(it.first, it.second.first, it.second.second, 1.0) }
        if (words.isNotEmpty()) {
            val events = Lyrics.eventsFromTokens(words)
            return LyricsBuildResult(LyricsTrack(true, offsetMs, "editorial", true, events), fallbackTokens.size, words.size, false)
        }
    }
    val tokens = if (fallbackTokens.any { it.endMs > it.startMs + 20.0 }) {
        fallbackTokens.map { it.copy(text = it.text) }
    } else {
        // Use recognized text split into words when the recognizer gave no timestamps.
        val words = Lyrics.splitWords(recognizedText)
        val totalMs = pcm.size * 1000.0 / sampleRate
        words.mapIndexed { i, w -> TimedToken(w, totalMs * i / max(1, words.size), totalMs * (i + 1) / max(1, words.size)) }
    }
    val events = Lyrics.alignTokensByEnergy(tokens, pcm, sampleRate)
    return LyricsBuildResult(LyricsTrack(true, offsetMs, "editorial", true, events), fallbackTokens.size, 0, true)
}
