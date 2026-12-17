// The eyes: MediaProjection mirrors the screen into an ImageReader; the newest frame is kept and turned into a Shot
// when the run asks. Lives only while a task runs (TaskService), a recording, or the CLI screen share (ShareService),
// on a token the person granted for that one.
package ai.manina.agent.capture

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.util.DisplayMetrics
import android.view.Display
import kotlinx.coroutines.delay

/** A screen the capture can't see: all black, or [blurred] by the phone's own screen-sharing protection. */
class SecureScreen(val blurred: Boolean = false) : Exception(if (blurred) "the screen is blurred for screen sharing" else "the screen is protected (all black)")

/**
 * Android's capture dialog, for the whole screen. From Android 14 the dialog also offers "A single app" (the default on
 * Android 15): then only that app reaches the capture and every other screen stays black or frozen, so a task that
 * opens another app ends as "protected" (reproduced on our test phone). The default-display config removes that choice.
 */
fun MediaProjectionManager.wholeScreenIntent(): Intent =
    if (Build.VERSION.SDK_INT >= 34) createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
    else createScreenCaptureIntent()

/** How long an all-black frame is read again before the screen counts as protected. */
private const val BLACK_WAIT_MS = 3_000L

/** How long a blurred frame is read again: opening an app or a folder blurs the screen behind it for a moment. */
private const val BLUR_WAIT_MS = 2_000L

class ScreenCapture(private val context: Context, private var projection: MediaProjection) {
    private val thread = HandlerThread("capture").apply { start() }
    private val handler = Handler(thread.looper)
    private val display: Display = (context.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager).getDisplay(Display.DEFAULT_DISPLAY)
    private val metrics = DisplayMetrics().also {
        @Suppress("DEPRECATION") display.getRealMetrics(it)
    }
    private val reader = ImageReader.newInstance(metrics.widthPixels, metrics.heightPixels, PixelFormat.RGBA_8888, 3)
    private var latest: Image? = null
    @Volatile private var frames = 0L
    private val lock = Any()
    private var virtual: VirtualDisplay? = null
    @Volatile private var stopped = false

    /** Called by the system when the person stops sharing (status bar chip, lock screen): the run must stop. */
    var onStop: (() -> Unit)? = null

    /**
     * While true, a stopped share makes [shot] wait for [restart] (the person shares again) instead of failing; the
     * owner gives up by setting it false (or calling [stop]).
     */
    @Volatile var awaitingShare = false
    @Volatile private var closed = false

    fun start() {
        watch(projection)
        reader.setOnImageAvailableListener({ r ->
            val img = runCatching { r.acquireLatestImage() }.getOrNull() ?: return@setOnImageAvailableListener
            synchronized(lock) { latest?.close(); latest = img; frames++ }
        }, handler)
        mirror()
    }

    private fun watch(p: MediaProjection) {
        // Android 14: a callback must be registered before the virtual display.
        p.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                if (p !== projection) return // an earlier share, already replaced
                stopped = true
                this@ScreenCapture.onStop?.invoke()
            }
        }, handler)
    }

    private fun mirror() {
        virtual = projection.createVirtualDisplay(
            "manina", metrics.widthPixels, metrics.heightPixels, metrics.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, reader.surface, null, handler,
        )
    }

    /** The person shared the screen again after it stopped (a new consent, a new projection): mirroring resumes. */
    fun restart(p: MediaProjection) {
        if (closed) { runCatching { p.stop() }; return }
        runCatching { virtual?.release() }
        synchronized(lock) { latest?.close(); latest = null }
        projection = p
        watch(p)
        stopped = false
        mirror()
    }

    /** Throws when sharing stopped, unless the person may still share again (then waits for it). */
    private suspend fun checkStopped() {
        while (stopped && awaitingShare && !closed) delay(250)
        if (stopped) throw IllegalStateException("screen capture stopped")
    }

    /** The current screen. Waits briefly for the first frame; throws SecureScreen on a frame that stays black or blurred. */
    suspend fun shot(): Shot {
        var bitmap: Bitmap? = null
        var tries = 0
        while (tries < 50) { // up to 5 s for the first frame after start (or after sharing again)
            if (stopped) { checkStopped(); tries = 0; continue }
            bitmap = synchronized(lock) { latest?.let { toBitmap(it) } }
            if (bitmap != null) break
            delay(100); tries++
        }
        var frame = bitmap ?: throw IllegalStateException("no screen frame arrived")
        var shot = Shot.make(frame, display.rotation)
        // An app starting in dark mode shows an all-black window for a moment (Redmi Note 11, Android 13: every task
        // after dark mode was turned on ended as "protected"). Read again; only a screen that stays black is secure.
        var waited = 0L
        while (Shot.allBlack(shot.gray) && waited < BLACK_WAIT_MS) {
            delay(200); waited += 200
            checkStopped()
            synchronized(lock) { latest?.let { toBitmap(it) } }?.let { frame = it; shot = Shot.make(it, display.rotation) }
        }
        if (Shot.allBlack(shot.gray)) throw SecureScreen()
        // Some phones blur an app for screen sharing instead of blacking it out: soft all over, no sharp edge.
        waited = 0L
        while (Shot.blurred(Shot.detail(frame)) && waited < BLUR_WAIT_MS) {
            delay(250); waited += 250
            checkStopped()
            synchronized(lock) { latest?.let { toBitmap(it) } }?.let { frame = it; shot = Shot.make(it, display.rotation) }
        }
        if (waited >= BLUR_WAIT_MS && Shot.blurred(Shot.detail(frame))) throw SecureScreen(blurred = true)
        return shot
    }

    /**
     * A full-size frame that arrived after this call (the mouse arrow is drawn in it), or the latest one after
     * [waitMs] when the screen didn't change; null before the first frame.
     */
    suspend fun freshFrame(waitMs: Long = 400): Bitmap? {
        val seen = frames
        var waited = 0L
        while (frames == seen && waited < waitMs && !stopped) { delay(20); waited += 20 }
        return synchronized(lock) { latest?.let { toBitmap(it) } }
    }

    /** For the CLI's screen share (ShareService): frames so far, the newest one, and the screen's rotation now. */
    val frameCount: Long get() = frames
    fun latestBitmap(): Bitmap? = synchronized(lock) { latest?.let { toBitmap(it) } }
    val rotation: Int get() = display.rotation

    private fun toBitmap(img: Image): Bitmap {
        val plane = img.planes[0]
        val rowPixels = plane.rowStride / plane.pixelStride
        val padded = Bitmap.createBitmap(rowPixels, img.height, Bitmap.Config.ARGB_8888)
        plane.buffer.rewind()
        padded.copyPixelsFromBuffer(plane.buffer)
        return if (rowPixels == img.width) padded else Bitmap.createBitmap(padded, 0, 0, img.width, img.height)
    }

    fun stop() {
        onStop = null
        closed = true
        awaitingShare = false
        stopped = true
        runCatching { virtual?.release() }
        synchronized(lock) { latest?.close(); latest = null }
        runCatching { reader.close() }
        runCatching { projection.stop() }
        thread.quitSafely()
    }
}
