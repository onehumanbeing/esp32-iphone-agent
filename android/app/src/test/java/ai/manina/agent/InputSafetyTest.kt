package ai.manina.agent

import ai.manina.agent.act.Action
import ai.manina.agent.act.ActResult
import ai.manina.agent.act.appFromStep
import ai.manina.agent.act.matchInstalled
import ai.manina.agent.api.ApiError
import ai.manina.agent.api.Ask
import ai.manina.agent.api.PlanInput
import ai.manina.agent.board.BoardError
import ai.manina.agent.board.CommandReply
import ai.manina.agent.board.Coords
import ai.manina.agent.board.MousePointer
import ai.manina.agent.board.PointerModes
import ai.manina.agent.capture.Geometry
import ai.manina.agent.capture.Shot
import ai.manina.agent.capture.StaleFrame
import ai.manina.agent.ocr.Ocr
import ai.manina.agent.ocr.TextLine
import ai.manina.agent.run.Brain
import ai.manina.agent.run.Phone
import ai.manina.agent.run.Recovery
import ai.manina.agent.run.RunControl
import ai.manina.agent.run.RunLoop
import ai.manina.agent.run.TapGuard
import android.view.InputDevice
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class InputSafetyTest {
    private val id = java.util.UUID.randomUUID().toString()
    private fun frame(level: Int = 0, epoch: Long = 1, rotation: Int = 0): Shot =
        Shot("img", 500, 1000, 1000, 2000, rotation,
            ByteArray(Shot.THUMB_W * Shot.THUMB_H) { level.toByte() }, byteArrayOf(), epoch)

    private val tap = ActResult("TAP", 1.0, "step 1", "Select tile", null, 250.0 to 500.0, 1.0, null)
    private val done = tap.copy(op = "DONE", step = "done", stepText = "")

    private open inner class Panel : Phone {
        var taps = 0
        var shots = 0
        override suspend fun shot() = frame().also { shots++ }
        override suspend fun tap(s: Shot, x: Double, y: Double, what: String) { taps++ }
        override suspend fun swipe(s: Shot, direction: String) = Unit
        override suspend fun back() = Unit
        override suspend fun home() = Unit
        override suspend fun type(text: String) = Unit
        override suspend fun open(app: String) = true
        override fun isInstalled(app: String) = false
        override suspend fun reset() = Unit
    }

    private open inner class Planner(val answer: (Int) -> ActResult) : Brain {
        override val nativePlan = true
        val goals = mutableListOf<String>()
        val histories = mutableListOf<String>()
        override suspend fun plan(goal: String, image: String, runId: String, ask: Ask): String {
            goals += goal
            return "1. Select tile"
        }
        override suspend fun act(goal: String, image: String, plan: String, history: String, runId: String): ActResult {
            histories += history
            return answer(histories.size)
        }
    }

    @Test fun nativeBoundaries() {
        val full = "🌱".repeat(500)
        assertEquals(1000, full.length)
        for (kind in listOf("plan", "replan", "open", "type", "check")) {
            val ask = Ask(kind, "a".repeat(4000), "b".repeat(8000), "c".repeat(1000))
            assertEquals(full, PlanInput.validate(full, "img", id, ask))
            for (bad in listOf(full + "x", "\uFEFF \n", "z".repeat(1001), "\uD83C")) {
                assertThrows(ApiError::class.java) { PlanInput.validate(bad, "img", id, ask) }
            }
        }
        assertEquals("Tile", PlanInput.validate("Tile", "x".repeat(1_900_000), id, Ask("plan")))
        assertThrows(ApiError::class.java) { PlanInput.validate("Tile", "x".repeat(1_900_001), id, Ask("plan")) }
        for (ask in listOf(Ask("open", step = "x".repeat(1001)), Ask("type", plan = "x".repeat(4001)),
            Ask("replan", history = "x".repeat(8001)), Ask("plan", platform = "x".repeat(33)), Ask("other"))) {
            assertThrows(ApiError::class.java) { PlanInput.validate("Tile", "img", id, ask) }
        }
    }

    @Test fun wholeSectionsAndSteering() = runTest {
        val exact = "a".repeat(994)
        assertEquals("Tile\n\n$exact", PlanInput.goal("Tile", "note", exact))
        assertEquals("Tile\n\nnote", PlanInput.goal("Tile", "note", exact + "b"))
        assertEquals("Tile\n\nnote\n\nprior", PlanInput.goal("Tile", "note", "prior"))
        fun steer(vararg parts: String) = object : RunControl { override fun steering() = parts.toList() }
        val extra = "a".repeat(610)
        val planner = Planner { done }
        RunLoop(planner, Panel(), "Tile", control = steer(extra)).run()
        assertTrue(planner.goals.single().endsWith(extra))
        val invalid = Planner { done }
        val state = RunLoop(invalid, Panel(), "Tile", control = steer(extra, extra)).run()
        assertEquals("goal_too_long", state.error?.code)
        assertTrue(invalid.histories.isEmpty() && invalid.goals.isEmpty())
    }

    @Test fun invalidRequestDoesNotFallBack() = runTest {
        val planner = object : Planner({ done }) {
            override suspend fun plan(goal: String, image: String, runId: String, ask: Ask): String {
                goals += goal
                throw ApiError(400, "input")
            }
        }
        assertEquals("error", RunLoop(planner, Panel(), "Tile").run().status)
        assertEquals(1, planner.goals.size)
        assertTrue(planner.histories.isEmpty())
    }

    @Test fun repeatedPointAcrossReplan() = runTest {
        val panel = Panel()
        val planner = Planner { tap }
        assertEquals("needs", RunLoop(planner, panel, "Tile", maxSteps = 6).run().status)
        assertEquals(1, panel.taps)
        assertEquals(2, planner.goals.size)
        val rows = planner.histories[2].lines()
        assertTrue(rows.first().endsWith("screen did NOT change"))
        assertEquals("blocked", JSONObject(rows.last()).getString("action"))
        assertTrue(planner.histories.last().contains("screen did NOT change"))
    }

    @Test fun ocrPointOverridesDifferentProposals() = runTest {
        val panel = Panel()
        val planner = Planner { tap.copy(stepText = "Tap \"Tile\"", point = it * 35.0 to 110.0) }
        val ocr = object : Ocr {
            override suspend fun read(s: Shot) = listOf(TextLine("Tile", 200, 410, 300, 500))
        }
        assertEquals("needs", RunLoop(planner, panel, "Tile", ocr = ocr, maxSteps = 5).run().status)
        assertEquals(1, panel.taps)
    }

    @Test fun movementOutsideTargetHasABudget() {
        val guard = TapGuard()
        val point = Action("tap", 500, 500)
        val still = frame()
        guard.sent(point, still)
        assertTrue(guard.blocks(point.copy(x = 530), still))
        assertFalse(guard.blocks(point.copy(y = 531), still))
        val animation = frame().also { it.gray.fill(100, 1000, 3000) }
        assertFalse(guard.blocks(point, animation))
        guard.sent(point, animation)
        assertTrue(guard.blocks(point, still))
        assertFalse(guard.blocks(point, frame(100)))
        assertTrue(guard.blocks(point, frame(100, 2)))
    }

    @Test fun countedProgressOutsideTheControl() {
        val guard = TapGuard()
        val point = Action("tap", 500, 500)
        val a = frame()
        val b = frame().also { it.gray.fill(100, 1000, 3000) }
        guard.sent(point, a, listOf(1))
        guard.sent(point, b, listOf(1))
        assertTrue(guard.blocks(point, a, listOf(1)))
        assertFalse(guard.blocks(point, a, listOf(2)))
        assertTrue(guard.blocks(point, b, listOf(2)))
    }

    @Test fun exactNamesAndArticles() {
        val labels = mapOf("org.example.one" to "Pebble", "org.example.two" to "The Pebble")
        assertEquals("org.example.two", matchInstalled("the Pebble", labels))
        assertEquals("org.example.one", matchInstalled("org.example.one", labels))
        for (article in listOf("The", "a", "an")) {
            val one = labels.filterKeys { it.endsWith("one") }
            val name = appFromStep("Open $article Pebble app") { matchInstalled(it, one) != null }
            assertEquals("org.example.one", matchInstalled(name, one))
        }
        assertNull(matchInstalled("a Pebble", labels + ("org.example.three" to "Pebble")))
        assertNull(matchInstalled("ThePebble", labels.filterKeys { it.endsWith("one") }))
    }

    @Test fun interruptedWriteIsNeverReplayed() = runTest {
        val panel = object : Panel() {
            override suspend fun tap(s: Shot, x: Double, y: Double, what: String) {
                taps++
                throw BoardError("Interrupted", uncertain = true)
            }
        }
        val planner = Planner { tap }
        val state = runCatching { RunLoop(planner, panel, "Tile", control = resume).run() }
        assertTrue(state.exceptionOrNull() is BoardError || state.getOrNull()?.status == "error")
        assertEquals(1, panel.taps)
        assertEquals(1, planner.histories.size)
    }

    private val resume = object : RunControl { override suspend fun recover(e: Exception) = true }

    @Test fun lostDuringSettleOrBeforeFirstFrame() = runTest {
        for (failure in listOf(1, 3)) {
            val panel = object : Panel() {
                override suspend fun shot(): Shot {
                    if (++shots == failure) throw BoardError("Disconnected")
                    return frame(epoch = if (shots > failure) 2 else 1)
                }
            }
            val planner = Planner { if (it == 1) tap else done }
            val state = RunLoop(planner, panel, "Tile", control = resume, lookAhead = true).run()
            assertEquals("done", state.status)
            assertEquals(1, panel.taps)
            assertTrue(panel.shots > failure)
        }
    }

    @Test fun lostAfterTapDoesNotRepeatIt() = runTest {
        val panel = object : Panel() {
            override suspend fun shot(): Shot {
                if (++shots == 3) throw BoardError("Disconnected")
                return frame(epoch = if (shots > 3) 2 else 1)
            }
        }
        val planner = Planner { tap }
        val state = RunLoop(planner, panel, "Tile", control = resume, lookAhead = true, maxSteps = 5).run()
        assertEquals("needs", state.status)
        assertEquals(1, panel.taps)
    }

    @Test fun stopAndRetryLimits() = runTest {
        var calls = 0
        val recovery = Recovery()
        assertFalse(recovery.reconnect { calls++; delay(40_000) })
        assertFalse(recovery.reconnect { calls++ })
        assertEquals(2, calls)
        try {
            Recovery().reconnect { throw CancellationException("Stop") }
            fail()
        } catch (_: CancellationException) { }
    }

    @Test fun inputAndReplyChecks() {
        assertNull(PointerModes.activeSource(listOf(InputDevice.SOURCE_KEYBOARD)))
        assertEquals("mouse", PointerModes.activeSource(listOf(InputDevice.SOURCE_MOUSE)))
        assertEquals("abs", PointerModes.activeSource(listOf(InputDevice.SOURCE_STYLUS)))
        assertEquals(7 to "ok", CommandReply.parse("7 ok"))
        assertNull(CommandReply.parse("ready"))
        assertFalse(CommandReply.accepted("okay"))
        assertFalse(CommandReply.accepted(""))
        assertTrue(CommandReply.accepted("ok 3"))
    }

    @Test fun wrongOrLateReplyCannotFinishAnotherWrite() = runTest {
        val reply = kotlinx.coroutines.CompletableDeferred<String>()
        val pending = mapOf(5 to reply)
        CommandReply.deliver("4 ok", pending)
        assertFalse(reply.isCompleted)
        CommandReply.deliver("5 ok", pending)
        val failed = kotlinx.coroutines.CompletableDeferred(1)
        assertTrue(runCatching { CommandReply.await(failed, reply) }.exceptionOrNull() is BoardError)
        assertEquals("ok", CommandReply.await(kotlinx.coroutines.CompletableDeferred(0), reply))
    }

    @Test fun unverifiedOpenCannotFinish() = runTest {
        val panel = object : Panel() {
            override val checksLaunch = true
            override fun isInstalled(app: String) = true
            override suspend fun shot() = frame().also { if (++shots > 1) it.gray.fill(100, 1200, 1250) }
        }
        val planner = Planner { if (it == 1) tap.copy(op = "OPEN", stepText = "Open Pebble") else done }
        assertEquals("needs", RunLoop(planner, panel, "Pebble", steps = "Open Pebble").run().status)
    }

    @Test fun sameControlWithVisibleProgress() = runTest {
        val panel = object : Panel() {
            override suspend fun shot() = frame(40 * taps)
        }
        val planner = Planner { if (it <= 4) tap else done }
        assertEquals("done", RunLoop(planner, panel, "Tiles").run().status)
        assertEquals(4, panel.taps)
    }

    @Test fun projectionAndRotation() {
        val g = Geometry(1000, 2000, 0, 320)
        assertTrue(g.matches(1000 to 2000))
        assertFalse(g.matches(1000 to 1500))
        assertFalse(frame().sameDisplay(frame(epoch = 2)))
        assertFalse(frame().sameDisplay(frame(rotation = 2)))
        val corners = listOf(0 to 0, 32767 to 0, 32767 to 32767, 0 to 32767)
        for (r in 0..3) {
            assertEquals(corners[r], Coords.toAbs(0.0, 0.0, 1000, 2000, r))
            assertEquals(16384 to 16384, Coords.toAbs(499.5, 999.5, 1000, 2000, r))
            val p = Coords.swipePath("up")!!
            val start = Coords.natural(p[0], p[1], r)
            val end = Coords.natural(p[2], p[3], r)
            assertTrue(when (r) {
                0 -> start.second > end.second
                1 -> start.first < end.first
                2 -> start.second < end.second
                else -> start.first > end.first
            })
        }
    }

    @Test fun staleGestureForcesAnotherDecision() = runTest {
        val panel = object : Panel() {
            override suspend fun tap(s: Shot, x: Double, y: Double, what: String) { throw StaleFrame() }
        }
        val planner = Planner { tap }
        val state = RunLoop(planner, panel, "Tile").run()
        assertEquals("error", state.status)
        assertEquals(3, planner.histories.size)
        assertEquals(0, panel.taps)
    }

    @Test fun changingTileCannotRepeatWithoutBound() = runTest {
        val panel = object : Panel() {
            override suspend fun shot() = frame(if (taps % 2 == 0) 20 else 180)
        }
        val planner = Planner { if (it < 12) tap else done }
        assertEquals("needs", RunLoop(planner, panel, "Select a tile").run().status)
        assertEquals(4, panel.taps)
    }

    @Test fun onlyNearbyDigitsCanExtendACountedSequence() {
        val digits = listOf(TextLine("3", 4, 4, 24, 24), TextLine("5", 190, 490, 210, 510))
        assertEquals(listOf(5), TapGuard.nearby(digits, 250.0, 500.0, 500, 1000))
        val guard = TapGuard(TapGuard.budget("Select the tile 6 times"))
        val point = Action("tap", 500, 500)
        for (n in 0..6) {
            val image = frame().also { it.gray.fill((40 + n * 30).toByte(), 1000, 3000) }
            assertEquals(n == 6, guard.blocks(point, image, listOf(n)))
            if (n < 6) guard.sent(point, image, listOf(n))
        }
        assertEquals(2, TapGuard.budget("Select twice"))
        assertEquals(5, TapGuard.budget("选择五边形 5 次"))
    }

    @Test fun verifiedArrowDoesNotHideAChangedControl() {
        val plain = frame()
        val arrow = frame()
        for (j in 98..101) for (i in 45..47) arrow.gray[j * Shot.THUMB_W + i] = 100
        assertTrue(plain.targetChanged(arrow, 500, 500))
        assertFalse(plain.targetChanged(arrow, 500, 500, 1f))
        assertTrue(plain.targetChanged(frame(100), 500, 500, 1f))
        assertTrue(plain.targetChanged(frame(epoch = 3), 500, 500, 1f))
    }

    @Test fun swipeFinishesForwardOnlyOnMeasuredTravel() {
        assertEquals(50, MousePointer.remaining(500.0, 400.0, 200))
        assertEquals(-50, MousePointer.remaining(-500.0, -400.0, -200))
        for (distance in listOf(0.0, 120.0, 550.0, -400.0)) {
            assertEquals(0, MousePointer.remaining(500.0, distance, 200))
        }
        assertEquals(0, MousePointer.remaining(0.0, 0.0, 0))
    }
}
