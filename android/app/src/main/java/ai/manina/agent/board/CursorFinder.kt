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
        return out
    }

    fun moved(before: List<Tip>, after: List<Tip>, nearX: Double, nearY: Double, s: Float): Tip? {
        val same = 4 * maxOf(1f, s)
        return after.filter { a -> before.none { b -> Math.abs(a.x - b.x) <= same && Math.abs(a.y - b.y) <= same } }
            .minByOrNull { (it.x - nearX) * (it.x - nearX) + (it.y - nearY) * (it.y - nearY) }
    }

    private fun luma(c: Int) = (((c shr 16) and 0xFF) * 299 + ((c shr 8) and 0xFF) * 587 + (c and 0xFF) * 114) / 1000
}
