// The app's frame, like the iOS TabView: Agent, Runs, Files and Settings tabs, with pushed screens over them.
package ai.manina.agent.ui

import ai.manina.agent.R
import ai.manina.agent.run.Instruction
import ai.manina.agent.run.RunState
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.imePadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.unit.dp

class RootActions(
    val home: HomeActions,
    val settings: SettingsActions,
    val setup: SetupActions,
    val report: (ReportTarget) -> Unit,
)

@Composable
fun Root(vm: AppViewModel, run: RunState?, instruction: Instruction, instructionText: String, a: RootActions) {
    val running = run?.status == "running"
    // A run that ends adds a row to Runs, and may have taught its intent new steps (AfterRun).
    LaunchedEffect(run?.status) { vm.reloadRuns(); vm.reloadIntents() }
    BackHandler(vm.route != null || vm.tab != Tab.Agent) {
        when (val r = vm.route) {
            null -> vm.tab = Tab.Agent
            is Route.Setup -> if (r.single || r.page == SetupPage.Welcome) { vm.finishOnboarding(); vm.pop() }
                else { vm.pop(); vm.push(Route.Setup(SetupPage.entries[r.page.ordinal - 1], false)) }
            else -> vm.pop()
        }
    }
    Box(Modifier.fillMaxSize().background(p.grouped).imePadding()) {
        when (val r = vm.route) {
            is Route.Review -> vm.run(r.id)?.let { saved ->
                ReviewScreen(vm, saved, ReviewActions(a.report, runAgain = { goal, steps, intent ->
                    vm.pop(); vm.tab = Tab.Agent
                    if (intent != null) a.home.startIntent(intent) else a.home.start(goal, steps, false)
                }, continueRun = { words -> vm.pop(); vm.tab = Tab.Agent; a.home.continueRun(saved.id, words) }, stop = a.home.stop), openSave = r.save)
            } ?: LaunchedEffect(r) { vm.pop() }
            is Route.Intent -> vm.intent(r.id)?.let { item ->
                IntentScreen(vm, item, enabled = blocker(vm) == null && !running) { i -> vm.pop(); a.home.startIntent(i) }
            } ?: LaunchedEffect(r) { vm.pop() }
            is Route.IntentFile -> IntentFileScreen(vm, r)
            is Route.Setup -> SetupScreen(vm, r.page, r.single, a.setup)
            Route.Calibrate -> CalibrationScreen(vm)
            is Route.Files -> key(r) { FilesRoute(vm, r.relative, r.edit) }
            Route.Memory -> MemoryScreen(vm, stringResource(R.string.settings))
            is Route.Settings -> SettingsPageScreen(vm, r.page, a.settings)
            null -> Column(Modifier.fillMaxSize()) {
                Box(Modifier.weight(1f)) {
                    when (vm.tab) {
                        Tab.Agent -> HomeScreen(vm, run, instruction, instructionText, a.home)
                        Tab.Runs -> RunsScreen(vm, run?.takeIf { running }?.id)
                        Tab.Files -> FilesScreen(vm, "")
                        Tab.Settings -> SettingsScreen(vm, a.settings)
                    }
                }
                TabBar(vm)
            }
        }
    }
}

@Composable
private fun TabBar(vm: AppViewModel) {
    Column(Modifier.fillMaxWidth().background(p.bar).navigationBarsPadding()) {
        HorizontalDivider(thickness = 0.5.dp, color = p.line)
        Row(Modifier.fillMaxWidth().padding(top = 6.dp, bottom = 4.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
            TabItem(vm, Tab.Agent, ImageVector.vectorResource(R.drawable.ic_agent_glyph), stringResource(R.string.tab_agent))
            TabItem(vm, Tab.Runs, Icons.Filled.History, stringResource(R.string.tab_runs))
            TabItem(vm, Tab.Files, Icons.Outlined.Folder, stringResource(R.string.files_title))
            TabItem(vm, Tab.Settings, Icons.Filled.Settings, stringResource(R.string.settings))
        }
    }
}

@Composable
private fun RowScope.TabItem(vm: AppViewModel, tab: Tab, icon: ImageVector, title: String) {
    val on = vm.tab == tab
    Column(
        Modifier.weight(1f).clickable(remember { MutableInteractionSource() }, null) { vm.tab = tab },
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(icon, title, tint = if (on) p.accent else p.muted.copy(alpha = 0.75f), modifier = Modifier.size(26.dp))
        Text(title, style = Type.caption2, color = if (on) p.accent else p.muted)
    }
}
