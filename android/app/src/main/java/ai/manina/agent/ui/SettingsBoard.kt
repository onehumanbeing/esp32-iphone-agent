// Settings › Board (iOS BoardSettingsView): the board's name and state, what its status says, pairing another one,
// its RAM log (iOS BoardLogDump), and Forget (iOS Unpair Board: `unpair` erases the bonds and the CLI keys on the board).
// While this page or Diagnostics is open the app holds the board link; it lets go on leaving unless a task runs.
package ai.manina.agent.ui

import ai.manina.agent.App
import ai.manina.agent.R
import ai.manina.agent.board.BoardLink
import ai.manina.agent.board.BoardLog
import ai.manina.agent.board.BoardPicker
import ai.manina.agent.board.BoardStatus
import ai.manina.agent.board.FirmwareUpdater
import ai.manina.agent.service.DebugLog
import ai.manina.agent.service.TaskBus
import android.Manifest
import android.companion.CompanionDeviceManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** The board link as a Settings page sees it: connected or not, its last status, and a connect that reports why not. */
@Stable
class BoardView(val app: App, private val scope: CoroutineScope) {
    var connecting by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)

    fun connect(address: String?) {
        val device = address?.let { BoardPicker.device(app, it) } ?: return
        if (connecting || taskRunning()) return
        scope.launch {
            connecting = true
            error = null
            try { app.board.connect(device) } catch (e: Exception) { error = e.message } finally { connecting = false }
        }
    }

    companion object {
        fun taskRunning() = TaskBus.run.value?.status == "running"

        fun permitted(context: Context) = Build.VERSION.SDK_INT < 31 ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
    }
}

/** Connects on open (when Bluetooth is allowed and no task holds the link), closes on leave. */
@Composable
fun rememberBoardView(vm: AppViewModel): BoardView {
    val app = LocalContext.current.applicationContext as App
    val scope = rememberCoroutineScope()
    val view = remember { BoardView(app, scope) }
    val pairingBusy = vm.pairing in setOf("scanning", "bonding", "connecting")
    LaunchedEffect(vm.boardAddress, pairingBusy) {
        if (!pairingBusy && BoardView.permitted(app)) view.connect(vm.boardAddress)
    }
    // An update in progress keeps the link: `ota on` goes over it and the board's return is watched on it.
    DisposableEffect(Unit) {
        onDispose { if (!BoardView.taskRunning() && app.firmware.state.value.phase == FirmwareUpdater.Phase.Idle) app.board.close() }
    }
    val state by app.board.state.collectAsState()
    val json by app.board.status.collectAsState()
    LaunchedEffect(json, state) {
        if (state == BoardLink.State.Ready) BoardStatus.parse(json)?.let {
            app.settings.boardFirmware = it.fw
            app.settings.boardTarget = ai.manina.agent.board.Firmware.target(it)
        }
    }
    return view
}

@Composable
fun BoardSettingsScreen(vm: AppViewModel, a: SettingsActions) {
    val context = LocalContext.current
    val view = rememberBoardView(vm)
    val app = view.app
    val scope = rememberCoroutineScope()
    val state by app.board.state.collectAsState()
    val json by app.board.status.collectAsState()
    val connected = state == BoardLink.State.Ready
    val status = if (connected) BoardStatus.parse(json) else null
    val paired = vm.boardAddress != null
    var asking by remember { mutableStateOf(false) }
    var forgetting by remember { mutableStateOf(false) }
    var dumping by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf<String?>(null) }
    val name = vm.boardName ?: vm.boardAddress ?: stringResource(R.string.s_board_default_name)

    SubPage(stringResource(R.string.board), vm::pop) {
        Section {
            ListRow(first = true) {
                AgentFace(if (connected) Mood.Idle else Mood.Sleeping, Modifier.size(width = 52.dp, height = 58.dp))
                Column(Modifier.weight(1f).padding(start = Space.xs), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(name, style = Type.headline, color = p.ink)
                    Text(stringResource(when {
                        connected -> R.string.s_connected
                        !paired -> R.string.s_not_paired
                        view.connecting || state == BoardLink.State.Connecting -> R.string.s_connecting
                        else -> R.string.s_not_connected
                    }), style = Type.subheadline, color = p.muted)
                }
            }
            vm.boardAddress?.let { ValueRow(stringResource(R.string.s_address), it, mono = true) }
            if (paired) ValueRow(stringResource(R.string.pointer),
                stringResource(if (vm.pointerMode == "mouse") R.string.pointer_mouse_short else R.string.pointer_touch))
            status?.hid?.let { ValueRow(stringResource(R.string.s_bluetooth_hid), it) }
            status?.board?.let { ValueRow(stringResource(R.string.s_model), it) }
        }
        if (paired) FirmwareSection(app, status, connected)
        Section(footer = view.error ?: note ?: if (vm.pairing == "none_found") stringResource(R.string.none_found) else pairingNote(vm.pairing)?.let { stringResource(it) }) {
            if (!paired) ActionRow(stringResource(R.string.pair_board), first = true, busy = vm.pairing in setOf("scanning", "bonding", "connecting"), onClick = a.findBoard)
            else {
                if (!connected) ActionRow(stringResource(R.string.s_connect), first = true, busy = view.connecting) {
                    a.withBluetooth { view.connect(vm.boardAddress) }
                }
                ActionRow(stringResource(R.string.s_pair_other), first = connected, busy = vm.pairing in setOf("scanning", "bonding", "connecting"), onClick = a.findBoard)
                ActionRow(stringResource(R.string.s_board_log), busy = dumping, enabled = connected) {
                    dumping = true
                    note = null
                    scope.launch {
                        note = shareBoardLog(context, app)
                        dumping = false
                    }
                }
            }
        }
        if (paired) CliShareSection(a)
        if (paired) Section(footer = stringResource(R.string.s_forget_footer, name)) {
            ActionRow(stringResource(R.string.s_forget), first = true, destructive = true, busy = forgetting) { asking = true }
        }
    }
    if (asking) ConfirmDialog(stringResource(R.string.s_forget_confirm), stringResource(R.string.s_forget_action), onConfirm = {
        asking = false
        forgetting = true
        val address = vm.boardAddress
        scope.launch {
            if (app.board.connected) runCatching { app.board.send("unpair") } // the board erases its bonds and restarts
            app.board.close()
            address?.let { disassociate(context, it) }
            vm.forgetBoard()
            forgetting = false
        }
    }, onCancel = { asking = false })
}

/** Reads the board's RAM log and crash line, saves them and opens the share sheet; a line to show when it can't. */
private suspend fun shareBoardLog(context: Context, app: App): String? = try {
    val log = BoardLog.read { app.board.send(it) } ?: return context.getString(R.string.s_board_log_old)
    val crash = runCatching { app.board.send("crash") }.getOrDefault("")
    val file = withContext(Dispatchers.IO) {
        File(context.cacheDir, "share").apply { mkdirs() }.resolve("board.log").apply { writeText("crash: $crash\n\n$log") }
    }
    DebugLog.share(context, file, "text/plain")
    null
} catch (e: Exception) {
    e.message
}

/** Drops the companion association made when the board was picked (Android 8+), so the picker offers it fresh. */
private fun disassociate(context: Context, address: String) {
    if (Build.VERSION.SDK_INT < 26) return
    runCatching {
        @Suppress("DEPRECATION")
        context.getSystemService(CompanionDeviceManager::class.java)?.disassociate(address)
    }
}
