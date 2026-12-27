package ai.manina.agent.run

import ai.manina.agent.board.BoardError
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull

/** Share a retry budget across step boundaries, even if the next connection drops immediately. */
internal class Recovery {
    private var remaining = 2

    // The first connection is bounded separately. Reserve recovery for a previously working link.
    suspend fun <T : Any> initial(connect: suspend () -> T): T =
        withTimeoutOrNull(12_000) { connect() } ?: throw BoardError("Connection timed out.", unavailable = true)

    suspend fun reconnect(connect: suspend () -> Unit): Boolean = withTimeoutOrNull(30_000) {
        while (remaining > 0) {
            currentCoroutineContext().ensureActive()
            remaining--
            try {
                if (withTimeoutOrNull(14_000) { connect(); true } == true) return@withTimeoutOrNull true
            } catch (e: BoardError) {
                if (e.unavailable || e.uncertain) throw e
                currentCoroutineContext().ensureActive()
            }
            if (remaining > 0) delay(1000)
        }
        false
    } ?: false
}
