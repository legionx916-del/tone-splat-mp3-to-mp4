package com.tonesplat.studio.gl

import android.graphics.Bitmap
import android.graphics.Matrix
import android.opengl.GLES30
import android.opengl.GLUtils
import com.tonesplat.studio.engine.AudioFeatureFrame
import com.tonesplat.studio.engine.EffectKind
import com.tonesplat.studio.engine.LayerDefinition
import com.tonesplat.studio.engine.ResolvedModulation
import com.tonesplat.studio.engine.StudioProject
import com.tonesplat.studio.engine.activeClipsAt
import com.tonesplat.studio.engine.clamp01
import com.tonesplat.studio.engine.ensureTimeline
import com.tonesplat.studio.engine.number
import com.tonesplat.studio.engine.resolveLayerModulation
import com.tonesplat.studio.engine.resolveTimelineEffects
import com.tonesplat.studio.engine.toUniforms
import com.tonesplat.studio.engine.transitionCode
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer

/**
 * GLES 3.0 renderer. Compiles the canonical shader unchanged and drives every effect from
 * resolved LayerModulation records. Used identically by GLSurfaceView preview and the
 * MediaCodec export surface.
 */
class StudioRenderer(
    val width: Int,
    val height: Int,
    private val source: Bitmap,
    private val heightMap: Bitmap,
    private val normalMap: Bitmap,
    private val pinMask: Bitmap,
    private val vertexSource: String,
    private val fragmentSource: String,
) {
    private val program: Int
    private val vbo: Int
    private val textures = IntArray(12) // source, height, normal, pin, camera, lyrics, prev0, prev1, empty, overlay, clipA, clipB
    private val fbos = IntArray(2)
    private val uniformLocations = HashMap<String, Int>()
    // Bitmap rows start at the top; GL texture rows start at the bottom. Flip on upload so the
    // canonical shader (fragCoord bottom-left, same as WebGL2) sees upright artwork, camera, and lyrics.
    private val flipY = Matrix().apply { preScale(1f, -1f) }
    private val sourceWidth = source.width
    private val sourceHeight = source.height
    private var cameraWidth = 1
    private var cameraHeight = 1
    private var lastCamera: Bitmap? = null
    private var lastLyrics: Bitmap? = null
    private var lastClipA: Bitmap? = null
    private var lastClipB: Bitmap? = null
    private var readIndex = 0
    private var frameCountDrawn = 0L

    private val quad: FloatBuffer = ByteBuffer.allocateDirect(8 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
        put(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f))
        position(0)
    }

    init {
        program = GlUtil.buildProgram(vertexSource, fragmentSource)
        require(program != 0) { "Canonical shader graph failed to compile/link" }
        val ids = IntArray(1)
        GLES30.glGenBuffers(1, ids, 0)
        vbo = ids[0]
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbo)
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, 8 * 4, quad, GLES30.GL_STATIC_DRAW)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 0, 0)

        GLES30.glGenTextures(textures.size, textures, 0)
        // Immutable source upload. The source Bitmap is only read here; no glTexSubImage writes later.
        uploadBitmap(textures[TEX_SOURCE], source)
        uploadBitmap(textures[TEX_HEIGHT], heightMap)
        uploadBitmap(textures[TEX_NORMAL], normalMap)
        uploadBitmap(textures[TEX_PIN], pinMask)
        upload1x1(textures[TEX_EMPTY], 0, 0, 0, 0)
        upload1x1(textures[TEX_CAMERA], 0, 0, 0, 0)
        upload1x1(textures[TEX_LYRICS], 0, 0, 0, 0)
        upload1x1(textures[TEX_OVERLAY], 0, 0, 0, 0)
        upload1x1(textures[TEX_CLIP_A], 0, 0, 0, 0)
        upload1x1(textures[TEX_CLIP_B], 0, 0, 0, 0)

        GLES30.glGenTextures(2, textures, TEX_PREV0)
        GLES30.glGenFramebuffers(2, fbos, 0)
        for (i in 0..1) {
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, textures[TEX_PREV0 + i])
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA8, width, height, 0, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, null)
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fbos[i])
            GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D, textures[TEX_PREV0 + i], 0)
            val status = GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER)
            require(status == GLES30.GL_FRAMEBUFFER_COMPLETE) { "Feedback FBO incomplete: 0x${status.toString(16)}" }
        }
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        resetFeedback()
    }

    private fun uploadBitmap(tex: Int, bitmap: Bitmap) {
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, tex)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        val upright = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, flipY, true)
        try {
            GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, upright, 0)
        } finally {
            if (upright !== bitmap) upright.recycle()
        }
    }

    private fun upload1x1(tex: Int, r: Int, g: Int, b: Int, a: Int) {
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, tex)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA, 1, 1, 0, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, byteArrayOf(r.toByte(), g.toByte(), b.toByte(), a.toByte()).let { ByteBuffer.wrap(it) })
    }

    /** Clear both feedback buffers. Call on seek, project switch, or before an export run. */
    fun resetFeedback() {
        for (i in 0..1) {
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fbos[i])
            GLES30.glClearColor(0f, 0f, 0f, 1f)
            GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
        }
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        readIndex = 0
        frameCountDrawn = 0L
    }

    private fun loc(name: String): Int = uniformLocations.getOrPut(name) { GLES30.glGetUniformLocation(program, name) }

    private fun setVec4(name: String, x: Float, y: Float, z: Float, w: Float) {
        val l = loc(name); if (l >= 0) GLES30.glUniform4f(l, x, y, z, w)
    }
    private fun setVec4(name: String, v: FloatArray) = setVec4(name, v[0], v[1], v[2], v[3])
    private fun setVec2(name: String, x: Float, y: Float) {
        val l = loc(name); if (l >= 0) GLES30.glUniform2f(l, x, y)
    }
    private fun setFloat(name: String, v: Float) {
        val l = loc(name); if (l >= 0) GLES30.glUniform1f(l, v)
    }
    private fun setInt(name: String, v: Int) {
        val l = loc(name); if (l >= 0) GLES30.glUniform1i(l, v)
    }
    private fun setSampler(name: String, unit: Int) = setInt(name, unit)

    private fun mod4(m: ResolvedModulation, driveOverride: Double? = null): FloatArray =
        floatArrayOf((driveOverride ?: m.drive).toFloat(), m.flowSpeed.toFloat(), m.seed.toFloat(), m.pinMaskCode.toFloat())

    /**
     * Render one frame through the full shader graph. blitToDefault=true sends the result to the
     * bound EGL surface (preview/encoder). false leaves it in the feedback FBO.
     */
    fun drawFrame(
        project: StudioProject,
        frame: AudioFeatureFrame,
        cameraBitmap: Bitmap?,
        lyricsBitmap: Bitmap?,
        exported: Boolean,
        blitToDefault: Boolean = true,
        overlayBitmap: Bitmap? = null,
        clipBitmaps: Map<String, Bitmap> = emptyMap(),
        bpm: Double = 120.0,
        energy: Double? = null,
    ) {
        val byKind: Map<EffectKind, LayerDefinition> = project.layers.associateBy { it.kind }
        val mods: Map<EffectKind, ResolvedModulation> = byKind.mapValues { (_, layer) -> resolveLayerModulation(layer, frame, exported) }
        fun layer(kind: EffectKind): LayerDefinition = byKind[kind] ?: error("Project has no $kind layer")
        fun mod(kind: EffectKind): ResolvedModulation = mods[kind] ?: error("No modulation for $kind")

        // Camera and lyric layers use an active floor so they stay visible while enabled;
        // their animation strength still comes from the resolved drive.
        val camLayer = layer(EffectKind.cameraWarp)
        val camMod = mod(EffectKind.cameraWarp)
        val hasCamera = cameraBitmap != null && camMod.active
        val camDrive = if (camMod.active) maxOf(0.06, camMod.drive) else 0.0

        val lyricsLayer = layer(EffectKind.lyrics)
        val lyricsMod = mod(EffectKind.lyrics)
        val hasLyrics = lyricsBitmap != null && lyricsMod.active && project.lyricsTrack.enabled &&
            (!exported || project.lyricsTrack.exportVisible)

        // Upload dynamic textures only when the Bitmap identity changes.
        if (cameraBitmap != null && cameraBitmap !== lastCamera) {
            uploadBitmap(textures[TEX_CAMERA], cameraBitmap)
            cameraWidth = cameraBitmap.width
            cameraHeight = cameraBitmap.height
            lastCamera = cameraBitmap
        }
        if (lyricsBitmap != null) {
            // LyricOverlay reuses one bitmap, so upload every active-lyrics frame to pick up redraws.
            uploadBitmap(textures[TEX_LYRICS], lyricsBitmap)
            lastLyrics = lyricsBitmap
        }
        val hasOverlay = overlayBitmap != null
        if (overlayBitmap != null) uploadBitmap(textures[TEX_OVERLAY], overlayBitmap)

        // Shared timeline: active photo clips + transition pair, same math as the web studio.
        val timeline = ensureTimeline(project.timeline, project.durationSec)
        val pair = activeClipsAt(timeline.clips, frame.timeSec)
        val srcA: Bitmap? = pair.current?.let { clipBitmaps[it.assetRef] }
        val srcB: Bitmap? = pair.next?.let { clipBitmaps[it.assetRef] }
        if (srcA != null && srcA !== lastClipA) { uploadBitmap(textures[TEX_CLIP_A], srcA); lastClipA = srcA }
        if (srcB != null && srcB !== lastClipB) { uploadBitmap(textures[TEX_CLIP_B], srcB); lastClipB = srcB }

        val writeIndex = 1 - readIndex
        val prevTex = textures[TEX_PREV0 + readIndex]
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fbos[writeIndex])
        GLES30.glViewport(0, 0, width, height)
        GLES30.glDisable(GLES30.GL_BLEND)
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        GLES30.glUseProgram(program)

        for ((unit, tex) in intArrayOf(
            textures[TEX_SOURCE], textures[TEX_HEIGHT], textures[TEX_NORMAL], textures[TEX_PIN],
            if (hasCamera) textures[TEX_CAMERA] else textures[TEX_EMPTY],
            if (hasLyrics) textures[TEX_LYRICS] else textures[TEX_EMPTY],
            prevTex,
            if (hasOverlay) textures[TEX_OVERLAY] else textures[TEX_EMPTY],
            if (srcA != null) textures[TEX_CLIP_A] else textures[TEX_EMPTY],
            if (srcB != null) textures[TEX_CLIP_B] else textures[TEX_EMPTY],
        ).withIndex()) {
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0 + unit)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, tex)
        }
        setSampler("uSource", 0); setSampler("uHeight", 1); setSampler("uNormal", 2); setSampler("uPinMask", 3)
        setSampler("uCamera", 4); setSampler("uLyrics", 5); setSampler("uPrev", 6)
        setSampler("uOverlay", 7); setSampler("uClipA", 8); setSampler("uClipB", 9)

        setVec2("uResolution", width.toFloat(), height.toFloat())
        setFloat("uTime", frame.timeSec.toFloat())
        setFloat("uBeatPhase", frame.beatPhase.toFloat())
        setFloat("uSourceAspect", sourceWidth.toFloat() / sourceHeight.toFloat())
        setFloat("uCameraAspect", cameraWidth.toFloat() / cameraHeight.toFloat())
        setFloat("uFrameIndex", frame.frameIndex.toFloat())
        setFloat("uGlobalSeed", project.seed.toFloat())
        setInt("uHasCamera", if (hasCamera) 1 else 0)
        setInt("uHasLyrics", if (hasLyrics) 1 else 0)
        setInt("uHasArtwork", 1)

        val imp = layer(EffectKind.impasto)
        setVec4("uImpasto", mod4(mod(EffectKind.impasto)))
        setVec4("uImpastoParams", imp.number("strength", 0.72).toFloat(), imp.number("lightAngle", 0.82).toFloat(), imp.number("ridge", 0.9).toFloat(), imp.number("displacement", 0.017).toFloat())

        val rip = layer(EffectKind.ripples)
        setVec4("uRipple", mod4(mod(EffectKind.ripples)))
        setVec4("uRippleParams", rip.number("frequency", 34.0).toFloat(), rip.number("amplitude", 0.021).toFloat(), rip.number("centerX", 0.5).toFloat(), rip.number("centerY", 0.52).toFloat())
        setVec4("uRippleExtra", rip.number("beatWarp", 0.55).toFloat(), 0f, 0f, 0f)

        val splat = layer(EffectKind.splat)
        setVec4("uSplat", mod4(mod(EffectKind.splat)))
        setVec4("uSplatParams", splat.number("rings", 3.0).toFloat(), splat.number("width", 0.075).toFloat(), splat.number("amplitude", 0.028).toFloat(), splat.number("glow", 0.62).toFloat())
        setVec4("uSplatExtra", splat.number("frequency", 7.5).toFloat(), 0f, 0f, 0f)

        val particles = layer(EffectKind.particles)
        setVec4("uParticles", mod4(mod(EffectKind.particles)))
        setVec4("uParticleParams", particles.number("density", 26.0).toFloat(), particles.number("speed", 0.55).toFloat(), particles.number("size", 0.0036).toFloat(), particles.number("edgeGate", 0.7).toFloat())

        val fb = layer(EffectKind.feedback)
        setVec4("uFeedback", mod4(mod(EffectKind.feedback)))
        setVec4("uFeedbackParams", fb.number("zoom", 0.012).toFloat(), fb.number("swirl", 0.09).toFloat(), fb.number("decay", 0.8).toFloat(), fb.number("chroma", 0.1).toFloat())

        setVec4("uCameraMod", (if (camMod.active) camDrive else 0.0).toFloat(), camMod.flowSpeed.toFloat(), camMod.seed.toFloat(), camMod.pinMaskCode.toFloat())
        setVec4("uCameraParams", camMod.blendModeCode.toFloat(), camLayer.number("warp", 0.02).toFloat(), camLayer.number("opacity", 0.9).toFloat(), camLayer.number("mirror", 1.0).toFloat())

        setVec4("uLyricsMod", (if (lyricsMod.active) maxOf(0.06, lyricsMod.drive) else 0.0).toFloat(), lyricsMod.flowSpeed.toFloat(), lyricsMod.seed.toFloat(), lyricsMod.pinMaskCode.toFloat())
        setVec4("uLyricParams", lyricsLayer.number("opacity", 0.96).toFloat(), lyricsLayer.number("highlight", 0.82).toFloat(), 0f, 0f)

        val em = layer(EffectKind.colorEmission)
        setVec4("uEmission", mod4(mod(EffectKind.colorEmission)))
        setVec4("uEmissionParams", em.number("hueShift", 0.05).toFloat(), em.number("saturation", 1.08).toFloat(), em.number("contrast", 1.06).toFloat(), em.number("glow", 0.42).toFloat())
        setVec4("uEmissionTint", em.number("tintR", 1.0).toFloat(), em.number("tintG", 0.46).toFloat(), em.number("tintB", 0.24).toFloat(), 0f)

        // ---- Timeline clips, stacked beat effects, text overlays ----
        setVec4("uClipMix", if (srcA != null) 1f else 0f, if (srcB != null) 1f else 0f, transitionCode(pair.transition).toFloat(), pair.progress.toFloat())
        setVec4(
            "uClipParams",
            (pair.current?.opacity ?: 1.0).toFloat(), (pair.next?.opacity ?: 1.0).toFloat(),
            (pair.current?.scale ?: 1.0).toFloat(), (pair.next?.scale ?: 1.0).toFloat(),
        )
        setVec2(
            "uClipAspects",
            if (srcA != null) srcA.width.toFloat() / srcA.height else 1f,
            if (srcB != null) srcB.width.toFloat() / srcB.height else 1f,
        )
        setVec4("uBands", frame.bass.toFloat(), frame.mids.toFloat(), frame.highs.toFloat(), frame.transient.toFloat())
        val energyValue = energy ?: minOf(1.0, frame.rms * 0.7 + frame.bass * 0.3)
        val fx = resolveTimelineEffects(timeline, frame.timeSec, frame, bpm, energyValue)
        val tu = fx.toUniforms()
        setVec4("uFxA", tu.fxA); setVec4("uFxB", tu.fxB); setVec4("uFxC", tu.fxC); setVec4("uFxD", tu.fxD)
        setVec4("uGrades", tu.grades); setVec4("uFxBeat", tu.fxBeat); setVec4("uFxBeatB", tu.fxBeatB)
        setInt("uHasOverlay", if (hasOverlay) 1 else 0)

        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbo)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 0, 0)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)

        if (blitToDefault) {
            GLES30.glBindFramebuffer(GLES30.GL_READ_FRAMEBUFFER, fbos[writeIndex])
            GLES30.glBindFramebuffer(GLES30.GL_DRAW_FRAMEBUFFER, 0)
            GLES30.glBlitFramebuffer(0, 0, width, height, 0, 0, width, height, GLES30.GL_COLOR_BUFFER_BIT, GLES30.GL_NEAREST)
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
            GLES30.glViewport(0, 0, width, height)
        } else {
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        }
        readIndex = writeIndex
        frameCountDrawn++
    }

    /** Read the last frame presented to the default framebuffer as RGBA bytes (bottom-up). */
    fun readDefaultFramebufferRgba(): ByteArray {
        val buf = ByteBuffer.allocateDirect(width * height * 4).order(ByteOrder.nativeOrder())
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glPixelStorei(GLES30.GL_PACK_ALIGNMENT, 1)
        GLES30.glReadPixels(0, 0, width, height, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, buf)
        val out = ByteArray(width * height * 4)
        buf.position(0)
        buf.get(out)
        return out
    }

    fun release() {
        GLES30.glDeleteProgram(program)
        GLES30.glDeleteBuffers(1, intArrayOf(vbo), 0)
        GLES30.glDeleteTextures(textures.size, textures, 0)
        GLES30.glDeleteFramebuffers(2, fbos, 0)
        uniformLocations.clear()
    }

    companion object {
        const val TEX_SOURCE = 0
        const val TEX_HEIGHT = 1
        const val TEX_NORMAL = 2
        const val TEX_PIN = 3
        const val TEX_CAMERA = 4
        const val TEX_LYRICS = 5
        const val TEX_PREV0 = 6
        const val TEX_PREV1 = 7
        const val TEX_EMPTY = 8
        const val TEX_OVERLAY = 9
        const val TEX_CLIP_A = 10
        const val TEX_CLIP_B = 11
    }
}

object GlUtil {
    fun compile(type: Int, source: String): Int {
        val shader = GLES30.glCreateShader(type)
        GLES30.glShaderSource(shader, source)
        GLES30.glCompileShader(shader)
        val status = IntArray(1)
        GLES30.glGetShaderiv(shader, GLES30.GL_COMPILE_STATUS, status, 0)
        if (status[0] == 0) {
            val log = GLES30.glGetShaderInfoLog(shader)
            GLES30.glDeleteShader(shader)
            error("Shader compile failed: $log")
        }
        return shader
    }

    fun buildProgram(vertexSource: String, fragmentSource: String): Int {
        val vs = compile(GLES30.GL_VERTEX_SHADER, vertexSource)
        val fs = compile(GLES30.GL_FRAGMENT_SHADER, fragmentSource)
        val program = GLES30.glCreateProgram()
        GLES30.glAttachShader(program, vs)
        GLES30.glAttachShader(program, fs)
        GLES30.glLinkProgram(program)
        val status = IntArray(1)
        GLES30.glGetProgramiv(program, GLES30.GL_LINK_STATUS, status, 0)
        GLES30.glDeleteShader(vs)
        GLES30.glDeleteShader(fs)
        if (status[0] == 0) {
            val log = GLES30.glGetProgramInfoLog(program)
            GLES30.glDeleteProgram(program)
            error("Program link failed: $log")
        }
        return program
    }
}
