package ai.manina.agent

import ai.manina.agent.record.Change
import ai.manina.agent.record.DemoAnalysis
import ai.manina.agent.record.DemoLine
import ai.manina.agent.record.DemoRun
import ai.manina.agent.record.DemoStep
import ai.manina.agent.record.DemoSteps
import ai.manina.agent.record.DemoVision
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DemoTest {
    private val w = DemoVision.W
    private val h = DemoVision.H

    /** Horizontal stripes whose pattern depends on the row, shifted up by [shift] rows. */
    private fun stripes(shift: Int) = ByteArray(w * h) { i -> val y = i / w + shift; (if ((y / 7) % 2 == 0) 30 + (y * 3) % 60 else 200).toByte() }

    @Test fun theStatusBarClockNamesNoTap() {
        val clock = DemoLine("9:41", 80, 20, 30, 12)
        val alarm = DemoLine("Alarm", 160, 80, 60, 15)
        // a tap just under the status bar takes the page's words, never the time; with only the time near, no name
        assertEquals("Alarm", DemoAnalysis.labelAt(100, 60, listOf(clock, alarm)))
        assertNull(DemoAnalysis.labelAt(80, 20, listOf(clock)))
        assertNull(DemoAnalysis.labelAt(500, 500, listOf(DemoLine("10:30 PM", 500, 500, 60, 15))))
        assertTrue(DemoAnalysis.clockLike("21:05"))
        assertFalse(DemoAnalysis.clockLike("Alarm 2"))
    }

    @Test fun scrollIsSeen() {
        val c = DemoVision.change(stripes(0), stripes(30))
        assertTrue(c is Change.Scroll)
        assertTrue((c as Change.Scroll).dy > 0.1) // content moved up
        assertNull(DemoVision.scroll(stripes(0), stripes(0)))
    }

    @Test fun smallChangeAndNewScreen() {
        val a = ByteArray(w * h) { 100 }
        val b = a.copyOf().also { for (y in 150..160) for (x in 60..70) it[y * w + x] = 250.toByte() }
        val c = DemoVision.change(a, b) as Change.Small
        assertTrue(c.x in 700..800 && c.y in 760..840)
        assertEquals(Change.NewScreen, DemoVision.change(a, ByteArray(w * h) { (if ((it / w) % 2 == 0) 0 else 250).toByte() }))
        val hint = DemoVision.hint(c, listOf(DemoLine("Wi-Fi", 740, 790), DemoLine("Far", 100, 100)))
        assertTrue(hint, hint.contains("near \"Wi-Fi\""))
    }

    @Test fun replyBecomesDraft() {
        val d = DemoAnalysis.draft("""
            NAME: Turn on Wi-Fi
            PROMPT: Open Settings and turn on Wi-Fi
            STEP 1: open "Settings" | sure
            STEP 2: tap 500 300 "Network & internet" | sure
            STEP 3: none | sure
            STEP 4: swipe 500 700 500 300 | unsure
            STEP 5: tap 1200 5 | sure
            STEP 9: type "hello" | sure
        """.trimIndent(), frames = 6)
        assertEquals("Turn on Wi-Fi", d.name)
        assertEquals("Open Settings and turn on Wi-Fi", d.prompt)
        assertEquals(listOf("open", "tap", "swipe", "note", "type"), d.steps.map { it.name })
        assertEquals("Network & internet", d.steps[1].label)
        assertEquals(1, d.steps[1].frame)
        assertEquals("up", d.steps[2].action.optString("direction"))
        assertFalse(d.steps[2].sure)
        assertFalse(d.steps[3].sure) // out-of-range tap: a note
        assertNull(d.steps[4].frame) // change 9 of 6 screens
        assertFalse(d.steps[4].sure)
        assertEquals(listOf(0 to 4, 4 to 5), DemoAnalysis.windows(6))
    }

    @Test fun guessWithoutAModel() {
        val lines = listOf(
            listOf(DemoLine("Wi-Fi", 300, 400, 80, 15), DemoLine("Bluetooth", 300, 500)),
            listOf(DemoLine("Wi-Fi", 200, 80), DemoLine("Use Wi-Fi", 300, 300)),
            emptyList(),
        )
        val d = ai.manina.agent.record.DemoGuess.guess(listOf(Change.NewScreen, Change.Scroll(0.3)),
            ai.manina.agent.record.DemoGuess.Screens(lines, { _, _ -> false }, { false }))
        assertEquals("tap", d.steps[0].name)
        assertEquals("Wi-Fi", d.steps[0].label)
        assertFalse(d.steps[0].sure)
        assertEquals("swipe", d.steps[1].name)
        assertTrue(d.steps[1].sure)
        assertEquals("Repeat these steps: tap \"Wi-Fi\"", d.prompt)
    }

    private fun step(json: String, frame: Int?, sure: Boolean = true) = DemoStep(JSONObject(json), frame, sure)
    private val keyboard = "qwertyuiop".mapIndexed { i, c -> DemoLine(c.toString(), 50 + i * 100, 800) }

    @Test fun refineKeyboardOpensAndDetours() {
        val screens = mapOf(
            0 to listOf(DemoLine("Settings", 300, 600)),
            1 to keyboard + DemoLine("Send", 900, 950),
            2 to keyboard,
        )
        val steps = listOf(
            step("""{"action":"home"}""", 0),
            step("""{"action":"tap","x":300,"y":580}""", 0),
            step("""{"action":"type","text":"hi"}""", 1),
            step("""{"action":"tap","x":905,"y":945}""", 1),
            step("""{"action":"tap","x":150,"y":800}""", 2),
            step("""{"action":"tap","x":600,"y":300,"label":"Details"}""", 3),
            step("""{"action":"back"}""", 4),
        )
        val reader = DemoSteps.Reader({ screens[it].orEmpty() }, { a, b -> setOf(a, b) == setOf(3, 5) }, { it == "Settings" })
        val out = DemoSteps.refine(steps, "", after = 5, reader = reader)
        assertEquals(listOf("open", "type", "key", "tap", "back"), out.map { it.name }) // keyboard letter dropped (typed)
        assertEquals("Settings", out[0].action.optString("app"))
        assertEquals("enter", out[2].action.optString("combo"))
        assertTrue(out[3].detour && out[4].detour)
        assertFalse(out[1].detour)
    }

    @Test fun tapLabelFromTheScreen() {
        val lines = listOf(DemoLine("Display", 300, 300, 60, 12), DemoLine("Sound", 300, 700, 60, 12))
        assertEquals("Display", DemoSteps.name(step("""{"action":"tap","x":310,"y":305}""", 0), 310, 305, lines).label)
        val moved = DemoSteps.name(step("""{"action":"tap","x":300,"y":300,"label":"Sound"}""", 0), 300, 300, lines)
        assertEquals(700, moved.action.optInt("y"))
        val wrong = DemoSteps.name(step("""{"action":"tap","x":300,"y":300,"label":"Battery"}""", 0), 300, 300, lines)
        assertEquals("Display", wrong.label)
        assertFalse(wrong.sure)
    }

    @Test fun runStepsGoBackToRecordedActions() {
        val tap = DemoRun.step(1, step("""{"action":"tap","x":300,"y":400,"label":"Wi-Fi"}""", 0, sure = false))
        assertEquals("Tap \"Wi-Fi\"", tap.text)
        assertEquals(0.0, tap.confidence!!, 0.0)
        val a = DemoRun.action(tap)
        assertEquals(listOf("tap", "300", "400", "Wi-Fi"), listOf("action", "x", "y", "label").map { a.get(it).toString() })
        val note = DemoRun.step(2, step("""{"action":"note","text":"Type the text"}""", 0))
        assertEquals("Type the text", DemoRun.action(note).optString("text"))
        val swipe = DemoRun.action(DemoRun.step(3, step(DemoAnalysis.swipe(500, 700, 500, 300).toString(), 0)))
        assertEquals("up", swipe.optString("direction"))
    }
}
