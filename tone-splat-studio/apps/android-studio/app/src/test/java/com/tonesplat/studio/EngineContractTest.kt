package com.tonesplat.studio

import com.tonesplat.studio.engine.AudioFeatureFrame
import com.tonesplat.studio.engine.BandSource
import com.tonesplat.studio.engine.DerivedAssetRefs
import com.tonesplat.studio.engine.OverlayKind
import com.tonesplat.studio.engine.TimelineClip
import com.tonesplat.studio.engine.TimelineCutMode
import com.tonesplat.studio.engine.TimelineEffect
import com.tonesplat.studio.engine.TimelineEffectKind
import com.tonesplat.studio.engine.TimelineLengthMode
import com.tonesplat.studio.engine.TimelineState
import com.tonesplat.studio.engine.TransitionKind
import com.tonesplat.studio.engine.arrangeClipsToBeats
import com.tonesplat.studio.engine.arrangeClipsToSections
import com.tonesplat.studio.engine.beatEnvelope
import com.tonesplat.studio.engine.bringClipToFront
import com.tonesplat.studio.engine.detectSections
import com.tonesplat.studio.engine.sendClipToBack
import com.tonesplat.studio.engine.trimClipStart
import com.tonesplat.studio.engine.detectBeats
import com.tonesplat.studio.engine.ensureTimeline
import com.tonesplat.studio.engine.exportDurationSec
import com.tonesplat.studio.engine.resolveTimelineEffects
import com.tonesplat.studio.engine.toUniforms
import com.tonesplat.studio.engine.validateTimeline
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
import kotlinx.serialization.decodeFromString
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
        for (key in listOf("format", "fps", "sampleRate", "frameIndex", "ptsUs", "sourceArtworkRef", "sourceArtworkSha256", "derivedAssets", "audioSidecarRef", "layers", "lyricsTrack", "enabled", "offsetMs", "styleId", "exportVisible", "events", "timeline", "liquidMirror", "beatDecay", "exportPresetId")) {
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
    fun timelineRoundTripsWithWebFieldNames() {
        val p = project()
        assertNotNull(p.timeline)
        assertEquals(1, p.timeline!!.effects.size)
        assertEquals(TimelineEffectKind.liquidMirror, p.timeline!!.effects[0].kind)
        assertEquals("youtube", p.timeline!!.exportPresetId)
        val back = parseProjectJson(p.toJson())
        assertEquals(p.timeline, back.timeline)
        // A timeline written by Web Studio must decode on Android unchanged.
        val webTimeline = """{"clips":[{"id":"clip-a","assetRef":"clips/a.png","name":"Photo","startSec":0.0,"endSec":4.0,"layer":0,"transition":"splatWipe","transitionSec":0.6,"opacity":1.0,"scale":1.0}],"effects":[{"id":"fx-1","kind":"drizzle","intensity":0.6,"startSec":0.0,"endSec":8.0,"enabled":true,"beatDecay":5},{"id":"fx-2","kind":"bubbles","intensity":0.6,"startSec":0.0,"endSec":8.0,"enabled":true,"beatDecay":4},{"id":"fx-3","kind":"liquidMirror","intensity":0.7,"startSec":0.0,"endSec":8.0,"enabled":true,"beatDecay":3}],"overlays":[{"id":"overlay-1","kind":"text","text":"TONE-SPLAT","startSec":0.0,"endSec":4.0,"x":0.5,"y":0.16,"size":0.07,"color":"#ffffff"}],"beats":[{"id":"beat-1","timeSec":0.5,"source":"auto","strength":0.9}],"cutMode":"bar","lengthMode":"30","snapToBeats":true,"sectionIntensity":true,"exportPresetId":"tiktok-reels-shorts"}"""
        val parsed = StudioJson.decodeFromString<TimelineState>(webTimeline)
        assertEquals(TimelineLengthMode.s30, parsed.lengthMode)
        assertEquals(TransitionKind.splatWipe, parsed.clips[0].transition)
        assertEquals(OverlayKind.text, parsed.overlays[0].kind)
        assertEquals(3, parsed.effects.size)
        val round = parseProjectJson(p.copy(timeline = parsed).toJson())
        assertEquals(parsed, round.timeline)
        assertTrue(validateTimeline(round.timeline, round.durationSec).isEmpty())
        assertTrue(ensureTimeline(null, 8.0).effects.map { it.kind } == listOf(TimelineEffectKind.liquidMirror))
    }

    @Test
    fun timelineEffectsStackPerKindAndHonorWindows() {
        val t = TimelineState(
            effects = listOf(
                TimelineEffect("a", TimelineEffectKind.drizzle, 0.5, 0.0, 8.0, true, 5.0),
                TimelineEffect("b", TimelineEffectKind.drizzle, 0.9, 0.0, 8.0, true, 2.0),
                TimelineEffect("c", TimelineEffectKind.glitch, 0.5, 0.0, 8.0, false, 14.0),
                TimelineEffect("d", TimelineEffectKind.bubbles, 0.5, 0.0, 2.0, true, 4.0),
            )
        )
        val frame = AudioFeatureFrame(1.0, 30, 0.8, 0.4, 0.2, 0.5, 0.9, 0.25, -1)
        val high = resolveTimelineEffects(t, 1.0, frame, 120.0, 1.0)
        // Full-energy section: 0.9 * (0.55 + 0.85) clamps to 1.0. Stacked copies take the max.
        assertEquals(1.0, high.values[TimelineEffectKind.drizzle]!!, 1e-9)
        assertEquals(0.0, high.values[TimelineEffectKind.glitch] ?: 0.0, 0.0)
        assertEquals(maxOf(beatEnvelope(0.25, 0.5, 5.0), beatEnvelope(0.25, 0.5, 2.0)), high.beat[TimelineEffectKind.drizzle]!!, 1e-9)
        val mid = resolveTimelineEffects(t, 1.0, frame, 120.0, 0.5).values[TimelineEffectKind.drizzle]!!
        assertEquals(0.9 * (0.55 + 0.85 * 0.5), mid, 1e-9)
        assertEquals(null, resolveTimelineEffects(t, 2.5, frame, 120.0, 1.0).values[TimelineEffectKind.bubbles])
        // Calm section scales every drive down.
        val calm = resolveTimelineEffects(t, 1.0, frame, 120.0, 0.0).values[TimelineEffectKind.drizzle]!!
        assertEquals(0.9 * 0.55, calm, 1e-9)
        val u = high.toUniforms()
        assertEquals(1.0f, u.fxA[1], 1e-6f)
        assertEquals(0.5f * (0.55f + 0.85f), u.fxA[2], 1e-5f)
        assertEquals(0.0f, u.fxA[3], 1e-6f)
        assertEquals(0.0f, u.fxB[0], 1e-6f)
    }

    @Test
    fun timelineBeatsClipsAndLengthFollowWebMath() {
        val frames = (0 until 120).map { i ->
            AudioFeatureFrame(i / 30.0, i, 0.5, 0.3, 0.2, 0.5, if (i == 30) 0.9 else 0.1, (i % 15) / 15.0, -1)
        }
        val beats = detectBeats(frames, 30)
        assertEquals(7, beats.size)
        assertEquals(0.5, beats[0].timeSec, 1e-9)
        assertEquals(true, beats.all { it.source == "auto" })
        val clips = listOf(
            TimelineClip("c1", "clips/a.png", "A", 0.0, 1.0, 0, TransitionKind.cut, 0.0, 1.0, 1.0),
            TimelineClip("c2", "clips/b.png", "B", 1.0, 2.0, 1, TransitionKind.fade, 0.6, 1.0, 1.0),
        )
        val arranged = arrangeClipsToBeats(clips, beats, TimelineCutMode.bar, 4.0)
        assertEquals(0.0, arranged[0].startSec, 1e-9)
        assertEquals(0.5, arranged[0].endSec, 1e-9)
        assertEquals(0.5, arranged[1].startSec, 1e-9)
        assertEquals(4.0, arranged[1].endSec, 1e-9)
        assertEquals(8.0, exportDurationSec(TimelineLengthMode.s15, 8.0), 0.0)
        assertEquals(15.0, exportDurationSec(TimelineLengthMode.s15, 20.0), 0.0)
        assertEquals(30.0, exportDurationSec(TimelineLengthMode.s30, 45.0), 0.0)
        assertEquals(20.0, exportDurationSec(TimelineLengthMode.s30, 20.0), 0.0)
        assertEquals(20.0, exportDurationSec(TimelineLengthMode.whole, 20.0), 0.0)
        val bad = TimelineState(effects = listOf(TimelineEffect("x", TimelineEffectKind.drizzle, 1.5, 0.0, 8.0, true, 5.0)))
        assertTrue(validateTimeline(bad, 8.0).any { it.contains("intensity") })
        assertTrue(validateTimeline(bad.copy(effects = emptyList()), 8.0).isEmpty())
    }

    @Test
    fun clipEditingSectionsAndOrdering() {
        val frames = (0 until 240).map { i ->
            val high = i >= 120
            AudioFeatureFrame(i / 30.0, i, if (high) 0.9 else 0.1, 0.3, 0.2, if (high) 0.9 else 0.15, 0.1, 0.0, -1)
        }
        val sections = detectSections(frames, 30, 8.0)
        assertEquals(2, sections.size)
        assertEquals(0.0, sections.first().startSec, 1e-9)
        assertEquals(8.0, sections.last().endSec, 1e-9)
        assertTrue(sections.last().energy > sections.first().energy)
        assertTrue(sections.first().label.startsWith("CALM"))
        assertTrue(sections.last().label.startsWith("PEAK"))
        val clips = listOf(
            TimelineClip("a", "clips/a.png", "A", 0.0, 2.0, 0, TransitionKind.cut, 0.0, 1.0, 1.0),
            TimelineClip("b", "clips/b.mp4", "B", 2.0, 5.0, 1, TransitionKind.fade, 0.6, 1.0, 1.0, mediaType = "video", sourceStartSec = 0.5),
        )
        assertEquals("a", bringClipToFront(clips, "a").maxBy { it.layer }.id)
        assertEquals("a", sendClipToBack(clips, "a").minBy { it.layer }.id)
        val trimmed = trimClipStart(clips[1], 3.0)
        assertEquals(3.0, trimmed.startSec, 1e-9)
        assertEquals(1.5, trimmed.sourceStartSec!!, 1e-9)
        // Trimming the start of a video cannot move the source offset below zero.
        assertEquals(0.0, trimClipStart(clips[1], 1.0).sourceStartSec!!, 1e-9)
        val arranged = arrangeClipsToSections(clips, sections, 8.0)
        assertEquals(2, arranged.size)
        assertEquals(sections[0].startSec, arranged[0].startSec, 1e-9)
        assertEquals(sections[0].endSec, arranged[0].endSec, 1e-9)
        assertEquals(sections[1].startSec, arranged[1].startSec, 1e-9)
        assertEquals(8.0, arranged[1].endSec, 1e-9)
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
