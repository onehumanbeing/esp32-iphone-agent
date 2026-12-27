package ai.manina.agent.api

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * A sign-in waiting for the browser (App.login), app-wide rather than a screen's: switching to the browser, a rebuilt
 * screen or the app being restarted doesn't lose it. Its port, state and start time are kept ([load], [save]) and
 * bound again at the next launch ([resume]), so the page already open in the browser still reaches the app.
 *
 * The server listens until the page posts or the person cancels (LoginServer: a closed one turns Allow into "can't
 * reach this page"). [WAIT_MS] only ends the foreground notice that keeps the app alive in the background ([keepAlive])
 * and turns "finish signing in" into "continue signing in", which opens the same page again.
 */
class LoginWait(
    private val load: () -> String?,
    private val save: (String?) -> Unit,
    private val scope: CoroutineScope,
    /** Saves the account; a throw is shown as [Status.Failed]. */
    private val signedIn: suspend (LoginCallback) -> Unit,
    private val keepAlive: (Boolean) -> Unit = {},
    private val now: () -> Long = System::currentTimeMillis,
    private val bind: (Int, String) -> LoginServer = { port, state -> LoginServer(port, state) },
    private val waitMs: Long = WAIT_MS,
) {
    sealed class Status {
        object Idle : Status()
        /** The page is open: the person signs in there. */
        data class Waiting(val since: Long) : Status()
        /** Past [WAIT_MS]: still listening, offered as "continue signing in". */
        object Continue : Status()
        data class Failed(val message: String) : Status()
    }

    internal data class Pending(val port: Int, val state: String, val since: Long) {
        fun encode() = "$port|$state|$since"

        companion object {
            fun decode(s: String?): Pending? {
                val p = s?.split('|')?.takeIf { it.size == 3 } ?: return null
                return Pending(p[0].toIntOrNull() ?: return null, p[1].ifEmpty { return null }, p[2].toLongOrNull() ?: return null)
            }
        }
    }

    private val state = MutableStateFlow<Status>(Status.Idle)
    val status: StateFlow<Status> = state
    private var server: LoginServer? = null
    private var waiting: Job? = null
    private var clock: Job? = null

    val pending: Boolean get() = state.value is Status.Waiting || state.value is Status.Continue

    /**
     * Sign in, or continue signing in: the server to open the page for. While one is pending it is the same port and
     * state (a new pair would turn the page already open into a dead link), and its wait starts again.
     */
    @Synchronized
    fun begin(): LoginServer {
        val open = server?.takeIf { it.isOpen && waiting?.isActive == true }
        if (open != null) { startClock(now()); return open }
        val kept = Pending.decode(load())?.takeIf { fresh(it) }
        val s = kept?.let { runCatching { bind(it.port, it.state) }.getOrNull() } ?: bind(0, LoginServer.newState())
        listen(s, now())
        return s
    }

    /** At launch: a sign-in left pending by a process that ended is listened for again, on its own port and state. */
    @Synchronized
    fun resume() {
        if (server != null) return
        val kept = Pending.decode(load()) ?: return
        if (!fresh(kept)) { save(null); return }
        // Its port taken by now: the page open in the browser can't reach the app; "continue" opens a new one.
        val s = runCatching { bind(kept.port, kept.state) }.getOrNull()
        if (s == null) { state.value = Status.Continue; return }
        listen(s, kept.since)
    }

    @Synchronized
    fun cancel() {
        clock?.cancel(); waiting?.cancel() // first, so the closed socket below reads as a cancel
        server?.close(); server = null
        save(null); keepAlive(false)
        state.value = Status.Idle
    }

    private fun fresh(p: Pending) = now() - p.since in 0 until KEEP_MS

    private fun listen(s: LoginServer, since: Long) {
        server = s
        save(Pending(s.port, s.state, since).encode())
        waiting = scope.launch {
            val cb = try { s.await() } catch (e: CancellationException) { throw e } catch (e: Exception) { null }
            if (cb == null) return@launch // closed: a cancel or a new sign-in
            synchronized(this@LoginWait) { clock?.cancel(); server = null; save(null) }
            keepAlive(false)
            state.value = try { signedIn(cb); Status.Idle } catch (e: CancellationException) { throw e } catch (e: Exception) {
                Status.Failed(e.message ?: e.toString())
            }
        }
        startClock(since)
    }

    /** The page's wait from [since]: kept alive and shown as waiting for [waitMs] ([WAIT_MS]), then "continue signing in". */
    private fun startClock(since: Long) {
        clock?.cancel()
        val left = waitMs - (now() - since)
        if (left <= 0) { keepAlive(false); state.value = Status.Continue; return }
        state.value = Status.Waiting(since)
        keepAlive(true)
        clock = scope.launch {
            delay(left)
            keepAlive(false)
            if (state.value is Status.Waiting) state.value = Status.Continue
        }
    }

    companion object {
        /**
         * How long the app stays alive in the background for the page, then asks to continue: 10 minutes. Choosing an
         * account, an email code or a slow network take minutes; past 10 the sign-in has more likely been left.
         */
        const val WAIT_MS = 10 * 60_000L

        /** A pending sign-in kept across restarts for a day, then dropped: far above any real sign-in. */
        const val KEEP_MS = 24 * 60 * 60_000L
    }
}
