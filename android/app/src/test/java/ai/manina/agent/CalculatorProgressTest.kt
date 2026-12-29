package ai.manina.agent

import ai.manina.agent.run.CalculatorProgress
import ai.manina.agent.run.Step
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Test

class CalculatorProgressTest {
    private val goal = "Use Calculator to evaluate a sum and divide it"
    private val keys = listOf("C", "6", "+", "6", "=", "÷", "3", "=")
    private val plan = keys.joinToString("\n") { "Tap \"$it\"" }
    private val taps = keys.mapIndexed { i, key -> Step(i + 1, "TAP", "Tap \"$key\"", action = "tap", changed = true) }

    @Test fun keepTheWholePlanUntilTheLastEquals() {
        for (i in taps.indices) assertFalse(CalculatorProgress.finished(goal, plan, taps.take(i)))
        assertTrue(CalculatorProgress.finished(goal, plan, taps))
        assertTrue(CalculatorProgress.finished(goal, plan.substringBeforeLast("Tap") + "Press the equals key", taps))
    }

    @Test fun aRestartNearEqualsNeedsASpecificConfirmedPrefix() {
        fun next(n: Int) = CalculatorProgress.nextAfterRestart(goal, plan, taps.take(n), "Tap C")
        assertEquals("Tap \"=\"", next(4))
        assertEquals("Tap \"÷\"", next(5))
        assertEquals("Tap \"3\"", next(6))
        assertNull(next(2))
        assertNull(next(8))
        assertNull(CalculatorProgress.nextAfterRestart(goal, plan, taps.take(4), "Tap ="))
        assertNull(CalculatorProgress.nextAfterRestart(goal, plan, taps.take(3) + taps[3].copy(changed = false), "Tap C"))
        assertTrue(CalculatorProgress.sameKey("Tap =", "Press the equals key"))
        assertFalse(CalculatorProgress.sameKey("Tap =", "Tap C"))
    }

    @Test fun readingAResultDoesNotStartAnotherKeypadPlan() {
        assertFalse(CalculatorProgress.needsTransfer(goal, plan, taps))
        assertFalse(CalculatorProgress.needsTransfer("$goal and copy the result", plan, taps.dropLast(1)))
        assertTrue(CalculatorProgress.needsTransfer("$goal and copy the result", plan, taps))
        assertTrue(CalculatorProgress.needsTransfer("用计算器求和并复制结果", plan, taps))
    }

    @Test fun aChainEndsOnlyAtItsLastEquals() {
        assertTrue(CalculatorProgress.needsReadback(goal, plan, taps))
        assertFalse(CalculatorProgress.needsReadback(goal, plan, taps.take(5)))
        assertFalse(CalculatorProgress.needsReadback(goal, plan.lines().take(5).joinToString("\n"), taps.take(5)))
        assertFalse(CalculatorProgress.needsReadback("$goal and copy the result", plan, taps))
    }

    @Test fun onlyAnExplicitHoldOnAFreshResultIsSent() {
        val copy = "$goal and copy the answer"
        val hold = "Tap and hold the result"
        assertTrue(CalculatorProgress.copyResult(copy, taps, hold))
        val retry = taps + Step(9, "", "unsure", action = "check") + Step(9, "WAIT", hold)
        assertTrue(CalculatorProgress.copyResult(copy, retry, "Tap and hold \"1,200\""))
        assertFalse(CalculatorProgress.copyResult(copy, retry + Step(10, "OPEN", "Open", action = "open"), hold))
        assertFalse(CalculatorProgress.copyResult(goal, taps, hold))
        assertFalse(CalculatorProgress.copyResult(copy, taps, "Tap the result"))
        assertFalse(CalculatorProgress.copyResult(copy, listOf(taps.last().copy(changed = null)), hold))
        assertFalse(CalculatorProgress.copyResult(copy, taps.take(1), hold))
        assertFalse(CalculatorProgress.copyResult(copy, taps, "Long press the icon"))
    }

    @Test fun anAnswerIsNotAKey() {
        assertTrue(CalculatorProgress.answerOnly(goal, "1. DONE: 4"))
        assertFalse(CalculatorProgress.answerOnly(goal, "Tap Done"))
        assertFalse(CalculatorProgress.answerOnly(goal, "1. Tap 4\n2. DONE: 4"))
        assertEquals("Tap \"3\"", CalculatorProgress.nextAfterRestart(goal, plan, taps.take(6), "Tap 6"))
    }

    @Test fun clearOnAnEmptyScreenCanPrecedeConfirmedKeys() {
        val prefix = listOf(taps.first().copy(changed = false, text = "点 C"))
        assertTrue(CalculatorProgress.finished(goal, plan, prefix + taps.drop(1)))
    }

    @Test fun unrelatedOrUnconfirmedInputKeepsTheFullPlan() {
        assertFalse(CalculatorProgress.finished("Open the keypad", plan, taps))
        assertFalse(CalculatorProgress.finished(goal, plan, taps.drop(1)))
        assertFalse(CalculatorProgress.finished(goal, plan, taps.dropLast(1) + taps.last().copy(changed = null)))
        assertFalse(CalculatorProgress.finished(goal, plan + "\nTap Save", taps))
        assertFalse(CalculatorProgress.finished(goal, plan, taps.toMutableList().also { it[2] = taps[3] }))
    }
}
