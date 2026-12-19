// Settings › Look ahead (iOS speculativeLook, on by default): the next model request starts once the screen is nearly
// still instead of after a fixed wait, and the answer is checked against a fresh frame before its move is sent; if the
// screen changed meanwhile, the model is asked again on the new one.
package ai.manina.agent.run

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

    /** A fresh frame when the screen is no longer the one the model saw ([seen]); null when it is. */
    suspend fun fresh(phone: Phone, seen: Shot): Shot? = phone.shot().takeIf { !seen.sameDisplay(it) || Shot.changed(seen.gray, it.gray) }
}
