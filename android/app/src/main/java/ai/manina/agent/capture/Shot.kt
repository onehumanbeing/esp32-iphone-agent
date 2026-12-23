// A phone frame as the model sees it (a JPEG at most 540 wide, like the web Playground and the CLI's shot.go) plus a
// small grayscale thumbnail to tell whether the screen changed after an action.
package ai.manina.agent.capture

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.util.Base64
import java.io.ByteArrayOutputStream
import kotlin.math.abs

class Shot(
    val base64: String,
    /** The upload's size: the coordinates /act answers in. */
    val width: Int,
    val height: Int,
    /** The frame's own size: the screen in device pixels. */
    val frameW: Int,
    val frameH: Int,
    /** Display.getRotation() when the frame was taken. */
    val rotation: Int,
    val gray: ByteArray,
    val jpeg: ByteArray,
    val generation: Long = 0,
    val sequence: Long = 0,
) {
    /** A point on the upload to device pixels. */
    fun toDevice(x: Double, y: Double): Pair<Double, Double> = x * frameW / width to y * frameH / height

    fun sameDisplay(other: Shot) = generation == other.generation && rotation == other.rotation &&
        frameW == other.frameW && frameH == other.frameH

    /**
     * The screen under a tap moved since this frame: the control under it changed and so did the screen as a whole.
     * A small part that moves by itself (a search box's rotating hint, a clock, a badge) while the rest holds still
     * doesn't refuse the tap, even when the tap is on that part (on our test phone the browser's search box never
     * held still, and every tap on it ended the run as "the screen keeps changing").
     */
    fun tapMoved(other: Shot, x: Int, y: Int, mouseScale: Float? = null): Boolean =
        !sameDisplay(other) || targetChanged(other, x, y, mouseScale) && !similar(gray, other.gray)

    /** Ignore distant movement when comparing the control under a proposed tap. */
    fun targetChanged(other: Shot, x: Int, y: Int, mouseScale: Float? = null): Boolean {
        if (!sameDisplay(other)) return true
        if (gray.size != THUMB_W * THUMB_H || gray.size != other.gray.size) return changed(gray, other.gray)
        val cx = x * (THUMB_W - 1) / 1000
        val cy = y * (THUMB_H - 1) / 1000
        // The thumbnail is THUMB_W x THUMB_H whatever the frame's shape, so on a landscape frame one cell is wide and
        // flat. The window around the point is the same size on the screen either way (about 5 portrait cells, ~60 px
        // on a 1080-wide phone): counted in cells it was 4x too wide in landscape and took in what moves beside a
        // button (a game's backdrop), refusing the tap.
        val (rx, ry) = targetWindow(frameW, frameH)
        var moved = 0
        for (j in maxOf(0, cy - ry)..minOf(THUMB_H - 1, cy + ry)) {
            for (i in maxOf(0, cx - rx)..minOf(THUMB_W - 1, cx + rx)) {
                // Only the verified mouse approach can obscure the target with its arrow.
                if (mouseScale != null) {
                    val dx = ((i + 0.5) / THUMB_W - x / 1000.0) * frameW
                    val dy = ((j + 0.5) / THUMB_H - y / 1000.0) * frameH
                    if (dx in -12 * mouseScale..48 * mouseScale && dy in -12 * mouseScale..64 * mouseScale) continue
                }
                val k = j * THUMB_W + i
                if (abs((gray[k].toInt() and 255) - (other.gray[k].toInt() and 255)) > 32) moved++
            }
        }
        return moved >= 8
    }

    companion object {
        /** Half the window [targetChanged] compares, in thumbnail cells per axis: ~5 portrait cells on the screen either way. */
        internal fun targetWindow(frameW: Int, frameH: Int): Pair<Int, Int> {
            if (frameW <= 0 || frameH <= 0) return 5 to 5
            val half = 5.0 * minOf(frameW, frameH) / THUMB_W // screen pixels
            return maxOf(1, Math.round(half * THUMB_W / frameW).toInt()) to maxOf(1, Math.round(half * THUMB_H / frameH).toInt())
        }

        /** The model is evaluated on 540-wide JPEGs; more only adds upload time. */
        const val UPLOAD_MAX_WIDTH = 540
        const val THUMB_W = 90
        const val THUMB_H = 195
        /** Keeps one request under the site's 2 MB proxy limit. */
        private const val UPLOAD_MAX_BASE64 = 1_900_000

        fun uploadSize(w: Int, h: Int): Pair<Int, Int> =
            if (w <= UPLOAD_MAX_WIDTH) w to h else UPLOAD_MAX_WIDTH to maxOf(1, (h * UPLOAD_MAX_WIDTH + w / 2) / w)

        fun make(frame: Bitmap, rotation: Int, generation: Long = 0, sequence: Long = 0): Shot {
            val (w, h) = uploadSize(frame.width, frame.height)
            val up = if (w == frame.width) frame else Bitmap.createScaledBitmap(frame, w, h, true)
            var jpeg = ByteArray(0)
            var enc = ""
            for (q in intArrayOf(85, 75, 65, 55)) {
                jpeg = ByteArrayOutputStream().also { up.compress(Bitmap.CompressFormat.JPEG, q, it) }.toByteArray()
                enc = Base64.encodeToString(jpeg, Base64.NO_WRAP)
                if (enc.length <= UPLOAD_MAX_BASE64) break
            }
            return Shot(enc, w, h, frame.width, frame.height, rotation, thumbnail(frame), jpeg, generation, sequence)
        }

        /** The gray thumbnail [changed] and [similar] compare (also made from a saved reference frame). */
        fun thumbnail(src: Bitmap): ByteArray {
            val t = Bitmap.createBitmap(THUMB_W, THUMB_H, Bitmap.Config.ARGB_8888)
            val paint = Paint(Paint.FILTER_BITMAP_FLAG).apply { colorFilter = ColorMatrixColorFilter(ColorMatrix().apply { setSaturation(0f) }) }
            Canvas(t).drawBitmap(src, null, android.graphics.Rect(0, 0, THUMB_W, THUMB_H), paint)
            val px = IntArray(THUMB_W * THUMB_H)
            t.getPixels(px, 0, THUMB_W, 0, 0, THUMB_W, THUMB_H)
            return ByteArray(px.size) { (px[it] and 0xff).toByte() }
        }

        /**
         * Pixels that moved by more than 24 levels, skipping the status bar (top 4%, its clock ticks). Measured on a
         * calculator: one digit typed = 0.3-1.2% of pixels, unchanged = 0.00%; 0.1% is the line. Same as the CLI.
         */
        fun changed(a: ByteArray, b: ByteArray, skip: List<Cells> = emptyList()): Boolean = movedShare(a, b, skip) > CHANGE_LINE

        /** [changed]'s line: a share of the thumbnail's pixels below the status bar. */
        const val CHANGE_LINE = 0.001

        /** The share of pixels [changed] counts, leaving out the cells in [skip] (where the mouse arrow is drawn). */
        fun movedShare(a: ByteArray, b: ByteArray, skip: List<Cells> = emptyList()): Double {
            if (a.size != b.size || a.isEmpty()) return 1.0
            val start = (a.size / THUMB_W * 4 + 99) / 100 * THUMB_W
            var moved = 0
            for (i in start until a.size) {
                val d = (a[i].toInt() and 0xff) - (b[i].toInt() and 0xff)
                if ((d > 24 || d < -24) && skip.none { it.has(i % THUMB_W, i / THUMB_W) }) moved++
            }
            return moved.toDouble() / (a.size - start)
        }

        /**
         * Two frames show the same screen, loosely (iOS Vision.similar): the status bar and small things (badges, the
         * clock, a cursor) ignored. Mean difference under 10 levels and under 4% of pixels off by more than 40.
         */
        fun similar(a: ByteArray, b: ByteArray): Boolean {
            if (a.size != b.size || a.isEmpty()) return false
            val start = (a.size / THUMB_W * 4 + 99) / 100 * THUMB_W
            var total = 0L
            var big = 0
            for (i in start until a.size) {
                val d = abs((a[i].toInt() and 0xff) - (b[i].toInt() and 0xff))
                total += d
                if (d > 40) big++
            }
            val n = (a.size - start).toDouble()
            return total / n < 10 && big / n < 0.04
        }

        /**
         * A frame that is all black: a secure window (FLAG_SECURE) or a DRM video. The app stops and hands back,
         * never works around it. "All" = every thumbnail pixel under 8 levels between 8% and 90% of the height (the
         * status and navigation bars are still drawn over a secure window).
         */
        /** Width of the gray copy [blurred] reads: edges a sixth of a 1080 screen apart still show. */
        const val DETAIL_W = 180

        /** A gray copy of [src], [DETAIL_W] wide, for [blurred]. */
        fun detail(src: Bitmap): ByteArray {
            val h = maxOf(1, src.height * DETAIL_W / maxOf(1, src.width))
            val t = Bitmap.createBitmap(DETAIL_W, h, Bitmap.Config.ARGB_8888)
            val paint = Paint(Paint.FILTER_BITMAP_FLAG).apply { colorFilter = ColorMatrixColorFilter(ColorMatrix().apply { setSaturation(0f) }) }
            Canvas(t).drawBitmap(src, null, android.graphics.Rect(0, 0, DETAIL_W, h), paint)
            val px = IntArray(DETAIL_W * h)
            t.getPixels(px, 0, DETAIL_W, 0, 0, DETAIL_W, h)
            return ByteArray(px.size) { (px[it] and 0xff).toByte() }
        }

        /**
         * A screen the phone blurred for screen sharing: between 10% and 90% of the height, many pixels step softly
         * from their neighbours and almost none sharply. A flat page or a splash (an icon on a plain background) has
         * few soft steps; text, icons and photos have sharp ones. [gray] is [DETAIL_W] wide (see [detail]).
         */
        fun blurred(gray: ByteArray, w: Int = DETAIL_W): Boolean {
            val h = gray.size / w
            if (w < 2 || h < 10) return false
            var sharp = 0
            var soft = 0
            var n = 0
            for (y in h * 10 / 100 until h * 90 / 100) for (x in 0 until w - 1) {
                val i = y * w + x
                val v = gray[i].toInt() and 0xff
                val d = maxOf(abs(v - (gray[i + 1].toInt() and 0xff)), abs(v - (gray[i + w].toInt() and 0xff)))
                n++
                if (d > 24) sharp++ else if (d >= 3) soft++
            }
            return soft > n / 5 && sharp * 100 < (sharp + soft) * 7
        }

        /** A sharp floating control may cover one band of a protected background. */
        fun obscured(gray: ByteArray): Boolean {
            if (blurred(gray)) return true
            val band = gray.size / DETAIL_W / 4 * DETAIL_W
            return band > 0 && (0..3).count { blurred(gray.copyOfRange(band * it, band * (it + 1))) } >= 3
        }

        /** A visible cursor alone cannot establish that the underlying display is shared. */
        fun masked(gray: ByteArray): Boolean {
            if (allBlack(gray)) return true
            if (gray.size != THUMB_W * THUMB_H) return false
            var left = THUMB_W
            var right = 0
            var top = THUMB_H
            var bottom = 0
            for (y in THUMB_H * 8 / 100 until THUMB_H * 90 / 100) for (x in 0 until THUMB_W) {
                if ((gray[y * THUMB_W + x].toInt() and 255) < 8) continue
                left = minOf(left, x)
                right = maxOf(right, x)
                top = minOf(top, y)
                bottom = maxOf(bottom, y)
                if (right - left > 6 || bottom - top > 8) return false
            }
            return true
        }

        fun allBlack(gray: ByteArray): Boolean {
            val rows = gray.size / THUMB_W
            if (rows == 0) return false
            val from = rows * 8 / 100 * THUMB_W
            val to = rows * 90 / 100 * THUMB_W
            return (from until to).all { (gray[it].toInt() and 0xff) < 8 }
        }
    }
}

/** A box on the [Shot.thumbnail], in its cells (inclusive). */
data class Cells(val x0: Int, val y0: Int, val x1: Int, val y1: Int) {
    fun has(x: Int, y: Int) = x in x0..x1 && y in y0..y1
}

/**
 * Where the board's mouse arrow was left, as a share of the frame ([fx], [fy]: its tip), and its [scale]
 * (densityDpi / 480). The captured frames show the arrow, so a move that only moved it could read as "screen changed".
 */
data class Arrow(val fx: Double, val fy: Double, val scale: Float) {
    /** The arrow and its shadow on a [w] x [h] frame, with room for a tip that stopped a few pixels off. */
    fun cells(w: Int, h: Int): Cells {
        val x = fx * w
        val y = fy * h
        fun cx(px: Double) = (px * Shot.THUMB_W / w).toInt().coerceIn(0, Shot.THUMB_W - 1)
        fun cy(px: Double) = (px * Shot.THUMB_H / h).toInt().coerceIn(0, Shot.THUMB_H - 1)
        return Cells(cx(x - MARGIN * scale), cy(y - MARGIN * scale), cx(x + (WIDE + MARGIN) * scale), cy(y + (TALL + MARGIN) * scale))
    }

    companion object {
        /** Android's arrow at 480 dpi, shadow included, in pixels; the tip is its top left. */
        const val WIDE = 30.0
        const val TALL = 46.0
        /** How far off the target the tip can stop (MousePointer stops within 7 px x scale) plus a cell's rounding. */
        const val MARGIN = 14.0
    }
}
