package ai.manina.agent.data

import ai.manina.agent.run.RunState
import ai.manina.agent.run.Step
import ai.manina.agent.run.StepClock
import ai.manina.agent.run.StepTiming
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File
import java.nio.file.Files

class RunTimingTest {
    private val tmp = Files.createTempDirectory("timing").toFile()
    private val store = RunStore(tmp)
    private val timing = StepTiming(frame = 40, check = 10, llm = 900, hid = 300, other = 50)
    private val step = Step(1, "TAP", "点WLAN", "", 0.9, "tap", 500, 250, t = 1_764_480_001.5, timing = timing)

    private fun saved(): SavedRun {
        store.save(RunState("r", "x", "done", steps = listOf(step)), 1_764_480_000_000, false)
        return store.get("r")!!
    }

    @Test fun clockSplitsTheStep() {
        var now = 1_000L
        val c = StepClock { now }
        c.frame { now += 40 }
        c.check { now += 10 }
        c.actions { now += 100; c.model { now += 500 }; c.waiting { now += 9_000 }; now += 200 }
        now += 50
        assertEquals(StepTiming(frame = 40, check = 10, llm = 500, hid = 300, other = 50), c.timing())
        assertEquals(1.0, c.t, 0.0)
    }

    @Test fun timingAndTimeRoundTrip() {
        assertEquals(step, saved().steps.single())
    }

    @Test fun oldRunsStillLoad() {
        File(store.dir("old"), "run.json").writeText(JSONObject().put("id", "old").put("goal", "g").put("status", "done")
            .put("steps", JSONArray().put(JSONObject().put("n", 1).put("op", "TAP").put("text", "a").put("action", "tap").put("x", 1).put("y", 2))).toString())
        val s = store.get("old")!!.steps.single()
        assertNull(s.t)
        assertNull(s.timing)
        assertEquals(1, s.x)
    }

    @Test fun traceCarriesIosTimingKeys() {
        val run = saved()
        val line = TraceFormat.jsonl(run).trim().lines().map(::JSONObject).first { it.optString("kind") == "step" && it.optString("action") == "tap" }
        assertEquals(1_764_480_001.5, line.getDouble("t"), 0.0)
        assertEquals(900, line.getJSONObject("timing").getInt("llm_ms"))
        assertEquals(0.3, line.getDouble("act_s"), 1e-9)
        // iOS's extra parts fold in as iOS's review reads them
        assertEquals(StepTiming(1, 2 + 3, 4, 5, 6 + 7 + 8), StepTiming.from(JSONObject("""{"frame_ms":1,"verdict_ms":2,"landing_ms":3,"llm_ms":4,"hid_ms":5,"other_ms":6,"lead_ms":7,"housekeeping_ms":8}""")))
    }

    @Test fun fixPointIsKeptAsIosCgPoint() {
        val run = saved()
        RunReview.save(run, listOf(DraftStep(step, verdict = false, fix = 620 to 140)))
        val entry = JSONObject(File(run.dir, RunReview.FILE).readText()).getJSONArray("steps").getJSONObject(0)
        assertEquals("[620,140]", entry.getJSONArray("fix").toString())
        val back = RunReview.load(run).single()
        assertEquals(620 to 140, back.fix)
        assertEquals(step, back.step)
        // an iPhone's review.json: fractional CGPoint
        val ios = """{"steps":[{"action":"{\"action\":\"tap\",\"x\":1,\"y\":2}","verdict":false,"fix":[100.4,899.6],"note":"","uncertain":false,"inserted":false,"t":5.5}]}"""
        val d = RunReview.read(ios).single()
        assertEquals(100 to 900, d.fix)
        assertEquals(5.5, d.step.t!!, 0.0)
    }
}
