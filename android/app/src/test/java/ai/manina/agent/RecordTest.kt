package ai.manina.agent

import ai.manina.agent.act.ActResult
import ai.manina.agent.act.readAct
import ai.manina.agent.api.Ask
import ai.manina.agent.capture.Shot
import ai.manina.agent.ocr.OcrStep
import ai.manina.agent.run.Brain
import ai.manina.agent.run.Phone
import ai.manina.agent.run.Record
import ai.manina.agent.run.RecordAudit
import ai.manina.agent.run.RecordBook
import ai.manina.agent.run.Recorded
import ai.manina.agent.run.RunLoop
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RecordTest {
    @Test fun fieldsFromPlan() {
        assertEquals(listOf("店铺名称", "实付金额", "下单时间", "收货地址"),
            Record.fields("1. RECORD: 店铺名称, 实付金额，下单时间、收货地址\n2. 打开订单"))
        assertEquals(listOf("shop", "total"), Record.fields("record： shop; total"))
        assertEquals(emptyList<String>(), Record.fields("1. 打开订单\n2. 记录: 店名"))
    }

    @Test fun actorSeesRecordLineAsTheApps() {
        val plan = Record.forActor("1. RECORD: shop, total\n2. Open orders")
        assertTrue(plan.startsWith("1. (done by the app"))
        assertTrue(plan.endsWith("\n2. Open orders"))
    }

    @Test fun lineNeedsTheFirstFieldAndTwoValues() {
        val fields = listOf("店铺名称", "实付金额", "下单时间")
        assertEquals("麦当劳 · ¥31.2 · 2026-11-12 20:46", Record.line("店铺名称: 麦当劳\n- 实付金额：¥31.2\n下单时间: 2026-11-12 20:46\nnoise", fields))
        assertNull(Record.line("NONE", fields))
        assertNull(Record.line("实付金额: ¥31.2\n下单时间: 20:46", fields)) // no name
        assertNull(Record.line("店铺名称: 麦当劳", fields)) // one value
        assertEquals("A · 1", Record.line("Shop Name: A\nshop-name: B\nTOTAL: 1", listOf("shop name", "total")))
    }

    @Test fun bookKeepsOneLinePerItem() {
        val b = RecordBook()
        assertEquals(Recorded.KEPT, b.add("麦当劳 · ¥31.2"))
        assertEquals(Recorded.ALREADY, b.add("麦当劳  · ¥31.2"))
        assertEquals(Recorded.KEPT, b.add("麦当劳 · ¥31.2 · 2026-11-12 20:46")) // completes it in place
        assertEquals(1, b.all().size)
        assertEquals(Recorded.KEPT, b.add("麦当劳 · ¥18.0 · 2026-11-13 12:00")) // another order
        assertEquals(2, b.all().size)
    }

    @Test fun auditProblems() {
        assertNull(RecordAudit.problems("OK"))
        assertEquals("MISSING: 肯德基 ¥20\nNAME: use 麦当劳", RecordAudit.problems("Found:\n- MISSING: 肯德基 ¥20\n* NAME: use 麦当劳\nthanks"))
        assertTrue(RecordAudit.keep("麦当劳"))
        assertTrue(!RecordAudit.keep("20:46") && !RecordAudit.keep("1"))
    }

    @Test fun eachWithoutReadNeedsRecord() {
        assertNull(OcrStep.parse("each \"¥*\" open \"查看更多\""))
        val e = OcrStep.parse("3. each \"¥*\" open \"查看更多\"", listOf("店名", "金额")) as OcrStep.Each
        assertEquals("店名, 金额", e.what)
        assertEquals("查看更多", e.open)
        assertTrue(e.record)
        assertTrue(!(OcrStep.parse("each \"¥*\" read \"店名\"") as OcrStep.Each).record)
    }

    private class Shots : Phone {
        private var level = 0
        override suspend fun shot(): Shot {
            level += 40
            return Shot("img$level", 540, 960, 1080, 1920, 0, ByteArray(Shot.THUMB_W * Shot.THUMB_H) { level.toByte() }, ByteArray(0))
        }
        override suspend fun tap(s: Shot, x: Double, y: Double, what: String) {}
        override suspend fun swipe(s: Shot, direction: String) {}
        override suspend fun back() {}
        override suspend fun home() {}
        override suspend fun type(text: String) {}
        override suspend fun open(app: String) = true
        override fun isInstalled(app: String) = false
        override suspend fun reset() {}
    }

    private class Answers(val answers: MutableList<String>) : Brain {
        val plans = mutableListOf<String>()
        override suspend fun plan(goal: String, image: String, runId: String, ask: Ask) = "1. RECORD: shop, total\n2. Open each order"
        override suspend fun act(goal: String, image: String, plan: String, history: String, runId: String): ActResult {
            plans += plan
            return readAct(answers.removeAt(0))
        }
    }

    @Test fun recordRunReadsScreensAndChecksBeforeDone() = runTest {
        val brain = Answers(mutableListOf(
            """{"op":"SWIPE_UP","op_prob":0.9,"step":"step 2","step_text":"scroll"}""",
            """{"op":"DONE","op_prob":0.9,"step":"done"}""",
            """{"op":"DONE","op_prob":0.9,"step":"done"}""",
        ))
        var audits = 0
        val s = RunLoop(brain, Shots(), "list my orders",
            reader = { _, _, _ -> "shop: A\ntotal: ¥1" },
            auditor = { _, _, _ -> if (audits++ == 0) "MISSING: B ¥2" else "OK" }).run()
        assertEquals("done", s.status)
        assertEquals(2, audits)
        assertTrue(s.answer.contains("A · ¥1"))
        assertTrue(s.steps.any { it.op == RunLoop.RECORD && it.text == "A · ¥1" })
        assertTrue(s.steps.any { it.action == RunLoop.AUDIT && it.value.contains("MISSING: B ¥2") })
        assertTrue(brain.plans.first().startsWith("1. (done by the app"))
    }
}
