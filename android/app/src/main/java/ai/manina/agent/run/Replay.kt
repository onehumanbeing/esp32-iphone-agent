// Tap first, ask later (ios/IPhoneAgent/Agent/Replay.swift): a saved intent's recorded steps are done without the model
// while the screen matches each step's reference screen. The first mismatch, a step that changes nothing, or a step the
// app can't repeat blindly hands the rest of the task to the model for good. Scripts (ai, read, write, manual, until)
// and finding a tap by its label are run by ScriptRun.kt.
package ai.manina.agent.run

import ai.manina.agent.capture.Shot
import org.json.JSONObject
import kotlin.math.abs

/** One recorded step: the action (0-1000 screen units, as the actor's), trusted or not, its reference screen's gray thumbnail. */
class ReplayStep(val action: JSONObject, val sure: Boolean, val gray: ByteArray?) {
    val name: String get() = action.optString("action")
}

object Replay {
    /** Moves Android can repeat blindly; anything else goes to the model. */
    val REPLAYABLE = setOf("tap", "swipe", "type", "home", "back", "open", "wait")

    /** Null: do it now. Otherwise why the model takes over from here. */
    fun decide(step: ReplayStep, screen: ByteArray): String? {
        val name = step.name
        if (name !in REPLAYABLE) return "not a move"
        if (!step.sure) return "unsure"
        if (name == "open") return step.action.optString("app").let { if (it.isEmpty() || ai.manina.agent.record.DemoAnalysis.clockLike(it)) "unknown app" else null } // from any screen
        if (name == "type" && step.action.optString("text").isEmpty()) return "unknown text"
        if (name == "swipe" && direction(step.action).isEmpty()) return "unknown swipe"
        val ref = step.gray ?: return "no reference screen"
        return if (Shot.similar(ref, screen)) null else "miss (screen differs)"
    }

    /** A swipe's direction: its own, or from x1, y1 to x2, y2 (iOS records the path). "up" moves the content up. */
    fun direction(a: JSONObject): String {
        a.optString("direction").takeIf { it in setOf("up", "down", "left", "right", "shade", "quick") }?.let { return it }
        if (!a.has("x1") || !a.has("y2")) return ""
        val dx = a.optDouble("x2") - a.optDouble("x1")
        val dy = a.optDouble("y2") - a.optDouble("y1")
        if (dx.isNaN() || dy.isNaN() || (dx == 0.0 && dy == 0.0)) return ""
        return if (abs(dy) >= abs(dx)) (if (dy < 0) "up" else "down") else (if (dx < 0) "left" else "right")
    }

    /**
     * A recorded step in words, never a spot (iOS 2026-11-13: a raw x/y in a prompt made the model tap that spot on
     * other screens). A tap is named by its label, else as something nothing names.
     */
    fun words(a: JSONObject): String = when (a.optString("action")) {
        "tap" -> a.optString("label").takeIf { it.length >= 2 && !ai.manina.agent.record.DemoAnalysis.clockLike(it) }?.let { "Tap \"$it\"" } ?: "Tap an icon or picture (no text names it)"
        "swipe" -> "Swipe " + direction(a).ifEmpty { "up" }
        "type" -> "Type \"${a.optString("text")}\""
        "clear" -> "Clear the text field"
        "key" -> "Press " + a.optString("combo").ifEmpty { "a key" }
        "home" -> "Go to the Home Screen"
        "back" -> "Go back"
        "open" -> "Open " + a.optString("app").ifEmpty { "the app" }
        "wait" -> "Wait a moment"
        "note" -> a.optString("text")
        "ai" -> a.optString("goal")
        else -> a.toString()
    }

    /** The recorded actions that parse, for a run (the caller adds each step's reference screen). */
    fun parse(action: String): JSONObject? = runCatching { JSONObject(action) }.getOrNull()
}
