package ai.manina.agent.run

import ai.manina.agent.act.planLines

/** A calculator plan can contain two equals keys. Track the whole sequence, never just the last digit. */
internal object CalculatorProgress {
    private val calculator = Regex("(?i)\\bcalculator\\b|计算器|計算機")
    private val transfer = Regex("""(?i)\b(?:copy|paste)\b|复制|複製|粘贴|貼上""")
    private val key = Regex("""(?i)(?:tap|press|点击?|點擊?|按)\s*["“']?([0-9+−×÷*/=().-]|AC|C)["”']?""")

    private val equalsKey = Regex(
        """(?i)(?:tap|press) (?:the )?(?:orange )?equals(?: (?:button|key))?(?: (?:at|in|on) (?:the )?bottom[- ]right(?: corner)?)?[.]?"""
    )

    /** Only a transfer needs another plan. A fresh keypad plan for a simple sum can start it over. */
    fun needsTransfer(goal: String, plan: String, steps: List<Step>) =
        steps.lastOrNull()?.action == "tap" && transfer.containsMatchIn(goal) && finished(goal, plan, steps)

    /** Once a chain has ended, the last few taps alone can look like another operation is due. */
    fun needsReadback(goal: String, plan: String, steps: List<Step>): Boolean {
        if (steps.lastOrNull()?.action != "tap" || transfer.containsMatchIn(goal)) return false
        val (keys, count) = progress(goal, plan, steps) ?: return false
        return count == keys.size && keys.count { it == "=" } > 1
    }

    private val holdResult = Regex("""(?i)^(?:(?:tap|press) and hold|long[ -]?press)\b(?:.*\b(?:result|answer|value|display)\b|\s+["“']?[-−]?\d[\d,.]*["”']?(?:\s|$))|^长按.*(?:结果|答案)|^長按.*(?:結果|答案)""")

    /** A result menu belongs to the calculation just completed. Never infer a hold from a plain tap. */
    fun copyResult(goal: String, steps: List<Step>, step: String): Boolean {
        if (!calculator.containsMatchIn(goal) || !transfer.containsMatchIn(goal) || !holdResult.containsMatchIn(step.trim())) return false
        val last = steps.lastOrNull {
            val abstained = it.action == "check" && it.text == "unsure"
            val waiting = it.op == "WAIT" && it.action.isEmpty()
            !abstained && !waiting
        } ?: return false
        return last.action == "tap" && last.changed == true && button(last.text) == "="
    }

    fun answerOnly(goal: String, plan: String) = calculator.containsMatchIn(goal) && Reopen.done(plan) &&
        Reopen.answer(plan).isNotBlank()

    private fun button(text: String) = key.matchEntire(text.trim())?.groupValues?.get(1)
        ?: "=".takeIf { equalsKey.matches(text.trim()) }

    private data class Progress(val keys: List<String>, val count: Int)

    /** The actor sees only a short history. A matching suffix of confirmed taps can cover more than that window. */
    private fun progress(goal: String, plan: String, steps: List<Step>): Progress? {
        if (steps.lastOrNull()?.action != "tap" || !calculator.containsMatchIn(goal)) return null
        val keys = planLines(plan).map { button(it) ?: return null }
        if (keys.lastOrNull() != "=" || keys.none { it in listOf("+", "-", "−", "×", "÷", "*", "/") }) return null
        val entered = steps.takeLast(keys.size).map { step ->
            val label = button(step.text)
            // Clear on an already empty display is a no-op.
            label?.takeIf { step.action == "tap" &&
                (step.changed == true || step.changed == false && it in listOf("AC", "C")) }
        }
        val count = (entered.size downTo 1).firstOrNull { size -> entered.takeLast(size) == keys.take(size) } ?: return null
        return Progress(keys, count)
    }

    fun finished(goal: String, plan: String, steps: List<Step>): Boolean =
        progress(goal, plan, steps)?.let { it.count == it.keys.size } == true

    /** If the actor tries to start over at an equals key, ask it to locate just the next key on this screen. */
    fun nextAfterRestart(goal: String, plan: String, steps: List<Step>, proposed: String): String? {
        val requested = button(proposed) ?: return null
        val (keys, count) = progress(goal, plan, steps) ?: return null
        val next = keys.getOrNull(count) ?: return null
        if (requested == next) return null
        val restart = requested in listOf("C", "AC", keys.first()) && (next == "=" || "=" in keys.take(count))
        val missedDigit = keys.count { it == "=" } > 1 && count > 5 &&
            requested.singleOrNull()?.isDigit() == true && next.singleOrNull()?.isDigit() == true
        if (!restart && !missedDigit) return null
        return planLines(plan)[count]
    }

    fun sameKey(expected: String, actual: String) = button(expected)?.let { it == button(actual) } == true
}
