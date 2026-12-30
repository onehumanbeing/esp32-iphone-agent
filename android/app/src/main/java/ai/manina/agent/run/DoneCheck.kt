package ai.manina.agent.run

/**
 * A done that comes with an answer (a value read off the screen, a result looked up) is checked once more before the
 * run ends: the planner's check (kind "check") looks at a fresh frame, not the one the action model answered on, with
 * the answer in the recent actions. The model's answer was sometimes read off a frame from before the page finished
 * loading, or off the wrong row (reproduced on our test phone).
 */
object DoneCheck {
    /**
     * At most 2 checks a run: a check that keeps finding the goal unmet would otherwise hold a right answer back to the
     * step limit. After the second, the next done goes through as the model gave it.
     */
    const val MAX = 2

    /** The recent-actions row the check sees: the done and its answer. */
    fun row(answer: String) = "{\"action\": \"done\"} -> answer: " + org.json.JSONObject.quote(answer.take(300))

    private val NUMBER = Regex("""(?<!\d)[-−]?\d+(?:\.\d+)?""")
    private val readRequest = Regex("""(?i)\b(?:show|tell|read|what|which|how much|how many)\b|显示|顯示|告诉我|告訴我|查看|多少|哪个|哪個""")

    fun needsReading(goal: String): Boolean = readRequest.containsMatchIn(goal)

    private val measurement = Regex("""[-−+]?\d+(?:\.\d+)?(?:\s*(?:°(?:[CF])?|℃|℉|%|度))?""")

    /** Only a single measurement can replace a conflicting answer. Keep the sign and unit from the screen. */
    fun measurement(text: String): String? = text.trim().takeIf { measurement.matches(it) }

    /** The numbers in [s], thousands separators dropped ("8,849" is 8849). */
    private fun numbers(s: String) = NUMBER.findAll(s.replace(Regex("""(?<=\d),(?=\d{3}\b)"""), "")).map { it.value.replace('−', '-') }.toSet()

    private val WORD = Regex("""[\p{IsHan}]|[\p{L}\p{N}]{2,}""")

    /** The words in [s], lowercased: Latin words and numbers of 2+ characters, each Chinese character on its own. */
    private fun words(s: String) = WORD.findAll(s.lowercase()).map { it.value }.toSet()

    /**
     * The check read a different value: both answers hold numbers and they share none, or, when the model's answer has
     * no number, the two share no word ("English (US)" against "搜狗输入法小米版", "Task visibly completed." against
     * "London, New York").
     */
    fun differs(answer: String, checked: String): Boolean {
        val a = numbers(answer); val c = numbers(checked)
        if (a.isNotEmpty() && c.isNotEmpty()) return a.intersect(c).isEmpty()
        if (a.isNotEmpty()) return false
        val wa = words(answer); val wc = words(checked)
        return wa.isNotEmpty() && wc.isNotEmpty() && wa.intersect(wc).isEmpty()
    }

    /** Back to the model when the check found the goal not met on the screen now: what is left, as the check wrote it. */
    fun notMet(answer: String, left: String) =
        "Not done yet: a check of the screen now does not show \"${answer.take(120)}\" answering the goal. Still to do:\n" +
            left.take(400) + "\nDo that from this screen, then answer from what the screen shows."

    /** Back to the model when the check read another value on the screen now. */
    /** A done with no answer that the check of the screen doesn't agree with. */
    fun left(left: String) =
        "Not done yet: a check of the screen now shows more to do:\n" + left.take(400) + "\nDo that from this screen."

    fun otherValue(answer: String, checked: String) =
        "Not done yet: you answered \"${answer.take(120)}\", but the screen now shows \"${checked.take(120)}\". " +
            "Look at the screen again and answer with the value it shows for the goal."
}
