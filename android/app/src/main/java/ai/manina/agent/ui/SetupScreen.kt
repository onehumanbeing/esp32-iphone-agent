// First-run setup (ios/IPhoneAgent/UI/OnboardingView.swift): welcome with the disclosure, the board, the account.
// One thing per page, the character as the guide, the main button pinned at the bottom and "Later" on every step.
// Home's chips and Settings open a single page with Done. The Board page offers demo mode to someone without a board.
package ai.manina.agent.ui

import ai.manina.agent.R
import ai.manina.agent.api.Credentials
import ai.manina.agent.api.Links
import ai.manina.agent.board.looksLikeBoard
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.automirrored.filled.Login
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.TheaterComedy
import androidx.compose.material.icons.outlined.Circle
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

class SetupActions(
    val findBoard: () -> Unit,
    val pairedBoards: List<BoardItem>,
    val pick: (String) -> Unit,
    val signIn: () -> Unit,
    val pasteKey: () -> Unit,
    val openUrl: (String) -> Unit,
)

/** A device the person can pick: address and name. */
data class BoardItem(val address: String, val name: String?)

@Composable
fun SetupScreen(vm: AppViewModel, page: SetupPage, single: Boolean, a: SetupActions) {
    fun finish() { vm.finishOnboarding(); vm.pop() }
    val pages = SetupPage.entries.filter { ai.manina.agent.BuildConfig.ACCOUNTS || it != SetupPage.Account }
    fun advance() {
        if (single) return finish()
        val next = pages.getOrNull(pages.indexOf(page) + 1) ?: return finish()
        vm.pop(); vm.push(Route.Setup(next, false))
    }
    Column(Modifier.fillMaxSize().background(p.grouped)) {
        Row(Modifier.fillMaxWidth().statusBarsPadding().height(44.dp).padding(horizontal = Space.xl), verticalAlignment = Alignment.CenterVertically) {
            if (!single && page != SetupPage.Welcome) Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                pages.drop(1).forEach { s ->
                    Box(Modifier.width(if (s == page) 22.dp else 8.dp).height(8.dp).clip(CircleShape)
                        .background(if (s.ordinal <= page.ordinal) p.accent else p.fill))
                }
            }
            Spacer(Modifier.weight(1f))
            // One Done on the board page: its bottom button says it once the board is in (the two did the same).
            val bottomDone = single && page == SetupPage.Board && vm.boardAddress != null && vm.pairing !in setOf("scanning", "bonding", "connecting")
            if ((single || page != SetupPage.Welcome) && !bottomDone) Text(
                stringResource(if (single) R.string.setup_done else R.string.setup_later), style = if (single) Type.headline else Type.body,
                color = p.accent, modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable { if (single) finish() else advance() }.padding(Space.xs),
            )
        }
        AnimatedContent(page, Modifier.weight(1f), label = "setup") { pg ->
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = Space.xl).padding(bottom = Space.xl),
                verticalArrangement = Arrangement.spacedBy(Space.xl)) {
                when (pg) {
                    SetupPage.Welcome -> WelcomePage(vm, a)
                    SetupPage.Board -> BoardPage(vm, a)
                    SetupPage.Account -> AccountPage(vm)
                }
            }
        }
        BottomBar {
            when (page) {
                SetupPage.Welcome -> if (!vm.disclosureAccepted) {
                    BigButton(stringResource(R.string.agree), null, { vm.acceptDisclosure(); advance() })
                    Text(stringResource(R.string.not_now), style = Type.body, color = p.accent,
                        modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable { finish() }.padding(Space.s))
                } else BigButton(stringResource(if (single) R.string.setup_done else R.string.get_started), null, ::advance)
                SetupPage.Board -> {
                    val busy = vm.pairing in setOf("scanning", "bonding", "connecting")
                    if (vm.boardAddress != null && !busy) BigButton(stringResource(if (single) R.string.setup_done else R.string.continue_), null, ::advance)
                    else BigButton(stringResource(R.string.pair_board), Icons.Filled.Bluetooth, a.findBoard, enabled = !busy)
                }
                SetupPage.Account -> when {
                    vm.credentials != null -> BigButton(stringResource(R.string.setup_done), null, ::advance)
                    vm.signingIn -> Row(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                        if (vm.signInContinue) BigButton(stringResource(R.string.sign_in_continue), Icons.AutoMirrored.Filled.Login, a.signIn, modifier = Modifier.weight(2f))
                        else BigButton(stringResource(R.string.signing_in), null, {}, enabled = false, modifier = Modifier.weight(2f))
                        TintedButton(stringResource(R.string.cancel), null, vm::cancelSignIn, Modifier.weight(1f))
                    }
                    else -> Row(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                        BigButton(stringResource(R.string.blocker_sign_in), Icons.AutoMirrored.Filled.Login, a.signIn, modifier = Modifier.weight(1f))
                        TintedButton(stringResource(R.string.key_title), Icons.Filled.Key, a.pasteKey, Modifier.weight(1f))
                    }
                }
            }
        }
    }
}

@Composable
fun PageHeader(mood: Mood, title: String, message: String) {
    Column(Modifier.fillMaxWidth().padding(top = Space.l), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(Space.m)) {
        AgentFace(mood, Modifier.size(width = 96.dp, height = 108.dp))
        Text(title, style = Type.largeTitle.copy(fontSize = Type.title2.fontSize * 1.27f), color = p.ink, textAlign = TextAlign.Center)
        Text(message, style = Type.body, color = p.muted, textAlign = TextAlign.Center)
    }
}

/** A grouped, rounded container like an inset list section. */
@Composable
fun Panel(content: @Composable ColumnScope.() -> Unit) = Column(
    Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(p.surface).padding(Space.l),
    verticalArrangement = Arrangement.spacedBy(Space.xs), content = content,
)

/** A checklist row: done, in progress (a spinner while the app waits) or to do, with an optional line below. */
@Composable
fun CheckRow(title: String, done: Boolean, active: Boolean = false, waiting: Boolean = false, detail: String? = null, onClick: (() -> Unit)? = null) {
    Row(Modifier.fillMaxWidth().then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier).padding(vertical = Space.xs),
        horizontalArrangement = Arrangement.spacedBy(Space.m)) {
        Box(Modifier.size(24.dp, 22.dp), contentAlignment = Alignment.Center) {
            if (waiting && !done) CircularProgressIndicator(Modifier.size(18.dp), color = p.muted, strokeWidth = 2.dp)
            else Icon(if (done) Icons.Filled.CheckCircle else Icons.Outlined.Circle, null,
                tint = if (done) p.ok else if (active) p.accent else p.tertiary, modifier = Modifier.size(22.dp))
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = Type.body.copy(fontWeight = if (active || waiting) FontWeight.SemiBold else FontWeight.Normal),
                color = if (onClick != null && !done) p.accent else p.ink)
            if (detail != null) Text(detail, style = Type.footnote, color = p.muted)
        }
    }
}

@Composable
private fun WelcomePage(vm: AppViewModel, a: SetupActions) {
    PageHeader(Mood.Idle, stringResource(R.string.welcome_title), stringResource(R.string.welcome_msg))
    Panel {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.s)) {
            Icon(Icons.Filled.Shield, null, tint = p.accent, modifier = Modifier.size(20.dp))
            Text(stringResource(R.string.disclosure_title), style = Type.headline, color = p.ink)
        }
        Spacer(Modifier.height(Space.xs))
        Text(stringResource(R.string.disclosure_intro), style = Type.footnote, color = p.muted)
        listOf(R.string.disclosure_1, R.string.disclosure_2, R.string.disclosure_3).forEach {
            Text("•  " + stringResource(it), style = Type.footnote, color = p.muted)
        }
        Text(stringResource(R.string.disclosure_4), style = Type.footnote, color = p.muted)
        Text(stringResource(R.string.privacy_policy), style = Type.footnote.copy(fontWeight = FontWeight.SemiBold), color = p.accent,
            modifier = Modifier.clickable { a.openUrl(Links.PRIVACY) }.padding(vertical = Space.xs))
    }
}

/** What to tell the person about a pairing state (Setup and Settings › Board), or null. */
fun pairingNote(state: String?): Int? = when (state) {
    "bonding" -> R.string.pair_bonding  // MIUI may put Android's prompt in a notification (Redmi Note 11, Android 11)
    "hid_off" -> R.string.pair_hid_off
    "declined" -> R.string.pair_declined
    "failed" -> R.string.pair_failed
    else -> null
}

@Composable
private fun BoardPage(vm: AppViewModel, a: SetupActions) {
    val paired = vm.boardAddress != null
    val connected = paired && (vm.hidPresent || vm.pairing == "hid_ok")
    val mood = when {
        vm.pairing in setOf("scanning", "bonding", "connecting") -> Mood.Listening
        connected -> Mood.Success
        paired -> Mood.Idle
        else -> Mood.Sleeping
    }
    PageHeader(mood, stringResource(R.string.board_title), stringResource(R.string.board_msg))
    Panel {
        CheckRow(if (paired) stringResource(R.string.check_paired, vm.boardName ?: vm.boardAddress!!) else stringResource(R.string.check_not_paired),
            done = paired, active = !paired, waiting = vm.pairing == "bonding")
        CheckRow(stringResource(R.string.check_hid), done = connected, active = paired && !connected, waiting = vm.pairing == "connecting")
        if (connected) {
            val mouse = vm.pointerMode == "mouse"
            CheckRow(stringResource(if (mouse) R.string.check_pointer_mouse else R.string.check_pointer_abs), done = true)
            if (mouse) CheckRow(stringResource(R.string.check_calibrated), done = vm.mouseCal != null, active = vm.mouseCal == null,
                onClick = { vm.push(Route.Calibrate) })
        }
    }
    pairingNote(vm.pairing)?.let { Notice(stringResource(it)) }
    val boards = a.pairedBoards.filter { looksLikeBoard(it.name) && it.address != vm.boardAddress }
    if (boards.isNotEmpty()) Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(stringResource(R.string.choose_other_board).uppercase(), style = Type.footnote, color = p.muted, modifier = Modifier.padding(start = Space.l))
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(p.surface)) {
            boards.forEachIndexed { i, d ->
                ListRow({ a.pick(d.address) }, first = i == 0) {
                    SettingsIcon(Icons.Filled.Bluetooth, androidx.compose.ui.graphics.Color(0xFF007AFF))
                    Column(Modifier.weight(1f)) {
                        Text(d.name ?: d.address, style = Type.body, color = p.ink)
                        Text(d.address, style = Type.caption, color = p.muted)
                    }
                }
            }
        }
    }
    if (!paired) Column(verticalArrangement = Arrangement.spacedBy(Space.xs)) {
        Text(stringResource(R.string.board_try_without), style = Type.footnote, color = p.muted)
        Text(stringResource(R.string.get_board), style = Type.footnote.copy(fontWeight = FontWeight.SemiBold), color = p.accent,
            modifier = Modifier.clickable { a.openUrl(Links.HARDWARE) }.padding(vertical = Space.xs))
        TintedButton(stringResource(R.string.demo_try), Icons.Filled.TheaterComedy, vm::enterDemo)
    }
}

@Composable
private fun AccountPage(vm: AppViewModel) {
    val c = vm.credentials
    PageHeader(if (c != null) Mood.Success else Mood.Idle, stringResource(R.string.account_title), stringResource(R.string.account_msg))
    Panel {
        CheckRow(
            stringResource(if (c != null) R.string.signed_in else R.string.not_signed_in), done = c != null, active = c == null, waiting = vm.signingIn,
            detail = when (c) {
                is Credentials.Account -> c.email.ifEmpty { "manina.ai" }
                is Credentials.Key -> stringResource(R.string.using_key)
                null -> null
            },
        )
    }
    vm.notice?.let { Notice(it) }
}
