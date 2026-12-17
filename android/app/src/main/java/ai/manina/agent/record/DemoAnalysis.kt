// A demonstration, change by change (ios/IPhoneAgent/App/DemoAnalysis.swift, DemoRecorder.swift draft): between each
// two kept screens, what the person did. The phone measures where the screen changed (DemoVision) and reads the text
// on it (OCR); a model, WINDOW changes per call, names the action, and a last call names the task. Without a model of
// one's own (Manina AI Free has none for this, as iOS's free line can't record), DemoGuess names each change from what
// the phone measured alone.
package ai.manina.agent.record

import org.json.JSONObject

/** One inferred step: the action as a recorded step's JSON (0-1000 units), the keyframe it was done on (0-based), trusted or not. */
data class DemoStep(val action: JSONObject, val frame: Int?, val sure: Boolean, val detour: Boolean = false) {
    val name: String get() = action.optString("action")
    val label: String? get() = action.optString("label").takeIf { name == "tap" && it.isNotEmpty() }
}

data class DemoDraft(val name: String, val prompt: String, val steps: List<DemoStep>)

object DemoAnalysis {
    /** Changes per model call: five screens. */
    const val WINDOW = 4
    /** How far (0-1000) a tap may be from the text that names it (iOS IntentLearner.reach). */
    const val REACH = 90.0

    const val PROMPT = "You watch a person use an Android phone, screen by screen. Fingers are not visible. For each change between two " +
        "consecutive screens, name the one action that caused it. Coordinates are 0-1000 of the screen width and height.\n" +
        "Reply with one line per change, in this format only:\n" +
        "STEP <change number>: <command> | sure or unsure\n" +
        "Commands: open \"App name\", tap X Y \"what was tapped\", swipe X1 Y1 X2 Y2, type \"text\", home, back, " +
        "ai \"what to achieve\", read \"what\", none.\n" +
        "When the person opened an app (its icon on the Home screen, in the app drawer, in a folder or from search), write open \"App name\" " +
        "with the name under its icon, instead of the taps that got there.\n" +
        "After tap, name what was tapped as it reads on the screen (an app's name, a button, a row's title). Write " +
        "none when the person did nothing: an app still opening, an animation or a page still loading.\n" +
        "Each change comes with what the phone measured (where the screen changed, or that the content scrolled) and " +
        "the text on the screen before it, with positions. For a tap, give the position of the text or control that was " +
        "tapped on the screen before. Use tap / swipe / type for controls that stay in the same place every time. When " +
        "a step depends on what the screen shows this time (a search result, an item in a list that changes, a " +
        "message), write ai \"what to achieve\" instead. When the person was reading information off the screen, write " +
        "read \"what\". Say unsure when the screens do not clearly show the action."

    const val SUMMARY_PROMPT = "These are the steps a person did on an Android phone, in order. Reply in this format only:\n" +
        "NAME: <short name for the task>\n" +
        "PROMPT: <one instruction that would make an AI agent repeat this task, naming the apps and the items by their " +
        "names, never by screen positions>"

    /** The question for changes [first] … [first] + hints.size - 1 (1-based: change n is screen n → n+1). */
    fun question(first: Int, hints: List<String>, texts: List<List<DemoLine>>): String = buildString {
        append("These are ${hints.size + 1} screens in order. Name the action of each change.\n")
        hints.forEachIndexed { k, hint ->
            append("\nChange ${first + k} (screen ${k + 1} to ${k + 2}): $hint.")
            append("\nText on screen ${k + 1}: ").append(texts.getOrNull(k).orEmpty().ifEmpty { null }?.joinToString("; ") { it.listed } ?: "(none)")
        }
    }

    /** The windows of a recording of [frames] screens: (first screen, last screen), 0-based, each WINDOW changes. */
    fun windows(frames: Int): List<Pair<Int, Int>> =
        (0 until maxOf(frames - 1, 0) step WINDOW).map { it to minOf(it + WINDOW, frames - 1) }

    /** The model's STEP lines of a reply. */
    fun stepLines(reply: String) = reply.lines().map { it.trim() }.filter { it.uppercase().startsWith("STEP") }

    /** NAME, PROMPT and STEP lines into a draft (unparseable or "unsure" steps are marked unsure; none and wait left out). */
    fun draft(reply: String, frames: Int): DemoDraft {
        var name = ""
        var prompt = ""
        val steps = mutableListOf<DemoStep>()
        for (raw in reply.lines()) {
            val line = raw.trim()
            if (line.uppercase().startsWith("NAME:")) name = line.substring(5).trim()
            if (line.uppercase().startsWith("PROMPT:")) prompt = line.substring(7).trim()
            val colon = line.indexOf(':')
            if (!line.uppercase().startsWith("STEP") || colon < 0) continue
            val n = line.substring(4, colon).trim().toIntOrNull() ?: 0
            val parts = line.substring(colon + 1).split("|", limit = 2)
            val command = parts[0].trim()
            val sure = parts.size > 1 && parts[1].trim().lowercase() == "sure"
            val valid = n in 1..frames
            val (bare, label) = splitLabel(command)
            if (bare.lowercase() == "none" || bare.lowercase() == "wait") continue
            val action = parseAction(bare) ?: JSONObject().put("action", "note").put("text", command)
            if (label != null && action.optString("action") == "tap") action.put("label", label)
            steps += DemoStep(action, if (valid) n - 1 else null, sure && valid && action.optString("action") != "note")
        }
        return DemoDraft(name, prompt, steps)
    }

    /** `tap X Y "label"` → (`tap X Y`, label); any other command is left as it is. */
    fun splitLabel(command: String): Pair<String, String?> {
        val t = command.trim()
        val open = t.indexOf('"')
        if (!t.lowercase().startsWith("tap ") || open < 0 || !t.endsWith("\"") || open >= t.length - 1) return t to null
        val label = t.substring(open + 1, t.length - 1)
        return t.substring(0, open).trim() to label.ifEmpty { null }
    }

    /** Only the documented demonstration commands are accepted; anything malformed stays an editable note (null). */
    fun parseAction(command: String): JSONObject? {
        val t = command.trim()
        val tokens = t.split(Regex("\\s+")).filter { it.isNotEmpty() }
        val head = tokens.firstOrNull()?.lowercase() ?: return null
        fun rest() = t.substring(tokens[0].length).trim().trim('"', '“', '”')
        fun nums() = tokens.drop(1).map { it.toDoubleOrNull()?.takeIf { n -> n.isFinite() && n in 0.0..1000.0 } }
        return when (head) {
            "tap" -> nums().takeIf { tokens.size == 3 && it.all { n -> n != null } }?.let {
                JSONObject().put("action", "tap").put("x", it[0]!!.toInt()).put("y", it[1]!!.toInt())
            }
            "swipe" -> nums().takeIf { tokens.size == 5 && it.all { n -> n != null } }?.let {
                swipe(it[0]!!.toInt(), it[1]!!.toInt(), it[2]!!.toInt(), it[3]!!.toInt())
            }
            "type" -> rest().takeIf { it.isNotEmpty() }?.let { JSONObject().put("action", "type").put("text", it) }
            "home", "back", "wait" -> if (tokens.size == 1) JSONObject().put("action", head) else null
            "open" -> rest().takeIf { it.isNotEmpty() }?.let { JSONObject().put("action", "open").put("app", it) }
            "ai", "read" -> rest().takeIf { it.isNotEmpty() }?.let { JSONObject().put("action", head).put(if (head == "ai") "goal" else "what", it) }
            else -> null
        }
    }

    /** A swipe with its path (iOS records paths) and its direction (Android replays a direction). */
    fun swipe(x1: Int, y1: Int, x2: Int, y2: Int): JSONObject {
        val o = JSONObject().put("action", "swipe").put("x1", x1).put("y1", y1).put("x2", x2).put("y2", y2)
        val dx = x2 - x1
        val dy = y2 - y1
        val dir = if (kotlin.math.abs(dy) >= kotlin.math.abs(dx)) (if (dy < 0) "up" else "down") else (if (dx < 0) "left" else "right")
        return o.put("direction", dir)
    }

    /** The status bar's band, 0-1000 from the top: its words (the clock, the carrier) name nothing on the page. */
    const val STATUS_BAND = 45
    private val CLOCK = Regex("""^\d{1,2}[:：.]\d{2}(\s?[AaPp]\.?[Mm]\.?)?$""")

    /** Words like a clock ("9:41", "21:05"): they change by the minute, so a replay never finds them again. */
    fun clockLike(text: String) = CLOCK.matches(text.trim())

    /** Whether a line may name a tap: below the status bar and not a time. */
    fun nameable(l: DemoLine) = l.y - l.halfH > STATUS_BAND && !clockLike(l.text)

    /** The text at a spot (within REACH, rows weighed twice); one character names nothing (iOS IntentLearner.label). */
    fun labelAt(x: Int, y: Int, lines: List<DemoLine>): String? {
        val near = lines.filter(::nameable).minByOrNull { it.distance(x, y, rows = 2.0) } ?: return null
        if (near.distance(x, y, rows = 2.0) > REACH) return null
        return near.text.trim().takeIf { it.length >= 2 }
    }
}
