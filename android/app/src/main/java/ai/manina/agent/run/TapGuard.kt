package ai.manina.agent.run

import ai.manina.agent.act.Action
import ai.manina.agent.capture.Shot
import ai.manina.agent.ocr.TextLine
import kotlin.math.abs

internal class RepeatedTap : Exception()

/** Only dispatched points count. Replanning and unrelated animation do not clear a stationary control. */
internal class TapGuard(private val limit: Int = 4) {
    companion object {
        private val count = Regex("""(?i)(?<![0-9])([0-9]{1,3})\s*(?:times\b|次)""")

        /** How many times the goal asks for something ("3 times", "twice"), or null. */
        fun requested(goal: String): Int? = count.find(goal)?.groupValues?.get(1)?.toIntOrNull()?.coerceIn(1, 50)
            ?: if (Regex("""(?i)\btwice\b|两次""").containsMatchIn(goal)) 2 else null

        fun budget(goal: String): Int = requested(goal) ?: 4

        fun nearby(lines: List<TextLine>, x: Double, y: Double, width: Int, height: Int): List<Int?> =
            lines.filter { abs(it.cx - x) <= width * 0.25 && abs(it.cy - y) <= height * 0.10 }
                .map { it.text.trim().toIntOrNull() }
    }

    // Count consecutive dispatches even if the control animates or unrelated numbers tick.
    private var consecutive = 0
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
            abs(a.toLong() - b) == 1L
        }
    }

    fun blocks(point: Action, frame: Shot, counters: List<Int?> = emptyList()): Boolean {
        val old = before ?: return false
        if (!Moves.same(last ?: return false, point)) return false
        if (consecutive >= limit) return true
        if (!stationary(point, frame)) return false
        if (!old.sameDisplay(frame) || !Shot.changed(old.gray, frame.gray)) return true
        return attempts >= 2 && !advanced(counters)
    }

    fun sent(point: Action, frame: Shot, counters: List<Int?> = emptyList()) {
        consecutive = if (last?.let { Moves.same(it, point) } == true) consecutive + 1 else 1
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
        consecutive = 0
    }
}
