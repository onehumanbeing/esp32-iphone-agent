package ai.manina.agent.data

import ai.manina.agent.run.RunState
import ai.manina.agent.run.Step
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.nio.file.Files

/** A run opened while it goes on: its steps come live, and once it ends the saved run.json has them all. */
class LiveStepsTest {
    private val open = Step(1, "OPEN", "Open Settings", "Settings", 0.95, "open")
    private val tap = Step(2, "TAP", "Tap About phone", "", 0.9, "tap", 500, 400)

    @Test fun liveStepsOnlyForTheRunGoingOn() {
        val runs = RunStore(Files.createTempDirectory("runs").toFile())
        runs.save(RunState("r1", "Open Settings"), 1_000, noBoard = false) // saved as it begins: no steps
        val saved = runs.get("r1")!!
        assertEquals(emptyList<DraftStep>(), RunReview.load(saved))

        val live = RunState("r1", "Open Settings", steps = listOf(open, tap))
        assertEquals(listOf(open, tap), RunReview.liveSteps(saved, live)?.map { it.step })
        assertNull(RunReview.liveSteps(saved, live.copy(id = "r2")))
        assertNull(RunReview.liveSteps(saved, live.copy(status = "done")))
        assertNull(RunReview.liveSteps(saved, null))
    }

    @Test fun runReadAgainAfterItEndsHasEveryStep() {
        val runs = RunStore(Files.createTempDirectory("runs").toFile())
        val start = RunState("r1", "Open Settings")
        runs.save(start, 1_000, noBoard = false)
        runs.save(start.copy(steps = listOf(open)), 1_000, noBoard = false) // each new step
        assertEquals(listOf(open), RunReview.load(runs.get("r1")!!).map { it.step })
        runs.save(start.copy(status = "done", steps = listOf(open, tap)), 1_000, noBoard = false) // the end
        val ended = runs.get("r1")!!
        assertEquals("done", ended.status)
        assertEquals(listOf(open, tap), RunReview.load(ended).map { it.step })
    }
}
