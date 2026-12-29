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
