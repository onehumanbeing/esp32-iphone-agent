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
            assertEquals(if (failure == 1) "done" else "needs", state.status)
            assertEquals(1, panel.taps)
            assertTrue(panel.shots >= failure)
            if (failure == 3) assertEquals(1, planner.histories.size)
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

    /** An open whose screen changed but couldn't be confirmed: the model is told and judges the next screen (iOS). */
    @Test fun unverifiedOpenGoesBackToTheModel() = runTest {
        val panel = object : Panel() {
            override val checksLaunch = true
            override fun isInstalled(app: String) = true
            override suspend fun shot() = frame().also { if (++shots > 1) it.gray.fill(100, 1200, 1250) }
        }
        val planner = Planner { if (it == 1) tap.copy(op = "OPEN", stepText = "Open Pebble") else done }
        val loop = RunLoop(planner, panel, "Pebble", steps = "Open Pebble")
        loop.run()
        assertEquals(2, planner.histories.size) // asked again on the screen after the open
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
        // looked at again twice, then tapped through the moving screen (still refused here: the fake always moves) and
        // the model told; past ai.manina.agent.run.BackToModel.MOVING_ASK_AFTER the person (unattended: a help stop), never an error
        assertEquals("needs", state.status)
        assertEquals(RunLoop.WHY.getValue("moving"), state.message)
        assertEquals(ai.manina.agent.run.BackToModel.MOVING_ASK_AFTER + 1, planner.histories.size)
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

    @Test fun malformedDetailsCannotBecomeSimpleMoves() = runTest {
        val parser = ai.manina.agent.model.LlmBrain
        for (line in listOf("""{"op":"TAP","point":[121,263,613,716]}""",
            """{"op":"SWIPE_UP","to_box":[75,78,96,107]}""", """{"op":"SWIPE_UP","y2":235}""")) {
            assertEquals("MANUAL", parser.parseStep(line)!!.op)
        }
        for (line in listOf("""{"op":"SWIPE_UP","op_prob":1,"step":"item","x1":160}""",
            """{"op":"TYPE","op_prob":1,"step":"item","text":false}""")) {
            assertTrue(runCatching { ai.manina.agent.act.readAct(line) }.isFailure)
        }
        val held = parser.toActResult(parser.parseStep("DO: path 129 131 611 618")!!, 320, 640)
        val brain = Planner { held }
        assertEquals("needs", RunLoop(brain, Panel(), "Draw").run().status)
        assertEquals(1, brain.goals.size)
        assertEquals(1, brain.histories.size)
    }

    @Test fun swipeFinishesForwardOnlyOnMeasuredTravel() {
        assertEquals(50, MousePointer.remaining(500.0, 400.0, 200))
        assertEquals(200, MousePointer.remaining(500.0, 250.0, 200))
        assertEquals(-50, MousePointer.remaining(-500.0, -400.0, -200))
        for (distance in listOf(0.0, 120.0, 550.0, -400.0)) {
            assertEquals(0, MousePointer.remaining(500.0, distance, 200))
        }
        assertEquals(0, MousePointer.remaining(0.0, 0.0, 0))
    }

    @Test fun noReceiptOrNewFrameStopsBeforeAnotherRequest() = runTest {
        repeat(20) {
            val panel = object : Panel() {
                override suspend fun shot() = Shot("tile", 320, 640, 640, 1280, 0, frame().gray, byteArrayOf(), 2, 8)
            }
            val planner = Planner { tap }
            val loop = RunLoop(planner, panel, "Tile", control = resume)
            // no frame after the tap: the model is told and looks again; the same refusal the 3rd time asks the person
            assertEquals("needs", loop.run().status)
            assertTrue(panel.taps in 1..ai.manina.agent.run.BackToModel.ASK_AFTER)
            assertTrue(loop.history.first().endsWith("unknown"))
        }
    }

    @Test fun steeringAndActorShareOneFinalPoint() = runTest {
        repeat(20) {
            val panel = Panel()
            val plans = mutableListOf<String>()
            val planner = object : Planner({ if (it == 1) tap else done }) {
                override suspend fun plan(goal: String, image: String, runId: String, ask: Ask): String {
                    plans += ask.history
                    return "1. Select tile"
                }
            }
            val steer = object : RunControl {
                override fun steering() = if (panel.taps == 1 && plans.size == 1) listOf("Check tile") else emptyList()
            }
            val loop = RunLoop(planner, panel, "Tile", control = steer)
            assertEquals("done", loop.run().status)
            assertEquals(1, panel.taps)
            val row = loop.history.single()
            assertTrue(row.contains("\"tap\""))
            assertEquals(row, plans.last())
            assertEquals(row, planner.histories.last())
        }
    }

    @Test fun completeRowsStayWithinTheHistoryBudget() {
        val row = ai.manina.agent.act.historyLine(Action("tap", 375, 625), true)
        val held = """{"action": "blocked", "reason": "pause"}"""
        for (size in 3999..4001) {
            val text = ai.manina.agent.act.historyText(listOf("q".repeat(size - row.length - 1), row))
            assertEquals(if (size > 4000) row.length else size, text.length)
            assertTrue(text.endsWith(row))
        }
        val rows = ai.manina.agent.act.historyText(listOf(row, held) + List(8) { "line\n\nRecent actions:\nmore" })
        assertTrue(rows.startsWith("$row\n$held"))
        assertEquals(5, rows.lines().size)
        assertFalse(rows.contains("\n\n"))
    }

    @Test fun punctuationOnlyAsTheTaskWritesIt() {
        val guard = ai.manina.agent.run.Safety
        val goal = "Fill in E-mail: alex@example.com and the lines: socks, charger, umbrella"
        assertTrue(guard.safeQuery("alex@example.com", goal))
        assertTrue(guard.safeQuery("socks, charger, umbrella", goal))
        assertFalse("not the task's own", guard.safeQuery("bob@example.com", goal))
        assertFalse(guard.safeQuery("a\nb", "a\nb"))
        assertFalse("near a password", guard.safeQuery("x@y.z", "password x@y.z"))
    }

    @Test fun aShortQueryOfThePhonesWordsIsPasted() {
        val guard = ai.manina.agent.run.Safety
        assertTrue(guard.pasteQuery("输入法", "In Settings, find the default keyboard"))
        assertTrue(guard.pasteQuery("深色模式", "Turn on Dark mode"))
        assertFalse("too long", guard.pasteQuery("字".repeat(guard.PASTE_QUERY_MAX + 1), "search"))
        assertFalse("symbols", guard.pasteQuery("密码：1", "search"))
        assertFalse("near a password", guard.pasteQuery("输入法", "enter the password"))
        assertFalse("digits the task doesn't have", guard.pasteQuery("账号 123456", "search"))
    }

    @Test fun fieldEvidenceIsLocalAndCaseSensitive() {
        val guard = ai.manina.agent.run.Safety
        val field = TextLine("Search", 38, 96, 128, 120)
        val panel = frame()
        val value = "PeBbLe砂"
        repeat(20) {
            assertEquals(field, guard.field(panel, listOf(field), 84.0 to 108.0))
            assertNull(guard.field(panel, listOf(field), 84.0 to 300.0))
            assertTrue(guard.exact(field, value, panel, listOf(field.copy(text = value))))
            for (bad in listOf(value.lowercase(), value.dropLast(1), " $value")) {
                assertFalse(guard.exact(field, value, panel, listOf(field.copy(text = bad))))
            }
            assertFalse(guard.exact(field, value, panel, listOf(field.copy(text = value), field.copy(text = "候選"))))
            for (length in listOf(15, 16, 17, 199, 200, 201)) {
                assertEquals(length <= 200, guard.safeQuery("a".repeat(length), "search"))
            }
            assertFalse(guard.safeQuery(value, "password"))
            assertFalse(guard.safeQuery(value.lowercase(), "Find $value"))
            assertFalse(guard.safeQuery("a\nb", "search"))
            assertTrue(guard.overlay(listOf(field.copy(text = "Choose an app"))))
            assertTrue(guard.overlay(listOf(field.copy(text = "Stylus tutorial"))))
        }
    }

    @Test fun ninePointsRoundTrip() {
        for (r in 0..3) for (x in listOf(137, 421, 823)) for (y in listOf(179, 517, 857)) {
            val image = frame(rotation = r)
            val p = image.toDevice(image.width * x / 1000.0, image.height * y / 1000.0)
            val expected = Coords.natural(x / 1000.0, y / 1000.0, r)
            val a = Coords.toAbs(p.first, p.second, image.frameW, image.frameH, r)
            assertEquals(expected.first, a.first / 32767.0, .001)
            assertEquals(expected.second, a.second / 32767.0, .001)
        }
    }

    @Test fun incompatibleGesturesNeverScrollOrTap() = runTest {
        val parser = ai.manina.agent.model.LlmBrain
        for (line in listOf("path 131 215 681 725", "swipe 117 243 521 613", "swipe 114 281 114 752 hold",
            "tap 316 157 twice", "drag_v1 145 234 1001 245", "drag_v1 11 29 12 30", "tap -2 145")) {
            val proposal = parser.toActResult(parser.parseStep("DO: $line")!!, 320, 640)
            val panel = object : Panel() {
                override suspend fun swipe(s: Shot, direction: String) = error("Unexpected scroll")
            }
            val planner = Planner { proposal }
            assertEquals("needs", RunLoop(planner, panel, "Tile").run().status)
            assertEquals(0, panel.taps)
            assertEquals(1, planner.histories.size)
        }
    }

    @Test fun strokesRetainBothEndpointsAndStopOnInterruption() = runTest {
        val parser = ai.manina.agent.model.LlmBrain
        repeat(20) {
            val paths = List(10) { i -> ai.manina.agent.act.Drag(135, 216 + 21 * i, 689, 712 - 14 * i) }
            for (interrupt in listOf(false, true)) {
                val sent = mutableListOf<ai.manina.agent.act.Drag>()
                val panel = object : Panel() {
                    override val precisePointer = true
                    override suspend fun shot() = frame(if (sent.size % 2 == 0) 55 else 135)
                    override suspend fun drag(s: Shot, path: ai.manina.agent.act.Drag) {
                        sent += path
                        if (interrupt) throw BoardError("Interrupted", uncertain = true)
                    }
                    override suspend fun swipe(s: Shot, direction: String) = error("Unexpected scroll")
                }
                val planner = Planner { i ->
                    if (i > paths.size) done else paths[i - 1].let { p ->
                        val line = "DO: drag_v1 ${p.x1} ${p.y1} ${p.x2} ${p.y2}"
                        parser.toActResult(parser.parseStep(line, dragConfirmed = true)!!, 320, 640)
                    }
                }
                val loop = RunLoop(planner, panel, "Draw lines", control = resume)
                if (interrupt) {
                    assertTrue(runCatching { loop.run() }.exceptionOrNull() is BoardError)
                    assertEquals(paths.take(1), sent)
                    assertTrue(loop.history.single().endsWith("unknown"))
                } else {
                    assertEquals("done", loop.run().status)
                    assertEquals(paths, sent)
                    assertEquals(paths.size, loop.history.size)
                    assertTrue(loop.history.all { it.contains("\"points\"") })
                }
            }
        }
    }

    @Test fun noModelRequestAfterLossOfInput() = runTest {
        val planner = Planner { done }
        val panel = object : Panel() {
            override fun checkReady() { throw BoardError("Missing pointer") }
        }
        assertTrue(runCatching { RunLoop(planner, panel, "Select").run() }.exceptionOrNull() is BoardError)
        assertTrue(planner.histories.isEmpty() && planner.goals.isEmpty())
    }

    @Test fun exactArgumentAndLengthLimits() {
        val parser = ai.manina.agent.model.LlmBrain
        val item = parser.parseStep("""{"op":"TYPE","text":" PaNeL\n圖形 "}""")!!
        assertEquals(" PaNeL\n圖形 ", parser.toActResult(item, 100, 200).argument)
        for (n in listOf(15, 16, 17, 199, 200, 201)) {
            val word = "Q".repeat(n)
            assertEquals(if (n < 200) "TYPE" else "HANDBACK", parser.parseStep("DO: type $word")!!.op)
        }
    }

    @Test fun statusAndPartialInputBoundaries() {
        val commands = ai.manina.agent.board.HidCommands
        assertTrue(CommandReply.fresh(4999))
        assertFalse(CommandReply.fresh(5000))
        assertFalse(CommandReply.fresh(-1))
        assertEquals(7, commands.partial("err typed 7 of 12: budget", 12))
        for (receipt in listOf("err typed 7 of 11: budget", "err typed 7 of 12: asleep",
            "err typed 0 of 12: budget", "err typed 7 of 12: budget extra")) {
            assertNull(commands.partial(receipt, 12))
        }
    }

    @Test fun replayUsesOneFinalPointBeforeTheActor() = runTest {
        repeat(20) {
            val panel = Panel()
            val replay = ai.manina.agent.run.ReplayStep(JSONObject("""{"action":"tap","x":327,"y":697}"""), true, frame().gray)
            val planner = Planner { done }
            val loop = RunLoop(planner, panel, "Tile", recorded = listOf(replay))
            assertEquals("done", loop.run().status)
            assertEquals(1, panel.taps)
            assertEquals(1, planner.histories.single().lines().count { it.startsWith("{\"action\": \"tap\"") })
        }
    }

    @Test fun aCursorDoesNotExposeAHiddenDisplay() {
        val tile = ByteArray(Shot.THUMB_W * Shot.THUMB_H)
        repeat(4) { tile[tile.size / 2 + it] = 122 }
        assertTrue(Shot.masked(tile))
        tile[tile.size / 3] = 100
        assertFalse(Shot.masked(tile))
    }

    @Test fun aSharpBandCannotClearAnObscuredBackground() {
        val w = Shot.DETAIL_W
        val pattern = ByteArray(w * 360) { i ->
            val y = i / w
            val x = i % w
            if (y in 92..171) (if (x % 3 == 0) 15 else 231).toByte()
            else (128 + 62 * Math.sin(x / 8.0) * Math.cos(y / 10.0)).toInt().toByte()
        }
        assertTrue(Shot.obscured(pattern))
        assertFalse(Shot.obscured(ByteArray(w * 360) { (it % w).toByte() }))
    }

    @Test fun unsupportedRepliesCannotAuthorizeStrokes() = runTest {
        val parser = ai.manina.agent.model.LlmBrain
        val line = "DO: drag_v1 131 267 713 649"
        for (confirmed in listOf(false, true)) for (absolute in listOf(false, true)) {
            val moves = mutableListOf<ai.manina.agent.act.Drag>()
            val device = object : Panel() {
                override val precisePointer = absolute
                override suspend fun shot() = frame(if (moves.isEmpty()) 35 else 188)
                override suspend fun drag(s: Shot, path: ai.manina.agent.act.Drag) { moves += path }
                override suspend fun swipe(s: Shot, direction: String) = error("Unexpected scroll")
            }
            val proposal = parser.toActResult(parser.parseStep(line, confirmed)!!, 320, 640)
            val brain = Planner { if (it == 1) proposal else done }
            val state = RunLoop(brain, device, "Draw line").run()
            // nothing drawn unless both hold; a refused stroke goes back to the model (here it then says done)
            if (confirmed && absolute) assertEquals("done", state.status)
            assertEquals(if (confirmed && absolute) 1 else 0, moves.size)
            assertEquals(0, device.taps)
        }
        assertEquals("MANUAL", parser.parseDoLine(line)!!.op)
    }

    @Test fun checkInitialTimeoutSeparatelyFromRecovery() = runTest {
        var calls = 0
        val budget = Recovery()
        val failure = runCatching { budget.initial { calls++; delay(45_000); true } }.exceptionOrNull()
        assertTrue(failure is BoardError && failure.unavailable)
        assertEquals(1, calls)
        assertTrue(budget.reconnect { calls++ })
        assertTrue(budget.reconnect { calls++ })
        assertFalse(budget.reconnect { calls++ })
        assertEquals(3, calls)
        assertTrue(CommandReply.busy("""{"owner":"cli"}"""))
        assertTrue(CommandReply.busy("""{"busy":1}"""))
        assertFalse(CommandReply.busy("""{"owner":"app"}"""))
        assertFalse(CommandReply.busy(null))
    }

    @Test fun aSearchBoxNamingWhatItSearchesIsAField() {
        val safety = ai.manina.agent.run.Safety
        val tap = 120.0 to 108.0
        for (name in listOf("Search settings", "Search apps", "搜索设置")) {
            val box = TextLine(name, 38, 96, 238, 120)
            assertEquals(name, box, safety.field(frame(), listOf(box), tap))
        }
        for (name in listOf("Searching for devices now", "Search history and recent places to visit", "Find my phone")) {
            assertNull(name, safety.field(frame(), listOf(TextLine(name, 38, 96, 238, 120)), tap))
        }
        val box = TextLine("Search settings", 38, 96, 238, 120)
        assertNull("not near a password", safety.field(frame(), listOf(box, TextLine("Password", 38, 300, 160, 324)), tap))
    }

    @Test fun aCaretIsOneNarrowBlinkingColumn() {
        val safety = ai.manina.agent.run.Safety
        val w = 100
        val before = IntArray(w * 200) { 0xFFFFFFFF.toInt() }
        fun after(vararg cols: Int, rows: IntRange = 40..69) = before.copyOf().also { p -> for (x in cols) for (y in rows) p[y * w + x] = 0xFF2060FF.toInt() }
        val caret = safety.caretAt(before, after(30, 31), w)!!
        assertEquals(listOf(30, 40, 32, 70), listOf(caret.left, caret.top, caret.right, caret.bottom))
        assertEquals("", caret.text)
        assertNull("nothing blinked", safety.caretAt(before, before, w))
        assertNull("too wide: a word, not a caret", safety.caretAt(before, after(30, 31, 32, 33, 34, 35, 36), w))
        assertNull("two places changed", safety.caretAt(before, after(30, 80), w))
        assertNull("too short", safety.caretAt(before, after(30, rows = 40..44), w))
        assertNull("too tall", safety.caretAt(before, after(30, rows = 0..60), w))

        val at = TextLine("", 97, 44, 100, 66)
        val icon = TextLine("Q", 60, 46, 76, 64)
        assertTrue("a magnifier left of the caret isn't text", safety.empty(at, listOf(icon)))
        assertFalse("text up to the caret is", safety.empty(at, listOf(TextLine("abc", 40, 46, 96, 64))))
        assertFalse("text after it is", safety.empty(at, listOf(TextLine("v", 100, 46, 112, 64))))
        assertFalse("never near a password", safety.empty(at, listOf(icon, TextLine("Password", 40, 300, 160, 320))))
        assertTrue(safety.exact(at, "蓝牙", frame(), listOf(icon, TextLine("蓝牙", 99, 46, 140, 64))))
        assertFalse(safety.exact(at, "蓝牙", frame(), listOf(icon, TextLine("v", 99, 46, 112, 64))))
    }

    @Test fun emptyFieldAllowsJitterButRejectsOtherContent() {
        val safety = ai.manina.agent.run.Safety
        val anchor = TextLine("Title", 38, 213, 116, 239)
        val target = 243.0 to 228.0
        assertEquals(anchor, safety.field(frame(), listOf(anchor), target))
        assertTrue(safety.empty(anchor, listOf(anchor.copy(left = 41, bottom = 243))))
        assertTrue(safety.empty(anchor, emptyList()))
        assertTrue(safety.empty(anchor, listOf(anchor.copy(top = 142, bottom = 159))))
        assertFalse(safety.empty(anchor, listOf(anchor.copy(text = "Quartz"))))
        assertFalse(safety.empty(anchor, listOf(anchor, anchor.copy(left = 285, right = 357))))
        assertFalse(safety.empty(anchor, listOf(anchor.copy(text = "Suggestions"))))
        assertFalse(safety.empty(anchor, listOf(anchor.copy(text = "Passcode"))))
        assertNull(safety.field(frame(), listOf(anchor, anchor.copy(left = 285, right = 357)), target))
        for (phrase in listOf("Practice with a digital pen", "Explore handwriting", "Try a stylus")) {
            assertTrue(safety.overlay(listOf(anchor.copy(text = phrase))))
        }
        assertTrue(safety.overlay(listOf(anchor.copy(text = "Learn more"), anchor.copy(text = "Pen input"))))
        assertFalse(safety.overlay(listOf(anchor.copy(text = "Drawing with graphite"))))
        assertFalse("a row of Settings", safety.overlay(listOf(anchor.copy(text = "Dual apps"), anchor.copy(text = "Second space"))))
        assertTrue(safety.overlay(listOf(anchor.copy(text = "Dual apps"), anchor.copy(text = "Just once"))))
    }

    /** A refused start: Home and the icon (not here), the model told; the 3rd failed open asks the person (iOS openStuckAfter). */
    @Test fun refusedLaunchesGoHomeThenAsk() = runTest {
        val actions = mutableListOf<String>()
        val device = object : Panel() {
            override suspend fun open(app: String): Boolean { actions += app; return false }
            var homes = 0
            override suspend fun home() { homes++ }
        }
        val brain = Planner { tap.copy(op = "OPEN", stepText = "Open Opal", argument = "Opal") }
        val loop = RunLoop(brain, device, "Open Opal", steps = "Open Opal")
        assertEquals("needs", loop.run().status)
        assertEquals(List(ai.manina.agent.run.BackToModel.ASK_AFTER) { "Opal" }, actions)
        assertEquals(ai.manina.agent.run.BackToModel.ASK_AFTER - 1, device.homes)
        assertEquals(0, device.taps)
        assertTrue(loop.history.any { "find the Opal icon" in it })
    }

    @Test fun explicitTapRemainsATapOnALaunchStep() = runTest {
        val device = object : Panel() {
            override fun isInstalled(app: String) = true
            override suspend fun open(app: String) = error("Unexpected launch")
        }
        val brain = Planner { if (it == 1) tap.copy(stepText = "Open Opal") else done }
        assertEquals("done", RunLoop(brain, device, "Select tile", steps = "Open Opal").run().status)
        assertEquals(1, device.taps)
    }

    @Test fun projectionNeedsKnownFullSizeOnNewerSystems() {
        val g = Geometry(400, 800, 0, 240)
        assertTrue(g.ready(null, 33))
        assertFalse(g.ready(null, 34))
        assertFalse(g.ready(800 to 400, 34))
        assertTrue(g.ready(400 to 800, 34))
        assertFalse(g.settled(749, 100, 100))
        assertTrue(g.settled(750, 100, 100))
        assertFalse(g.settled(820, 100, 700))
        assertTrue(g.settled(850, 100, 700))
    }

    @Test fun launcherFallbackUsesOneKeyAtMost() = runTest {
        val calls = mutableListOf<String>()
        suspend fun home(initial: Boolean, sent: Boolean, changed: Boolean, allowed: Boolean, stale: Boolean = false) {
            calls.clear()
            ai.manina.agent.run.goHome(
                initial, { calls += "key"; sent }, { calls += "frame"; changed }, { allowed },
                { if (stale) throw StaleFrame() else calls += "launch" },
            )
        }
        // Manina's own screen in front: the launcher, checked by Manina having left; a dropped start gets the board's key,
        // and with Manina still in front it steps aside (starts nothing) and the key goes to the screen behind it
        for (gone in listOf(true, false)) {
            calls.clear()
            ai.manina.agent.run.goHome(true, { calls += "key"; true }, { calls += "frame"; true }, { false },
                { calls += "launch" }, left = { calls += "left"; gone })
            assertEquals(if (gone) listOf("launch", "left") else listOf("launch", "left", "key", "left"), calls)
        }
        var lefts = 0
        calls.clear()
        ai.manina.agent.run.goHome(true, { calls += "key"; true }, { calls += "frame"; true }, { false },
            { calls += "launch" }, left = { calls += "left"; ++lefts == 2 })
        assertEquals(listOf("launch", "left", "key", "left"), calls)
        for (aside in listOf(true, false)) {
            calls.clear()
            ai.manina.agent.run.goHome(true, { calls += "key"; throw StaleFrame() }, { calls += "frame"; true }, { false },
                { calls += "launch"; throw StaleFrame() }, left = { calls += "left"; false }, stepAside = { calls += "aside"; aside })
            assertEquals(listOf("launch", "left", "key", "left", "aside") + (if (aside) listOf("key") else emptyList()), calls)
        }
        home(false, true, false, true)
        assertEquals(listOf("key", "frame", "launch"), calls)
        home(false, true, true, false)
        assertEquals(listOf("key", "frame"), calls)
        home(false, false, false, true)
        assertEquals(listOf("key", "launch"), calls)
        // Home pressed on the Home screen (nothing changes, background starts blocked): Android says Home is in front
        calls.clear()
        ai.manina.agent.run.goHome(false, { calls += "key"; true }, { calls += "frame"; false }, { false },
            { calls += "launch" }, atHome = { calls += "home"; true })
        assertEquals(listOf("key", "frame", "home"), calls)
        for (stale in listOf(true, false)) {
            val error = runCatching { home(false, true, false, stale, stale) }.exceptionOrNull()
            assertTrue(error is BoardError && error.uncertain)
            assertEquals(listOf("key", "frame"), calls)
        }
    }

    @Test fun slowApproachIsBoundedAndNeverReverses() {
        assertEquals(28, MousePointer.finish(700.0, 560.0, 240))
        assertEquals(-14, MousePointer.finish(-600.0, -580.0, -290))
        assertEquals(0, MousePointer.finish(-600.0, -605.0, -290))
        assertEquals(0, MousePointer.finish(600.0, 580.0, -290))
        assertEquals(0, MousePointer.finish(600.0, 10.0, 4))
    }

    @Test fun transitionNeedsTwoStableFramesAfterASingleLaunch() = runTest {
        var opens = 0
        val panel = object : Panel() {
            override val checksLaunch = true
            override suspend fun open(app: String): Boolean { opens++; return true }
            override suspend fun shot() = frame(if (++shots <= 2) 20 else 166)
        }
        val reader = object : Ocr {
            override suspend fun read(s: Shot) = listOf(TextLine("Opal", 143, 279, 329, 342))
        }
        val loop = RunLoop(Planner { done }, panel, "Select tile", ocr = reader)
        assertTrue(loop.replayOpen("Opal", loop.phone.shot()))
        assertEquals(1, opens)
        assertEquals(4, panel.shots)
        assertEquals(1, loop.history.size)
    }

    @Test fun partialReceiptRequiresTheExactPrefixBeforeContinuing() = runTest {
        val writes = mutableListOf<String>()
        suspend fun deliver(accept: Boolean) {
            writes.clear()
            val checkpoint = ai.manina.agent.board.TextCheckpoint {
                assertEquals("Mar", it)
                if (!accept) throw StaleFrame()
            }
            kotlinx.coroutines.withContext(checkpoint) {
                ai.manina.agent.board.typeAscii("Marble") {
                    writes += it
                    if (writes.size == 1) "err typed 3 of 6: budget" else "ok"
                }
            }
        }
        assertTrue(runCatching { deliver(false) }.exceptionOrNull() is StaleFrame)
        assertEquals(listOf("type Marble"), writes)
        deliver(true)
        assertEquals(listOf("type Marble", "type ble"), writes)
        for (reply in listOf("ok 2", "err typed 3 of 5: budget", "err typed 3 of 6: asleep")) {
            writes.clear()
            val failure = runCatching { ai.manina.agent.board.typeAscii("Marble") { writes += it; reply } }.exceptionOrNull()
            assertTrue(failure is BoardError && failure.uncertain)
            assertEquals(1, writes.size)
        }
    }
}
