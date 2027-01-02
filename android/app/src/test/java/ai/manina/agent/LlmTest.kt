package ai.manina.agent

import ai.manina.agent.act.AUTO_MIN_OP_PROB
import ai.manina.agent.act.decide
import ai.manina.agent.api.Ask
import ai.manina.agent.model.LlmBrain
import ai.manina.agent.model.LlmClient
import ai.manina.agent.model.ModelSettings
import ai.manina.agent.model.Prompts
import ai.manina.agent.model.Provider
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class LlmTest {
    @Test fun requestBody() {
        val b = LlmClient("https://api.example.com/v1/", "k", JSONObject("""{"enable_thinking": false, "temperature": 0.2}"""))
            .body("m1", "SYS", "hello", "QUJD")
        assertEquals("m1", b.getString("model"))
        assertTrue(b.getBoolean("stream"))
        assertEquals(0.2, b.getDouble("temperature"), 0.0) // extra body wins
        assertFalse(b.getBoolean("enable_thinking"))
        val msgs = b.getJSONArray("messages")
        assertEquals("SYS", msgs.getJSONObject(0).getString("content"))
        val content = msgs.getJSONObject(1).getJSONArray("content")
        assertEquals("data:image/jpeg;base64,QUJD", content.getJSONObject(0).getJSONObject("image_url").getString("url"))
        assertEquals("hello", content.getJSONObject(1).getString("text"))
        assertFalse(b.has("thinking"))
        val ds = LlmClient("https://api.deepseek.com", "k").body("deepseek-chat", "s", "t", null)
        assertEquals("disabled", ds.getJSONObject("thinking").getString("type"))
        assertEquals(1, ds.getJSONArray("messages").getJSONObject(1).getJSONArray("content").length())
        // DeepSeek Flash through OpenRouter: its own field, unless Extra body sets one
        fun onOpenRouter(model: String, extra: String = "{}") =
            LlmClient("https://openrouter.ai/api/v1", "k", JSONObject(extra)).body(model, "s", "t", null)
        for (m in listOf("deepseek/deepseek-v4.1-flash", "~deepseek/deepseek-flash-latest"))
            assertFalse(m, onOpenRouter(m).getJSONObject("reasoning").getBoolean("enabled"))
        assertEquals("low", onOpenRouter("deepseek/deepseek-v4.1-flash", """{"reasoning": {"effort": "low"}}""")
            .getJSONObject("reasoning").getString("effort"))
        assertFalse(onOpenRouter("deepseek/deepseek-v4.1-flash", """{"reasoning_effort": "low"}""").has("reasoning"))
        assertFalse(onOpenRouter("qwen/qwen3.8-max-prime").has("reasoning"))
        // DeepSeek, by any host: text first
        val dsImg = LlmClient("https://tokenhub.example/v1", "k").body("deepseek-v4.1-flash", "s", "t", "QUJD")
            .getJSONArray("messages").getJSONObject(1).getJSONArray("content")
        assertEquals("t", dsImg.getJSONObject(0).getString("text"))
        assertEquals("image_url", dsImg.getJSONObject(1).getString("type"))
    }

    @Test fun stream() {
        val sse = """
            data: {"choices":[{"delta":{"role":"assistant"}}]}

            data: {"choices":[{"delta":{"reasoning_content":"hmm"}}]}
            data: {"choices":[{"delta":{"content":"{\"op\": "}}]}
            data: {"choices":[{"delta":{"content":"\"BACK\"}"}}]}
            data: [DONE]
        """.trimIndent()
        var tokens = 0
        assertEquals("""{"op": "BACK"}""", LlmClient.readStream(sse.reader().buffered()) { tokens++ })
        assertEquals(1, tokens)
        assertEquals("red", LlmClient.messageText(JSONObject("""{"choices":[{"message":{"content":"red"}}]}""")))
        assertEquals("ab", LlmClient.messageText(JSONObject("""{"choices":[{"message":{"content":[{"type":"text","text":"a"},{"type":"text","text":"b"}]}}]}""")))
    }

    @Test fun models() {
        val (ids, _) = LlmClient.parseModels("""{"data":[{"id":"a"},{"id":"b"},{"id":"a"}]}""", false)
        assertEquals(listOf("a", "b"), ids)
        val or = """{"data":[
            {"id":"x/vision:free","architecture":{"input_modalities":["text","image"],"output_modalities":["text"]},"pricing":{"prompt":"0","completion":"0"}},
            {"id":"x/paid","architecture":{"input_modalities":["image"],"output_modalities":["text"]},"pricing":{"prompt":"0.1","completion":"0.2"}},
            {"id":"x/text","architecture":{"input_modalities":["text"],"output_modalities":["text"]}},
            {"id":"x/guard-v","architecture":{"input_modalities":["image"],"output_modalities":["text"]}}]}"""
        val (orIds, free) = LlmClient.parseModels(or, true)
        assertEquals(listOf("openrouter/auto", "x/vision:free", "x/paid"), orIds)
        assertEquals(setOf("x/vision:free"), free)
        assertEquals("Incorrect API key", LlmClient.short("""{"error":{"message":"Incorrect API key","code":"invalid_api_key"}}"""))
        assertEquals("model", LlmClient.error(401, "{}").kind)
    }

    @Test fun parseReplies() {
        val tap = LlmBrain.parseStep("""```json
            {"think": "The search box is at the top.", "step": "Tap the search box", "op": "TAP", "x": 500, "y": 120}
            ```""")!!
        assertEquals("TAP", tap.op); assertEquals(500.0, tap.x!!, 0.0); assertEquals("Tap the search box", tap.step)
        assertEquals("SWIPE_UP", LlmBrain.parseStep("""<think>{"op":"X"}</think> {"action": "scroll", "direction": "down"}""")!!.op)
        assertEquals("SWIPE_LEFT", LlmBrain.parseStep("""{"op": "swipe", "direction": "left"}""")!!.op)
        val point = LlmBrain.parseStep("""Sure! {"op": "click", "point": [250, "800"]} done""")!!
        assertEquals("TAP", point.op); assertEquals(800.0, point.y!!, 0.0)
        assertEquals("微信", LlmBrain.parseStep("""{"op": "OPEN", "app": "微信"}""")!!.app)
        assertEquals("a \"b\" }", LlmBrain.parseStep("""{"op": "TYPE", "text": "a \"b\" }"}""")!!.text)
        assertEquals("HANDBACK", LlmBrain.parseStep("""{"op": "fail", "reason": "needs a login"}""")!!.op)
        assertNull(LlmBrain.parseStep("""{"op": "TAP"}""")) // no point
        assertNull(LlmBrain.parseStep("I am not sure."))
        // The iOS format, for a model that keeps to it.
        assertEquals(LlmBrain.parseStep("THINK: x\nDO: tap 152 362")!!.y!!, 362.0, 0.0)
        assertEquals("SWIPE_UP", LlmBrain.parseStep("DO: swipe 500 800 500 300")!!.op)
        assertEquals("all set", LlmBrain.parseStep("THINK: ok\nDO: done all set")!!.answer)
    }

    @Test fun actResults() {
        val tap = LlmBrain.toActResult(LlmBrain.parseStep("""{"step": "Tap Send", "op": "TAP", "x": 500, "y": 250}""")!!, 540, 1200)
        val d = decide(tap, AUTO_MIN_OP_PROB)
        assertEquals("tap", d.kind); assertEquals(270.0, d.x, 0.01); assertEquals(300.0, d.y, 0.01)
        assertEquals("Tap Send", tap.text)
        fun kind(json: String) = decide(LlmBrain.toActResult(LlmBrain.parseStep(json)!!, 540, 1200), AUTO_MIN_OP_PROB)
        assertEquals("done", kind("""{"op": "DONE", "answer": "sent"}""").kind)
        assertEquals("back", kind("""{"op": "BACK"}""").kind)
        assertEquals("up", kind("""{"op": "SWIPE_UP"}""").direction)
        assertEquals("type", kind("""{"op": "TYPE", "text": "hi"}""").kind)
        assertEquals("open", kind("""{"op": "OPEN", "app": "Clock"}""").kind)
        assertEquals("home", kind("""{"op": "HOME"}""").reason)
        assertEquals("wait", kind("""{"op": "WAIT"}""").reason)
        assertEquals("offscreen", kind("""{"op": "HANDBACK", "reason": "sign in"}""").reason)
    }

    @Test fun plans() {
        assertEquals("1. Open Clock\n2. Tap Alarm", LlmBrain.parsePlan("""{"plan": ["Open Clock", "Tap Alarm"]}"""))
        assertEquals("1. Open Clock\n2. Tap Alarm", LlmBrain.parsePlan("Here:\n1. Open Clock\n2) Tap Alarm"))
        assertTrue(LlmBrain.planQuestion("g", Ask("replan", "1. a", "h")).contains("Plan so far:\n1. a"))
        assertTrue(LlmBrain.planQuestion("g", Ask("type", step = "type hi")).contains("\"text\""))
        assertTrue(LlmBrain.actQuestion("g", "", "").contains("Plan:\n(none yet)"))
        // the gateway's act arm parses this layout (jev.step_input): Goal, "\n\nPlan:\n", "\n\nRecent actions:\n"
        val q = LlmBrain.actQuestion("Open Settings", "1. Open Settings\n2. tap \"Wi-Fi\"", "{\"action\": \"open\"} -> screen changed")
        assertTrue(Regex("\n\nPlan:\n(.*?)\n\nRecent actions:\n", RegexOption.DOT_MATCHES_ALL).containsMatchIn(q))
        assertTrue(q.startsWith("Goal: Open Settings"))
        // its reply: THINK names the plan step, DO the action in 0-1000
        val arm = LlmBrain.parseStep("THINK: Manina - tap \"Wi-Fi\"\nDO: tap 830 82")!!
        assertEquals("TAP", arm.op); assertEquals(830.0, arm.x!!, 0.0); assertEquals("tap \"Wi-Fi\"", arm.step)
    }

    @Test fun settings() {
        val plain = mutableMapOf<String, String?>()
        val secrets = mutableMapOf<String, String?>()
        val s = ModelSettings({ plain[it] }, { k, v -> plain[k] = v }, { secrets[it] }, { k, v -> secrets[k] = v })
        assertEquals(Provider.Manina, s.provider)
        assertFalse(s.ownModelReady)
        s.provider = Provider.Qwen
        assertEquals("qwen3.8-flash", s.model()) // the recommended tested model
        assertFalse(s.ownModelReady)
        s.setApiKey(" sk-1 ")
        assertEquals("sk-1", s.apiKey())
        assertTrue(s.ownModelReady)
        assertTrue(JSONObject(s.extraBody()).has("enable_thinking"))
        s.chooseModel("qwen-vl-max")
        assertEquals("""{"enable_thinking": false}""", s.extraBody()) // kept from before
        s.setPlannerModel("qwen3.8-max")
        val c = s.config()
        assertEquals("qwen3.8-max", c.plannerModel); assertEquals("qwen-vl-max", c.actorModel)
        assertTrue(c.baseUrl.contains("dashscope"))
        s.provider = Provider.Others
        assertFalse(s.isConfigured(Provider.Others))
        s.setBaseUrl("http://10.0.0.2:8000/v1")
        assertTrue(s.isConfigured(Provider.Others))
    }

    @Test fun prompts() {
        val dir = File("../../prompts/android")
        val system = Prompts.system(File(dir, "actor.md").readText(), File(dir, "app-rules.md").readText(), true)
        for (op in listOf("TAP", "SWIPE_UP", "TYPE", "OPEN", "BACK", "HOME", "WAIT", "DONE", "HANDBACK", "REMEMBER", "LEARN")) assertTrue(op, system.contains("\"$op\""))
        assertFalse(system.contains("AssistiveTouch") || system.contains("Dynamic Island") || system.contains("Spotlight"))
        assertTrue(system.endsWith("stay as specified."))
    }

    /** A 429 says which limit it is (iOS rateLimitError); a content filter isn't "unavailable" (CLAUDE.md). */
    @Test fun rateLimitsAndFilters() {
        val day = LlmClient.error(429, """{"error":{"message":"Rate limit exceeded: free-models-per-day"}}""", openRouter = true)
        assertEquals("rate_day", day.kind)
        assertEquals(LlmClient.OPENROUTER, day.code)
        assertEquals("rate_minute", LlmClient.error(429, """{"error":{"message":"slow down"}}""").kind)
        assertEquals("content", LlmClient.error(400, """{"error":{"code":"data_inspection_failed","message":"x"}}""").kind)
        assertEquals("model", LlmClient.error(500, "oops").kind)
    }

    /** Token parameter: an output limit from Extra body goes under the chosen name; none is added; auto sends it as written. */
    @Test fun tokenParameter() {
        val extra = org.json.JSONObject("""{"max_tokens": 900}""")
        val renamed = LlmClient("https://x/v1", "k", extra, "max_completion_tokens").body("m", "s", "t", null)
        assertEquals(900, renamed.getInt("max_completion_tokens"))
        assertEquals(false, renamed.has("max_tokens"))
        assertEquals(900, LlmClient("https://x/v1", "k", extra).body("m", "s", "t", null).getInt("max_tokens"))
        val none = LlmClient("https://x/v1", "k", org.json.JSONObject(), "max_tokens").body("m", "s", "t", null)
        assertEquals(false, none.has("max_tokens") || none.has("max_completion_tokens"))
    }
}
