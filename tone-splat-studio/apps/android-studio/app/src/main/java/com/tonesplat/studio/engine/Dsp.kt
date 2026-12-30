package com.tonesplat.studio.engine

import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Deterministic PCM envelope extractor. Same constants and order of operations as dsp.ts.
 * Do not add platform clocks or platform smoothing here.
 */
object Dsp {
    const val FFT_SIZE = 2048
    const val FFT_HALF = FFT_SIZE / 2
    val BASS_RANGE = 20.0 to 250.0
    val MIDS_RANGE = 250.0 to 2000.0
    val HIGHS_RANGE = 2000.0 to 16000.0
    const val BASS_GAIN = 8.0
    const val MIDS_GAIN = 18.0
    const val HIGHS_GAIN = 40.0
    const val RMS_GAIN = 4.0
    const val TRANSIENT_GAIN = 2.5
    const val ATTACK = 0.7
    const val RELEASE = 0.18
    const val FLUX_EMA = 0.1
    const val FLUX_THRESHOLD_GAIN = 1.35
    const val MIN_BPM = 70.0
    const val MAX_BPM = 180.0
    const val FALLBACK_BPM = 120.0

    private val hann: DoubleArray = DoubleArray(FFT_SIZE) { k ->
        0.5 - 0.5 * cos(2.0 * Math.PI * k / (FFT_SIZE - 1))
    }

    private fun bandBins(sampleRate: Int, loHz: Double, hiHz: Double): Pair<Int, Int> {
        val binHz = sampleRate.toDouble() / FFT_SIZE
        var lo = ceil(loHz / binHz).toInt()
        var hi = floor(hiHz / binHz).toInt()
        if (lo < 1) lo = 1
        if (hi > FFT_HALF - 1) hi = FFT_HALF - 1
        if (hi < lo) hi = lo
        return lo to hi
    }

    private data class Beat(val bpm: Double, val periodFrames: Int, val offsetFrames: Int)

    private fun estimateBeat(flux: DoubleArray, fps: Int): Beat {
        val n = flux.size
        var maxFlux = 0.0
        var fluxMean = 0.0
        for (v in flux) {
            if (v > maxFlux) maxFlux = v
            fluxMean += v
        }
        fluxMean = if (n > 0) fluxMean / n else 0.0
        val minLag = max(1, Math.round(60.0 * fps / MAX_BPM).toInt())
        val maxLag = max(minLag, Math.round(60.0 * fps / MIN_BPM).toInt())
        if (n < minLag * 2 || maxFlux < 1e-6) {
            return Beat(FALLBACK_BPM, max(1, Math.round(60.0 * fps / FALLBACK_BPM).toInt()), 0)
        }
        var bestLag = -1
        var bestCorr = 0.0
        var lag = minLag
        while (lag <= maxLag) {
            if (lag >= n) break
            var corr = 0.0
            for (i in lag until n) corr += (flux[i] - fluxMean) * (flux[i - lag] - fluxMean)
            if (corr > bestCorr) {
                bestCorr = corr
                bestLag = lag
            }
            lag++
        }
        if (bestLag < 0) return Beat(FALLBACK_BPM, max(1, Math.round(60.0 * fps / FALLBACK_BPM).toInt()), 0)
        var offsetFrames = 0
        var bestScore = -1.0
        for (offset in 0 until bestLag) {
            var score = 0.0
            var i = offset
            while (i < n) {
                score += flux[i]
                i += bestLag
            }
            if (score > bestScore) {
                bestScore = score
                offsetFrames = offset
            }
        }
        return Beat(60.0 * fps / bestLag, bestLag, offsetFrames)
    }

    /** Returns one active global word index per frame, honoring lyrics offsetMs. */
    fun activeWordsPerFrame(frameCount: Int, fps: Int, lyrics: LyricsTrack?): IntArray {
        val out = IntArray(frameCount) { -1 }
        if (lyrics == null || lyrics.events.isEmpty()) return out
        val words = lyrics.events.flatMap { it.words }
            .filter { it.endMs > it.startMs }
            .sortedBy { it.startMs }
        if (words.isEmpty()) return out
        val offset = lyrics.offsetMs
        var wi = 0
        for (f in 0 until frameCount) {
            val tMs = f * 1000.0 / fps
            while (wi < words.size && words[wi].startMs + offset + (words[wi].endMs - words[wi].startMs) <= tMs) wi++
            if (wi < words.size) {
                val w = words[wi]
                if (tMs >= w.startMs + offset && tMs < w.endMs + offset) out[f] = w.index
            }
        }
        return out
    }

    fun extractAudioFeatures(
        pcm: FloatArray,
        sampleRate: Int,
        fps: Int,
        lyrics: LyricsTrack? = null,
        maxFrames: Int? = null,
    ): AudioAnalysis {
        require(sampleRate > 0) { "sampleRate must be a positive integer" }
        require(fps > 0) { "fps must be a positive integer" }
        require(pcm.isNotEmpty()) { "PCM buffer is empty" }
        val durationSec = pcm.size.toDouble() / sampleRate
        val frameCount = min(totalFrames(durationSec, fps), maxFrames ?: Int.MAX_VALUE)
        val activeWords = activeWordsPerFrame(frameCount, fps, lyrics)
        val re = DoubleArray(FFT_SIZE)
        val im = DoubleArray(FFT_SIZE)
        val mag = DoubleArray(FFT_HALF)
        val prevMag = DoubleArray(FFT_HALF)
        val flux = DoubleArray(frameCount)
        val frames = ArrayList<AudioFeatureFrame>(frameCount)
        val (bassLo, bassHi) = bandBins(sampleRate, BASS_RANGE.first, BASS_RANGE.second)
        val (midLo, midHi) = bandBins(sampleRate, MIDS_RANGE.first, MIDS_RANGE.second)
        val (highLo, highHi) = bandBins(sampleRate, HIGHS_RANGE.first, HIGHS_RANGE.second)
        var prevBass = 0.0
        var prevMids = 0.0
        var prevHighs = 0.0
        var prevRms = 0.0
        var meanFlux = 0.0

        for (frameIndex in 0 until frameCount) {
            // Window starts at the frame's time. Partly padded frames near the end keep zeros.
            val start = floor(frameIndex.toDouble() * sampleRate / fps).toInt()
            var sumSquares = 0.0
            for (k in 0 until FFT_SIZE) {
                val idx = start + k
                val s = if (idx < pcm.size) pcm[idx].toDouble() else 0.0
                sumSquares += s * s
                re[k] = s * hann[k]
                im[k] = 0.0
            }
            Fft.transform(re, im)
            for (k in 0 until FFT_HALF) {
                mag[k] = sqrt(re[k] * re[k] + im[k] * im[k]) / FFT_HALF
            }
            fun bandRms(lo: Int, hi: Int): Double {
                var sum = 0.0
                for (k in lo..hi) sum += mag[k] * mag[k]
                return sqrt(sum / (hi - lo + 1))
            }
            fun smooth(prev: Double, cur: Double): Double = prev + (if (cur > prev) ATTACK else RELEASE) * (cur - prev)

            prevBass = smooth(prevBass, bandRms(bassLo, bassHi))
            prevMids = smooth(prevMids, bandRms(midLo, midHi))
            prevHighs = smooth(prevHighs, bandRms(highLo, highHi))
            val rmsRaw = sqrt(sumSquares / FFT_SIZE)
            prevRms = smooth(prevRms, rmsRaw)

            var fluxSum = 0.0
            for (k in 0 until FFT_HALF) {
                val diff = mag[k] - prevMag[k]
                if (diff > 0.0) fluxSum += diff
                prevMag[k] = mag[k]
            }
            flux[frameIndex] = fluxSum
            val threshold = 0.001 + meanFlux * FLUX_THRESHOLD_GAIN
            val transient = 1.0 - exp(-max(0.0, fluxSum - threshold) * TRANSIENT_GAIN)
            meanFlux = meanFlux * (1.0 - FLUX_EMA) + fluxSum * FLUX_EMA

            frames.add(
                AudioFeatureFrame(
                    timeSec = frameIndex.toDouble() / fps,
                    frameIndex = frameIndex,
                    bass = clamp01(1.0 - exp(-prevBass * BASS_GAIN)),
                    mids = clamp01(1.0 - exp(-prevMids * MIDS_GAIN)),
                    highs = clamp01(1.0 - exp(-prevHighs * HIGHS_GAIN)),
                    rms = clamp01(1.0 - exp(-prevRms * RMS_GAIN)),
                    transient = clamp01(transient),
                    beatPhase = 0.0,
                    activeWordIndex = activeWords[frameIndex],
                )
            )
        }

        val beat = estimateBeat(flux, fps)
        val result = frames.mapIndexed { i, f ->
            val shifted = i - beat.offsetFrames
            val mod = ((shifted % beat.periodFrames) + beat.periodFrames) % beat.periodFrames
            f.copy(beatPhase = mod.toDouble() / beat.periodFrames)
        }
        return AudioAnalysis(result, beat.bpm, frameCount, durationSec, fps, sampleRate)
    }

    /** 16 kHz mono resample used by local speech models. Linear interpolation, deterministic. */
    fun resampleLinear(pcm: FloatArray, fromRate: Int, toRate: Int): FloatArray {
        if (fromRate == toRate) return pcm.copyOf()
        val outLength = max(1, Math.round(pcm.size.toDouble() * toRate / fromRate).toInt())
        val out = FloatArray(outLength)
        val ratio = fromRate.toDouble() / toRate
        for (i in 0 until outLength) {
            val pos = i * ratio
            val i0 = floor(pos).toInt()
            val i1 = min(pcm.size - 1, i0 + 1)
            val frac = pos - i0
            out[i] = (pcm[min(i0, pcm.size - 1)] * (1.0 - frac) + pcm[i1] * frac).toFloat()
        }
        return out
    }

    /** Downmix interleaved stereo PCM to mono. */
    fun downmixInterleaved(interleaved: FloatArray, channels: Int): FloatArray {
        require(channels > 0) { "channels must be positive" }
        if (channels == 1) return interleaved.copyOf()
        val frames = interleaved.size / channels
        val out = FloatArray(frames)
        for (i in 0 until frames) {
            var sum = 0f
            for (c in 0 until channels) sum += interleaved[i * channels + c]
            out[i] = sum / channels
        }
        return out
    }
}
