// Settings › Board › Firmware (iOS App/FirmwareUpdater.swift): finds the newest signed release for the board's channel,
// downloads and checks it while the phone still has internet, then sends it to the board over the board's Wi-Fi
// (the --android firmware has no BLE update path) and waits until the board is back on Bluetooth with it.
// Nothing here can brick the board: it writes the other app slot, checks the image's SHA-256 before switching, and its
// bootloader goes back to the old firmware if the new one doesn't come up (ota.cpp, verifyRollbackLater/ota_confirm).
package ai.manina.agent.board

import ai.manina.agent.App
import ai.manina.agent.BuildConfig
import ai.manina.agent.R
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** The board's `net` read: its hotspot (or the home network it joined), its address and per-boot token. */
data class BoardNet(val mode: String, val ssid: String, val pass: String, val ip: String, val token: String) {
    val reachable get() = ip.isNotEmpty() && ip != "0.0.0.0" && token.isNotEmpty()

    companion object {
        fun parse(json: String): BoardNet? = runCatching {
            val j = JSONObject(json)
            BoardNet(j.optString("mode"), j.optString("ssid"), j.optString("pass"), j.optString("ip"), j.optString("vtok"))
        }.getOrNull()
    }
}

class FirmwareUpdater(private val app: App) {
    enum class Phase { Idle, Downloading, Join, Sending, Restarting, Done, Failed }

    data class State(
        val phase: Phase = Phase.Idle,
        val checking: Boolean = false,
        val target: String? = null, // the channel the release below was looked up for
        val release: FirmwareRelease? = null,
        val noRelease: Boolean = false, // the channel has nothing published (yet)
        val checkError: String? = null,
        val net: BoardNet? = null,
        val progress: Double = 0.0,
        val attempt: Int = 0,
        val message: String? = null, // Join: why the last send didn't reach the board; Failed: what went wrong
    ) {
        val busy get() = phase == Phase.Downloading || phase == Phase.Sending || phase == Phase.Restarting
    }

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state
    private var image: ByteArray? = null
    private var manifest: String? = null
    private var checkedAt = 0L

    val busy get() = _state.value.busy
    private val appVersion get() = BuildConfig.VERSION_NAME.substringBefore('-')

    /** A newer release for [target] that this app may install. */
    fun available(target: String?, current: String?): Boolean {
        val s = _state.value
        val r = s.release ?: return false
        val fw = FirmwareVersion.of(current) ?: return false
        return target != null && s.target == target && r.ver > fw && r.fits(appVersion)
    }

    /** Newer firmware is out but needs a newer app. */
    fun needsNewerApp(target: String?, current: String?): Boolean {
        val r = _state.value.release ?: return false
        val fw = FirmwareVersion.of(current) ?: return false
        return target != null && _state.value.target == target && r.ver > fw && !r.fits(appVersion)
    }

    /** Looks for a release; [auto] (the page opened) at most once a minute. */
    fun check(target: String, auto: Boolean = false) {
        val s = _state.value
        if (s.checking || s.busy || (auto && s.target == target && System.currentTimeMillis() - checkedAt < 60_000)) return
        checkedAt = System.currentTimeMillis()
        _state.update { it.copy(checking = true, checkError = null) }
        app.scope.launch {
            val next = try {
                val (r, url) = Firmware.latest(target)
                manifest = url
                _state.value.copy(target = target, release = r, noRelease = false)
            } catch (e: Firmware.NoRelease) {
                _state.value.copy(target = target, release = null, noRelease = true)
            } catch (e: Exception) {
                _state.value.copy(target = target, release = null, noRelease = false, checkError = e.message)
            }
            _state.value = next.copy(checking = false)
            Log.i("Manina", "firmware: check $target: ${next.release?.version ?: if (next.noRelease) "none published" else "failed: ${next.checkError}"}")
        }
    }

    /** Update: download and check the image (internet), then read where to send it and ask the person to join. */
    fun start() {
        val s = _state.value
        val r = s.release ?: return
        if (s.busy || !app.board.connected) return
        _state.update { it.copy(phase = Phase.Downloading, progress = 0.0, attempt = 0, message = null) }
        app.scope.launch {
            try {
                image = Firmware.image(r, manifest ?: return@launch, app.cacheDir)
                val net = BoardNet.parse(app.board.readNet())?.takeIf { it.reachable }
                    ?: throw Firmware.Failure(app.getString(R.string.fw_no_wifi))
                _state.update { it.copy(phase = Phase.Join, net = net) }
            } catch (e: Exception) {
                fail(e.message ?: e.toString(), restarting = false)
            }
        }
    }

    /** Send: the phone is on the board's network now. Up to three tries for a dropped connection; an unreachable
     *  board goes back to the join step instead (the phone isn't on its Wi-Fi). */
    fun send() {
        val s = _state.value
        val img = image ?: return
        val net = s.net ?: return
        val r = s.release ?: return
        if (s.phase != Phase.Join) return
        app.scope.launch {
            val before = FirmwareVersion.of(status()?.fw)
            val upBefore = status()?.up ?: 0L
            Log.i("Manina", "firmware: updating $before -> ${r.ver} via ${net.ip}")
            var last: Exception? = null
            for (n in 1..3) {
                _state.update { it.copy(phase = Phase.Sending, progress = 0.0, attempt = n, message = null) }
                try {
                    // The listener runs only once asked (ota.h); it stays up 2 min after the last session.
                    if (!app.board.connected) reconnect()
                    if (app.board.connected) app.board.send("ota on").let { if (it.startsWith("err")) throw Firmware.Failure("board: $it") }
                    withContext(Dispatchers.IO) {
                        Firmware.push(img, net.ip, net.token) { p -> _state.update { it.copy(progress = maxOf(it.progress, p)) } }
                    }
                    last = null
                    break
                } catch (e: Firmware.Unreachable) {
                    val why = app.getString(if (net.mode == "ap") R.string.fw_unreachable_ap else R.string.fw_unreachable_sta, net.ssid)
                    _state.update { it.copy(phase = Phase.Join, message = why) }
                    return@launch
                } catch (e: Firmware.Failure) {
                    last = e
                    break // the board answered and said no: trying again won't change it
                } catch (e: Exception) {
                    last = e
                    Log.i("Manina", "firmware: try $n failed: ${e.message}")
                    delay(3_000)
                }
            }
            last?.let { return@launch fail(it.message ?: it.toString(), restarting = false) }
            _state.update { it.copy(phase = Phase.Restarting, progress = 1.0) }
            waitForBoard(r, upBefore)
        }
    }

    /** The board restarts and comes back on Bluetooth; the old version after a while means its bootloader went back. */
    private suspend fun waitForBoard(r: FirmwareRelease, upBefore: Long) {
        val end = System.currentTimeMillis() + 90_000
        var restarted = false
        while (System.currentTimeMillis() < end) {
            if (!app.board.connected) {
                restarted = true
                reconnect()
            }
            val s = status()
            val up = s?.up
            if (app.board.connected && up != null && (up < upBefore || restarted)) {
                restarted = true
                val fw = FirmwareVersion.of(s.fw)
                if (fw != null && fw >= r.ver) {
                    app.settings.boardFirmware = s.fw
                    Log.i("Manina", "firmware: updated, board back on ${s.fw}")
                    _state.update { it.copy(phase = Phase.Done) }
                    return
                }
                if (up > 10_000) return fail(app.getString(R.string.fw_rolled_back, s.fw), restarting = true)
            }
            delay(500)
        }
        fail(app.getString(R.string.fw_not_back), restarting = true)
    }

    private suspend fun reconnect() {
        app.store.get("board")?.let { BoardPicker.device(app, it) }?.let { runCatching { app.board.connect(it) } }
    }

    private fun status() = BoardStatus.parse(app.board.status.value)

    private fun fail(message: String, restarting: Boolean) {
        Log.i("Manina", "firmware: failed: $message")
        val kept = if (restarting) "" else " " + app.getString(R.string.fw_kept)
        _state.update { it.copy(phase = Phase.Failed, message = message + kept) }
    }

    /** Back to the start after the result was shown (or Later on the join step). */
    fun dismiss() {
        if (busy) return
        _state.update { it.copy(phase = Phase.Idle, progress = 0.0, attempt = 0, message = null) }
    }
}
