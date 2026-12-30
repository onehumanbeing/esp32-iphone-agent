package ai.manina.agent

import ai.manina.agent.data.replaceRunFile
import ai.manina.agent.trial.HeldLease
import ai.manina.agent.trial.TrialWire
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

class RunSnapshotTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun onlyTheActiveLocalTaskCanResume() {
        val store = ai.manina.agent.data.RunStore(temp.newFolder())
        val state = ai.manina.agent.run.RunState(java.util.UUID.randomUUID().toString(), "Read the label",
            plan = "Read", steps = listOf(ai.manina.agent.run.Step(1, "OPEN", "Open")))
        store.save(state, 123L, false)
        assertNull(store.interrupted())
        store.checkpoint(state.id, true, "type")
        val first = store.interrupted()!!
        assertEquals(state, first.state())
        assertTrue(first.free)
        assertEquals(123L, first.run.startedAt)
        assertEquals("type", first.pending)
        store.checkpoint(state.id, true)
        assertEquals("", store.interrupted()!!.pending)
        store.save(state.copy(status = "done"), 123L, false)
        assertNull(store.interrupted())
        store.save(state, 123L, false)
        File(store.dir(state.id), ".imported").createNewFile()
        assertNull(store.interrupted())
        store.clearCheckpoint()
        assertNull(store.interrupted())
    }

    @Test fun onlyMatchingOpenLeasesAreHeldForRecovery() {
        val held = HeldLease.decode(HeldLease("example", "fixture", 20, 123L, run = "active", generation = 2).encode())!!
        val reply = org.json.JSONObject().put("allowed", true).put("generation", 2).put("remaining_seconds", 30)
        assertTrue(held.permits("active", reply))
        assertFalse(held.permits("different", reply))
        assertFalse(held.permits("active", reply.put("generation", 3)))
        assertFalse(held.permits("active", reply.put("generation", 2).put("remaining_seconds", 0)))
        assertFalse(held.permits("active", reply.put("remaining_seconds", 1).put("allowed", false)))
        assertTrue(HeldLease.decode(held.encode())!!.resumable("active"))
        assertFalse(held.resumable("other"))
        assertFalse(HeldLease.decode(held.encode("{}"))!!.resumable("active"))
        assertFalse(HeldLease.decode("example\nfixture\n20\n123\n")!!.resumable("active"))
    }

    @Test fun failedWriteKeepsPreviousSnapshot() {
        val dir = temp.newFolder()
        replaceRunFile(dir) { it.write(1) }
        val file = File(dir, "run.json")
        assertThrows(IOException::class.java) {
            replaceRunFile(dir) { it.write(2); throw IOException() }
        }
        assertArrayEquals(byteArrayOf(1), file.readBytes())
        assertEquals(listOf("run.json"), dir.list()?.toList())
        replaceRunFile(dir) { it.write(3) }
        assertArrayEquals(byteArrayOf(3), file.readBytes())
    }

    @Test fun interruptedReleaseKeepsTheActualOutcome() {
        for (status in listOf("done", "stopped", "board", "needs", "error")) {
            val end = TrialWire.runEnd(status, 8, "1.0")
            val held = HeldLease("example", "fixture", 42, 100L)
            val restored = HeldLease.decode(held.encode(end.toString()))!!
            val result = restored.outcome(5, "1.1") { _, _ -> error("already finished") }
            for (field in listOf("outcome", "reason", "steps", "app_version")) assertEquals(end.get(field), result.get(field))
            assertEquals("settlement_interrupted", result.getString("error"))
        }
    }

    @Test fun onlyTheMatchingProcessIsConsidered() {
        val held = HeldLease.decode(HeldLease("example", "fixture", 42, 100L).encode())!!
        val end = held.outcome(3, "1.0") { pid, since ->
            assertEquals(42, pid)
            assertEquals(100L, since)
            "crash"
        }
        assertEquals("crash", end.getString("error"))
        assertEquals("app_restart", end.getString("reason"))
        assertEquals(3, end.getInt("steps"))
        assertEquals(setOf("outcome", "reason", "stage", "steps", "app_version", "error"), end.keys().asSequence().toSet())
        assertNull(HeldLease.decode("invalid"))
        assertNotNull(HeldLease.decode("example\nfixture"))
    }
}
