// Settings › Board › Computer (CLI): "Share screen with the computer". Off by default; when on, Start sharing asks
// Android's capture dialog (every time) and runs ShareService, which only a computer paired with this board can watch.
package ai.manina.agent.ui

import ai.manina.agent.App
import ai.manina.agent.R
import ai.manina.agent.service.ShareBus
import ai.manina.agent.service.ShareService
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource

@Composable
fun CliShareSection(a: SettingsActions) {
    val context = LocalContext.current
    val app = context.applicationContext as App
    var on by remember { mutableStateOf(app.settings.shareScreen) }
    val state by ShareBus.state.collectAsState()
    val footer = state.note ?: stringResource(when {
        state.watching -> R.string.cli_share_footer_watching
        state.sharing -> R.string.cli_share_footer_waiting
        else -> R.string.cli_share_footer
    })
    Section(header = stringResource(R.string.cli_share_header), footer = footer) {
        ToggleRow(stringResource(R.string.cli_share_toggle), null, SettingsColors.Indigo, on, first = true, onChange = {
            on = it
            app.settings.shareScreen = it
            if (!it) ShareService.stop(context)
        })
        if (on) {
            if (state.sharing) ActionRow(stringResource(R.string.cli_share_stop), destructive = true) { ShareService.stop(context) }
            else ActionRow(stringResource(R.string.cli_share_start), onClick = a.shareScreen)
        }
    }
}
