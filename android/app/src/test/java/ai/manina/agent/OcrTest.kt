package ai.manina.agent

import ai.manina.agent.act.ActResult
import ai.manina.agent.act.readAct
import ai.manina.agent.api.Ask
import ai.manina.agent.capture.Shot
import ai.manina.agent.ocr.Lists
import ai.manina.agent.ocr.Ocr
import ai.manina.agent.ocr.OcrStep
import ai.manina.agent.ocr.TapText
import ai.manina.agent.ocr.TextLine
import ai.manina.agent.ocr.norm
import ai.manina.agent.run.Brain
import ai.manina.agent.run.OcrRunner
import ai.manina.agent.run.Phone
import ai.manina.agent.run.RunControl
import ai.manina.agent.run.RunLoop
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OcrTest {
    private fun line(text: String, x: Int, y: Int, w: Int = 100, h: Int = 30) = TextLine(text, x, y, x + w, y + h)

    /** A phone whose screen is a list of screens (OCR lines); taps, swipes and back move between them. */
    private class Screens(var at: String, val map: Map<String, List<TextLine>>, val moves: (String, String) -> String) : Phone, Ocr {
        val did = mutableListOf<String>()
        private val levels = mutableMapOf<String, Int>()
        override suspend fun shot(): Shot {
            val l = levels.getOrPut(at) { (levels.size + 1) * 30 }
            return Shot("img", 540, 1000, 1080, 2000, 0, ByteArray(Shot.THUMB_W * Shot.THUMB_H) { l.toByte() }, ByteArray(0))
        }
        override suspend fun read(s: Shot) = map[at].orEmpty()
        private fun go(what: String) { did += what; at = moves(at, what) }
        override suspend fun tap(s: Shot, x: Double, y: Double, what: String) = go("tap ${x.toInt()} ${y.toInt()}")
        override suspend fun swipe(s: Shot, direction: String) = go("swipe $direction")
        override suspend fun back() = go("back")
        override suspend fun home() = go("home")
        override suspend fun type(text: String) = go("type $text")
        override suspend fun open(app: String): Boolean { go("open $app"); return true }
        override fun isInstalled(app: String) = false
        override suspend fun reset() {}
    }

    @Test fun parsesSteps() {
        assertEquals(OcrStep.Tap("删除"), OcrStep.parse("3. tap \"删除\""))
        assertEquals(OcrStep.Tap("Wi-Fi"), OcrStep.parse("点击「Wi-Fi」"))
        assertEquals(OcrStep.Tap("Don't allow"), OcrStep.parse("tap \"Don't allow\""))
        assertNull(OcrStep.parse("点WLAN"))
        assertNull(OcrStep.parse("tap the Settings icon"))
        assertEquals(OcrStep.Wait("支付成功", false, 5.0), OcrStep.parse("wait \"支付成功\""))
        assertEquals(OcrStep.Wait("加载中", true, 20.0), OcrStep.parse("wait gone \"加载中\" 20"))
        assertEquals(OcrStep.Wait("x", false, 90.0), OcrStep.parse("wait \"x\" 600"))
        assertEquals(OcrStep.Wait("加载中", true, 5.0), OcrStep.parse("等待「加载中」消失"))
        assertNull(OcrStep.parse("wait"))
        assertEquals(OcrStep.Each("已完成", "店名, 金额", 20, "查看更多"),
            OcrStep.parse("each \"已完成\" read \"店名, 金额\" max 20 open \"查看更多\""))
        assertEquals(OcrStep.Each("¥*", "金额", 10), OcrStep.parse("each \"¥*\" read \"金额\""))
        assertEquals(300, (OcrStep.parse("each \"a\" read \"b\" max 9999") as OcrStep.Each).max)
        assertNull(OcrStep.parse("each \"已完成\""))
        assertEquals(OcrStep.Collect("订单", 20), OcrStep.parse("collect 订单 (max 20)"))
        assertEquals(OcrStep.Collect("the services", null), OcrStep.parse("collect \"the services\""))
    }

    @Test fun findsWords() {
        val lines = listOf(line("删除", 100, 100), line("删除全部", 100, 300, 200), line("确认删除", 300, 500))
        assertEquals(TapText.Found.At(150.0, 115.0), TapText.find("删除", lines, 540, 1000)) // the exact line wins
        assertEquals(TapText.Found.None, TapText.find("发送", lines, 540, 1000))
        assertTrue(TapText.find("全部", listOf(line("全部", 0, 0), line("查看全部", 0, 100)), 540, 1000) is TapText.Found.At)
        assertTrue(TapText.find("x", listOf(line("x", 0, 0), line("X", 0, 100)), 540, 1000) is TapText.Found.Several)
        // inside a longer line: the words' share of its width
        assertEquals(TapText.Found.At(175.0, 15.0), TapText.find("设置", listOf(line("打开设置", 100, 0)), 540, 1000))
        // a branch in brackets the screen leaves out; full-width folded
        assertTrue(TapText.find("示例餐厅(中心店)", listOf(line("示例餐厅", 0, 0)), 540, 1000) is TapText.Found.At)
        assertEquals("abc12", norm("ＡＢＣ 1-2"))
        // a tab label at the foot: aimed up at its icon
        val tab = TapText.find("订单", listOf(line("订单", 0, 960, 100, 20)), 540, 1000) as TapText.Found.At
        assertEquals(940.0, tab.y, 0.01)
    }

    @Test fun cardsAndRows() {
        val lines = listOf(
            line("示例餐厅", 10, 200), line("已完成", 300, 200), line("¥75.4", 10, 240),
            line("咖啡店", 10, 500), line("已完成", 300, 500), line("￥ 20", 10, 540),
            line("已完成", 300, 950), // under the band: cut off
        )
        val cards = Lists.cards("已完成", lines, 540, 1000)
        assertEquals(2, cards.size)
        assertEquals(350.0, cards[0].x, 0.01)
        assertTrue(cards[0].key.startsWith("已完成|示例餐厅"))
        assertEquals(listOf(10.0 + 50, 10.0 + 50), Lists.cards("¥*", lines, 540, 1000).map { it.x })
        assertEquals(cards[1], Lists.next(cards, setOf(cards[0].key)))
        assertEquals(listOf("示例餐厅  已完成", "¥75.4", "咖啡店  已完成", "￥ 20"), Lists.rows(lines, 1000))
    }

    @Test fun waitsAndTimesOut() = runTest {
        var t = 0L
        val shown = Screens("a", mapOf("b" to listOf(line("支付成功", 100, 400)))) { s, _ -> s }
        var reads = 0
        val ocr = object : Ocr { override suspend fun read(s: Shot) = if (++reads >= 3) shown.map["b"]!! else emptyList() }
        val r = OcrRunner(shown, ocr, clock = { t.also { t += 800 } })
        val ok = r.wait(OcrStep.Wait("支付成功", false, 5.0))
        assertTrue(ok.ok)
        val never = OcrRunner(shown, object : Ocr { override suspend fun read(s: Shot) = emptyList<TextLine>() }, clock = { t.also { t += 1000 } })
        val late = never.wait(OcrStep.Wait("支付成功", false, 3.0))
        assertFalse(late.ok)
        assertTrue(late.line, late.line.contains("did not show after 3 s"))
    }

    @Test fun collectsUntilTheListStops() = runTest {
        val pages = mapOf(
            "p1" to listOf(line("订单 A", 0, 200), line("订单 B", 0, 400)),
            "p2" to listOf(line("订单 B", 0, 200), line("订单 C", 0, 400)),
        )
        val phone = Screens("p1", pages) { s, m -> if (m == "swipe up" && s == "p1") "p2" else s }
        val r = OcrRunner(phone, phone, settleMs = 0)
        val o = r.collect(OcrStep.Collect("订单", null))
        assertEquals(listOf("订单 A", "订单 B", "订单 C"), r.notebook)
        assertTrue(o.listDone)
        assertTrue(o.line, o.line.contains("stopped moving"))
        val first = OcrRunner(Screens("p1", pages) { s, _ -> s }, object : Ocr { override suspend fun read(s: Shot) = pages["p1"]!! }, settleMs = 0)
        assertTrue(first.collect(OcrStep.Collect("订单", 1)).line.contains("the number asked for"))
        assertEquals(1, first.notebook.size)
    }

    @Test fun eachOpensReadsAndGoesBack() = runTest {
        val list = listOf(line("店 A", 0, 200), line("已完成", 300, 200), line("店 B", 0, 500), line("已完成", 300, 500))
        val pages = mapOf("list" to list, "A" to listOf(line("店 A 详情", 0, 300)), "B" to listOf(line("店 B 详情", 0, 300)))
        val phone = Screens("list", pages) { s, m ->
            when {
                s == "list" && m == "tap 350 215" -> "A"
                s == "list" && m == "tap 350 515" -> "B"
                m == "back" -> "list"
                else -> s
            }
        }
        val r = OcrRunner(phone, phone, settleMs = 0)
        val o = r.each(OcrStep.Each("已完成", "店名", 10))
        assertEquals(listOf("店 A 详情", "店 B 详情"), r.notebook)
        assertEquals(2, o.added)
        assertTrue(o.ok && o.listDone)
        assertFalse(r.each(OcrStep.Each("删除", "x", 10)).ok) // words that delete are never tapped through
    }

    private class OneBrain(val answers: MutableList<String>) : Brain {
        val asks = mutableListOf<String>()
        override suspend fun plan(goal: String, image: String, runId: String, ask: Ask): String { asks += ask.kind; return "" }
        override suspend fun act(goal: String, image: String, plan: String, history: String, runId: String): ActResult = readAct(answers.removeAt(0))
    }

    /** tap "WLAN" in an intent's steps: tapped where OCR read it, not at the model's point. */
    @Test fun runLoopTapsTheWords() = runTest {
        val phone = Screens("s", mapOf("s" to listOf(line("WLAN", 100, 300)))) { _, m -> m }
        val brain = OneBrain(mutableListOf(
            """{"op":"TAP","op_prob":0.9,"step":"step 1","step_text":"tap \"WLAN\"","point":{"x":10,"y":10},"present_prob":0.9}""",
            """{"op":"DONE","op_prob":0.9,"step":"done"}""",
        ))
        val s = RunLoop(brain, phone, "打开WLAN", steps = "tap \"WLAN\"", ocr = phone).run()
        assertEquals("done", s.status)
        assertEquals("tap 150 315", phone.did.first())
    }

    /** wait "X" that never shows: the person is asked (no planner here), never a silent loop. */
    @Test fun runLoopWaitTimeoutAsks() = runTest {
        val phone = Screens("s", emptyMap()) { s, _ -> s }
        val brain = OneBrain(mutableListOf("""{"op":"WAIT","op_prob":0.9,"step":"step 1","step_text":"wait \"成功\" 1"}"""))
        var asked = ""
        val control = object : RunControl { override suspend fun help(reason: String, takingOver: Boolean): String { asked = reason; return "stop" } }
        val s = RunLoop(brain, phone, "g", steps = "wait \"成功\" 1", control = control, ocr = phone).run()
        assertEquals("needs", s.status)
        assertTrue(asked, asked.contains("did not show"))
        assertEquals("wait", s.steps.last().action)
    }
}
