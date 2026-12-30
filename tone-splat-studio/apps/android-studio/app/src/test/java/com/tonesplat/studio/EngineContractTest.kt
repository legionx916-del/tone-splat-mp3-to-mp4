package com.tonesplat.studio

import com.tonesplat.studio.engine.BandSource
import com.tonesplat.studio.engine.DerivedAssetRefs
import com.tonesplat.studio.engine.Dsp
import com.tonesplat.studio.engine.EffectKind
import com.tonesplat.studio.engine.Histogram
import com.tonesplat.studio.engine.ImpastoDeriver
import com.tonesplat.studio.engine.LayerModulation
import com.tonesplat.studio.engine.LayerIds
import com.tonesplat.studio.engine.Lyrics
import com.tonesplat.studio.engine.NewProjectInput
import com.tonesplat.studio.engine.ProjectBundle
import com.tonesplat.studio.engine.Resolution
import com.tonesplat.studio.engine.StudioJson
import com.tonesplat.studio.engine.applyPreset
import com.tonesplat.studio.engine.auditFrameTimestamps
import com.tonesplat.studio.engine.createStudioProject
import com.tonesplat.studio.engine.number
import com.tonesplat.studio.engine.parseProjectJson
import com.tonesplat.studio.engine.ptsUs
import com.tonesplat.studio.engine.resolveLayerModulation
import com.tonesplat.studio.engine.savePreset
import com.tonesplat.studio.engine.sha256Hex
import com.tonesplat.studio.engine.toJson
import com.tonesplat.studio.engine.totalFrames
import com.tonesplat.studio.engine.validateProject
import com.tonesplat.studio.engine.withPlayhead
import kotlinx.serialization.encodeToString
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File

class EngineContractTest {
    private val shaA = "a".repeat(64)
    private val shaB = "b".repeat(64)

    private fun project() = createStudioProject(
        NewProjectInput(
            title = "Golden Test", fps = 30, sampleRate = 48000, audioDurationSec = 8.0,
            sourceArtworkRef = "artwork/$shaA.png", sourceArtworkSha256 = shaA,
            derivedAssets = DerivedAssetRefs("derived/$shaA.height.png", "derived/$shaA.normal.png", "derived/$shaA.pin.png"),
            audioSidecarRef = "audio/$shaB.wav", audioSha256 = shaB, audioMime = "audio/wav", artworkMime = "image/png",
        )
    )

    @Test
    fun integerTimingContract() {
        assertEquals(10_800, totalFrames(180.0, 60))
        assertEquals(240, totalFrames(8.0, 30))
        assertEquals(0L, ptsUs(0, 60))
        assertEquals(16_666L, ptsUs(1, 60))
        assertEquals(50_000L, ptsUs(3, 60))
        assertEquals(179_983_333L, ptsUs(10_799, 60))
        assertEquals(33_333L, ptsUs(1, 30))
    }

    @Test
    fun droppedAndShiftedFrameAudit() {
        val submitted = (0 until 10).map { ptsUs(it, 30) }
        assertTrue(auditFrameTimestamps(submitted, submitted).ok)
        val dropped = submitted.filterIndexed { i, _ -> i != 4 }
        val drop = auditFrameTimestamps(submitted, dropped)
        assertFalse(drop.ok)
        assertTrue(drop.message.contains("failed"))
        val shifted = submitted.toMutableList().also { it[2] += 1 }
        val shift = auditFrameTimestamps(submitted, shifted)
        assertFalse(shift.ok)
        assertEquals(2, shift.mismatches.first().frameIndex)
        assertEquals(submitted[2] + 1, shift.mismatches.first().muxedPtsUs)
        assertFalse(auditFrameTimestamps(submitted, null).ok)
    }

    @Test
    fun projectFactoryValidatesAndSerializesV1() {
        val p = project()
        assertTrue(validateProject(p).errors.toString(), validateProject(p).ok)
        assertEquals("studio-project.v1", p.format)
        assertEquals(240, p.frameCount)
        assertEquals(0L, p.ptsUs)
        assertEquals(8, p.layers.size)
        assertEquals(8, p.layers.map { it.kind }.toSet().size)
        val json = p.toJson()
        for (key in listOf("format", "fps", "sampleRate", "frameIndex", "ptsUs", "sourceArtworkRef", "sourceArtworkSha256", "derivedAssets", "audioSidecarRef", "layers", "lyricsTrack", "enabled", "offsetMs", "styleId", "exportVisible", "events")) {
            assertTrue("Missing $key in project JSON", json.contains("\"$key\""))
        }
        val back = parseProjectJson(json)
        assertEquals(p, back)
        val bad = p.copy(ptsUs = 1L)
        assertFalse(validateProject(bad).ok)
        val playHead = p.withPlayhead(17)
        assertEquals(566_666L, playHead.ptsUs)
        assertTrue(validateProject(playHead).ok)
        val big = createStudioProject(
            NewProjectInput(fps = 60, sampleRate = 48000, audioDurationSec = 180.0, sourceArtworkRef = "artwork/$shaA.png",
                sourceArtworkSha256 = shaA, derivedAssets = p.derivedAssets, audioSidecarRef = "audio/$shaB.mp3", audioSha256 = shaB,
                audioMime = "audio/mpeg", artworkMime = "image/png")
        )
        assertEquals(10_800, big.frameCount)
        assertEquals(180.0, big.durationSec, 0.0)
    }

    @Test
    fun modulationResolvesEveryEffectAndHonorsExportVisible() {
        val p = project()
        val frame = com.tonesplat.studio.engine.AudioFeatureFrame(1.0, 30, 0.8, 0.4, 0.2, 0.5, 0.9, 0.25, 2)
        for (layer in p.layers) {
            assertTrue(layer.number("__missing", 1.0) >= 0)
            val live = resolveLayerModulation(layer, frame, exported = false)
            assertTrue("${layer.kind} drive", live.drive > 0.0)
            val hidden = resolveLayerModulation(layer.copy(exportVisible = false), frame, exported = true)
            assertEquals(0.0, hidden.drive, 0.0)
            assertFalse(hidden.active)
            assertTrue(resolveLayerModulation(layer.copy(exportVisible = false), frame, exported = false).active)
            val off = resolveLayerModulation(layer.copy(enabled = false), frame, exported = false)
            assertEquals(0.0, off.drive, 0.0)
        }
        // Serialized field names of the contract.
        val mod = LayerModulation(LayerIds.RIPPLES, com.tonesplat.studio.engine.BlendMode.ADD, BandSource.bass, 0.8, com.tonesplat.studio.engine.PinMaskId.focal, 0.6, 3, true)
        val json = StudioJson.encodeToString(mod)
        for (key in listOf("layerId", "blendMode", "bandSource", "intensity", "pinMaskId", "flowSpeed", "seed", "exportVisible")) {
            assertTrue("Missing $key in modulation JSON", json.contains("\"$key\""))
        }
    }

    @Test
    fun presetSwitchKeepsTimingAndLyrics() {
        val p = project().withPlayhead(64)
        val ion = p.applyPreset("ion-splay")
        assertEquals("ion-splay", ion.activePresetId)
        assertEquals(64, ion.frameIndex)
        assertEquals(p.ptsUs, ion.ptsUs)
        assertEquals(p.lyricsTrack, ion.lyricsTrack)
        assertEquals(p.sourceArtworkSha256, ion.sourceArtworkSha256)
        assertEquals(0.96, ion.layers.first { it.kind == EffectKind.ripples }.intensity, 0.0)
        assertEquals(0.85, p.layers.first { it.kind == EffectKind.ripples }.intensity, 0.0)
        assertTrue(validateProject(ion).ok)
        val saved = ion.savePreset("my-look", "My Look")
        assertTrue(saved.presets.any { it.id == "my-look" && !it.builtIn })
        assertTrue(validateProject(saved).ok)
    }

    @Test
    fun enhancedLrcRoundTripKeepsWordLevelEndTimes() {
        val lrc = """
            [00:01.00]<00:01.00>Hold <00:01.30>the <00:01.65>light<00:02.00>
            [00:04.25]<00:04.25>Let <00:04.55>it <00:04.75>splat<00:05.20>
        """.trimIndent()
        val (offset, events) = Lyrics.parseLrc(lrc)
        assertEquals(0.0, offset, 0.0)
        assertEquals(2, events.size)
        assertEquals(listOf("Hold", "the", "light"), events[0].words.map { it.text })
        assertEquals(1300.0, events[0].words[1].startMs, 0.0)
        assertEquals(1650.0, events[0].words[1].endMs, 0.0)
        assertEquals(5200.0, events[1].words[2].endMs, 0.0)
        assertEquals(listOf(0, 1, 2, 3, 4, 5), events.flatMap { it.words }.map { it.index })
        val formatted = Lyrics.formatLrc(com.tonesplat.studio.engine.LyricsTrack(true, 0.0, "editorial", true, events))
        assertTrue(formatted.contains("<00:01.00>Hold"))
        val back = Lyrics.parseLrc(formatted)
        assertEquals(events, back.second)
    }

    @Test
    fun plainLrcAndJsonRoundTrip() {
        val (_, events) = Lyrics.parseLrc("[00:01.00]Hello bright world\n[00:04.50]Second line here\n")
        assertEquals(2, events.size)
        assertEquals(listOf("Hello", "bright", "world"), events[0].words.map { it.text })
        assertEquals(4500.0, events[0].words[2].endMs, 0.0)
        assertEquals(0.0, events[0].words[0].confidence, 0.0)
        val track = com.tonesplat.studio.engine.LyricsTrack(true, 500.0, "bold", true, events)
        val json = Lyrics.exportLyricsJson(track)
        val back = Lyrics.importLyricsJson(json)
        assertEquals(track, back)
        val active = Lyrics.activeLyricAt(back, 1700.0)
        assertEquals("Hello", active.word?.text)
        assertNotNull(active.event)
        assertEquals(-1, Lyrics.activeWordAt(back, 500.0))
    }

    @Test
    fun tokensGroupIntoRealLinesWithoutOverlaps() {
        val events = Lyrics.eventsFromTokens(listOf(
            com.tonesplat.studio.engine.TimedToken(" We", 100.0, 320.0),
            com.tonesplat.studio.engine.TimedToken(" rise.", 300.0, 600.0),
            com.tonesplat.studio.engine.TimedToken(" We", 900.0, 1100.0),
            com.tonesplat.studio.engine.TimedToken(" fall.", 1100.0, 1500.0),
            com.tonesplat.studio.engine.TimedToken(" Again", 1600.0, 2100.0),
        ))
        assertEquals(listOf("We rise.", "We fall.", "Again"), events.map { it.text })
        assertEquals(listOf(0, 1, 2, 3, 4), events.flatMap { it.words }.map { it.index })
        for (e in events) for (i in 1 until e.words.size) assertTrue(e.words[i].startMs >= e.words[i - 1].endMs)
    }

    @Test
    fun dartEnergyAlignmentKeepsRecognizedTokens() {
        val pcm = FloatArray(48000) { (kotlin.math.sin(it * 0.2) * (if (it in 12000..24000) 0.5 else 0.02)).toFloat() }
        val result = com.tonesplat.studio.engine.buildLyricsTrack(
            "one two three", null,
            listOf(com.tonesplat.studio.engine.TimedToken("one", 200.0, 500.0), com.tonesplat.studio.engine.TimedToken("two", 600.0, 900.0), com.tonesplat.studio.engine.TimedToken("three", 1000.0, 1400.0)),
            pcm, 48000,
        )
        assertEquals(1, result.track.events.size)
        assertEquals("one two three", result.track.events[0].text)
        assertTrue(result.usedEnergySnap)
    }

    @Test
    fun impastoNeverMutatesSourceAndIsDeterministic() {
        val w = 64; val h = 48
        val src = IntArray(w * h) { i ->
            val x = i % w; val y = i / w
            val ridge = (kotlin.math.sin(x * 0.45) * kotlin.math.cos(y * 0.36) * 40).toInt()
            val r = (120 + x * 1.5 + ridge).toInt().coerceIn(0, 255)
            val g = (80 + y * 2.2 + ridge * 0.5).toInt().coerceIn(0, 255)
            val b = (170 - x + ridge * 0.4).toInt().coerceIn(0, 255)
            (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }
        val before = src.copyOf()
        val a = ImpastoDeriver.derivePixels(src, w, h)
        assertArrayEquals(before, src)
        val b = ImpastoDeriver.derivePixels(src, w, h)
        assertArrayEquals(a.heightMap, b.heightMap)
        assertArrayEquals(a.normalMap, b.normalMap)
        assertArrayEquals(a.pinMask, b.pinMask)
        val heights = a.heightMap.map { (it ushr 16) and 0xFF }.toSet()
        assertTrue("Height map is flat", heights.size > 40)
        assertTrue("Normals must point toward the viewer", a.normalMap.all { (it and 0xFF) >= 128 })
        val center = (h / 2) * w + w / 2
        assertTrue("Focal centre pin is weak", ((a.pinMask[center] ushr 8) and 0xFF) > 200)
        assertTrue("Combined centre pin is weak", ((a.pinMask[center] ushr 24) and 0xFF) > 150)
        assertTrue("Border pin is weak", (a.pinMask[0] and 0xFF) > 200)
    }

    @Test
    fun bundleRoundTripCarriesProjectAndAssets() {
        val p = project()
        val assets = mapOf(
            p.sourceArtworkRef to byteArrayOf(1, 2, 3, 4),
            p.audioSidecarRef to "not-real-audio-test-bytes".toByteArray(),
            p.derivedAssets.heightMapRef to byteArrayOf(5),
            p.derivedAssets.normalMapRef to byteArrayOf(6),
            p.derivedAssets.pinMaskRef to byteArrayOf(7),
        )
        val out = ByteArrayOutputStream()
        ProjectBundle.write(p, assets, out)
        val loaded = ProjectBundle.read(ByteArrayInputStream(out.toByteArray()))
        assertEquals(p, loaded.project)
        assertArrayEquals(assets[p.sourceArtworkRef], loaded.assets[p.sourceArtworkRef])
        val missing = assets - p.audioSidecarRef
        var threw = false
        try { ProjectBundle.write(p, missing, ByteArrayOutputStream()) } catch (e: IllegalArgumentException) { threw = true }
        assertTrue("Bundle must reject missing audio", threw)
    }

    @Test
    fun sha256AndHistogramHelpers() {
        assertEquals("2cf24dba5fb0a30e26e83b2ac5b9e29e1b161e5c1fa7425e73043362938b9824", sha256Hex("hello".toByteArray()))
        val a = ByteArray(64 * 4) { i ->
            when (i % 4) { 0 -> ((i / 4) * 4).toByte(); 1 -> (255 - (i / 4) * 3).toByte(); 2 -> 120; else -> 255.toByte() }
        }
        val h = Histogram.fromRgba(a, 16)
        assertTrue(Histogram.compare(h, h).ok)
        val white = ByteArray(64 * 4) { i -> if (i % 4 == 3) 255.toByte() else 250.toByte() }
        assertFalse(Histogram.compare(h, Histogram.fromRgba(white, 16)).ok)
    }

    @Test
    fun commitedShadersMatchCanonicalSource() {
        val root = File(System.getProperty("tonesplat.root") ?: ".").let { if (File(it, "packages/engine-core").exists()) it else File(it, "../..").canonicalFile }
        for (name in listOf("studio.vert.glsl", "studio.frag.glsl")) {
            val canonical = File(root, "packages/engine-core/shaders/$name").readText()
            val generated = File(root, "apps/android-studio/app/build/generated/engineAssets/shaders/$name")
            assertTrue("Generated shader missing; syncEngineShaders must run before tests: ${generated.absolutePath}", generated.exists())
            assertEquals("Shader drift in $name; Android must compile the canonical file unchanged", canonical, generated.readText())
        }
    }
}
