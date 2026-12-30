package com.tonesplat.studio.camera

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.Shader
import android.util.Size
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import java.nio.ByteBuffer
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * CameraX live/alpha compositor. ImageAnalysis RGBA_8888 frames become camera textures for the
 * GL renderer. Snapshots carry real feathered alpha for MASKED exports; no screen capture is used.
 */
class CameraController(private val context: Context) {
    private var provider: ProcessCameraProvider? = null
    private var analysis: ImageAnalysis? = null
    private val executor: ExecutorService = Executors.newSingleThreadExecutor()
    @Volatile private var featherLive: Boolean = false
    @Volatile private var running = false

    @Volatile var onFrame: ((Bitmap) -> Unit)? = null
    @Volatile var onError: ((String) -> Unit)? = null

    fun setFeatherLive(enabled: Boolean) { featherLive = enabled }

    fun start(owner: LifecycleOwner) {
        if (running) return
        val future = ProcessCameraProvider.getInstance(context)
        future.addListener({
            try {
                val cameraProvider = future.get()
                provider = cameraProvider
                val analysisUseCase = ImageAnalysis.Builder()
                    .setTargetResolution(Size(960, 720))
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                    .build()
                analysisUseCase.setAnalyzer(executor) { proxy ->
                    try {
                        if (!running) return@setAnalyzer
                        val bmp = imageToBitmap(proxy, featherLive)
                        onFrame?.invoke(bmp)
                    } catch (e: Exception) {
                        onError?.invoke("Camera frame failed: ${e.message}")
                    } finally {
                        proxy.close()
                    }
                }
                analysis = analysisUseCase
                cameraProvider.unbindAll()
                try {
                    cameraProvider.bindToLifecycle(owner, CameraSelector.DEFAULT_FRONT_CAMERA, analysisUseCase)
                } catch (_: Exception) {
                    cameraProvider.unbindAll()
                    cameraProvider.bindToLifecycle(owner, CameraSelector.DEFAULT_BACK_CAMERA, analysisUseCase)
                }
                running = true
            } catch (e: Exception) {
                onError?.invoke("Camera permission or binding failed: ${e.message}")
            }
        }, ContextCompat.getMainExecutor(context))
    }

    fun stop() {
        running = false
        try { provider?.unbindAll() } catch (_: Exception) {}
        provider = null
        analysis = null
    }

    fun shutdown() {
        stop()
        executor.shutdownNow()
    }

    companion object {
        /** Convert an RGBA_8888 ImageProxy into an upright ARGB bitmap, optionally alpha-masked. */
        fun imageToBitmap(proxy: ImageProxy, feather: Boolean): Bitmap {
            val plane = proxy.planes[0]
            val buffer: ByteBuffer = plane.buffer
            val pixelStride = plane.pixelStride
            val rowStride = plane.rowStride
            val w = proxy.width
            val h = proxy.height
            val rowPadding = rowStride - pixelStride * w
            val paddedWidth = w + rowPadding / pixelStride
            val raw = Bitmap.createBitmap(paddedWidth, h, Bitmap.Config.ARGB_8888)
            buffer.rewind()
            raw.copyPixelsFromBuffer(buffer)
            val cropped = if (paddedWidth != w) Bitmap.createBitmap(raw, 0, 0, w, h) else raw
            if (cropped !== raw) raw.recycle()

            val rotation = proxy.imageInfo.rotationDegrees
            val matrix = Matrix()
            if (rotation != 0) matrix.postRotate(rotation.toFloat())
            // Front camera preview is mirrored horizontally for a natural performance view.
            matrix.postScale(-1f, 1f)
            val oriented = Bitmap.createBitmap(cropped, 0, 0, cropped.width, cropped.height, matrix, true)
            if (oriented !== cropped) cropped.recycle()
            return if (feather) applyFeather(oriented) else oriented
        }

        /** Feathered circular alpha for MASKED compositing. The returned bitmap is new. */
        fun applyFeather(source: Bitmap): Bitmap {
            val out = Bitmap.createBitmap(source.width, source.height, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(out)
            canvas.drawBitmap(source, 0f, 0f, null)
            val radius = minOf(source.width, source.height) * 0.48f
            val cx = source.width / 2f
            val cy = source.height / 2f
            val paint = Paint(Paint.ANTI_ALIAS_FLAG)
            paint.shader = RadialGradient(
                cx, cy, radius,
                intArrayOf(0xFF000000.toInt(), 0xFF000000.toInt(), 0x00000000),
                floatArrayOf(0f, 0.72f, 1f),
                Shader.TileMode.CLAMP,
            )
            paint.xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
            canvas.drawCircle(cx, cy, radius, paint)
            return out
        }

        /**
         * Capture the current camera frame as an exportable snapshot. Cover-crops to targetW x targetH.
         * feather=true writes real alpha for MASKED; otherwise the snapshot is opaque.
         */
        fun snapshotBitmap(frame: Bitmap, targetW: Int, targetH: Int, feather: Boolean): Bitmap {
            val outW = targetW.coerceIn(320, 1920)
            val outH = targetH.coerceIn(320, 1920)
            val out = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(out)
            val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
            val srcRatio = frame.width.toFloat() / frame.height
            val dstRatio = outW.toFloat() / outH
            val src: Rect
            if (srcRatio > dstRatio) {
                val cw = (frame.height * dstRatio).toInt().coerceAtLeast(1)
                val left = (frame.width - cw) / 2
                src = Rect(left, 0, left + cw, frame.height)
            } else {
                val ch = (frame.width / dstRatio).toInt().coerceAtLeast(1)
                val top = (frame.height - ch) / 2
                src = Rect(0, top, frame.width, top + ch)
            }
            canvas.drawBitmap(frame, src, Rect(0, 0, outW, outH), paint)
            if (feather) {
                val radius = minOf(outW, outH) * 0.48f
                val cx = outW / 2f
                val cy = outH / 2f
                val mask = Paint(Paint.ANTI_ALIAS_FLAG)
                mask.shader = RadialGradient(cx, cy, radius, intArrayOf(Color.BLACK, Color.BLACK, 0x00000000), floatArrayOf(0f, 0.72f, 1f), Shader.TileMode.CLAMP)
                mask.xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
                canvas.drawCircle(cx, cy, radius, mask)
            }
            return out
        }
    }
}
