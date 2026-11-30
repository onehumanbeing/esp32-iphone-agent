// Settings › Board › Firmware (iOS FirmwareSection / FirmwareSheet): the board's version, an "update available" line,
// and the update in place: download, join the board's Wi-Fi, send with progress, wait for the board to come back.
// Only the Android build's own channel is offered (Firmware.target); any other board gets a line saying why not.
package ai.manina.agent.ui

import ai.manina.agent.App
import ai.manina.agent.R
import ai.manina.agent.board.BoardStatus
import ai.manina.agent.board.Firmware
import ai.manina.agent.board.FirmwareUpdater.Phase
import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowCircleDown
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp

@Composable
fun FirmwareSection(app: App, status: BoardStatus?, connected: Boolean) {
    val context = LocalContext.current
    val fw = app.firmware
    val s by fw.state.collectAsState()
    val current = status?.fw ?: app.settings.boardFirmware
    val target = Firmware.target(status)
    LaunchedEffect(target) { target?.let { fw.check(it, auto = true) } }
    val available = fw.available(target, current)
    val release = s.release
    val running = BoardView.taskRunning()

    val footer = when (s.phase) {
        Phase.Join -> s.message ?: s.net?.let {
            stringResource(if (it.mode == "ap") R.string.fw_join_ap else R.string.fw_join_sta, it.ssid)
        }
        Phase.Sending, Phase.Restarting -> stringResource(R.string.fw_keep_near)
        Phase.Failed -> s.message
        // the phone may still be on the board's own Wi-Fi, which has no internet
        Phase.Done -> if (s.net?.mode == "ap") stringResource(R.string.fw_done_rejoin, s.net!!.ssid) else null
        Phase.Downloading -> null
        Phase.Idle -> when {
            !connected -> null
            target == null && status?.board == null && status?.hid != null -> stringResource(R.string.fw_needs_usb)
            target == null -> stringResource(R.string.fw_other_board)
            fw.needsNewerApp(target, current) -> stringResource(R.string.fw_needs_app)
            available && running -> stringResource(R.string.fw_task_running)
            s.noRelease && s.target == target -> stringResource(R.string.fw_none_published)
            s.checkError != null -> stringResource(R.string.fw_check_failed) // the raw error (DNS, timeouts) reads as a crash
            !available && release != null && s.target == target -> stringResource(R.string.fw_up_to_date)
            else -> null
        }
    }

    Section(stringResource(R.string.s_firmware), footer = footer) {
        ValueRow(stringResource(R.string.fw_version), current ?: "–", first = true)
        when (s.phase) {
            Phase.Idle -> if (connected && target != null) {
                if (available && release != null) {
                    Notice(Icons.Filled.ArrowCircleDown, stringResource(R.string.fw_available, release.ver.toString()), p.warning)
                    release.notes?.let { Notice(null, it, p.muted) }
                    ActionRow(stringResource(R.string.fw_update_to, release.ver.toString()), enabled = !running, onClick = fw::start)
                } else ActionRow(stringResource(if (s.checking) R.string.fw_checking else R.string.fw_check), busy = s.checking) {
                    fw.check(target)
                }
            }
            Phase.Downloading -> ActionRow(stringResource(R.string.fw_downloading), busy = true) {}
            Phase.Join -> {
                s.net?.let { net ->
                    ValueRow(stringResource(R.string.fw_wifi), net.ssid)
                    if (net.mode == "ap" && net.pass.isNotEmpty()) ValueRow(stringResource(R.string.fw_password), net.pass, mono = true)
                }
                ActionRow(stringResource(R.string.fw_open_wifi), icon = Icons.Filled.Wifi) {
                    runCatching { context.startActivity(Intent(Settings.ACTION_WIFI_SETTINGS)) }
                }
                ActionRow(stringResource(R.string.fw_send), onClick = fw::send)
                ActionRow(stringResource(R.string.fw_later), onClick = fw::dismiss)
            }
            Phase.Sending -> ListRow {
                Column(Modifier.weight(1f).padding(vertical = Space.xs)) {
                    Text(stringResource(R.string.fw_sending, (s.progress * 100).toInt(), s.attempt), style = Type.body, color = p.ink)
                    LinearProgressIndicator({ s.progress.toFloat() }, Modifier.fillMaxWidth().padding(top = Space.s), color = p.accent, trackColor = p.line)
                }
            }
            Phase.Restarting -> ActionRow(stringResource(R.string.fw_restarting), busy = true) {}
            Phase.Done -> {
                Notice(Icons.Filled.CheckCircle, stringResource(R.string.fw_done, release?.ver?.toString().orEmpty()), p.ok)
                if (s.net?.mode == "ap") ActionRow(stringResource(R.string.fw_open_wifi), icon = Icons.Filled.Wifi) {
                    runCatching { context.startActivity(Intent(Settings.ACTION_WIFI_SETTINGS)) }
                }
                ActionRow(stringResource(R.string.status_done), onClick = fw::dismiss)
            }
            Phase.Failed -> {
                ActionRow(stringResource(R.string.fw_try_again), enabled = connected && !running, onClick = fw::start)
                ActionRow(stringResource(R.string.fw_close), onClick = fw::dismiss)
            }
        }
    }
}

/** A line of tinted text with an optional icon: the update banner, the release notes, the result. */
@Composable
private fun Notice(icon: ImageVector?, text: String, tint: androidx.compose.ui.graphics.Color) = ListRow {
    if (icon != null) Icon(icon, null, tint = tint, modifier = Modifier.size(22.dp))
    Text(text, style = if (icon != null) Type.body else Type.footnote, color = if (icon != null) tint else p.muted, modifier = Modifier.weight(1f))
}
