package com.tonesplat.studio

import android.graphics.BitmapFactory
import android.util.Base64
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.tonesplat.studio.engine.AudioFeatureFrame
import com.tonesplat.studio.engine.DerivedAssetRefs
import com.tonesplat.studio.engine.ExportSettings
import com.tonesplat.studio.engine.FrameHistogram
import com.tonesplat.studio.engine.Histogram
import com.tonesplat.studio.engine.ImpastoDeriver
import com.tonesplat.studio.engine.LayerDefinition
import com.tonesplat.studio.engine.NewProjectInput
import com.tonesplat.studio.engine.Resolution
import com.tonesplat.studio.engine.StudioJson
import com.tonesplat.studio.engine.createStudioProject
import com.tonesplat.studio.gl.EglCore
import com.tonesplat.studio.gl.StudioRenderer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Cross-platform shader histogram parity. The same canonical GLSL, project layers, artwork,
 * AudioFeatureFrame, and resolution from packages/engine-core/fixtures/shader-parity-histogram.json
 * are rendered through this GLES 3.0 offscreen context. Result must match the WebGL2 histogram
 * within the fixture's tolerance. Requires a device/emulator because it creates a real EGL context.
 */
@RunWith(AndroidJUnit4::class)
class ShaderParityTest {
    private fun d(jo: JsonObject, key: String): Double = jo[key]!!.jsonPrimitive.double

    private fun parseHistogram(o: JsonObject): FrameHistogram {
        fun arr(key: String): DoubleArray = o[key]!!.jsonArray.map { it.jsonPrimitive.double }.toDoubleArray()
        val mean = o["meanRgb"]!!.jsonArray.map { it.jsonPrimitive.double }.toDoubleArray()
        return FrameHistogram(
            bins = o["bins"]!!.jsonPrimitive.int,
            r = arr("r"), g = arr("g"), b = arr("b"), luma = arr("luma"),
            meanRgb = mean, meanLuma = d(o, "meanLuma"), pixels = o["pixels"]!!.jsonPrimitive.int,
        )
    }

    @Test
    fun canonicalShaderMatchesWebGl2Histogram() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val assets = instrumentation.context.assets
        val fixtureText = try {
            assets.open("shader-parity-histogram.json").bufferedReader().use { it.readText() }
        } catch (_: Exception) {
            null
        }
        assumeTrue("No shader parity fixture installed in androidTest assets yet", fixtureText != null)
        val root = Json.parseToJsonElement(fixtureText!!).jsonObject
        assertTrue(root["fixture"]!!.jsonPrimitive.content.startsWith("shader-parity-histogram"))
        val width = root["width"]!!.jsonPrimitive.int
        val height = root["height"]!!.jsonPrimitive.int
        val frame = StudioJson.decodeFromJsonElement<AudioFeatureFrame>(root["frame"]!!.jsonObject)
        val layers = Json { ignoreUnknownKeys = false }.decodeFromJsonElement<List<LayerDefinition>>(root["layers"]!!)
        val expected = parseHistogram(root["histogram"]!!.jsonObject)
        val tolerance = root["tolerance"]?.jsonPrimitive?.double ?: 0.055
        val artworkBytes = Base64.decode(root["artworkBase64"]!!.jsonPrimitive.content, Base64.DEFAULT)
        val source = BitmapFactory.decodeByteArray(artworkBytes, 0, artworkBytes.size)
        assertTrue("Fixture artwork failed to decode", source != null)
        val src = source!!
        val derived = ImpastoDeriver.derive(src)

        val sha = "a".repeat(64)
        val project = createStudioProject(
            NewProjectInput(
                title = "Shader Parity", fps = 30, sampleRate = 48000, audioDurationSec = 8.0,
                resolution = Resolution(width, height),
                sourceArtworkRef = "artwork/$sha.png", sourceArtworkSha256 = sha,
                derivedAssets = DerivedAssetRefs("derived/$sha.height.png", "derived/$sha.normal.png", "derived/$sha.pin.png"),
                audioSidecarRef = "audio/$sha.wav", audioSha256 = sha, audioMime = "audio/wav", artworkMime = "image/png",
            )
        ).copy(
            layers = layers,
            seed = root["seed"]?.jsonPrimitive?.int ?: 1337,
            exportSettings = ExportSettings(width = width, height = height),
            resolution = Resolution(width, height),
        )

        val vert = assets.open("shaders/studio.vert.glsl").bufferedReader().use { it.readText() }
        val frag = assets.open("shaders/studio.frag.glsl").bufferedReader().use { it.readText() }
        val egl = EglCore(recordable = false)
        var surface: android.opengl.EGLSurface? = null
        var renderer: StudioRenderer? = null
        try {
            surface = egl.createOffscreenSurface(width, height)
            egl.makeCurrent(surface)
            renderer = StudioRenderer(width, height, src, derived.heightMap, derived.normalMap, derived.pinMask, vert, frag)
            renderer.drawFrame(project, frame, cameraBitmap = null, lyricsBitmap = null, exported = true, blitToDefault = true)
            val rgba = renderer.readDefaultFramebufferRgba()
            val actual = Histogram.fromRgba(rgba, expected.bins)
            val comparison = Histogram.compare(expected, actual, tolerance)
            assertTrue("${comparison.message} fixture=${expected.meanRgb.toList()} actual=${actual.meanRgb.toList()}", comparison.ok)
        } finally {
            try { renderer?.release() } catch (_: Exception) {}
            try {
                egl.makeNothingCurrent()
                surface?.let { egl.releaseSurface(it) }
                egl.release()
            } catch (_: Exception) {}
        }
    }
}
