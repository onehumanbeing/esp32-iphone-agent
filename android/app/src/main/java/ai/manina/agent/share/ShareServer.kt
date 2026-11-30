// The LAN end of "Share screen with the computer": a TCP port that only a CLI holding this session's key gets
// through (ScreenProto.accept), then a JPEG whenever the screen changed and a tick 4 times a second when it didn't,
// so the CLI knows its last picture is current. One computer at a time: a new one replaces the old.
// Plain threads and java.net, unit tested on the JVM (ShareServerTest).
package ai.manina.agent.share

import android.util.Log
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException

/** What gets sent: the screen's frame counter, and the newest frame as a JPEG with its rotation. */
interface FrameSource {
    val count: Long
    fun jpeg(): Pair<ByteArray, Int>?
}

class ShareServer(
    private val key: ByteArray,
    private val source: FrameSource,
    /** The status JSON (`{"w","h","rot","pointer"}`) sent when a computer connects. */
    private val status: () -> String,
    /** A computer connected (true) or left (false). */
    private val onClient: (Boolean) -> Unit = {},
    private val now: () -> Long = System::currentTimeMillis,
) {
    companion object {
        private const val TAG = "Manina"
        const val TICK_MS = 250L
        private const val POLL_MS = 40L
        /** The CLI pings every 2 s: a link quiet this long is gone. */
        const val QUIET_MS = 6_000
    }

    private val socket = ServerSocket(0)
    val port: Int get() = socket.localPort
    @Volatile private var client: Client? = null
    @Volatile private var closed = false

    fun start() = Thread({ acceptLoop() }, "share-accept").apply { isDaemon = true }.start()

    val connected get() = client != null

    /** Ends the session with [reason] for the CLI (busy, stopped) and closes the port. */
    fun stop(reason: String) {
        closed = true
        client?.end(reason)
        runCatching { socket.close() }
    }

    private fun acceptLoop() {
        while (!closed) {
            val s = try { socket.accept() } catch (e: SocketException) { return }
            Thread({ serve(s) }, "share-client").apply { isDaemon = true }.start()
        }
    }

    private fun serve(s: Socket) {
        val c = try {
            s.soTimeout = QUIET_MS
            s.tcpNoDelay = true
            val input = BufferedInputStream(s.getInputStream())
            val out = BufferedOutputStream(s.getOutputStream(), 64 * 1024)
            Client(s, ScreenProto.accept(input, out, key).first)
        } catch (e: Exception) {
            Log.i(TAG, "share: refused a connection (${e.message})") // no key, a scanner, an old offer
            runCatching { s.close() }
            return
        }
        client?.end("another computer is watching now")
        client = c
        onClient(true)
        Thread({ c.readLoop() }, "share-read").apply { isDaemon = true }.start()
        c.sendLoop()
        if (client === c) { client = null; onClient(false) }
    }

    private inner class Client(private val s: Socket, private val session: ScreenProto.Session) {
        @Volatile private var open = true

        fun end(reason: String) {
            if (!open) return
            runCatching { session.send(ScreenProto.MSG_END, reason.toByteArray()) }
            close()
        }

        private fun close() { open = false; runCatching { s.close() } }

        /** Pings keep it open; anything that doesn't authenticate, or silence, closes it. */
        fun readLoop() {
            try { while (open) session.recv() } catch (e: Exception) { close() }
        }

        fun sendLoop() {
            try {
                session.send(ScreenProto.MSG_STATUS, status().toByteArray())
                var sent = -1L
                var ticked = 0L
                while (open) {
                    val n = source.count
                    val t = now()
                    if (n != sent) {
                        // Stamped when taken: a tick after it never claims an older picture is current.
                        source.jpeg()?.let { (jpeg, rot) -> session.send(ScreenProto.MSG_FRAME, ScreenProto.frameBody(t, rot, jpeg)) }
                        sent = n
                    } else if (t - ticked >= TICK_MS) {
                        session.send(ScreenProto.MSG_TICK, ScreenProto.le64(t))
                        ticked = t
                    }
                    Thread.sleep(POLL_MS)
                }
            } catch (e: Exception) {
                close()
            }
        }
    }
}

/** This phone's LAN addresses (IPv4, Wi-Fi first) with [port], for the offer. */
fun lanAddresses(port: Int): List<String> {
    val all = runCatching { NetworkInterface.getNetworkInterfaces().toList() }.getOrDefault(emptyList())
        .filter { runCatching { it.isUp && !it.isLoopback }.getOrDefault(false) }
        .sortedBy { if (it.name.startsWith("wlan") || it.name.startsWith("ap")) 0 else 1 }
        .flatMap { i -> i.inetAddresses.toList().filter { it is java.net.Inet4Address && it.isSiteLocalAddress } }
    return all.map { a: InetAddress -> "${a.hostAddress}:$port" }.distinct()
}
