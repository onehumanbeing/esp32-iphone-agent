// Finds Android's mouse arrow in a screen frame. The mouse path over Bluetooth can't be trusted open loop: Android
// accelerates the pointer by speed and BLE delivers reports in bunches, so the same `move` landed 2.2 to 2.7 px per
// unit apart on the Mi Note (2026-11-30). The arrow is a black fill with a white outline: a long white column with
// black right next to it, and the fill widening below the tip. Static things that look like it are ruled out by
// comparing with a frame taken before the move.
package ai.manina.agent.board

import android.graphics.Bitmap

object CursorFinder {
    data class Tip(val x: Int, val y: Int)

    /** Every arrow-like tip in [frame]; [s] scales the 1080p/xxhdpi arrow (densityDpi / 480). */
    fun candidates(frame: Bitmap, s: Float): List<Tip> {
        val w = frame.width
        val h = frame.height
        val px = IntArray(w * h).also { frame.getPixels(it, 0, w, 0, 0, w, h) }
        for (i in px.indices) px[i] = luma(px[i]) // in place: one pass, no per-pixel calls in the scan
        return scan(w, h, s, px)
    }

    /** Tests: a screen given as a function. */
    fun candidates(w: Int, h: Int, s: Float, luma: (Int, Int) -> Int): List<Tip> =
        scan(w, h, s, IntArray(w * h) { luma(it % w, it / w) })

    // A plain array, row by row with a run per column: a boxed (Int, Int) -> Int per pixel took 3 to 7 s a frame
    // on a 2014 phone.
    private fun scan(w: Int, h: Int, s: Float, l: IntArray): List<Tip> {
        val off = maxOf(1, Math.round(2 * s))
        val need = maxOf(4, Math.round(18 * s))
        val out = mutableListOf<Tip>()
        fun dark(x: Int, y: Int) = x in 0 until w && y in 0 until h && l[y * w + x] < 80
        val run = IntArray(w)
        for (y in 0 until h) {
            val row = y * w
            for (x in 0 until w - off) {
                if (l[row + x] > 190 && l[row + x + off] < 70) {
                    if (++run[x] == need) {
                        val tx = x + 1
                        val ty = y - need + 1
                        val widens = intArrayOf(10, 16, 22, 28).all { k -> dark(tx + Math.round(0.4f * k * s), ty + Math.round(k * s)) }
                        if (widens && !dark(tx - off, ty + Math.round(10 * s))) out += Tip(tx, ty)
                    }
                } else run[x] = 0
            }
        }
        return out + beams(w, h, s, l) + fingers(w, h, s, l)
    }

    /**
     * Android's text pointer (an I-beam), drawn instead of the arrow over a text field or editor: a thin dark stem with
     * light on both sides and a short bar across each end. Its hot spot, returned as the tip, is the middle of the stem.
     * Only the arrow was looked for, so in a notes editor every tap stopped on "the pointer can't be seen" (our test
     * phone, Android 13).
     */
    private fun beams(w: Int, h: Int, s: Float, l: IntArray): List<Tip> {
        val widest = maxOf(4, Math.round(5 * s))
        val need = maxOf(8, Math.round(30 * s))
        val arm = maxOf(3, Math.round(7 * s))
        val reach = maxOf(3, Math.round(6 * s))
        fun dark(x: Int, y: Int) = x in 0 until w && y in 0 until h && l[y * w + x] < 80
        fun bar(cx: Int, y: Int) = dark(cx - arm, y) && dark(cx + arm, y)
        val out = mutableListOf<Tip>()
        val run = IntArray(w)
        val width = IntArray(w)
        val seen = BooleanArray(w)
        for (y in 0..h) {
            seen.fill(false)
            if (y < h) {
                val row = y * w
                var x = 1
                while (x < w - 1) {
                    if (l[row + x] < 70 && l[row + x - 1] > 150) {
                        var e = x
                        while (e + 1 < w && l[row + e + 1] < 70 && e - x < widest) e++
                        if (e - x + 1 <= widest && e + 1 < w && l[row + e + 1] > 150) {
                            seen[x] = true
                            width[x] = e - x + 1
                        }
                        x = e + 1
                    } else x++
                }
            }
            for (x in 0 until w) {
                if (seen[x]) { run[x]++; continue }
                val n = run[x]
                run[x] = 0
                if (n < need) continue
                val top = y - n
                val bottom = y - 1
                val cx = x + width[x] / 2
                if ((1..reach).any { bar(cx, top - it) } && (1..reach).any { bar(cx, bottom + it) }) out += Tip(cx, (top + bottom) / 2)
            }
        }
        return out
    }

    /**
     * Android's link pointer (a hand), drawn instead of the arrow over a link or a button in a web page: a light hand with
     * a dark outline, the index finger raised. The finger is two dark edges a few pixels apart running down from a dark
     * cap; its tip is the hot spot. Only the arrow was looked for, so on a browser's results page every tap stopped on
     * "the pointer can't be seen" (our test phone, Android 13).
     */
    private fun fingers(w: Int, h: Int, s: Float, l: IntArray): List<Tip> {
        val narrow = maxOf(3, Math.round(4 * s))
        val wide = maxOf(narrow + 2, Math.round(12 * s))
        val need = maxOf(8, Math.round(14 * s))
        val reach = maxOf(3, Math.round(5 * s))
        fun dark(x: Int, y: Int) = x in 0 until w && y in 0 until h && l[y * w + x] < 80
        val out = mutableListOf<Tip>()
        var run = IntArray(w)
        var next = IntArray(w)
        val gap = IntArray(w)
        for (y in 0..h) {
            next.fill(0)
            if (y < h) {
                val row = y * w
                var x = 1
                while (x < w) {
                    // a light gap between two dark edges: [x, e)
                    if (l[row + x] >= 80 && l[row + x - 1] < 80) {
                        var e = x
                        while (e < w && l[row + e] >= 80 && e - x <= wide) e++
                        if (e < w && l[row + e] < 80 && e - x in narrow..wide) {
                            next[x] = 1 + maxOf(run[x], if (x > 0) run[x - 1] else 0, if (x + 1 < w) run[x + 1] else 0)
                            gap[x] = e - x
                        }
                        x = maxOf(e, x + 1)
                    } else x++
                }
            }
            for (x in 0 until w) {
                val n = run[x]
                if (n < need || next[x] > 0 || x > 0 && next[x - 1] > n || x + 1 < w && next[x + 1] > n) continue
                val top = y - n
                val cx = x + gap[x] / 2
                val cap = (reach downTo 1).firstOrNull { dark(cx, top - it) } ?: continue
                out += Tip(cx, top - cap)
            }
            val t = run; run = next; next = t
        }
        return out
    }

    fun moved(before: List<Tip>, after: List<Tip>, nearX: Double, nearY: Double, s: Float): Tip? {
        val same = 4 * maxOf(1f, s)
        return after.filter { a -> before.none { b -> Math.abs(a.x - b.x) <= same && Math.abs(a.y - b.y) <= same } }
            .minByOrNull { (it.x - nearX) * (it.x - nearX) + (it.y - nearY) * (it.y - nearY) }
    }

    private fun luma(c: Int) = (((c shr 16) and 0xFF) * 299 + ((c shr 8) and 0xFF) * 587 + (c and 0xFF) * 114) / 1000
}
