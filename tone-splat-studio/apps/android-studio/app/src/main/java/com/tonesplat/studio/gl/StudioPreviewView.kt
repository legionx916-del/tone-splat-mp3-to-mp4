package com.tonesplat.studio.gl

import android.content.Context
import android.graphics.Bitmap
import android.opengl.GLES30
import android.opengl.GLSurfaceView
import android.util.AttributeSet
import com.tonesplat.studio.engine.AudioFeatureFrame
import com.tonesplat.studio.engine.StudioProject
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10

data class PreviewArtwork(
    val source: Bitmap,
    val heightMap: Bitmap,
    val normalMap: Bitmap,
    val pinMask: Bitmap,
    val version: Long,
)

data class PreviewState(
    val project: StudioProject,
    val frame: AudioFeatureFrame,
    val camera: Bitmap?,
    val lyrics: Bitmap?,
    val resetEpoch: Long,
    val overlay: Bitmap? = null,
    val clipBitmaps: Map<String, Bitmap> = emptyMap(),
    val bpm: Double = 120.0,
    val energy: Double = 0.5,
)

class PreviewHolder {
    @Volatile var artwork: PreviewArtwork? = null
    @Volatile var state: PreviewState? = null
    @Volatile var onError: ((String) -> Unit)? = null
}

/** GLSurfaceView preview. It uses the same StudioRenderer/shader graph as offline export; it is never the export source. */
class StudioPreviewView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : GLSurfaceView(context, attrs) {
    /** Replaced by StudioViewModel's shared holder in Compose; preview frames arrive through it. */
    var holder: PreviewHolder = PreviewHolder()
    private val vertexSource: String
    private val fragmentSource: String

    init {
        vertexSource = context.assets.open("shaders/studio.vert.glsl").bufferedReader().use { it.readText() }
        fragmentSource = context.assets.open("shaders/studio.frag.glsl").bufferedReader().use { it.readText() }
        setEGLContextClientVersion(3)
        preserveEGLContextOnPause = true
        setRenderer(PreviewRenderer())
        renderMode = RENDERMODE_CONTINUOUSLY
    }

    private inner class PreviewRenderer : Renderer {
        private var width = 1
        private var height = 1
        private var renderer: StudioRenderer? = null
        private var builtArtworkVersion = -1L
        private var lastResetEpoch = -1L
        private var failed = false

        override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
            renderer = null
            builtArtworkVersion = -1L
            lastResetEpoch = -1L
            failed = false
            GLES30.glClearColor(0.035f, 0.033f, 0.05f, 1f)
            GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
        }

        override fun onSurfaceChanged(gl: GL10?, w: Int, h: Int) {
            width = w.coerceAtLeast(1)
            height = h.coerceAtLeast(1)
            GLES30.glViewport(0, 0, width, height)
            // FBO size follows the preview surface, so rebuild when the surface changes.
            renderer?.release()
            renderer = null
            builtArtworkVersion = -1L
        }

        override fun onDrawFrame(gl: GL10?) {
            val art = holder.artwork
            val st = holder.state
            if (art == null || st == null) {
                GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
                GLES30.glViewport(0, 0, width, height)
                GLES30.glClearColor(0.035f, 0.033f, 0.05f, 1f)
                GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
                return
            }
            if (failed) return
            try {
                if (renderer == null || builtArtworkVersion != art.version) {
                    renderer?.release()
                    renderer = StudioRenderer(width, height, art.source, art.heightMap, art.normalMap, art.pinMask, vertexSource, fragmentSource)
                    builtArtworkVersion = art.version
                    lastResetEpoch = -1L
                }
                val r = renderer!!
                if (lastResetEpoch != st.resetEpoch) {
                    r.resetFeedback()
                    lastResetEpoch = st.resetEpoch
                }
                r.drawFrame(
                    st.project, st.frame, st.camera, st.lyrics, exported = false, blitToDefault = true,
                    overlayBitmap = st.overlay, clipBitmaps = st.clipBitmaps, bpm = st.bpm, energy = st.energy,
                )
            } catch (e: Exception) {
                failed = true
                holder.onError?.invoke("Preview renderer failed: ${e.message}")
            }
        }
    }
}
