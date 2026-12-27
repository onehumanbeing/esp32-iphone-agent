// What a finished run teaches its intent (ios/IPhoneAgent/App/IntentLearner.swift), when Settings › Intents learn from
// runs is on: a run that finished with moves of its own becomes the intent's recorded steps (replayed first next time,
// Replay), and the plan it started from is kept in Files › Plans (PlanCache, PlanJudge); Wrong on that run in its review
// undoes both. Left out from iOS: lessons from "learn" steps and from failed runs, and demoting missed steps.
package ai.manina.agent.data

import ai.manina.agent.board.Coords
import ai.manina.agent.run.RunLoop
import ai.manina.agent.run.Step
import org.json.JSONObject
import java.io.File

object IntentLearner {
    /** The moves kept as recorded steps (iOS kept, less clear/key, which Android's runs don't do). */
    val KEPT = setOf("tap", "swipe", "type", "home", "back", "open")

    /** Done, with at least one move of its own (not all replayed): worth recording. */
    fun shouldLearn(status: String, steps: List<Step>) =
        status == "done" && steps.any { it.action in KEPT && it.op != RunLoop.REPLAY }

    /** The run's moves that changed the screen, as recorded actions (0-1000, iOS's format). */
    fun moves(steps: List<Step>): List<Step> = steps.filter { it.n > 0 && it.action in KEPT && it.changed != false }

    fun action(s: Step): JSONObject {
        val o = JSONObject().put("action", s.action)
        when (s.action) {
            "tap" -> {
                s.x?.let { o.put("x", it) }; s.y?.let { o.put("y", it) }
                s.value.trim().takeIf { it.length in 2..30 && !ai.manina.agent.record.DemoAnalysis.clockLike(it) }?.let { o.put("label", it) } // the words tapped (OCR), like iOS
            }
            "swipe" -> {
                o.put("direction", s.value)
                // the path too, so the iPhone app (which records paths) replays it as well
                Coords.swipePath(s.value)?.let { p -> listOf("x1", "y1", "x2", "y2").forEachIndexed { i, k -> o.put(k, (p[i] * 1000).toInt()) } }
            }
            "type" -> o.put("text", s.value)
            "open" -> o.put("app", s.value)
        }
        return o
    }

    /**
     * The intent with the run's moves as its recorded steps, their frames copied into [folder] as sNN.jpg (written aside
     * first, then swapped in); null when there is nothing to keep or the frames can't be written.
     */
    fun learn(intent: SavedIntent, run: SavedRun, folder: File): SavedIntent? {
        val moves = moves(run.steps).ifEmpty { return null }
        val staging = File(folder.parentFile, folder.name + ".new")
        staging.deleteRecursively()
        if (!staging.mkdirs()) return null
        val recorded = moves.mapIndexed { i, s ->
            val name = run.frame(s.n).takeIf { it.exists() }?.let { f ->
                "s%02d.jpg".format(i + 1).also { runCatching { f.copyTo(File(staging, it), overwrite = true) } }
            }
            RecordedStep(action(s).toString(), sure = true, frame = name)
        }
        val prev = previous(folder)
        prev.deleteRecursively()
        folder.renameTo(prev) // the old screens, for Undo (none when it had no recorded steps)
        if (!staging.renameTo(folder)) return null
        return intent.copy(recorded = recorded, previous = intent.recorded, learnedFrom = run.id, refRun = intent.refRun ?: run.id)
    }

    /** Wrong on the run it learned from (iOS undoLearned): the steps and screens from before; null when it learned nothing. */
    fun undo(intent: SavedIntent, folder: File): SavedIntent? {
        val run = intent.learnedFrom ?: return null
        folder.deleteRecursively()
        previous(folder).renameTo(folder)
        return intent.copy(recorded = intent.previous.orEmpty(), previous = null, learnedFrom = null,
            refRun = intent.refRun.takeIf { it != run })
    }

    private fun previous(folder: File) = File(folder.parentFile, folder.name + ".prev")

    /** done | failed | stopped (iOS Outcome): a stop by the person, the board or capture says nothing about the plan. */
    fun outcome(status: String) = when (status) {
        "done" -> "done"
        "stopped", "board", "capture", "secure" -> "stopped"
        else -> "failed"
    }
}

/** Whether a run's first plan is kept for the next runs (ios/IPhoneAgent/App/IntentLearner.swift PlanJudge). */
object PlanJudge {
    sealed interface Next {
        data class Judge(val plan: String) : Next
        data object Keep : Next
        data object Drop : Next
        data object Skip : Next
    }

    const val PROMPT = "An AI agent operating a phone ran a saved task, starting from the plan below. Decide whether this plan " +
        "should be saved and used as the starting plan of the next runs of the same task. Keep it when its steps are a " +
        "right way to do this task every time (right app, right order, nothing that only fits this one run), even when " +
        "the run was stopped by the user or broke off for a reason outside the plan. Do not keep it when it is wrong, " +
        "vague, misses needed steps, or the run shows it leads the wrong way. " +
        "Reply with one line: YES: <short reason> or NO: <short reason>."

    /**
     * Reuse off: nothing. A saved plan that was used and failed: dropped; used and still saved: left. Otherwise, with
     * learning on, a finished run keeps its plan at once and any other is judged by a model.
     */
    fun next(reuse: Boolean, learn: Boolean, plan: String, usedCached: Boolean, cachedKept: Boolean, outcome: String, goal: String = ""): Next {
        if (!reuse) return Next.Skip
        if (usedCached && outcome == "failed") return Next.Drop
        if (usedCached && cachedKept) return Next.Skip
        if (!learn || plan.isBlank() || ai.manina.agent.act.planStopsShort(plan, goal)) return Next.Skip // only opens the app: no plan to keep
        return if (outcome == "done") Next.Keep else Next.Judge(plan)
    }

    fun notes(task: String, plan: String, status: String, message: String, steps: List<Step>, lastPlan: String): String {
        val moves = steps.filter { it.action.isNotEmpty() }
        val lines = mutableListOf("Task: $task", "Plan:\n${plan.take(2000)}",
            "Run: ${IntentLearner.outcome(status)} after ${moves.size} step(s), ended with $status" + (if (message.isEmpty()) "" else ": ${message.take(300)}"))
        if (status == "stopped") lines += "The user stopped it."
        if (lastPlan.isNotBlank() && lastPlan.trim() != plan.trim()) lines += "It changed the plan; its last plan:\n${lastPlan.take(1000)}"
        val shown = moves.takeLast(30).map { s -> "- " + IntentLearner.action(s).toString().take(120) + (if (s.text.isEmpty()) "" else " — " + s.text.take(160)) }
        if (shown.isNotEmpty()) lines += (if (moves.size > shown.size) "Its last ${shown.size} steps:\n" else "Its steps:\n") + shown.joinToString("\n")
        return lines.joinToString("\n")
    }

    /** YES / NO and the reason from the reply's first line that says one; null when none does. */
    fun verdict(reply: String): Pair<Boolean, String>? {
        for (raw in reply.split("\n")) {
            val line = raw.trim().trim('-', '•', '*', '"', '`', '#', ' ')
            for ((word, keep) in listOf("YES" to true, "NO" to false)) {
                if (!line.uppercase().startsWith(word)) continue
                val rest = line.substring(word.length)
                if (rest.firstOrNull()?.isLetter() == true) continue // "NOTE", "Yesterday"
                return keep to rest.trim(':', '：', '-', '—', '*', '.', ',', '，', ' ').take(160)
            }
        }
        return null
    }
}
