// The command link to the board over BLE GATT (docs/ble-protocol.md): `cmd` takes `<id> <command>`, `reply` notifies
// `<id> ok|err ...`, `status` notifies a JSON heartbeat every second.
package ai.manina.agent.board

import ai.manina.agent.R

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.content.Context
import android.os.Build
import android.util.Log
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.CancellationException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

class BoardError(message: String, val uncertain: Boolean = false, val unavailable: Boolean = false) : Exception(message)

internal object CommandReply {
    fun parse(text: String): Pair<Int, String>? {
        val id = text.substringBefore(' ').toIntOrNull() ?: return null
        return id to text.substringAfter(' ', "")
    }

    fun busy(status: String?): Boolean {
        if (status == null) return false
        val fields = runCatching { org.json.JSONObject(status) }.getOrNull() ?: return false
        return fields.optString("owner") == "cli" || fields.optInt("busy") == 1 || fields.optBoolean("busy")
    }

    fun fresh(ageMillis: Long) = ageMillis in 0L until 5000L

    fun accepted(reply: String) = reply.substringBefore(' ') == "ok"

    suspend fun await(write: CompletableDeferred<Int>, reply: CompletableDeferred<String>): String {
        if (write.await() != BluetoothGatt.GATT_SUCCESS) throw BoardError("Command write failed.")
        return reply.await().also { if (it.isBlank()) throw BoardError("Missing command reply.") }
    }

    fun deliver(text: String, pending: Map<Int, CompletableDeferred<String>>) {
        parse(text)?.let { (id, response) -> pending[id]?.complete(response) }
    }
}

/** Recheck after waiting for the writer, including between pointer commands. */
internal class BeforeWrite(val check: (String) -> Unit) : kotlin.coroutines.AbstractCoroutineContextElement(Key) {
    companion object Key : kotlin.coroutines.CoroutineContext.Key<BeforeWrite>
}

@SuppressLint("MissingPermission") // callers check BLUETOOTH_CONNECT first (Permissions.kt)
class BoardLink(private val context: Context) {
    companion object {
        private const val TAG = "Manina"
        private fun uuid(suffix: String) = UUID.fromString("6e400001-a9e8-4b1b-9c39-6d6f8a3c$suffix")
        val SERVICE: UUID = uuid("0000")
        val CMD: UUID = uuid("0001")
        val REPLY: UUID = uuid("0002")
        val STATUS: UUID = uuid("0003")
        val VIDEO: UUID = uuid("0004")
        val NET: UUID = uuid("0005")
        private val CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

        /** How long a command may take: `type` stops itself before 4 s, a swipe glide ~1 s. */
        private const val REPLY_TIMEOUT_MS = 10_000L
    }

    enum class State { Off, Connecting, Ready }

    private val _state = MutableStateFlow(State.Off)
    val state: StateFlow<State> = _state
    private val _status = MutableStateFlow<String?>(null)
    /** The last status JSON (one per second while connected). */
    val status: StateFlow<String?> = _status
    /** Unprompted `btn <verb>` lines from the board (no command id). Observers must not consume Manina's own buttons blindly. */
    private val _buttonEvents = MutableSharedFlow<String>(extraBufferCapacity = 16, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    val buttonEvents: kotlinx.coroutines.flow.SharedFlow<String> get() = _buttonEvents

    @Volatile private var gatt: BluetoothGatt? = null
    @Volatile private var cmd: BluetoothGattCharacteristic? = null
    private val ids = AtomicInteger(1)
    private val pending = ConcurrentHashMap<Int, CompletableDeferred<String>>()
    private val sendLock = Mutex()
    private val connectLock = Mutex()
    private var descriptor: Pair<BluetoothGattDescriptor, CompletableDeferred<Int>>? = null
    private var gattOp: CompletableDeferred<Int>? = null
    private var ready: CompletableDeferred<Unit>? = null

    @Volatile private var statusAt = 0L
    @Volatile var session = 0L
        private set
    fun freshStatus() = status.value != null && CommandReply.fresh(android.os.SystemClock.elapsedRealtime() - statusAt)
    fun currentDevice(address: String) = gatt?.device?.address == address
    val connected get() = _state.value == State.Ready

    /** The MTU Android negotiated (0 until it says). */
    @Volatile var mtu = 0
        private set

    /** Bytes received on `video`: only the Diagnostics bench sends any (the app never turns the stream on). */
    val videoBytes = java.util.concurrent.atomic.AtomicLong()

    /** Subscribes to `video`, which the board's `bench` needs ("err video not subscribed" otherwise). */
    suspend fun subscribeVideo() = sendLock.withLock {
        val g = gatt ?: throw BoardError(context.getString(R.string.board_not_connected))
        val ch = g.getService(SERVICE)?.getCharacteristic(VIDEO) ?: throw BoardError("this board has no video channel")
        enableNotify(g, ch)
    }

    @Volatile private var netRead: CompletableDeferred<ByteArray>? = null

    /** The board's network config JSON, `net` (encrypted read; docs/ble-protocol.md "net"): its Wi-Fi, address and
     *  per-boot token, for a firmware update over Wi-Fi (Firmware.push). */
    suspend fun readNet(): String = sendLock.withLock {
        val g = gatt ?: throw BoardError(context.getString(R.string.board_not_connected))
        val ch = g.getService(SERVICE)?.getCharacteristic(NET) ?: throw BoardError("this board has no network config")
        val r = CompletableDeferred<ByteArray>().also { netRead = it }
        if (!g.readCharacteristic(ch)) throw BoardError("couldn't read the board's network config")
        try {
            withTimeout(REPLY_TIMEOUT_MS) { r.await() }.toString(Charsets.UTF_8)
        } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
            throw BoardError("the board didn't send its network config")
        } finally { netRead = null }
    }

    /** Connects (or reconnects) to the board and waits until commands can go. */
    suspend fun connect(device: BluetoothDevice) = connectLock.withLock {
        currentCoroutineContext().ensureActive()
        if (connected && gatt?.device?.address == device.address) return@withLock
        val r = CompletableDeferred<Unit>()
        try {
            synchronized(this) {
                close()
                _state.value = State.Connecting
                ready = r
                gatt = device.connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE)
                    ?: throw BoardError(context.getString(R.string.board_unreachable))
            }
            if (withTimeoutOrNull(20_000) { r.await() } == null) throw BoardError(context.getString(R.string.board_unreachable))
        } catch (e: Exception) {
            synchronized(this) { if (ready === r) close() }
            throw e
        }
    }

    @Synchronized fun close() {
        session++
        val old = gatt
        gatt = null
        cmd = null
        mtu = 0
        main.removeCallbacksAndMessages(null)
        _state.value = State.Off
        _status.value = null
        val error = BoardError(context.getString(R.string.board_disconnected))
        ready?.completeExceptionally(error)
        ready = null
        descriptor?.second?.completeExceptionally(error)
        descriptor = null
        gattOp?.completeExceptionally(error)
        gattOp = null
        netRead?.completeExceptionally(error)
        pending.values.forEach { it.completeExceptionally(error) }
        pending.clear()
        old?.close()
    }

    /** Sends one command and returns the board's reply text after the id ("ok", "ok 12", "err ..."). */
    suspend fun send(command: String): String = sendLock.withLock {
        val g = gatt ?: throw BoardError(context.getString(R.string.board_not_connected))
        val c = cmd ?: throw BoardError(context.getString(R.string.board_not_connected))
        val id = ids.getAndIncrement()
        val reply = CompletableDeferred<String>()
        val op = CompletableDeferred<Int>()
        val ctx = currentCoroutineContext()
        var started = false
        try {
            val bytes = "$id $command".toByteArray(Charsets.UTF_8)
            ctx[BeforeWrite]?.check?.invoke(command)
            synchronized(this) {
                ctx.ensureActive()
                if (g !== gatt || !connected) throw BoardError(context.getString(R.string.board_disconnected))
                pending[id] = reply
                gattOp = op
                started = if (Build.VERSION.SDK_INT >= 33) {
                    g.writeCharacteristic(c, bytes, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT) == BluetoothStatusCodes.SUCCESS
                } else {
                    @Suppress("DEPRECATION")
                    run { c.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT; c.value = bytes; g.writeCharacteristic(c) }
                }
            }
            if (!started) throw BoardError("Could not send the command.")
            withTimeoutOrNull(REPLY_TIMEOUT_MS) {
                CommandReply.await(op, reply)
            } ?: throw BoardError(context.getString(R.string.board_no_answer, command.substringBefore(' ')))
        } catch (e: Exception) {
            // A completed write leaves the queue available for release on Stop. Late replies are ID-bound.
            if (started && !op.isCompleted) synchronized(this) { if (gatt === g) close() }
            if (e is CancellationException || !started) throw e
            throw BoardError("Command delivery is uncertain.", uncertain = true)
        } finally {
            synchronized(this) { if (gattOp === op) gattOp = null }
            pending.remove(id)
        }
    }

    suspend fun ok(command: String): String {
        val response = send(command)
        if (!CommandReply.accepted(response)) throw BoardError("board: $response", uncertain = true)
        return response
    }

    suspend fun firstOk(options: List<String>): Boolean {
        for (option in options) {
            val response = send(option)
            if (CommandReply.accepted(response)) return true
            if (!response.startsWith("err unknown")) throw BoardError("Board command failed.", uncertain = true)
        }
        return false
    }

    private suspend fun enableNotify(g: BluetoothGatt, ch: BluetoothGattCharacteristic) {
        if (!g.setCharacteristicNotification(ch, true)) throw BoardError("Notifications unavailable.")
        val d = ch.getDescriptor(CCCD) ?: throw BoardError("Notification descriptor missing.")
        val op = CompletableDeferred<Int>()
        synchronized(this) {
            if (g !== gatt) throw BoardError("Connection changed.")
            descriptor = d to op
        }
        val v = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
        val started = if (Build.VERSION.SDK_INT >= 33) g.writeDescriptor(d, v) == BluetoothStatusCodes.SUCCESS else {
            @Suppress("DEPRECATION")
            run { d.value = v; g.writeDescriptor(d) }
        }
        // Android 6 sometimes never reports this write (its HID host shares the link). The board keeps a bonded
        // phone's subscriptions, so go on: a command that gets no reply still fails on its own timeout.
        val status = if (started) withTimeoutOrNull(5_000) { op.await() } else null
        if (status != null && status != BluetoothGatt.GATT_SUCCESS) throw BoardError("Subscription failed.")
        if (status == null)
            Log.w(TAG, "board link: no confirmation for notify on ${ch.uuid.toString().substring(32)} (started $started)")
    }

    private fun onLine(uuid: UUID, value: ByteArray) {
        when (uuid) {
            VIDEO -> videoBytes.addAndGet(value.size.toLong())
            STATUS -> {
                statusAt = android.os.SystemClock.elapsedRealtime()
                _status.value = value.toString(Charsets.UTF_8)
            }
            REPLY -> {
                val text = value.toString(Charsets.UTF_8)
                CommandReply.deliver(text, pending)
                // Unprompted lines (`btn ...`) carry no id: forwarded on buttonEvents for opt-in connectors.
                if (text.startsWith("btn ")) _buttonEvents.tryEmit(text.substring(4).trim())
            }
        }
    }

    @Volatile private var discovered = false

    private val main = android.os.Handler(android.os.Looper.getMainLooper())

    private fun discoverSoon(g: BluetoothGatt, why: String, delayMs: Long) {
        main.removeCallbacksAndMessages(null)
        main.postDelayed({ discover(g, why) }, delayMs)
    }

    @Synchronized private fun discover(g: BluetoothGatt, why: String) {
        if (discovered || gatt !== g) return
        discovered = true
        Log.i(TAG, "board link: discovering services ($why)")
        if (!g.discoverServices()) ready?.completeExceptionally(BoardError("couldn't read the board's services"))
    }

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int): Unit = synchronized(this@BoardLink) {
            if (g !== gatt) return
            Log.i(TAG, "board link: state $newState status $status")
            if (status != BluetoothGatt.GATT_SUCCESS) { close(); return }
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                discovered = false
                // Android 6 answers requestMtu at once with the HID link's cached MTU, then again when the real
                // exchange ends; a GATT write sent in between never completes and wedges the queue. So discover
                // only once the MTU callbacks have gone quiet (or none came at all).
                if (!g.requestMtu(247)) discover(g, "mtu request refused") else discoverSoon(g, "no mtu callback", 2_000)
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                ready?.completeExceptionally(BoardError("disconnected"))
                if (gatt === g) close()
            }
        }

        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int): Unit = synchronized(this@BoardLink) {
            if (g !== gatt) return
            if (status == BluetoothGatt.GATT_SUCCESS) this@BoardLink.mtu = mtu
            discoverSoon(g, "mtu $mtu status $status", 400)
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int): Unit = synchronized(this@BoardLink) {
            if (g !== gatt) return
            Log.i(TAG, "board link: services status $status")
            val s = g.getService(SERVICE)
            Log.i(TAG, "board link: services ${g.services.map { it.uuid.toString().take(8) }}")
            if (s == null || s.getCharacteristic(CMD) == null || s.getCharacteristic(REPLY) == null || status != BluetoothGatt.GATT_SUCCESS) {
                ready?.completeExceptionally(BoardError("this device isn't an ESP32 Agent board"))
                return
            }
            cmd = s.getCharacteristic(CMD)
            CoroutineScope(Dispatchers.IO).launch {
                try {
                    s.getCharacteristic(REPLY)?.let { enableNotify(g, it) }
                    s.getCharacteristic(STATUS)?.let { enableNotify(g, it) }
                    synchronized(this@BoardLink) {
                        if (g !== gatt) return@launch
                        _state.value = State.Ready
                        ready?.complete(Unit)
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "board link: notify setup failed", e)
                    synchronized(this@BoardLink) { if (g === gatt) ready?.completeExceptionally(e) }
                }
            }
        }

        override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int): Unit = synchronized(this@BoardLink) {
            if (g !== gatt) return
            if (c === cmd) gattOp?.complete(status)
        }

        override fun onCharacteristicRead(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray, status: Int): Unit = synchronized(this@BoardLink) {
            if (g !== gatt) return
            if (c.uuid == NET) netRead?.let { if (status == BluetoothGatt.GATT_SUCCESS) it.complete(value) else it.completeExceptionally(BoardError("network config read failed ($status)")) }
        }

        @Deprecated("Android 12 and older")
        override fun onCharacteristicRead(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int): Unit = synchronized(this@BoardLink) {
            if (g !== gatt) return
            @Suppress("DEPRECATION")
            onCharacteristicRead(g, c, c.value ?: ByteArray(0), status)
        }

        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int): Unit = synchronized(this@BoardLink) {
            if (g !== gatt) return
            descriptor?.takeIf { it.first === d }?.second?.complete(status)
        }

        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray): Unit = synchronized(this@BoardLink) {
            if (g !== gatt) return
            onLine(c.uuid, value)
        }

        @Deprecated("Android 12 and older")
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic): Unit = synchronized(this@BoardLink) {
            if (g !== gatt) return
            @Suppress("DEPRECATION")
            onLine(c.uuid, c.value ?: return)
        }
    }
}
