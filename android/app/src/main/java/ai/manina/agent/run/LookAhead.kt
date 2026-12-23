// Settings › Look ahead (iOS speculativeLook, on by default): the next model request starts once the screen is nearly
// still instead of after a fixed wait, and the answer is checked against a fresh frame before its move is sent; if the
// screen changed meanwhile, the model is asked again on the new one.
package ai.manina.agent.run

import ai.manina.agent.capture.Arrow
import ai.manina.agent.capture.Shot
import kotlinx.coroutines.delay

object LookAhead {
    /** The first look after a move: an animation has started by then. */
    const val FIRST_MS = 250L
    const val EVERY_MS = 150L

    /**
     * Waits until two frames in a row are alike, never longer than RunLoop.SETTLE_MS (the wait without Look ahead);
     * returns the last frame, which the next look sends.
     */
    suspend fun settle(phone: Phone, clock: () -> Long = System::currentTimeMillis): Shot {
        val started = clock()
        delay(FIRST_MS)
        var before = phone.shot()
        while (clock() - started < RunLoop.SETTLE_MS) {
            delay(EVERY_MS)
            val now = phone.shot()
            if (before.sameDisplay(now) && (now.sequence == 0L || now.sequence != before.sequence) &&
                !Shot.changed(before.gray, now.gray)) return now
            before = now
        }
        return before
    }

    /**
     * After a swipe, whatever Look ahead says: the frame once the list has come to rest. A list swiped past its end
     * springs back (MIUI on our Redmi test phone) and a flung one coasts on, so a frame taken on the way reads as
     * "screen changed" when nothing new came into view, and the guard against repeating a swipe that did nothing never
     * held. At rest = [STILL_LOOKS] looks [EVERY_MS] apart without a change (Shot.changed, the mouse arrow left out);
     * waited for at most [SWIPE_MS], then the last frame is compared as it is.
     */
    suspend fun still(phone: Phone, arrows: List<Arrow>): Shot {
        delay(FIRST_MS)
        var before = phone.shot()
        var quiet = 0
        var looks = 0
        while (quiet < STILL_LOOKS && looks < (SWIPE_MS - FIRST_MS) / EVERY_MS) {
            delay(EVERY_MS)
            looks++
            val now = phone.shot()
            val skip = arrows.map { it.cells(now.frameW, now.frameH) }
            quiet = if (before.sameDisplay(now) && !Shot.changed(before.gray, now.gray, skip)) quiet + 1 else 0
            before = now
        }
        runCatching { android.util.Log.i("Manina", "swipe: at rest after ${FIRST_MS + looks * EVERY_MS} ms") }
        return before
    }

    const val STILL_LOOKS = 2
    /** The longest wait for a swipe to come to rest. */
    const val SWIPE_MS = 2000L

    /** A fresh frame when the screen is no longer the one the model saw ([seen]); null when it is. */
    suspend fun fresh(phone: Phone, seen: Shot): Shot? = phone.shot().takeIf { !seen.sameDisplay(it) || Shot.changed(seen.gray, it.gray) }
}
