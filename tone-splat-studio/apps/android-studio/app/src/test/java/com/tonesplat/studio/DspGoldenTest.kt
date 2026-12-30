package com.tonesplat.studio

import com.tonesplat.studio.engine.AudioFeatureFrame
import com.tonesplat.studio.engine.Dsp
import com.tonesplat.studio.engine.LyricsTrack
import com.tonesplat.studio.engine.StudioJson
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Regenerates the reference PCM from packages/engine-core/scripts/referenceSignal.ts
 * and compares every AudioFeatureFrame with the golden fixture from the TypeScript engine.
 */
class DspGoldenTest {
    private val root: File = File(System.getProperty("tonesplat.root") ?: ".").let {
        if (File(it, "packages/engine-core").exists()) it else File(it, "../..").canonicalFile
    }
    private val twoPi = 2.0 * Math.PI
    private val kickTimes = doubleArrayOf(0.25, 0.75, 1.25, 1.75, 2.25, 2.75, 3.25, 3.75, 4.25, 4.75, 5.25, 5.75, 6.25, 6.75, 7.25, 7.75)
    private val hatOffsets = doubleArrayOf(0.1, 0.35, 0.6, 0.85)
    private val chords = doubleArrayOf(277.18, 369.99, 554.37)

    private fun referencePcm(): FloatArray {
        val sr = 48000
        val length = sr * 8
        val pcm = FloatArray(length)
        for (n in 0 until length) {
            val t = n.toDouble() / sr
            var s = 0.0
            for (tk in kickTimes) {
                val dt = t - tk
                if (dt >= 0.0 && dt < 0.24) {
                    val phase = twoPi * (48.0 * dt + 90.0 * (1.0 - exp(-dt * 24.0)) / 24.0)
                    s += 0.82 * exp(-dt * 16.0) * sin(phase)
                    s += 0.14 * exp(-dt * 5.0) * sin(twoPi * 65.0 * t)
                }
            }
            val chordEnv = 0.55 + 0.45 * sin(twoPi * 0.6 * t)
            for (f in chords) s += 0.06 * sin(twoPi * f * t) * chordEnv
            s += 0.022 * sin(twoPi * 3520.0 * t) * (0.6 + 0.4 * sin(twoPi * 2.0 * t))
            val beatIndex = floor((t - 0.25) / 0.5).toInt()
            val beatStart = 0.25 + beatIndex * 0.5
            for (h in hatOffsets.indices) {
                val dt = t - (beatStart + hatOffsets[h])
                if (dt >= 0.0 && dt < 0.05) {
                    var seed = ((n.toLong() * 1664525L + 1013904223L) and 0xFFFFFFFFL)
                    for (j in 0..h) seed = ((seed * 1664525L + 1013904223L) and 0xFFFFFFFFL)
                    val noise = (seed ushr 8) / 8388608.0 - 1.0
                    s += 0.13 * exp(-dt * 70.0) * noise
                }
            }
            pcm[n] = (if (s > 1.0) 1.0 else if (s < -1.0) -1.0 else s).toFloat()
        }
        return pcm
    }

    @Test
    fun matchesTypeScriptGoldenFixtureForEveryFrame() {
        val goldenFile = File(root, "packages/engine-core/fixtures/dsp-golden.json")
        assertTrue("Missing golden fixture ${goldenFile.absolutePath}", goldenFile.exists())
        val golden = Json.parseToJsonElement(goldenFile.readText()).jsonObject
        val sampleRate = golden["sampleRate"]!!.jsonPrimitive.int
        val fps = golden["fps"]!!.jsonPrimitive.int
        val goldenLyrics = StudioJson.decodeFromJsonElement<LyricsTrack>(golden["lyrics"] as JsonObject)
        val pcm = referencePcm()
        val analysis = Dsp.extractAudioFeatures(pcm, sampleRate, fps, goldenLyrics)
        assertEquals(golden["frameCount"]!!.jsonPrimitive.int, analysis.frameCount)
        assertEquals(240, analysis.frameCount)
        assertEquals(golden["bpm"]!!.jsonPrimitive.double, analysis.bpm, 1e-4)
        val frames = golden["frames"]!!.jsonArray
        var worst = 0.0
        for (i in frames.indices) {
            val want = frames[i].jsonObject
            val got = analysis.frames[i]
            assertEquals("frameIndex $i", want["frameIndex"]!!.jsonPrimitive.int, got.frameIndex)
            assertEquals("activeWordIndex $i", want["activeWordIndex"]!!.jsonPrimitive.int, got.activeWordIndex)
            fun check(name: String, expected: Double, actual: Double) {
                val d = abs(expected - actual)
                if (d > worst) worst = d
                assertTrue("frame $i $name expected $expected got $actual (diff $d)", d <= 1.5e-3)
            }
            check("timeSec", want["timeSec"]!!.jsonPrimitive.double, got.timeSec)
            check("bass", want["bass"]!!.jsonPrimitive.double, got.bass)
            check("mids", want["mids"]!!.jsonPrimitive.double, got.mids)
            check("highs", want["highs"]!!.jsonPrimitive.double, got.highs)
            check("rms", want["rms"]!!.jsonPrimitive.double, got.rms)
            check("transient", want["transient"]!!.jsonPrimitive.double, got.transient)
            check("beatPhase", want["beatPhase"]!!.jsonPrimitive.double, got.beatPhase)
        }
        println("DSP golden parity: ${analysis.frameCount} frames, worst absolute delta $worst")
    }

    @Test
    fun referenceSignalMatchesPcmShapeAndPeak() {
        val pcm = referencePcm()
        assertEquals(384_000, pcm.size)
        val peak = pcm.maxOf { abs(it) }
        assertTrue("Reference PCM must be audible, peak=$peak", peak > 0.2f)
        var sum = 0.0
        for (v in pcm) sum += v * v
        assertTrue(sqrt(sum / pcm.size) > 0.05)
    }

    @Test
    fun deterministicAcrossRuns() {
        val pcm = referencePcm()
        val a = Dsp.extractAudioFeatures(pcm, 48000, 30)
        val b = Dsp.extractAudioFeatures(pcm, 48000, 30)
        assertEquals(a.frames, b.frames)
        assertEquals(a.bpm, b.bpm, 0.0)
    }

    @Test
    fun featureContractHasExactFields() {
        val frame = AudioFeatureFrame(0.0, 0, 0.1, 0.2, 0.3, 0.4, 0.5, 0.6, -1)
        val names = StudioJson.encodeToString(AudioFeatureFrame.serializer(), frame)
        for (key in listOf("timeSec", "frameIndex", "bass", "mids", "highs", "rms", "transient", "beatPhase", "activeWordIndex")) {
            assertTrue("Missing $key in $names", names.contains("\"$key\""))
        }
    }
}
