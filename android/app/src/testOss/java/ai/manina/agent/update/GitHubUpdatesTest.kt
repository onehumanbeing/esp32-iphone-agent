package ai.manina.agent.update

import ai.manina.agent.update.UpdateState.Phase
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class GitHubUpdatesTest {
    private fun releases(vararg versions: String) = versions.joinToString(",", "[", "]") { v ->
        """{"tag_name":"android-app-$v","html_url":"https://github.com/o/r/releases/tag/android-app-$v",
           "assets":[{"name":"manina-ai-android-$v-oss.apk","browser_download_url":"https://github.com/o/r/d/$v.apk"}]}"""
    }

    private fun TestScope.updates(installed: String, now: () -> Long = { 1_000L }, fetch: () -> String) =
        GitHubUpdates(this, installed, now, fetch, StandardTestDispatcher(testScheduler))

    @Test fun newerReleaseShowsItsDownloadLink() = runTest {
        val u = updates("0.2.28") { releases("0.2.29", "0.2.28") }
        u.check(); advanceUntilIdle()
        assertEquals(UpdateState(Phase.Available, "0.2.29", "https://github.com/o/r/d/0.2.29.apk"), u.state.value)
        assertFalse(UpdatePolicy.prompt(u.state.value, running = false, asked = false)) // a link, never a dialog
    }

    @Test fun sameOrOlderReleaseShowsNothing() = runTest {
        val u = updates("0.2.28-debug") { releases("0.2.28", "0.2.27") }
        u.check(); advanceUntilIdle()
        assertEquals(UpdateState(), u.state.value)
    }

    @Test fun asksAgainOnlyAfterTheInterval() = runTest {
        var calls = 0
        var t = 1_000L
        val u = updates("0.2.28", { t }) { calls++; releases("0.2.28") }
        u.check(); advanceUntilIdle()
        u.check(); advanceUntilIdle()
        assertEquals(1, calls)
        t += GitHubUpdates.RECHECK_MS
        u.check(); advanceUntilIdle()
        assertEquals(2, calls)
    }

    @Test fun failedRequestIsTriedAgainNextTime() = runTest {
        var calls = 0
        val u = updates("0.2.28") { calls++; if (calls == 1) error("offline") else releases("0.2.30") }
        u.check(); advanceUntilIdle()
        assertEquals(UpdateState(), u.state.value)
        u.check(); advanceUntilIdle()
        assertEquals("0.2.30", u.state.value.version)
    }
}
