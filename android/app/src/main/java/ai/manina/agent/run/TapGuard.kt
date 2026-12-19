package ai.manina.agent.run

import ai.manina.agent.act.Action
import ai.manina.agent.capture.Shot

internal class RepeatedTap : Exception()

/** Only dispatched points count. Replanning and unrelated animation do not clear a stationary control. */
internal class TapGuard {
    private var last: Action? = null
    private var before: Shot? = null
    private var attempts = 0
    private var previous = emptyList<Int?>()

    private fun stationary(point: Action, frame: Shot): Boolean {
        val old = before ?: return false
        return Moves.same(last ?: return false, point) && (!old.sameDisplay(frame) || !old.targetChanged(frame, point.x!!, point.y!!))
    }

    private fun advanced(counters: List<Int?>): Boolean {
        if (previous.size != counters.size) return false
        return counters.indices.any { i ->
            val a = previous[i] ?: return@any false
            val b = counters[i] ?: return@any false
            kotlin.math.abs(a.toLong() - b) == 1L
        }
    }

    fun blocks(point: Action, frame: Shot, counters: List<Int?> = emptyList()): Boolean {
        val old = before ?: return false
        if (!stationary(point, frame)) return false
        if (!old.sameDisplay(frame) || !Shot.changed(old.gray, frame.gray)) return true
        return attempts >= 2 && !advanced(counters)
    }

    fun sent(point: Action, frame: Shot, counters: List<Int?> = emptyList()) {
        attempts = if (stationary(point, frame) && !advanced(counters)) attempts + 1 else 1
        previous = counters
        last = point
        before = frame
    }

    fun clear() {
        previous = emptyList()
        before = null
        last = null
        attempts = 0
    }
}
