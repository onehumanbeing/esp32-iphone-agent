package ai.manina.agent

import ai.manina.agent.act.ActResult
import ai.manina.agent.api.Ask
import ai.manina.agent.model.AIConsent
import ai.manina.agent.model.Breaker
import ai.manina.agent.model.Decider
import ai.manina.agent.model.Deciders
import ai.manina.agent.model.JevAnswer
import ai.manina.agent.model.JevBrain
import ai.manina.agent.model.JevRules
import ai.manina.agent.model.JevSettings
import ai.manina.agent.model.JevStepping
import ai.manina.agent.run.Brain
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DecidersTest {
    private val plan = "1. Open Settings\n2. Tap \"Bluetooth\"\n3. Type \"hello\" into the search field"

    private fun response(step: String, op: String, box: Boolean = true, opP: Double = 0.9, boxC: Double = 0.8): JSONObject {
        val stepIds = listOf("step 1", "step 2", "step 3", "done", "other")
        val sp = JSONObject(); stepIds.forEach { sp.put(it, if (it == step) 0.8 else 0.05) }
        val ops = JevRules.OPERATIONS.keys
        val rest = (1 - opP) / (ops.size - 1)
        val opp = JSONObject(); ops.forEach { opp.put(it, if (it == op) opP else rest) }
        val a = JSONObject()
            .put("step", JSONObject().put("choice", step).put("confidence", 0.8).put("probabilities", sp))
            .put("operation", JSONObject().put("choice", op).put("confidence", opP).put("probabilities", opp))
        if (box) a.put("box_now", JSONObject().put("confidence", boxC)
            .put("box", JSONObject().put("left", 0.4).put("right", 0.6).put("top", 0.2).put("bottom", 0.3)))
        return JSONObject().put("answers", a)
    }

    private val steps = JevRules.planSteps(plan)

    @Test fun jevRulesAsTheServer() {
        assertEquals(listOf("1", "2", "3"), steps.map { it.key })
        val tap = JevRules.reply(steps, response("step 2", "TAP"), null, 0.55)!!
        assertTrue(tap.taken); assertEquals("tap 500 250", tap.doLine); assertEquals(0.8, tap.prob!!, 1e-9) // min(op, box)
        assertEquals("low_confidence", JevRules.reply(steps, response("step 2", "TAP", boxC = 0.5), null, 0.55)!!.reason)
        // right after an unchanged screen a tap needs 0.1 more
        val missed = "{\"action\": \"tap\", \"x\": 100, \"y\": 100} -> screen did NOT change"
        assertEquals(0.65, JevRules.acceptFloor("TAP", 0.55, missed), 1e-9)
        assertEquals("repeat", JevRules.reply(steps, response("step 2", "TAP"), "{\"action\": \"tap\", \"x\": 510, \"y\": 240} -> screen changed", 0.55)!!.reason)
        assertEquals("open Settings", JevRules.reply(steps, response("step 1", "OPEN", box = false), null, 0.55)!!.doLine)
        assertEquals("type hello", JevRules.reply(steps, response("step 3", "TYPE", box = false), null, 0.55)!!.doLine)
        assertEquals("done", JevRules.reply(steps, response("done", "DONE", box = false), null, 0.55)!!.reason)
        assertEquals("off_plan", JevRules.reply(steps, response("other", "TAP"), null, 0.55)!!.reason)
        assertEquals("wait", JevRules.reply(steps, response("step 2", "WAIT", box = false), null, 0.55)!!.reason)
        assertEquals("op_not_allowed", JevRules.reply(steps, response("step 2", "SWIPE_UP", box = false), null, 0.55)!!.reason)
        val pay = JevRules.planSteps("1. Tap \"Pay now\"")
        val payResp = response("step 2", "TAP").apply {
            getJSONObject("answers").getJSONObject("step").put("choice", "step 1")
                .put("probabilities", JSONObject().put("step 1", 0.9).put("done", 0.05).put("other", 0.05))
        }
        assertEquals("final_action", JevRules.reply(pay, payResp, null, 0.55)!!.reason)
        assertNull("probabilities must cover the offered ids", JevRules.reply(JevRules.planSteps("1. a"), response("step 2", "TAP"), null, 0.55))
        val body = JevRules.request("goal", steps, "QUJD", "jev-latest")
        assertEquals("QUJD", body.getJSONObject("assets").getJSONObject("screenshot-1").getString("data_base64"))
        assertEquals("Tap \"Bluetooth\"", body.getJSONObject("questions").getJSONObject("step").getJSONObject("criteria").getString("step 2"))
    }

    @Test fun decidersModesAndStorage() {
        assertEquals(Deciders.Mode.ModelOnly, Deciders.STANDARD.mode)
        val jevFirst = Deciders.STANDARD.set(Decider.Jev, true)
        assertEquals(Deciders.Mode.JevFirst, jevFirst.mode)
        assertEquals(Deciders.Mode.ModelFirst, jevFirst.swapped().mode)
        assertEquals(Deciders.Mode.JevOnly, jevFirst.set(Decider.Model, false).mode)
        assertEquals("one stays on", Deciders.STANDARD, Deciders.STANDARD.set(Decider.Model, false))
        assertEquals(jevFirst.swapped(), Deciders.from(jevFirst.swapped().json()))
        assertEquals(Deciders.STANDARD, Deciders.from("""{"order":["jev"],"off":[]}"""))
        assertEquals("both off: the model comes back", Deciders.Mode.ModelOnly,
            Deciders.from("""{"order":["jev","model"],"off":["jev","model"]}""").mode)
        val plain = mutableMapOf<String, String>()
        val s = JevSettings({ plain[it] }, { k, v -> if (v == null) plain.remove(k) else plain[k] = v }, { plain["s.$it"] }, { k, v -> if (v == null) plain.remove("s.$k") else plain["s.$k"] = v })
        assertEquals(0.55, s.threshold, 0.0); s.threshold = 2.0; assertEquals(0.9, s.threshold, 0.0)
        assertTrue(s.race); s.race = false; assertFalse(s.race)
        assertEquals("jev-latest", s.model)
        val c = AIConsent({ plain[it] }, { k, v -> if (v == null) plain.remove(k) else plain[k] = v })
        s.deciders = jevFirst; c.grantJev(); assertTrue(c.jevGranted)
        c.revokeJev(s)
        assertFalse(c.jevGranted); assertFalse("withdrawing turns Jev off", s.deciders.isOn(Decider.Jev))
    }

    @Test fun consentPerHost() {
        val plain = mutableMapOf<String, String>()
        val c = AIConsent({ plain[it] }, { k, v -> if (v == null) plain.remove(k) else plain[k] = v })
        assertFalse(c.granted("https://api.openai.com/v1"))
        c.grant("https://api.openai.com/v1")
        assertTrue(c.granted("https://API.openai.com/v1/"))
        assertFalse("another host asks again", c.granted("https://openrouter.ai/api/v1"))
        c.grant("https://llm.handsy.tech/v1"); assertTrue("the same service, renamed", c.granted("https://llm.manina.ai/v1"))
        c.revoke(); assertNull(c.grantedHost)
    }

    @Test fun breakerOpensAndProbes() {
        var now = 0L
        val b = Breaker { now }
        repeat(3) { assertTrue(b.allow()); b.record(false) }
        assertFalse(b.allow()); assertTrue(b.isOpen)
        now += 120_001
        assertTrue("one probe", b.allow()); assertFalse(b.allow())
        b.record(true)
        assertFalse(b.isOpen); assertTrue(b.allow())
    }

    private class FakeModel(val wait: Long = 0) : Brain {
        var acts = 0
        override suspend fun plan(goal: String, image: String, runId: String, ask: Ask) = "1. x"
        override suspend fun act(goal: String, image: String, plan: String, history: String, runId: String): ActResult {
            acts++; delay(wait)
            return ActResult("BACK", 1.0, "llm", "model", null, null, null, null)
        }
    }

    @Test fun jevBrainModes() = runTest {
        val sure = JevStepping { _, _, _, _ -> JevAnswer(true, "tap 500 250", "Tap \"Bluetooth\"", 0.9) }
        val unsure = JevStepping { _, _, _, _ -> JevAnswer(reason = "low_confidence") }
        val size = { _: String -> 1000 to 2000 }
        var m = FakeModel()
        val tap = JevBrain(m, sure, Deciders.Mode.JevFirst, race = false, size = size).act("g", "img", plan, "", "r")
        assertEquals("TAP", tap.op); assertEquals("jev", tap.step); assertEquals(500.0 to 500.0, tap.point)
        assertEquals(0, m.acts)
        assertEquals("BACK", JevBrain(m, unsure, Deciders.Mode.JevFirst, race = false, size = size).act("g", "img", plan, "", "r").op)
        // racing: Jev's sure answer wins over the slower model
        m = FakeModel(wait = 10_000)
        assertEquals("jev", JevBrain(m, sure, Deciders.Mode.JevFirst, race = true, size = size).act("g", "img", plan, "", "r").step)
        // model first: Jev isn't asked while the model answers
        m = FakeModel()
        assertEquals("BACK", JevBrain(m, sure, Deciders.Mode.ModelFirst, race = false, size = size).act("g", "img", plan, "", "r").op)
        // Jev only and unsure: the step goes to the person; no plan yet: nothing for Jev to pick from
        val only = JevBrain(m, unsure, Deciders.Mode.JevOnly, race = false, size = size)
        assertEquals(0.0, only.act("g", "img", plan, "", "r").presentProb!!, 0.0)
        // a refusal on the person's side: told once, then Jev sits out
        var notices = 0
        val refused = JevBrain(FakeModel(), { _, _, _, _ -> JevAnswer(reason = "key_invalid") }, Deciders.Mode.JevFirst, false, size) { notices++ }
        repeat(2) { assertEquals("BACK", refused.act("g", "img", plan, "", "r").op) }
        assertEquals(1, notices)
    }
}
