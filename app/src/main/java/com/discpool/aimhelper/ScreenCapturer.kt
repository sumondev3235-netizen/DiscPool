package com.discpool.aimhelper

import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.os.Handler
import android.os.HandlerThread
import org.opencv.android.Utils
import org.opencv.core.Mat

/**
 * Captures the phone screen in real-time via MediaProjection -> VirtualDisplay -> ImageReader
 * and delivers OpenCV RGBA Mats on a dedicated background thread.
 *
 * Strictly visual-only: reads pixels, never injects touch events.
 */
class ScreenCapturer(
    private val mediaProjection: MediaProjection,
    private val width: Int,
    private val height: Int,
    private val densityDpi: Int,
    private val onFrame: (Mat) -> Unit,
    private val onProjectionStopped: () -> Unit
) {

    private var handlerThread: HandlerThread? = null
    private var handler: Handler? = null
    private var imageReader: ImageReader? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var lastProcessedMs: Long = 0L
    @Volatile private var running = false

    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() {
            stop()
            onProjectionStopped()
        }
    }

    /** Start capturing frames asynchronously. */
    fun start() {
        if (running) return
        running = true

        val thread = HandlerThread("ScreenCaptureThread").apply { start() }
        val bgHandler = Handler(thread.looper)
        handlerThread = thread
        handler = bgHandler

        // Android 14+ REQUIRES registering a MediaProjection.Callback before createVirtualDisplay().
        mediaProjection.registerCallback(projectionCallback, bgHandler)

        val reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)
        imageReader = reader

        reader.setOnImageAvailableListener({ r ->
            if (!running) return@setOnImageAvailableListener

            val image = r.acquireLatestImage() ?: return@setOnImageAvailableListener
            val now = System.currentTimeMillis()
            if (now - lastProcessedMs < Config.MIN_PROCESS_INTERVAL_MS) {
                image.close()
                return@setOnImageAvailableListener
            }
            lastProcessedMs = now

            var paddedBitmap: Bitmap? = null
            var croppedBitmap: Bitmap? = null
            val rgbaMat = Mat()
            try {
                val plane = image.planes[0]
                val buffer = plane.buffer
                val pixelStride = plane.pixelStride
                val rowStride = plane.rowStride
                val rowPadding = rowStride - pixelStride * width
                val paddedWidth = width + rowPadding / pixelStride

                paddedBitmap = Bitmap.createBitmap(paddedWidth, height, Bitmap.Config.ARGB_8888)
                buffer.rewind()
                paddedBitmap.copyPixelsFromBuffer(buffer)

                // Remove GPU row stride padding if present.
                val frameBitmap = if (rowPadding > 0) {
                    croppedBitmap = Bitmap.createBitmap(paddedBitmap, 0, 0, width, height)
                    croppedBitmap
                } else {
                    paddedBitmap
                }

                Utils.bitmapToMat(frameBitmap, rgbaMat)
                onFrame(rgbaMat)
            } catch (_: Exception) {
                // Swallow transient frame errors during orientation/app switches.
            } finally {
                rgbaMat.release()
                croppedBitmap?.recycle()
                paddedBitmap?.recycle()
                image.close()
            }
        }, bgHandler)

        virtualDisplay = mediaProjection.createVirtualDisplay(
            "DiscPoolAimCapture",
            width,
            height,
            densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            reader.surface,
            null,
            bgHandler
        )
    }

    /** Release all projection, display, and thread resources cleanly. */
    fun stop() {
        if (!running) return
        running = false

        try {
            imageReader?.setOnImageAvailableListener(null, null)
        } catch (_: Exception) {}

        try {
            virtualDisplay?.release()
        } catch (_: Exception) {}
        virtualDisplay = null

        try {
            imageReader?.close()
        } catch (_: Exception) {}
        imageReader = null

        try {
            mediaProjection.unregisterCallback(projectionCallback)
            mediaProjection.stop()
        } catch (_: Exception) {}

        handlerThread?.quitSafely()
        handlerThread = null
        handler = null
    }
}
