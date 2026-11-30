package ai.manina.agent

import ai.manina.agent.data.IntentStore
import ai.manina.agent.data.RunStore
import ai.manina.agent.data.SavedIntent
import ai.manina.agent.run.RunState
import ai.manina.agent.run.Step
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.nio.file.Files

class StoreTest {
    @Test fun runsRoundTripNewestFirst() {
        val runs = RunStore(Files.createTempDirectory("runs").toFile())
        val step = Step(1, "TAP", "点WLAN", "", 0.9, "tap", 500, 250)
        runs.save(RunState("a", "old", "done", "1. x", listOf(step)), 1_000, noBoard = false)
        runs.save(RunState("b", "new", "error", message = "boom"), 2_000, noBoard = true)
        runs.frame("a", 1, byteArrayOf(1, 2, 3))
        val list = runs.list()
        assertEquals(listOf("b", "a"), list.map { it.id })
        assertEquals(step, list[1].steps[0])
        assertEquals(true, list[0].noBoard)
        assertEquals(runs.get("a")?.frame(1), list[1].cover)
        runs.deleteAll(failedOnly = true)
        assertEquals(listOf("a"), runs.list().map { it.id })
        runs.delete("a")
        assertNull(runs.get("a"))
    }

    @Test fun intentsUpsertAndDelete() {
        var saved: String? = null
        val store = IntentStore({ saved }, { saved = it })
        val i = SavedIntent(name = "WLAN", prompt = "打开WLAN")
        store.upsert(i)
        store.upsert(i.copy(steps = "打开设置\n点WLAN"))
        assertEquals(listOf(i.copy(steps = "打开设置\n点WLAN")), store.list())
        store.delete(i.id)
        assertEquals(emptyList<SavedIntent>(), store.list())
    }
}
