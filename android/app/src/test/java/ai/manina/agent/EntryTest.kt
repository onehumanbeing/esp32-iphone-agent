package ai.manina.agent

import ai.manina.agent.data.SavedIntent
import ai.manina.agent.entry.Entry
import ai.manina.agent.entry.EntryRequest
import ai.manina.agent.entry.WidgetState
import ai.manina.agent.run.RunState
import ai.manina.agent.run.Step
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class EntryTest {
    @Test fun parsesLinks() {
        assertEquals(EntryRequest.Quick, Entry.parse("manina://quick"))
        assertEquals(EntryRequest.Review("3f2a-9c_1"), Entry.parse("manina://run/3f2a-9c_1"))
        assertEquals(EntryRequest.Key("hsk_live_abc"), Entry.parse("manina://key?x=1&k=hsk_live_abc"))
        assertEquals(EntryRequest.Key("hsk_live_a b"), Entry.parse("manina://key?k=hsk_live_a%20b"))
    }

    @Test fun openLinkOnlyOpensTheApp() {
        // The "Signed in" page links back with it; the manifest's BROWSABLE manina filter lets the browser open it.
        assertEquals("manina://open", Entry.OPEN_LINK)
        assertNull(Entry.parse(Entry.OPEN_LINK))
        assertNull(Entry.from("android.intent.action.VIEW", Entry.OPEN_LINK, null, null))
    }

    @Test fun refusesOtherLinks() {
        assertNull(Entry.parse("iphoneagent://quick"))
        assertNull(Entry.parse("https://manina.ai/run/1"))
        assertNull(Entry.parse("manina://run/..%2F..%2Fshared_prefs"))
        assertNull(Entry.parse("manina://run/../x"))
        assertNull(Entry.parse("manina://run/"))
        assertNull(Entry.parse("manina://key"))
        assertNull(Entry.parse("manina://nope"))
        assertNull(Entry.parse("not a uri"))
    }

    @Test fun readsActions() {
        assertEquals(EntryRequest.Quick, Entry.from(Entry.ACTION_QUICK, null, null, null))
        assertEquals(EntryRequest.Run(null, "i1"), Entry.from(Entry.ACTION_RUN, null, " ", "i1"))
        assertEquals(EntryRequest.Run("Set a timer", null), Entry.from(Entry.ACTION_RUN, null, " Set a timer ", ""))
        assertEquals(EntryRequest.Quick, Entry.from("android.intent.action.VIEW", "manina://quick", null, null))
        assertNull(Entry.from("android.intent.action.MAIN", null, "goal from a harness", null))
    }

    /** The finished notification's Retry and Continue: a run id that names a folder, nothing else. */
    @Test fun readsRunActions() {
        assertEquals(EntryRequest.Retry("r-1"), Entry.from(Entry.ACTION_RETRY, null, null, null, "r-1"))
        assertEquals(EntryRequest.Continue("r_2"), Entry.from(Entry.ACTION_CONTINUE, null, null, null, "r_2"))
        assertNull(Entry.from(Entry.ACTION_RETRY, null, null, null, "../x"))
        assertNull(Entry.from(Entry.ACTION_CONTINUE, null, null, null, null))
    }

    private val a = SavedIntent("a", "A", "open a")
    private val b = SavedIntent("b", "B", "open b")
    private val c = SavedIntent("c", "C", "open c")
    private val d = SavedIntent("d", "D", "open d")

    @Test fun ranksByRunsThenListOrder() {
        val goals = listOf("open c", "open b", "open c ", "something else")
        assertEquals(listOf("c", "b", "a", "d"), Entry.ranked(listOf(a, b, c, d), goals).map { it.id })
        assertEquals(listOf("a", "b"), Entry.ranked(listOf(a, b), emptyList()).map { it.id })
    }

    @Test fun lastIntentIsTheNewestMatchingRun() {
        assertEquals("b", Entry.last(listOf(a, b, c), listOf("typed", "open b", "open c"))?.id)
        assertEquals("a", Entry.last(listOf(a, b), listOf("typed"))?.id)
        assertNull(Entry.last(emptyList(), listOf("open a")))
    }

    @Test fun widgetState() {
        val running = RunState("r", "Set a timer", steps = listOf(Step(0, "plan", ""), Step(1, "tap", ""), Step(2, "tap", "")))
        assertEquals(WidgetState(WidgetState.Kind.Running, 2, "Set a timer"), WidgetState.of(true, running, null, null))
        assertEquals(WidgetState(WidgetState.Kind.Setup), WidgetState.of(false, null, "done", "x"))
        assertEquals(WidgetState(WidgetState.Kind.Ready, goal = "Set a timer", lastOk = true),
            WidgetState.of(true, running.copy(status = "done"), null, null))
        assertEquals(WidgetState(WidgetState.Kind.Ready, goal = "x", lastOk = false), WidgetState.of(true, null, "stopped", "x"))
        assertEquals(WidgetState(WidgetState.Kind.Ready), WidgetState.of(true, null, null, null))
    }
}
