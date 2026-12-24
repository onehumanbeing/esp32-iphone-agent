package ai.manina.agent.run

import ai.manina.agent.act.ActResult
import ai.manina.agent.act.readAct
import ai.manina.agent.api.ApiError
import ai.manina.agent.api.Ask
import ai.manina.agent.capture.Shot
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** A model that doesn't answer for a while is asked again (2, 4, 8 s, then every 15 s, up to 5 min); what it says is final. */
class ModelWaitTest {
    private class Phone1 : Phone {
        private var level = 0
        override suspend fun shot(): Shot { level = (level + 40) % 240; return Shot("img", 540, 1200, 1080, 2400, 0, ByteArray(Shot.THUMB_W * Shot.THUMB_H) { level.toByte() }, ByteArray(0)) }
        override suspend fun tap(s: Shot, x: Double, y: Double, what: String) {}
        override suspend fun swipe(s: Shot, direction: String) {}
        override suspend fun back() {}
        override suspend fun home() {}
        override suspend fun type(text: String) {}
        override suspend fun open(app: String) = true
        override fun isInstalled(app: String) = false
        override suspend fun reset() {}
    }

    private val timeout = ApiError(0, "unavailable", "timeout")
    private val done = """{"op":"DONE","op_prob":0.9,"step":"done"}"""

    /** act fails with [fails] in turn, then says DONE; the planner fails with [planFails] in turn, then plans. */
    private class Brain1(val fails: MutableList<ApiError>, val planFails: MutableList<ApiError> = mutableListOf()) : Brain {
        var acts = 0
        var plans = 0
        override suspend fun plan(goal: String, image: String, runId: String, ask: Ask): String {
            plans++
            planFails.removeFirstOrNull()?.let { throw it }
            return "1. Read the screen"
        }
        override suspend fun act(goal: String, image: String, plan: String, history: String, runId: String): ActResult {
            acts++
            fails.removeFirstOrNull()?.let { throw it }
            return readAct("""{"op":"DONE","op_prob":0.9,"step":"done"}""")
        }
    }

    @Test fun aTimeoutAtTheFirstStepIsAskedAgain() = runTest {
        val brain = Brain1(mutableListOf(timeout, ApiError(0, "offline", "network")))
        val states = mutableListOf<RunState>()
        val s = RunLoop(brain, Phone1(), "Read the screen", update = { states += it }).run()
        assertEquals("done", s.status)
        assertEquals(3, brain.acts)
        assertEquals(6_000L, currentTime) // 2 s, then 4 s
        assertTrue(states.any { it.waitingSince > 0 })
        assertEquals(0L, s.waitingSince)
    }

    @Test fun aModelThatNeverAnswersEndsTheRunAfterFiveMinutes() = runTest {
        val brain = Brain1(MutableList(100) { timeout })
        val s = RunLoop(brain, Phone1(), "Read the screen").run()
        assertEquals("error", s.status)
        assertEquals("timeout", s.error?.code)
        assertTrue(currentTime <= RunLoop.MODEL_WAIT_MS)
        assertEquals(23, brain.acts) // 2 + 4 + 8 + 19 x 15 = 299 s of waiting
    }

    @Test fun whatTheServerSaysIsNotAskedAgain() = runTest {
        for (e in listOf(ApiError(503, "unavailable"), ApiError(429, "limit"), ApiError(401, "signin"), ApiError(400, "content", "content_filter"))) {
            val brain = Brain1(mutableListOf(e))
            val s = RunLoop(brain, Phone1(), "Read the screen").run()
            assertEquals("error", s.status)
            assertEquals(1, brain.acts)
        }
    }

    @Test fun thePlannerIsAskedAgainInsteadOfGivingNoPlan() = runTest {
        val brain = Brain1(mutableListOf(), planFails = mutableListOf(timeout))
        val acted = mutableListOf<String>()
        val loop = RunLoop(object : Brain by brain {
            override suspend fun act(goal: String, image: String, plan: String, history: String, runId: String): ActResult {
                acted += plan; return brain.act(goal, image, plan, history, runId)
            }
        }, Phone1(), "Read the screen")
        assertEquals("done", loop.run().status)
        assertEquals(2, brain.plans)
        assertEquals("1. Read the screen", acted.first())
    }
}
