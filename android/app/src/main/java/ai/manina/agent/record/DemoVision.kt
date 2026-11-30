// What the phone measures about one change of a recording (ios/IPhoneAgent/Agent/Vision.swift scroll / motion and
// App/DemoAnalysis.swift hint): a scroll, a small change and the text nearest it, or a new screen. Android sees no
// touches either (MediaProjection shows no finger), so a step is inferred from the change and the text there.
// Works on Shot's gray thumbnails (Shot.THUMB_W x THUMB_H).
package ai.manina.agent.record

import ai.manina.agent.capture.Shot
import ai.manina.agent.ocr.TextLine
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max

/** A text line on a screen in 0-1000 units: its centre and half its box. */
data class DemoLine(val text: String, val x: Int, val y: Int, val halfW: Int = 0, val halfH: Int = 0) {
    /** From a spot to the line's box (0 inside it); [rows] weighs the vertical gap that many times. */
    fun distance(px: Int, py: Int, rows: Double = 1.0) =
        hypot(max(abs(px - x) - halfW, 0).toDouble(), rows * max(abs(py - y) - halfH, 0))

    val listed: String get() = "\"${text.take(30)}\" at $x $y"

    companion object {
        /** OCR lines read on a w x h image, top to bottom (at most [limit]). */
        fun of(lines: List<TextLine>, w: Int, h: Int, limit: Int = 30): List<DemoLine> =
            lines.sortedBy { it.top }.take(limit).map {
                DemoLine(it.text, (it.cx / w * 1000).toInt(), (it.cy / h * 1000).toInt(),
                    ((it.right - it.left) / 2.0 / w * 1000).toInt(), ((it.bottom - it.top) / 2.0 / h * 1000).toInt())
            }
    }
}

/** A change between two screens: where (0-1000) and how big, or a scroll by [scroll] of the height. */
sealed interface Change {
    data class Scroll(val dy: Double) : Change
    data class Small(val x: Int, val y: Int) : Change
    data object NewScreen : Change
    data object None : Change
}

object DemoVision {
    const val W = Shot.THUMB_W
    const val H = Shot.THUMB_H
    /** The status bar (iOS Vision.topMask): its clock ticks. */
    const val TOP_MASK = 0.06

    private fun px(g: ByteArray, i: Int) = g[i].toInt() and 0xff

    /**
     * How far the content moved up from [a] to [b] (fraction of the height; negative = down) when one vertical shift
     * explains the change far better than none: a scroll. Null for a still screen or a new one.
     */
    fun scroll(a: ByteArray, b: ByteArray, w: Int = W, h: Int = H): Double? {
        if (a.size != w * h || b.size != w * h) return null
        val top = (TOP_MASK * h).toInt() + 1
        fun diff(dy: Int): Double {
            var total = 0L
            var n = 0
            for (y in top until h) {
                val yy = y + dy
                if (yy < top || yy >= h) continue
                for (x in 0 until w) { total += abs(px(a, yy * w + x) - px(b, y * w + x)); n++ }
            }
            return if (n >= w * h / 4) total.toDouble() / n else Double.POSITIVE_INFINITY
        }
        val still = diff(0)
        if (still <= 6) return null
        var best = 0
        var bestDiff = Double.POSITIVE_INFINITY
        for (dy in -h / 2..h / 2) {
            if (dy == 0) continue
            val d = diff(dy)
            if (d < bestDiff) { bestDiff = d; best = dy }
        }
        return if (bestDiff < still * 0.4) best.toDouble() / h else null
    }

    /** A box of changed pixels, in thumbnail pixels. */
    data class Patch(val n: Int, val x0: Int, val y0: Int, val x1: Int, val y1: Int)

    /** 8-connected patches of pixels that moved by more than 25 levels below the status bar, specks under 3 left out. */
    fun patches(a: ByteArray, b: ByteArray, w: Int = W, h: Int = H): List<Patch> {
        val top = (TOP_MASK * h).toInt() + 1
        val hit = BooleanArray(w * h) { i -> i / w >= top && abs(px(a, i) - px(b, i)) > 25 }
        val seen = BooleanArray(w * h)
        val out = mutableListOf<Patch>()
        for (start in hit.indices) {
            if (!hit[start] || seen[start]) continue
            val stack = ArrayDeque<Int>().apply { add(start) }
            seen[start] = true
            var (n, x0, y0) = Triple(0, start % w, start / w)
            var (x1, y1) = x0 to y0
            while (stack.isNotEmpty()) {
                val i = stack.removeLast()
                val x = i % w
                val y = i / w
                n++
                x0 = minOf(x0, x); x1 = max(x1, x); y0 = minOf(y0, y); y1 = max(y1, y)
                for (ny in max(0, y - 1)..minOf(h - 1, y + 1)) for (nx in max(0, x - 1)..minOf(w - 1, x + 1)) {
                    val j = ny * w + nx
                    if (hit[j] && !seen[j]) { seen[j] = true; stack.add(j) }
                }
            }
            if (n >= 3) out += Patch(n, x0, y0, x1, y1)
        }
        return out
    }

    /**
     * A blank screen: an app's splash (white or one color) between Home and the app. Nearly every pixel between 8% and
     * 92% of the height within 12 levels of the most common one.
     */
    fun blank(g: ByteArray, w: Int = W, h: Int = H): Boolean {
        if (g.size != w * h) return false
        val from = h * 8 / 100 * w
        val to = h * 92 / 100 * w
        val count = IntArray(256)
        for (i in from until to) count[px(g, i)]++
        val mode = count.indices.maxBy { count[it] }
        val near = (maxOf(0, mode - 12)..minOf(255, mode + 12)).sumOf { count[it] }
        return near >= 0.97 * (to - from)
    }

    /** The kind of change from [a] to [b]: a scroll of at least 5%, a small change (under a fifth of the screen), a new screen. */
    fun change(a: ByteArray, b: ByteArray, w: Int = W, h: Int = H): Change {
        scroll(a, b, w, h)?.takeIf { abs(it) >= 0.05 }?.let { return Change.Scroll(it) }
        val found = patches(a, b, w, h)
        if (found.isEmpty()) return Change.None
        val area = found.sumOf { (it.x1 - it.x0 + 1) * (it.y1 - it.y0 + 1) }
        if (area > 0.2 * w * h) return Change.NewScreen
        val r = found.maxBy { (it.x1 - it.x0 + 1) * (it.y1 - it.y0 + 1) }
        return Change.Small(((r.x0 + r.x1 + 1) / 2.0 / w * 1000).toInt(), ((r.y0 + r.y1 + 1) / 2.0 / h * 1000).toInt())
    }

    /** The change in words for the model (iOS DemoAnalysis.hint). */
    fun hint(c: Change, lines: List<DemoLine>): String = when (c) {
        is Change.Scroll -> "the content moved ${if (c.dy > 0) "up" else "down"} by ${(abs(c.dy) * 100).toInt()}% of the screen (a scroll)"
        is Change.Small -> {
            val near = lines.minByOrNull { hypot((it.x - c.x).toDouble(), (it.y - c.y).toDouble()) }
            val text = near?.takeIf { hypot((it.x - c.x).toDouble(), (it.y - c.y).toDouble()) < 120 }?.let { ", near " + it.listed }.orEmpty()
            "a small change around ${c.x} ${c.y}$text"
        }
        Change.NewScreen -> "most of the screen changed (a new screen)"
        Change.None -> "almost nothing changed"
    }
}
