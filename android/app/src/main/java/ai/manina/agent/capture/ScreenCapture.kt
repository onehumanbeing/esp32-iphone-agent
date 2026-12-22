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
import android.os.SystemClock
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

/**
 * How long an all-black frame is read again, the display asked to draw again each second, before the screen counts as
 * protected (iOS ProtectedScreen.wait). 3 s read an app's black starting window as a hidden screen on our test phone.
 */
private const val BLACK_WAIT_MS = 8_000L

/** How long a black frame may stay the newest before the display is asked to draw again (ScreenCapture.shot). */
private const val BLACK_REDRAW_MS = 500L

/** How long a blurred frame is read again: opening an app or a folder blurs the screen behind it for a moment. */
private const val BLUR_WAIT_MS = 2_000L

/**
 * How long the display and the captured content may disagree on the size after a turn before the display's own size
 * is taken. Each reports the turn separately (in either order); when the second report doesn't come, or doesn't
 * match, the capture must not stay without frames.
 */
private const val CONTENT_LAG_MS = 600L

class ScreenCapture(private val context: Context, private var projection: MediaProjection) {
    private val thread = HandlerThread("capture").apply { start() }
    private val handler = Handler(thread.looper)
    private val manager = context.getSystemService(DisplayManager::class.java)
    private var reader: ImageReader? = null
    private var geometry: Geometry? = null
    private var content: Pair<Int, Int>? = null
    private var generation = 0L
    private var hidden = false
    private var lastAt = 0L
    private var firstAt = 0L
    private var epochStart = 0L
    /** Since when the display and the reported content size disagree (0: they agree). */
    private var mismatchAt = 0L
    private val listener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(id: Int) = Unit
        override fun onDisplayRemoved(id: Int) = Unit
        override fun onDisplayChanged(id: Int) {
            if (id == Display.DEFAULT_DISPLAY) synchronized(lock) { configure() }
        }
    }
    private var latest: Image? = null
    @Volatile private var frames = 0L
    private val lock = Any()
    private var virtual: VirtualDisplay? = null
    @Volatile private var stopped = false

    /** Called by the system when the person stops sharing (status bar chip, lock screen): the run must stop. */
    @Volatile var allowReshare = false
    var onStop: (() -> Unit)? = null

    /**
     * While true, a stopped share makes [shot] wait for [restart] (the person shares again) instead of failing; the
     * owner gives up by setting it false (or calling [stop]).
     */
    @Volatile var awaitingShare = false
    @Volatile private var closed = false

    fun start() = synchronized(lock) {
        manager.registerDisplayListener(listener, handler)
        watch(projection)
        configure()
    }

    private fun watch(p: MediaProjection) {
        p.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                synchronized(lock) {
                    if (closed || p !== projection) return
                    awaitingShare = allowReshare && onStop != null
                    stopped = true
                    invalidate()
                }
                this@ScreenCapture.onStop?.invoke()
            }

            override fun onCapturedContentVisibilityChanged(isVisible: Boolean) {
                synchronized(lock) {
                    if (closed || stopped || p !== projection || hidden == !isVisible) return
                    hidden = !isVisible
                    if (hidden) invalidate() else configure(force = true)
                }
            }

            override fun onCapturedContentResize(width: Int, height: Int) {
                synchronized(lock) {
                    if (closed || stopped || p !== projection) return
                    content = width to height
                    configure()
                }
            }
        }, handler)
    }

    private fun invalidate(newEpoch: Boolean = true) {
        if (newEpoch) {
            generation++
            epochStart = 0L
        }
        geometry = null
        latest?.close()
        latest = null
        reader?.close()
        reader = null
    }

    /** Called under lock. The projection is used for exactly one virtual display per consent. */
    private fun configure(force: Boolean = false, redraw: Boolean = false) {
        if (closed || stopped || hidden) return
        val g = Geometry.read(context)
        val agrees = g.matches(content)
        if (!force && g == geometry && (agrees || mismatchAt != 0L)) {
            if (agrees) mismatchAt = 0L
            return
        }
        virtual?.surface = null
        invalidate(newEpoch = !redraw || g != geometry || !agrees)
        // A turn half reported (the display turned, the content size not yet, or the other way round): the reader is
        // built for the display all the same, and the sizes are read again shortly, so frames keep coming either way.
        if (agrees) mismatchAt = 0L
        else {
            if (mismatchAt == 0L) mismatchAt = SystemClock.elapsedRealtime()
            handler.postDelayed({ synchronized(lock) { configure() } }, CONTENT_LAG_MS)
        }
        geometry = g
        val r = ImageReader.newInstance(g.width, g.height, PixelFormat.RGBA_8888, 3)
        reader = r
        r.setOnImageAvailableListener({ source ->
            synchronized(lock) {
                if (source !== reader) return@setOnImageAvailableListener
                val image = try {
                    source.acquireLatestImage()
                } catch (_: IllegalStateException) {
                    configure(force = true)
                    null
                } ?: return@setOnImageAvailableListener
                if (g != Geometry.read(context) || image.width != g.width || image.height != g.height) {
                    image.close()
                    configure(force = true)
                    return@setOnImageAvailableListener
                }
                if (latest == null) {
                    firstAt = SystemClock.elapsedRealtime()
                    if (epochStart == 0L) epochStart = firstAt
                }
                latest?.close()
                latest = image
                lastAt = SystemClock.elapsedRealtime()
                frames++
            }
        }, handler)
        val vd = virtual
        if (vd == null) {
            virtual = projection.createVirtualDisplay(
                "manina", g.width, g.height, g.density, DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                r.surface, null, handler,
            )
        } else {
            vd.resize(g.width, g.height, g.density)
            vd.surface = r.surface
        }
    }

    fun refresh() = synchronized(lock) { configure(force = true) }

    fun restart(p: MediaProjection) = synchronized(lock) {
        if (closed) { runCatching { p.stop() }; return@synchronized }
        runCatching { virtual?.release() }
        virtual = null
        invalidate()
        projection = p
        hidden = false
        content = null
        watch(p)
        stopped = false
        configure()
    }

    /** Throws when sharing stopped, unless the person may still share again (then waits for it). */
    private suspend fun checkStopped() {
        while (stopped && awaitingShare && !closed) delay(250)
        if (stopped) throw IllegalStateException("screen capture stopped")
    }

    private data class Frame(val bitmap: Bitmap, val rotation: Int, val epoch: Long, val number: Long)

    private fun snapshot(expected: Shot? = null): Frame? = synchronized(lock) {
        if (hidden) throw SecureScreen()
        val g = geometry ?: return null
        val lagged = mismatchAt != 0L && SystemClock.elapsedRealtime() - mismatchAt >= CONTENT_LAG_MS
        if (stopped || !g.ready(content, Build.VERSION.SDK_INT, lagged) || g != Geometry.read(context)) return null
        if (!g.settled(SystemClock.elapsedRealtime(), epochStart, firstAt)) return null
        if (expected != null && (expected.generation != generation || expected.sequence != frames)) return null
        latest?.let { Frame(toBitmap(it), g.rotation, generation, frames) }
    }

    fun checkCurrent(s: Shot) = synchronized(lock) {
        if (stopped || latest == null || generation != s.generation || geometry != Geometry.read(context)) throw StaleFrame()
    }

    private fun visible(b: Bitmap) {
        if (Shot.masked(Shot.thumbnail(b))) throw SecureScreen()
        if (Shot.obscured(Shot.detail(b))) throw SecureScreen(blurred = true)
    }

    fun checkVisible(s: Shot) {
        checkCurrent(s)
        val current = snapshot() ?: throw StaleFrame()
        visible(current.bitmap)
        checkCurrent(s)
    }

    fun checkTarget(s: Shot, at: Pair<Int, Int>?, mouseScale: Float?) {
        checkCurrent(s)
        synchronized(lock) {
            if (SystemClock.elapsedRealtime() - lastAt >= 1000) throw StaleFrame()
            if (frames == s.sequence) return
        }
        val current = snapshot() ?: throw StaleFrame()
        if (s.generation != current.epoch) throw StaleFrame()
        val b = current.bitmap
        visible(b)
        val now = Shot("", s.width, s.height, b.width, b.height, current.rotation,
            Shot.thumbnail(b), byteArrayOf(), current.epoch, current.number)
        val moved = if (at != null) s.tapMoved(now, at.first, at.second, mouseScale) else !Shot.similar(s.gray, now.gray)
        if (moved) throw StaleFrame()
        checkCurrent(s)
    }

    suspend fun shot(after: Long = 0): Shot {
        var redrawn = false
        var blackRedrawAt = 0L
        val start = SystemClock.elapsedRealtime()
        var missing = 0L
        var black = 0L
        var blur = 0L
        while (true) {
            checkStopped()
            val f = synchronized(lock) {
                if (hidden) throw SecureScreen()
                val noSize = Build.VERSION.SDK_INT >= 34 && content == null
                val aged = black == 0L && blur == 0L && latest != null && SystemClock.elapsedRealtime() - lastAt >= 1000
                if (noSize || aged || frames <= after) {
                    if (!redrawn && (noSize && missing >= 500 || latest != null && !noSize && (aged || missing >= 200))) {
                        configure(force = true, redraw = true)
                        redrawn = true
                    }
                    null
                } else snapshot()
            }
            if (f == null) {
                if (black > 0 && SystemClock.elapsedRealtime() - start >= BLACK_WAIT_MS) throw SecureScreen()
                if (blur > 0 && SystemClock.elapsedRealtime() - start >= BLUR_WAIT_MS) throw SecureScreen(true)
                if (SystemClock.elapsedRealtime() - start >= 2000 && black == 0L && blur == 0L) throw StaleFrame()
                delay(50)
                missing += 50
                continue
            }
            val shot = Shot.make(f.bitmap, f.rotation, f.epoch, f.number)
            when {
                Shot.masked(shot.gray) -> {
                    if (SystemClock.elapsedRealtime() - start >= BLACK_WAIT_MS) {
                        android.util.Log.i("Manina", "capture: black for ${BLACK_WAIT_MS} ms, newest frame ${SystemClock.elapsedRealtime() - lastAt} ms old, redrawn $redrawn")
                        throw SecureScreen()
                    }
                    // A black frame (the capture dialog closing) over a screen that then holds still (a Home screen):
                    // no newer frame comes on its own, and the run read the old black one as a hidden screen. The
                    // display is asked to draw again once (reproduced on our test phone).
                    // Again each second while it stays black: one redraw spent before the black frame came (an aged
                    // frame) left it the newest until the run asked the person.
                    val now = SystemClock.elapsedRealtime()
                    if (now - lastAt >= BLACK_REDRAW_MS && now - blackRedrawAt >= 1_000) {
                        synchronized(lock) { configure(force = true, redraw = true) }
                        redrawn = true
                        blackRedrawAt = now
                        android.util.Log.i("Manina", "capture: black frame with no newer one, redrawn")
                    }
                    delay(200)
                    black += 200
                }
                Shot.obscured(Shot.detail(f.bitmap)) -> {
                    if (SystemClock.elapsedRealtime() - start >= BLUR_WAIT_MS) throw SecureScreen(blurred = true)
                    delay(250)
                    blur += 250
                }
                else -> {
                    // A resize can race JPEG encoding. Only retry observation, never a gesture.
                    try {
                        checkCurrent(shot)
                        return shot
                    } catch (e: StaleFrame) {
                        if (missing >= 2_000) throw e
                        delay(50)
                        missing += 50
                    }
                }
            }
        }
    }

    /** Mouse corrections require an actual frame after movement. */
    suspend fun freshFrame(waitMs: Long = 400, requireNew: Boolean = false, seen: Long = frames): Bitmap? {
        var waited = 0L
        while (frames == seen && waited < waitMs && !stopped) { delay(20); waited += 20 }
        if (requireNew && frames == seen && !stopped) {
            // A static display may not repaint when the same surface is reattached.
            synchronized(lock) {
                if (frames == seen && reader != null) configure(force = true, redraw = true)
            }
            waited = 0
            while (waited < waitMs && !stopped) {
                if (frames != seen) latestBitmap()?.let { return it }
                delay(20)
                waited += 20
            }
        }
        return if (requireNew && frames == seen) null else latestBitmap()
    }

    val frameCount: Long get() = frames
    private fun safeFrame(): Frame? {
        return try { snapshot()?.also { visible(it.bitmap) } } catch (_: SecureScreen) { null }
    }

    fun latestBitmap(): Bitmap? = safeFrame()?.bitmap
    fun original(s: Shot): Bitmap? = snapshot(s)?.bitmap
    fun rotatedBitmap(): Pair<Bitmap, Int>? = safeFrame()?.let { it.bitmap to it.rotation }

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
        manager.unregisterDisplayListener(listener)
        synchronized(lock) {
            runCatching { virtual?.release() }
            invalidate()
        }
        runCatching { projection.stop() }
        thread.quitSafely()
    }
}
