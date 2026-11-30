// Settings › Diagnostics (iOS DiagnosticsView + Metrics): the BLE bench, the API ping, what the board's status says and
// the raw JSON, and the log export. Settings › Developer (iOS DeveloperView): demo mode, developer files, the remote
// debug log (service/RemoteLog.kt) and the API environment in debug builds. iOS's video, AirPlay, LAN and background
// rows have no Android counterpart.
package ai.manina.agent.ui

import ai.manina.agent.App
import ai.manina.agent.BuildConfig
import ai.manina.agent.R
import ai.manina.agent.api.Env
import ai.manina.agent.board.BoardLink
import ai.manina.agent.board.BoardLog
import ai.manina.agent.board.BoardStatus
import ai.manina.agent.service.DebugLog
import android.content.Context
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Archive
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.Handyman
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.TheaterComedy
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

private const val BENCH_KB = 64 // ~1-3 s at Android BLE speeds, inside the board link's 10 s reply wait

@Composable
fun DiagnosticsScreen(vm: AppViewModel) {
    val context = LocalContext.current
    val view = rememberBoardView(vm)
    val app = view.app
    val scope = rememberCoroutineScope()
    val state by app.board.state.collectAsState()
    val json by app.board.status.collectAsState()
    val connected = state == BoardLink.State.Ready
    val s = if (connected) BoardStatus.parse(json) else null
    var busy by remember { mutableStateOf(false) }
    var benchKbps by remember { mutableStateOf<Double?>(null) }
    var pingMs by remember { mutableStateOf<Long?>(null) }
    var note by remember { mutableStateOf<String?>(null) }
    var statusAt by remember { mutableLongStateOf(0L) }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(json) { if (json != null) statusAt = System.currentTimeMillis() }
    LaunchedEffect(Unit) { while (true) { now = System.currentTimeMillis(); delay(1_000) } }
    fun test(block: suspend () -> String?) {
        busy = true
        note = null
        scope.launch { note = try { block() } catch (e: Exception) { e.message ?: e.toString() }; busy = false }
    }
    val dash = "–"
    fun f(v: Number?) = v?.let { "%.0f".format(it.toDouble()) } ?: dash

    SubPage(stringResource(R.string.s_diagnostics), vm::pop) {
        Section(stringResource(R.string.s_tests), footer = note ?: view.error) {
            ActionRow(stringResource(R.string.s_bench, BENCH_KB), first = true, busy = busy, enabled = connected, icon = Icons.Filled.Speed) {
                test {
                    app.board.subscribeVideo()
                    val before = app.board.videoBytes.get()
                    val ms = app.board.ok("bench $BENCH_KB").removePrefix("ok").trim().substringBefore(' ').toDouble()
                    benchKbps = if (ms > 0) BENCH_KB * 8 * 1024 / ms else null
                    context.getString(R.string.s_bench_result, BENCH_KB, ms.toLong(), (app.board.videoBytes.get() - before) / 1024)
                }
            }
            ActionRow(stringResource(R.string.s_llm_ping), busy = busy, icon = Icons.Filled.Bolt) {
                test { pingMs = ping(app); null }
            }
            ActionRow(stringResource(R.string.s_export_logs), busy = busy, icon = Icons.Filled.Archive) {
                test { DebugLog.share(context, exportAllLogs(context, app), "application/zip"); null }
            }
        }
        Section(stringResource(R.string.s_ble)) {
            ValueRow(stringResource(R.string.s_board_ble_kbps), f(s?.bleKbps), first = true)
            ValueRow(stringResource(R.string.s_bench_kbps), f(benchKbps))
            ValueRow(stringResource(R.string.s_mtu), "${if (app.board.mtu > 0) app.board.mtu else dash} / ${s?.bleMtu ?: dash}")
            ValueRow("PHY", s?.blePhy?.let { "${it}M" } ?: dash)
            ValueRow(stringResource(R.string.s_drops), s?.bleDrop?.toString() ?: dash)
            ValueRow(stringResource(R.string.s_status_age), if (connected && statusAt > 0) "%.1f s".format((now - statusAt) / 1000.0) else dash)
        }
        Section(stringResource(R.string.s_agent)) {
            ValueRow(stringResource(R.string.s_llm_ping), pingMs?.let { "$it ms" } ?: dash, first = true)
        }
        Section(stringResource(R.string.board)) {
            ValueRow(stringResource(R.string.s_uptime), s?.up?.let { "${it / 1000} s" } ?: dash, first = true)
            ValueRow(stringResource(R.string.s_reset_reason), s?.rst ?: dash)
            ValueRow(stringResource(R.string.s_heap), s?.heap?.let { "${it / 1024} KB" } ?: dash)
            ValueRow("PSRAM", s?.psram?.let { "${it / 1024} KB" } ?: dash)
            ValueRow("USB", s?.usb ?: dash)
            ValueRow(stringResource(R.string.s_bluetooth_hid), s?.hid ?: dash)
            ValueRow(stringResource(R.string.s_firmware), s?.fw ?: dash)
        }
        if (connected && json != null) Section(stringResource(R.string.s_status_json)) {
            CodeBlock(runCatching { JSONObject(json!!).toString(2) }.getOrDefault(json!!))
        }
    }
}

/** Time to an answer from the API: the account call when signed in (token + API), else the API host itself. */
private suspend fun ping(app: App): Long {
    val started = System.nanoTime()
    if (app.auth.credentials() != null) app.api.account()
    else withContext(Dispatchers.IO) {
        val conn = URL(app.auth.env.api + "/").openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 15_000
            conn.readTimeout = 15_000
            conn.responseCode // any answer counts: the host was reached
        } finally {
            conn.disconnect()
        }
    }
    return (System.nanoTime() - started) / 1_000_000
}

/** The zip for About › Logs and Diagnostics: debug.log, and with a connected board its log and status. */
suspend fun exportAllLogs(context: Context, app: App): java.io.File {
    val extra = mutableMapOf<String, String>()
    if (app.board.connected) {
        runCatching { BoardLog.read { app.board.send(it) } }.getOrNull()?.let { log ->
            val crash = runCatching { app.board.send("crash") }.getOrDefault("")
            extra["board.log"] = "crash: $crash\n\n$log"
        }
        app.board.status.value?.let { extra["board-status.json"] = it }
    }
    return withContext(Dispatchers.IO) { DebugLog.zip(context, extra) }
}

@Composable
fun DeveloperScreen(vm: AppViewModel) {
    val settings = (LocalContext.current.applicationContext as App).settings
    var files by remember { mutableStateOf(settings.developerFiles) }
    SubPage(stringResource(R.string.developer), vm::pop) {
        Section(footer = stringResource(R.string.demo_footer)) {
            ToggleRow(stringResource(R.string.demo_mode), Icons.Filled.TheaterComedy, SettingsColors.Purple, vm.demo,
                { if (it) vm.enterDemo() else vm.leaveDemo() }, first = true)
        }
        Section(footer = stringResource(R.string.s_dev_files_footer)) {
            ToggleRow(stringResource(R.string.s_dev_files), Icons.Filled.Handyman, SettingsColors.Gray, files,
                { files = it; settings.developerFiles = it }, first = true)
        }
        RemoteLogSection()
        if (BuildConfig.DEBUG) Section(stringResource(R.string.environment), footer = vm.env.api) {
            listOf(Env.LIVE, Env.SANDBOX).forEachIndexed { i, e ->
                SettingsRow(e.name, Icons.Filled.Code, SettingsColors.Gray, if (vm.env.name == e.name) "✓" else null, first = i == 0, chevron = false,
                    onClick = { vm.switchEnv(e) })
            }
        }
    }
}

/** iOS RemoteLogSection: the endpoint URL and token of RemoteLog (both empty = off). */
@Composable
private fun RemoteLogSection() {
    val app = LocalContext.current.applicationContext as App
    var config by remember { mutableStateOf(ai.manina.agent.service.RemoteLog.load(app)) }
    fun set(c: ai.manina.agent.service.RemoteLogConfig) { config = c; ai.manina.agent.service.RemoteLog.save(app, c) }
    Section(stringResource(R.string.rl_title), footer = stringResource(R.string.rl_footer)) {
        FieldRow(stringResource(R.string.rl_url), config.url, { set(config.copy(url = it)) }, "https://…", androidx.compose.ui.text.input.KeyboardType.Uri)
        FieldRow(stringResource(R.string.rl_token), config.token, { set(config.copy(token = it)) }, "", androidx.compose.ui.text.input.KeyboardType.Password, secret = true)
        ValueRow(stringResource(R.string.rl_status), stringResource(if (config.endpoint == null) R.string.rl_off else R.string.rl_on))
    }
}

