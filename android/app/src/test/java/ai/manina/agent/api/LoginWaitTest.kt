package ai.manina.agent.api

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.HttpURLConnection
import java.net.ServerSocket
import java.net.URL

/** The sign-in's wait driven through its real 127.0.0.1 server with a made-up session, as the page posts it. */
class LoginWaitTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var kept: String? = null
    private val got = mutableListOf<LoginCallback>()
    private val alive = mutableListOf<Boolean>()
    private var clock = 1_000_000L

    private fun wait(waitMs: Long = LoginWait.KEEP_MS) = LoginWait({ kept }, { kept = it }, scope, { got += it }, { alive += it }, { clock }, waitMs = waitMs)

    @After fun stop() = scope.cancel()

    /** The page's post: 200 when the app took it. */
    private fun post(port: Int, state: String): Int {
        val c = URL("http://127.0.0.1:$port/callback").openConnection() as HttpURLConnection
        c.requestMethod = "POST"; c.doOutput = true; c.connectTimeout = 2_000; c.readTimeout = 2_000
        c.outputStream.use { it.write("state=$state&token_kind=manina&session_token=made-up&email=test%40example.com".toByteArray()) }
        return c.responseCode.also { c.disconnect() }
    }

    private fun idle(w: LoginWait) = runBlocking { withTimeout(5_000) { w.status.first { it == LoginWait.Status.Idle } } }

    @Test fun aPostSignsInAndEndsTheWait() {
        val w = wait()
        val s = w.begin()
        assertTrue(w.status.value is LoginWait.Status.Waiting)
        assertEquals(listOf(true), alive)
        assertEquals(200, post(s.port, s.state))
        idle(w)
        assertEquals("made-up", got.single().refreshToken)
        assertNull(kept)
        assertEquals(false, alive.last())
    }

    @Test fun aRestartedAppListensOnTheSamePortAndState() {
        val first = wait().begin()
        val port = first.port; val state = first.state
        first.close() // the process ended
        clock += 3 * 60_000 // three minutes in the browser
        val again = wait()
        again.resume()
        assertTrue(again.status.value is LoginWait.Status.Waiting)
        assertEquals(200, post(port, state)) // the page already open still reaches the app
        idle(again)
        assertEquals(1, got.size)
    }

    @Test fun pastTheWaitItOffersToContinueOnTheSamePage() {
        val w = wait(waitMs = 300)
        val s = w.begin()
        runBlocking { withTimeout(5_000) { w.status.first { it == LoginWait.Status.Continue } } }
        assertEquals(false, alive.last()) // the notice ends; the server keeps listening
        val same = w.begin() // continue signing in
        assertEquals(s.port, same.port); assertEquals(s.state, same.state)
        assertTrue(w.status.value is LoginWait.Status.Waiting)
        assertEquals(200, post(s.port, s.state))
        idle(w)
    }

    @Test fun theSignedInPageLinksBackToTheApp() {
        assertTrue(LoginServer.SIGNED_IN, LoginServer.SIGNED_IN.contains("<a href=\"manina://open\""))
    }

    @Test fun anHourInTheBrowserIsStillWaiting() {
        // Past the old 10-minute wait, in the same process and after a restart: still waiting, notice up.
        val w = wait()
        val s = w.begin()
        clock += 60 * 60_000
        assertTrue(w.status.value is LoginWait.Status.Waiting)
        assertEquals(listOf(true), alive)
        s.close() // the process ended
        val again = wait()
        again.resume()
        assertTrue(again.status.value is LoginWait.Status.Waiting)
        assertEquals(true, alive.last())
        assertEquals(200, post(s.port, s.state))
        idle(again)
        assertEquals(false, alive.last())
    }

    @Test fun aRestartPastTheWaitStillListensAndOffersToContinue() {
        val first = wait(waitMs = 10 * 60_000).begin()
        first.close()
        clock += 11 * 60_000
        val again = wait(waitMs = 10 * 60_000)
        again.resume()
        assertEquals(LoginWait.Status.Continue, again.status.value)
        assertEquals(200, post(first.port, first.state))
        idle(again)
    }

    @Test fun aTakenPortAsksToContinueOnANewPage() {
        val first = wait().begin()
        first.close()
        ServerSocket(first.port, 1, java.net.InetAddress.getByName("127.0.0.1")).use {
            val again = wait()
            again.resume()
            assertEquals(LoginWait.Status.Continue, again.status.value)
            val next = again.begin()
            assertNotEquals(first.port, next.port)
            assertEquals(200, post(next.port, next.state))
            idle(again)
        }
    }

    @Test fun aDayOldSignInIsDroppedAndCancelEndsIt() {
        wait().begin().close()
        clock += LoginWait.KEEP_MS + 1
        val again = wait()
        again.resume()
        assertEquals(LoginWait.Status.Idle, again.status.value)
        assertNull(kept)
        val w = wait()
        val s = w.begin()
        w.cancel()
        assertEquals(LoginWait.Status.Idle, w.status.value)
        assertNull(kept)
        assertTrue(!s.isOpen)
    }

    @Test fun aWrongStateIsRefusedAndWaitedPast() {
        val w = wait()
        val s = w.begin()
        assertEquals(400, post(s.port, "0".repeat(48)))
        assertTrue(w.status.value is LoginWait.Status.Waiting)
        assertEquals(200, post(s.port, s.state))
        idle(w)
    }
}
