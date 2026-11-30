// Continuing a finished run with a follow-up (ios/IPhoneAgent/Services/ThreadStore.swift, Agent/ChatContext.swift):
// on iOS the next task joins the chat thread and the planner sees the earlier turns. Android keeps the thread as a
// chain of runs: the new run's goal is the earlier goal plus the follow-up, run.json links it to the run it continues,
// and the planner gets the last few runs of that chain (their goal, outcome, answer or where they stopped).
package ai.manina.agent.data

object FollowUp {
    /** iOS ChatContext.maxChars: the earlier runs never crowd out the goal. */
    const val MAX_CHARS = 2500
    /** iOS renders the last 4 turns of a thread. */
    const val TURNS = 4

    /** "continue" (and the like) alone, or nothing: the same goal again, from the screen the run stopped on. */
    fun isContinue(text: String): Boolean {
        val t = text.trim().trim { it.isWhitespace() || !it.isLetterOrDigit() }.lowercase()
        return t.isEmpty() || t in setOf("继续", "接着做", "继续做", "continue", "go on", "keep going", "resume")
    }

    /** The new run's goal: the earlier goal, then the follow-up. */
    fun goal(previous: String, words: String): String =
        if (isContinue(words)) previous.trim() else previous.trim() + "\n\nFollow-up: " + words.trim()

    /** The run [id] and the runs it continued, oldest first, at most [limit]. */
    fun chain(id: String?, get: (String) -> SavedRun?, limit: Int = TURNS): List<SavedRun> {
        val out = mutableListOf<SavedRun>()
        var next = id
        while (next != null && out.size < limit) {
            val r = get(next) ?: break
            if (out.any { it.id == r.id }) break // a loop in hand-edited files
            out.add(0, r)
            next = r.previous
        }
        return out
    }

    /** For the planner: what the earlier runs did (iOS ChatContext.render + stopSummary), "" when there are none. */
    fun context(runs: List<SavedRun>): String {
        if (runs.isEmpty()) return ""
        var body = runs.joinToString("\n\n") { r ->
            val result = r.answer.ifEmpty { r.message }
            var s = "Goal: ${r.goal}\nResult (${r.status}): $result"
            if (r.status != "done") {
                val moves = r.steps.filter { it.n > 0 }
                s += "\nStopped after ${moves.size} step${if (moves.size == 1) "" else "s"}."
                moves.lastOrNull()?.let { m -> s += " Last step: " + listOf(m.action, m.text, m.value).filter { it.isNotEmpty() }.joinToString(" ").take(160) + "." }
                if (r.plan.isNotEmpty()) s += "\nPlan was:\n" + r.plan.take(500)
            }
            s
        }
        if (body.length > MAX_CHARS) body = "…" + body.takeLast(MAX_CHARS)
        return "Earlier runs in this chat (finished before this run started; the goal above already holds their words, " +
            "and what they did or showed is not progress of this run):\n" + body
    }
}
