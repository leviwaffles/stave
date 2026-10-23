package com.stave.capture

import android.content.Context
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.util.DisplayMetrics
import android.view.WindowManager

/**
 * Mirrors the screen into an ImageReader for the whole capture session and keeps only the
 * newest frame, so a capture is instant and never waits for the screen to change.
 *
 * Android 14+ rules: the projection's callback is registered before the virtual display is
 * created, and the display is created exactly once per projection (resized on rotation).
 */
class ScreenGrabber(
    private val context: Context,
    private val projection: MediaProjection,
    onStopped: () -> Unit,
) {
    private val thread = HandlerThread("stave-capture").apply { start() }
    private val handler = Handler(thread.looper)
    private val lock = Any()
    private var latest: Image? = null
    private var reader: ImageReader
    private val display: VirtualDisplay
    private var size: Triple<Int, Int, Int>

    init {
        projection.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() = onStopped()
        }, handler)
        size = screenSize()
        reader = newReader(size.first, size.second)
        display = projection.createVirtualDisplay(
            "stave-capture", size.first, size.second, size.third,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, reader.surface, null, handler,
        ) ?: error("Couldn't mirror the screen")
    }

    private fun newReader(w: Int, h: Int) = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 3).apply {
        setOnImageAvailableListener({ r ->
            val image = runCatching { r.acquireLatestImage() }.getOrNull() ?: return@setOnImageAvailableListener
            synchronized(lock) {
                latest?.close()
                latest = image
            }
        }, handler)
    }

    /** Follows rotation: same virtual display, new size and a fresh reader. */
    fun resizeIfNeeded() {
        val now = screenSize()
        if (now == size) return
        size = now
        val old = reader
        reader = newReader(now.first, now.second)
        display.resize(now.first, now.second, now.third)
        display.surface = reader.surface
        synchronized(lock) {
            latest?.close()
            latest = null
        }
        old.close()
    }

    /** The newest frame as a bitmap, or null if none has arrived yet. */
    fun grab(): Bitmap? = synchronized(lock) { latest?.let(::toBitmap) }

    private fun toBitmap(image: Image): Bitmap {
        val plane = image.planes[0]
        val w = image.width
        val h = image.height
        // Rows can be padded past the visible width (and the last row isn't), so copy row by row.
        val pixels = rgbaRowsToArgb(plane.buffer, w, h, plane.rowStride, plane.pixelStride)
        return Bitmap.createBitmap(pixels, w, h, Bitmap.Config.ARGB_8888)
    }

    fun release() {
        runCatching { display.release() }
        synchronized(lock) { latest?.close(); latest = null }
        runCatching { reader.close() }
        runCatching { projection.stop() }
        thread.quitSafely()
    }

    /** Real display size (including system bars) and density. */
    private fun screenSize(): Triple<Int, Int, Int> {
        val wm = context.getSystemService(WindowManager::class.java)
        val dpi = context.resources.displayMetrics.densityDpi
        return if (Build.VERSION.SDK_INT >= 30) {
            val b = wm.currentWindowMetrics.bounds
            Triple(b.width(), b.height(), dpi)
        } else {
            val m = DisplayMetrics()
            @Suppress("DEPRECATION")
            wm.defaultDisplay.getRealMetrics(m)
            Triple(m.widthPixels, m.heightPixels, dpi)
        }
    }
}
