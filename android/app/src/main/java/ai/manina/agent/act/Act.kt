// One Manina /act answer and what to do with it. A port of the Manina CLI's internal/act/act.go (itself a port of the
// web Playground's site/src/lib/locate/act.ts); keep the three in step.
package ai.manina.agent.act

import org.json.JSONObject
import kotlin.math.roundToInt

private val OPS = setOf("TAP", "TYPE", "KEY", "SWIPE_UP", "SWIPE_DOWN", "SWIPE_LEFT", "SWIPE_RIGHT", "HOME", "BACK", "WAIT", "DONE", "OPEN")

/** One /act answer. Pixels are those of the image that was sent. */
data class ActResult(
    val op: String,
    val opProb: Double,
    val step: String,
    val stepText: String?,
    val box: List<Double>?,
    val point: Pair<Double, Double>?,
    val presentProb: Double?,
    val confidence: Double?,
    val balanceMicroUsd: Double? = null,
    val freeCreditMicroUsd: Double? = null,
    /** DONE: what the run found for the person; REMEMBER / LEARN (own model only): the line to keep. */
    val answer: String = "",
    val argument: String = "",
    val drag: Drag? = null,
) {
    val text: String get() = stepText ?: ""
}

internal fun extendedGesture(j: JSONObject) =
    listOf("hold", "path", "points", "count", "x1", "y1", "x2", "y2", "to_box", "duration").any { !j.isNull(it) }

class InvalidAnswer : Exception("invalid_answer")

private fun JSONObject.optDoubleOrNull(key: String): Double? =
    if (!has(key) || isNull(key)) null else optDouble(key).takeIf { !it.isNaN() } ?: throw InvalidAnswer()

private fun Double?.probOk() = this == null || (this in 0.0..1.0)

/** Parses and checks one answer; anything malformed throws InvalidAnswer. */
fun readAct(body: String): ActResult {
    val j = try { JSONObject(body) } catch (e: Exception) { throw InvalidAnswer() }
    val op = j.optString("op")
    val opProb = j.optDouble("op_prob", Double.NaN)
    val step = j.optString("step")
    if (op !in OPS || opProb.isNaN() || opProb < 0 || opProb > 1 || (step.isEmpty() && op != "DONE")) throw InvalidAnswer()
    if (op == "TYPE" && j.has("text") && j.opt("text") !is String ||
        op == "OPEN" && j.has("app") && j.opt("app") !is String) throw InvalidAnswer()
    if ((op == "TAP" || op.startsWith("SWIPE_")) && extendedGesture(j)) throw InvalidAnswer()
    val box = j.optJSONArray("box")?.let { a -> (0 until a.length()).map { a.getDouble(it) } }
    if (box != null && box.size != 4) throw InvalidAnswer()
    val point = j.optJSONObject("point")?.let {
        if (extendedGesture(it)) throw InvalidAnswer()
        it.getDouble("x") to it.getDouble("y")
    }
    val r = ActResult(
        op = op, opProb = opProb, step = step,
        stepText = if (j.isNull("step_text")) null else j.optString("step_text"),
        box = box, point = point,
        presentProb = j.optDoubleOrNull("present_prob"),
        confidence = j.optDoubleOrNull("confidence"),
        balanceMicroUsd = j.optDoubleOrNull("balanceMicroUsd"),
        freeCreditMicroUsd = j.optDoubleOrNull("freeCreditMicroUsd"),
        answer = j.optString("answer"),
        argument = (j.opt(when (op) { "TYPE" -> "text"; "KEY" -> "key"; else -> "app" }) as? String).orEmpty()
            .ifEmpty { if (op == "KEY") j.optString("combo") else "" },
    )
    if (!r.presentProb.probOk() || !r.confidence.probOk() || !j.optDoubleOrNull("step_prob").probOk()) throw InvalidAnswer()
    return r
}

/** What the loop does with one answer. kind: tap, swipe, back, type, open, done, handback. */
data class Decision(
    val kind: String,
    val x: Double = 0.0,
    val y: Double = 0.0,
    val direction: String = "",
    val reason: String = "", // handback: home, wait, unsure, offscreen, lost
)

/** The op_prob a TAP, swipe or Back needs to run without handing back (set with the model). */
const val AUTO_MIN_OP_PROB = 0.7
private const val PRESENT_THRESHOLD = 0.5

fun decide(r: ActResult, threshold: Double): Decision = when {
    r.op == "DONE" -> Decision("done")
    // A scroll labelled as the last step still needs evidence from the next screen.
    r.op.startsWith("SWIPE_") && r.step == "done" -> Decision("handback", reason = "unsure")
    r.step == "done" -> Decision("done")
    r.step == "other" -> Decision("handback", reason = "lost")
    r.op == "TYPE" -> Decision("type")
    r.op == "OPEN" -> Decision("open")
    r.op == "KEY" -> Decision("key")
    r.opProb < threshold -> Decision("handback", reason = "unsure")
    r.op == "DRAG_V1" && r.drag != null -> Decision("drag")
    r.op == "HOME" -> Decision("handback", reason = "home")
    r.op == "WAIT" -> Decision("handback", reason = "wait")
    r.op == "BACK" -> Decision("back")
    r.op.startsWith("SWIPE_") -> Decision("swipe", direction = r.op.substring(6).lowercase())
    r.point == null || r.presentProb == null || r.presentProb < PRESENT_THRESHOLD -> Decision("handback", reason = "offscreen")
    else -> Decision("tap", r.point.first, r.point.second)
}

/** An action as the model reads it in its history: taps in 0-1000 of the image. */
data class Action(
    val action: String,
    val x: Int? = null,
    val y: Int? = null,
    val direction: String = "",
    val text: String = "",
    val app: String = "",
    val drag: Drag? = null,
)

fun tapAction(x: Double, y: Double, width: Double, height: Double): Action {
    fun n(v: Double, size: Double) = (v / size * 1000).roundToInt().coerceIn(0, 1000)
    return Action("tap", n(x, width), n(y, height))
}

private fun jsonString(s: String): String = JSONObject.quote(s)

/** One line of the model's history: the JSON action and what happened to the screen. */
fun historyLine(a: Action, changed: Boolean?): String {
    val parts = mutableListOf("\"action\": \"${a.action}\"")
    if (a.x != null && a.y != null) parts += listOf("\"x\": ${a.x}", "\"y\": ${a.y}")
    a.drag?.let { parts += "\"points\": [[${it.x1},${it.y1}],[${it.x2},${it.y2}]]" }
    if (a.direction.isNotEmpty()) parts += "\"direction\": \"${a.direction}\""
    if (a.action == "type") parts += "\"text\": " + jsonString(a.text)
    if (a.action == "key") parts += "\"key\": " + jsonString(a.text)
    if (a.action == "open") parts += "\"app\": " + jsonString(a.app)
    val outcome = when (changed) {
        null -> "unknown"
        true -> "screen changed"
        false -> "screen did NOT change" + (KEY_MISSED[a.action] ?: "")
    }
    return "{" + parts.joinToString(", ") + "} -> " + outcome
}

/**
 * Back and Home are keys from the board, and some screens never see them (an app keeps Escape for itself, a vendor skin
 * maps no Home key). The buttons on the screen still work: the model is pointed at them.
 */
private val KEY_MISSED = mapOf(
    "back" to " (the Back key did nothing here: tap the app's own back arrow, or the Back button of the navigation bar at the bottom if the phone shows one)",
    "home" to " (the Home key did nothing here: tap the Home button of the navigation bar at the bottom if the phone shows one)",
)

/** What the model gets: the last five lines, oldest first, or "" before the first action. */
fun historyText(lines: List<String>): String {
    val rows = lines.map { it.replace(Regex("""[\r\n\u2028\u2029]+"""), " ").trim() }
    val recent = rows.indexOfLast { DEVICE_ROW.containsMatchIn(it) }
    val held = rows.indexOfLast { it.startsWith("{\"action\": \"blocked\"") }
    val chosen = mutableSetOf<Int>()
    var left = 4000
    for (i in sequenceOf(recent, held) + rows.indices.reversed().asSequence()) {
        if (i < 0 || i in chosen || rows[i].isEmpty()) continue
        if (rows[i].length > left) continue
        chosen += i
        left -= rows[i].length + 1
        if (chosen.size == 5) break
    }
    return chosen.sorted().joinToString("\n") { rows[it] }
}

private val DEVICE_ROW = Regex("""^\{"action": "(tap|swipe|path|home|back|open|type|clock|submit)"[},]""")

private val NUMBERED = Regex("""^\d+[.)、]\s*""")

/** Splits a plan into one action per line, without numbers. */
fun planLines(plan: String): List<String> =
    plan.split("\n").map { NUMBERED.replace(it.trim(), "").trim() }.filter { it.isNotEmpty() }

/** Numbers the lines the way the model was trained on them. */
fun formatPlan(lines: List<String>): String = lines.mapIndexed { i, l -> "${i + 1}. $l" }.joinToString("\n")

/** The model is lost, or the screen did not change twice in a row. */
fun shouldReplan(d: Decision, unchangedInARow: Int): Boolean =
    (d.kind == "handback" && d.reason == "lost") || unchangedInARow >= 2

/**
 * The plan's last line already ran and changed the screen, and the model, still on that line, is now unsure of doing
 * it again: the task is done (a timer's Start leaves Stop where Start was). Same as the CLI's LastStepDone.
 */
/** The plan line after [lastStep] when the model says done before the plan's end; null when it is at the end or unknown. */
fun lineLeftAfter(plan: String, lastStep: String): String? {
    val lines = planLines(plan).map { it.trim() }.filter { it.isNotEmpty() }
    val i = lines.indexOf(lastStep.trim())
    return if (lastStep.isNotBlank() && i in 0 until lines.size - 1) lines[i + 1] else null
}

fun lastStepDone(d: Decision, stepText: String, plan: String, prevStep: String, prevChanged: Boolean): Boolean {
    if (d.kind != "handback" || d.reason != "unsure" || !prevChanged) return false
    val last = planLines(plan).lastOrNull()?.trim() ?: return false
    return last.isNotEmpty() && stepText.trim() == last && prevStep.trim() == last
}
