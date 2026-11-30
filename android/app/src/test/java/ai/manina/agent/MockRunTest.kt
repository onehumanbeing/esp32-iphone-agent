package ai.manina.agent

import ai.manina.agent.act.planLines
import ai.manina.agent.data.RunStore
import ai.manina.agent.mock.MockRun
import ai.manina.agent.mock.MockRunner
import ai.manina.agent.mock.MockScript
import ai.manina.agent.run.RunControl
import ai.manina.agent.run.RunLoop
import ai.manina.agent.run.RunState
import kotlinx.coroutines.async
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class MockRunTest {
    /** Strings by id, as a Context would give them; the example label keeps its placeholder. */
    private val text: (Int) -> String = { id -> if (id == R.string.demo_example) "Example: %1\$s" else "s$id" }
    private fun frame(i: Int) = byteArrayOf(i.toByte())
    private fun store() = RunStore(Files.createTempDirectory("demo").toFile())

    @Test fun scriptIsAPlanOfTapsEndingInDone() {
        val s = MockScript.steps
        assertEquals(MockScript.frames.size, s.size)
        assertEquals((1..s.size).toList(), s.map { it.frame }) // a screen of its own for every step
        s.dropLast(1).forEach { m -> assertTrue(m.x!! in 0..1000 && m.y!! in 0..1000) }
        assertEquals(null, s.last().x)
        assertEquals(MockScript.plan.size, planLines(MockScript.planText(text)).size)
        val done = MockScript.step(s.size, text)
        assertEquals("done", done.action)
        assertEquals("DONE", done.op)
        val tap = MockScript.step(1, text)
        assertEquals("tap", tap.action)
        assertEquals(162 to 577, tap.x to tap.y)
        // confident steps: the review doesn't mark them yellow
        assertFalse(ai.manina.agent.data.RunReview.unsure(tap))
        assertFalse(ai.manina.agent.data.RunReview.unsure(done))
    }

    @Test fun runPlaysEveryStepAndSavesADoneRun() = runTest {
        val store = store()
        val states = mutableListOf<RunState>()
        val shots = mutableMapOf<Int, ByteArray>()
        val end = MockRun(store, text, ::frame, publish = { states += it }, shot = { n, b -> shots[n] = b }, thinkMs = 1, actMs = 1).run("my task", "r1")
        assertEquals("done", end.status)
        assertEquals("s${MockScript.answer}", end.answer)
        assertEquals(MockScript.steps.size, end.steps.size)
        assertEquals("running", states.first().status)
        assertTrue(states.any { it.plan.isNotEmpty() && it.steps.isEmpty() }) // the plan shows before the first step
        assertEquals((1..MockScript.steps.size).toSet(), shots.keys)
        val saved = store.get("r1")!!
        assertEquals("done", saved.status)
        assertEquals("my task", saved.goal)
        assertFalse(saved.noBoard)
        assertEquals(end.steps, saved.steps)
        (1..MockScript.steps.size).forEach { n -> assertTrue(saved.frame(n).exists()) }
    }

    @Test fun stopSavesAStoppedRun() = runTest {
        val store = store()
        val job = async { MockRun(store, text, ::frame, thinkMs = 1_000, actMs = 1_000).run("my task", "r2") }
        advanceTimeBy(3_500)
        job.cancel()
        job.join()
        val saved = store.get("r2")!!
        assertEquals("stopped", saved.status)
        assertTrue(saved.steps.size in 1 until MockScript.steps.size)
    }

    @Test fun addedWordsBecomeSteerRowsAndPauseWaits() = runTest {
        var words = listOf("louder")
        var gates = 0
        val control = object : RunControl {
            override suspend fun gate(): Boolean { gates++; return false }
            override fun steering() = words.also { words = emptyList() }
        }
        val end = MockRun(store(), text, ::frame, control = control, thinkMs = 1, actMs = 1).run("t")
        val steer = end.steps.single { it.op == RunLoop.STEER }
        assertEquals("louder", steer.text)
        assertEquals(0, steer.n) // no frame of its own
        assertTrue(gates >= MockScript.steps.size)
    }

    @Test fun seedWritesTheLabeledExampleOnce() {
        val store = store()
        val run = MockRun(store, text, ::frame).seed()!!
        assertEquals(MockRun.EXAMPLE_ID, run.id)
        assertEquals("Example: s${MockScript.goal}", run.goal)
        assertEquals("done", run.status)
        assertNotNull(run.cover)
        val again = MockRun(store, { "other" }, ::frame).seed()!!
        assertEquals(run.goal, again.goal)
        assertEquals(1, store.list().size)
    }

    @Test fun demoRunsLiveApartFromTheRealOnes() {
        val files = Files.createTempDirectory("files").toFile()
        val cache = File(files, "cache")
        val real = RunStore(files)
        val demo = RunStore(MockRunner.root(cache))
        assertNotEquals(real.base.canonicalPath, demo.base.canonicalPath)
        MockRun(demo, text, ::frame).seed()
        assertTrue(real.list().isEmpty())
        assertTrue(!demo.base.canonicalPath.startsWith(real.base.canonicalPath))
    }
}
