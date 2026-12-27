// An app asked for again just after it was opened (the Manina CLI's run loop does the same): it is in front, so
// opening it again changes nothing. A launch by package clears the app's task, so on its first page the screen stays
// as it was, and the run used to end on "open the app" with the goal already on the screen. The screen is checked
// against the goal instead, once; asked for again with nothing done since, the run hands back.
package ai.manina.agent.run

import ai.manina.agent.act.planLines

object Reopen {
    /** Actions done since the open within which asking for the same app again counts as asking for it again. */
    const val WITHIN = 2

    /** Whether opening [app] now opens [lastOpen] again, [since] actions after it was opened. */
    fun asked(app: String, lastOpen: String, since: Int, key: (String) -> String): Boolean =
        app.isNotBlank() && lastOpen.isNotBlank() && since in 0..WITHIN && key(app) == key(lastOpen)

    /** Every line of [plan] only opens [app] (or the plan is empty): following it would open the app again. */
    fun onlyOpens(plan: String, app: String, named: (String) -> String, key: (String) -> String): Boolean =
        planLines(plan).all { line -> named(line).let { it.isNotEmpty() && key(it) == key(app) } }

    private val DONE_LINE = Regex("""^["“「]?(?:done|完成|已完成|已经完成|(?:目标|任务)已(?:经)?完成)(?:["”」]?[.。!！]?|\s*[:：]\s*(.*?)["”」]?)$""", RegexOption.IGNORE_CASE)

    /** A check's answer that says the goal is done: the one line DONE (or 完成), with what was found after a colon. */
    fun done(plan: String): Boolean = planLines(plan).let { it.size == 1 && DONE_LINE.matches(it[0].trim()) }

    /** What the check found for the goal, said with its DONE ("DONE: 42"), or "". */
    fun answer(plan: String): String =
        if (!done(plan)) "" else DONE_LINE.matchEntire(planLines(plan)[0].trim())?.groupValues?.get(1)?.trim().orEmpty()

    fun note(app: String) = "$app is already open in front (opened just now): do not open it again; do the next step from this screen."
}
