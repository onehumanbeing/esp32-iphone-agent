// After an intent's instruction is edited by hand (ios/IPhoneAgent/App/Replan.swift; Henry 2026-11-13: "type ok" became
// "write a comment on what you see" and the next run still typed "ok"), a model checks the saved steps, in words and
// never a spot, against the new words and proposes a name, one change per step and the checklist. Nothing changes
// until the person applies it. Android's saved steps are the recorded ones (as iOS) and then the typed plan lines.
package ai.manina.agent.data

import ai.manina.agent.act.planLines
import ai.manina.agent.run.Replay
import org.json.JSONObject

object Replan {
    const val PROMPT = "You keep a saved phone task consistent after its owner changed the instruction. You get the old and the new " +
        "instruction, the saved steps in words and the checklist. Reply in this format only:\n" +
        "NAME: <short name for the new task>\n" +
        "STEP <n>: keep | drop | type \"text\" | ai \"what to achieve\"\n" +
        "(one STEP line per saved step, in order)\n" +
        "HINTS:\n" +
        "- <hint>\n" +
        "Keep a step the new task still needs as it is. Use type \"…\" for a step that types words the new instruction " +
        "changed, ai \"…\" for a step that now depends on what the screen shows (for example writing a comment about it), " +
        "drop for a step the new task no longer needs. HINTS: the checklist hints that still hold, at most 6. Keep the " +
        "user's language."

    sealed interface Edit {
        data object Keep : Edit
        data object Drop : Edit
        data class Type(val text: String) : Edit
        data class Ai(val goal: String) : Edit
    }

    data class Proposal(val name: String, val edits: List<Edit>, val hints: List<String>) {
        val changes: Int get() = edits.count { it != Edit.Keep }
    }

    /** The intent's saved steps in words: recorded ones first, then the plan lines. */
    fun words(i: SavedIntent): List<String> =
        i.recorded.map { r -> Replay.parse(r.action)?.let(Replay::words) ?: "(unreadable)" } + planLines(i.steps)

    /** Worth asking: there are steps or a checklist the new words may no longer fit. */
    fun needed(i: SavedIntent) = i.recorded.isNotEmpty() || i.steps.isNotBlank() || i.hints.isNotEmpty()

    fun input(old: String, item: SavedIntent): String {
        val lines = mutableListOf("Old instruction: $old", "New instruction: ${item.prompt}", "Saved steps:")
        words(item).forEachIndexed { i, w -> lines += "${i + 1}. $w" }
        lines += "Checklist:" + if (item.hints.isEmpty()) " (none)" else "\n" + item.hints.joinToString("\n") { "- $it" }
        return lines.joinToString("\n")
    }

    /** Null when the reply names no step and the intent has steps; a step it leaves out is kept. */
    fun parse(reply: String, count: Int): Proposal? {
        var name = ""
        val edits = MutableList<Edit>(count) { Edit.Keep }
        val hints = mutableListOf<String>()
        var seen = false
        var inHints = false
        for (raw in reply.split("\n")) {
            val line = raw.trim()
            val upper = line.uppercase()
            if (upper.startsWith("NAME:")) { name = line.drop(5).trim(); continue }
            if (upper.startsWith("HINTS:")) { inHints = true; continue }
            if (inHints && (line.startsWith("-") || line.startsWith("•"))) { line.drop(1).trim().takeIf { it.isNotEmpty() }?.let { hints += it }; continue }
            if (!upper.startsWith("STEP")) continue
            val colon = line.indexOf(':').takeIf { it > 4 } ?: continue
            val n = line.substring(4, colon).trim().toIntOrNull()?.takeIf { it in 1..count } ?: continue
            seen = true
            val command = line.substring(colon + 1).trim()
            val head = command.takeWhile { !it.isWhitespace() }.lowercase()
            val rest = command.drop(head.length).trim().trim('"')
            edits[n - 1] = when {
                head == "drop" -> Edit.Drop
                head == "type" && rest.isNotEmpty() -> Edit.Type(rest)
                head == "ai" && rest.isNotEmpty() -> Edit.Ai(rest)
                else -> Edit.Keep
            }
        }
        return if (seen || (count == 0 && (name.isNotEmpty() || hints.isNotEmpty()))) Proposal(name, edits, hints.take(6)) else null
    }

    /** The intent with the proposal applied; a recorded step keeps its reference screen. */
    fun apply(p: Proposal, item: SavedIntent): SavedIntent {
        val r = item.recorded.size
        fun edit(i: Int) = p.edits.getOrElse(i) { Edit.Keep }
        val recorded = item.recorded.mapIndexedNotNull { i, s ->
            when (val e = edit(i)) {
                Edit.Keep -> s
                Edit.Drop -> null
                is Edit.Type -> RecordedStep(JSONObject().put("action", "type").put("text", e.text).toString(), true, s.frame)
                is Edit.Ai -> RecordedStep(JSONObject().put("action", "ai").put("goal", e.goal).toString(), true, s.frame)
            }
        }
        val plan = planLines(item.steps).mapIndexedNotNull { i, line ->
            when (val e = edit(r + i)) {
                Edit.Keep -> line
                Edit.Drop -> null
                is Edit.Type -> "Type \"${e.text}\""
                is Edit.Ai -> e.goal
            }
        }
        return item.copy(name = p.name.ifEmpty { item.name }, recorded = recorded, steps = plan.joinToString("\n"), hints = p.hints)
    }

    /** Something would change: a step, the name or the checklist. */
    fun changes(p: Proposal, item: SavedIntent) = p.changes > 0 || (p.name.isNotEmpty() && p.name != item.name) || p.hints != item.hints
}

/** Optimize with AI (ios/IPhoneAgent/Review/ReviewModel.swift): the run and the person's marks to a clearer instruction and checklist. */
object Optimizer {
    const val PROMPT = "You improve saved tasks for an AI agent that operates an Android phone. You get the task, " +
        "the steps of one run, and the user's corrections. Write a clearer instruction " +
        "and a short checklist of concrete hints that would make the next run succeed (for example \"Type the time " +
        "instead of scrolling the wheel\"). Keep the user's language. Reply in this format only:\n" +
        "PROMPT: <one clear instruction>\n" +
        "HINTS:\n" +
        "- <hint>\n" +
        "(at most 6 hints)"

    /** Marked wrong or with a note. */
    fun corrections(steps: List<DraftStep>) = steps.count { it.verdict == false || it.note.isNotEmpty() }

    fun input(prompt: String, hints: List<String>, outcome: String, steps: List<DraftStep>): String {
        val lines = mutableListOf("Task: $prompt")
        if (hints.isNotEmpty()) lines += "Current hints:\n" + hints.joinToString("\n") { "- $it" }
        lines += "Run outcome: $outcome"
        lines += "Steps:"
        steps.forEachIndexed { i, d ->
            val a = TraceFormat.action(d.step).apply { remove("thought"); remove("n"); remove("op"); remove("confidence"); remove("changed"); remove("calls") }
            var line = "${i + 1}. $a"
            if (d.step.text.isNotEmpty()) line += " (thought: ${d.step.text.take(200)})"
            if (d.verdict == true) line += " [USER: correct]"
            if (d.verdict == false) line += " [USER: wrong]"
            d.fix?.let { (x, y) -> line += " [USER: the right spot is $x $y]" }
            if (d.note.isNotEmpty()) line += " [USER NOTE: ${d.note}]"
            if (d.step.changed == false) line += " (screen did not change)"
            lines += line
        }
        return lines.joinToString("\n")
    }

    /** PROMPT: … / HINTS: - … ; null if the reply has no prompt. */
    fun parse(reply: String): Pair<String, List<String>>? {
        var prompt = ""
        val hints = mutableListOf<String>()
        var inHints = false
        for (raw in reply.split("\n")) {
            val line = raw.trim()
            when {
                line.uppercase().startsWith("PROMPT:") -> { prompt = line.drop(7).trim(); inHints = false }
                line.uppercase().startsWith("HINTS:") -> inHints = true
                inHints && (line.startsWith("-") || line.startsWith("•")) -> hints += line.drop(1).trim()
            }
        }
        return if (prompt.isEmpty()) null else prompt to hints.take(6)
    }
}
