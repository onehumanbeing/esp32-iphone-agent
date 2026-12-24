package ai.manina.agent.ui

import ai.manina.agent.App
import ai.manina.agent.R
import ai.manina.agent.run.RunLoop
import ai.manina.agent.api.ApiError
import ai.manina.agent.api.Credentials
import ai.manina.agent.api.Env
import ai.manina.agent.api.LoginServer
import ai.manina.agent.api.Report
import ai.manina.agent.board.BoardPicker
import ai.manina.agent.board.HidCommands
import ai.manina.agent.board.MouseCalibration
import ai.manina.agent.board.Pairing
import ai.manina.agent.board.PointerModes
import ai.manina.agent.data.SavedIntent
import ai.manina.agent.data.SavedRun
import ai.manina.agent.run.RunState
import android.annotation.SuppressLint
import android.app.Application
import android.bluetooth.BluetoothDevice
import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

enum class Tab { Agent, Runs, Files, Settings }

/** The setup pages (iOS onboarding): welcome with the disclosure, the board, the account. */
enum class SetupPage { Welcome, Board, Account }

/** A screen pushed over the tabs. */
sealed interface Route {
    data class Review(val id: String, val save: Boolean = false) : Route
    data class Intent(val id: String) : Route
    /** A .intent file opened from another app: pick what to add. */
    data class IntentFile(val name: String, val items: List<ai.manina.agent.data.IntentArchive.Item>) : Route
    /** [single]: opened from a chip or Settings, just this page with Done. */
    data class Setup(val page: SetupPage, val single: Boolean) : Route
    data object Calibrate : Route
    /** Files tab: a folder or file from Documents; [edit] opens Markdown as text. */
    data class Files(val relative: String, val edit: Boolean = false) : Route
    data object Memory : Route
    data class Settings(val page: SettingsPage) : Route
}

/** Pages pushed from the Settings tab (iOS SettingsView's NavigationLinks). */
enum class SettingsPage { Model, Board, Keyboard, Diagnostics, Developer, Privacy, About, Acknowledgements, Disclaimer, Logs, Tools, Jev }

class AppViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as App

    var tab by mutableStateOf(Tab.Agent)
    val stack = mutableStateListOf<Route>()
    val route: Route? get() = stack.lastOrNull()
    fun push(r: Route) { stack += r }
    fun pop() { if (stack.isNotEmpty()) stack.removeAt(stack.lastIndex) }

    var goal by mutableStateOf("")
    /** The agent's name as the person set it (iOS Settings.agentName); null: the default. */
    var agentName by mutableStateOf(app.settings.agentName)
        private set
    fun renameAgent(name: String) { app.settings.agentName = name; agentName = app.settings.agentName }
    /** A line under the Agent tab's header; [noticeOk]: it says something went well (check, not warning). */
    private var noticeLine by mutableStateOf<Pair<String, Boolean>?>(null)
    var notice: String?
        get() = noticeLine?.first
        set(v) { noticeLine = v?.let { it to false } }
    val noticeOk: Boolean get() = noticeLine?.second == true
    fun success(text: String) { noticeLine = text to true }
    var credentials by mutableStateOf(app.auth.credentials())
        private set
    var env by mutableStateOf(app.auth.env)
        private set
    var boardAddress by mutableStateOf(app.store.get("board"))
        private set
    var boardName by mutableStateOf(app.store.get("board_name"))
        private set
    var signingIn by mutableStateOf(false)
        private set
    private var signInJob: Job? = null
    private var login: LoginServer? = null

    var disclosureAccepted by mutableStateOf(app.store.flag(DISCLOSURE))
        private set
    fun acceptDisclosure() {
        app.store.setFlag(DISCLOSURE, true); disclosureAccepted = true
        viewModelScope.launch { app.trial.ensure() } // Manina AI Free without an account, where this phone can enroll
    }
    /** Enrolled on the gateway: Manina AI Free runs without a manina.ai sign-in. */
    var freeEnrolled by mutableStateOf(app.trial.enrolled.value)
        private set
    /** Settings › Privacy › Withdraw: nothing is sent again until the disclosure is accepted again. */
    fun withdrawDisclosure() { app.store.setFlag(DISCLOSURE, false); disclosureAccepted = false }
    val onboarded get() = app.store.flag(ONBOARDED)
    fun finishOnboarding() = app.store.setFlag(ONBOARDED, true)

    /** Demo mode (MockRunner): Start plays a scripted run; the person's runs, intents and memory aren't touched. */
    var demo by mutableStateOf(app.demo)
        private set

    /** From Setup › Board, Home or Settings › Developer: not while a real task or a recording is going on. */
    fun enterDemo() {
        val real = ai.manina.agent.service.TaskBus.run.value?.status == "running" && !ai.manina.agent.mock.MockRunner.running
        if (real || ai.manina.agent.record.DemoRecorder.state.value.busy) { notice = app.getString(R.string.demo_busy); return }
        app.demo = true
        demo = true
        ai.manina.agent.service.TaskBus.run.value = null
        ai.manina.agent.service.TaskBus.shots.clear()
        finishOnboarding()
        stack.clear()
        tab = Tab.Agent
        notice = null
        goal = app.getString(ai.manina.agent.mock.MockScript.goal)
        viewModelScope.launch { withContext(Dispatchers.IO) { ai.manina.agent.mock.MockRunner.seed(app) }; reloadRuns() }
    }

    /** Back to the real app: the demo run stops and every demo run is deleted. */
    fun leaveDemo() {
        viewModelScope.launch {
            ai.manina.agent.mock.MockRunner.stopAndWait()
            app.demo = false
            demo = false
            withContext(Dispatchers.IO) { ai.manina.agent.mock.MockRunner.root(app.cacheDir).deleteRecursively() }
            ai.manina.agent.service.TaskBus.run.value = null
            ai.manina.agent.service.TaskBus.shots.clear()
            stack.clear()
            tab = Tab.Agent
            goal = ""
            reloadRuns()
        }
    }

    // Run history and saved intents.
    var runs by mutableStateOf<List<SavedRun>>(emptyList())
        private set
    var intents by mutableStateOf(app.intents.list())
        private set

    fun reloadRuns() { viewModelScope.launch { runs = withContext(Dispatchers.IO) { app.runs.list() } } }
    fun run(id: String): SavedRun? = runs.firstOrNull { it.id == id } ?: app.runs.get(id)
    fun deleteRun(id: String) { app.runs.delete(id); reloadRuns() }
    fun deleteRuns(failedOnly: Boolean) {
        app.runs.deleteAll(failedOnly, keep = ai.manina.agent.service.TaskBus.run.value?.takeIf { it.status == "running" }?.id)
        reloadRuns()
    }

    fun intent(id: String) = intents.firstOrNull { it.id == id }
    fun saveIntent(i: SavedIntent) { app.intents.upsert(i); intents = app.intents.list() }
    /** Intent page › Undo: Use the Previous Steps (iOS undoLearned). */
    fun undoLearned(id: String) {
        val i = app.intents.list().firstOrNull { it.id == id } ?: return
        app.intents.folder(id)?.let { ai.manina.agent.data.IntentLearner.undo(i, it) }?.let(::saveIntent)
    }
    fun deleteIntent(id: String) { app.intents.delete(id); intents = app.intents.list() }
    fun reloadIntents() { intents = app.intents.list() }

    fun chooseBoard(address: String, name: String?) {
        app.store.put("board", address)
        app.store.put("board_name", name)
        boardAddress = address
        boardName = name
        refreshPointerMode()
    }

    /** Settings › Board › Forget: the app no longer uses this board (the caller sent `unpair` first when it could). */
    fun forgetBoard() {
        app.store.put("board", null)
        app.store.put("board_name", null)
        app.settings.boardFirmware = null
        app.settings.boardTarget = null
        boardAddress = null
        boardName = null
        pairing = null
        refreshPointerMode()
    }

    /** Pairing progress: scanning, none_found, bonding, connecting, hid_ok, hid_off, declined, failed; null when idle. */
    var pairing by mutableStateOf<String?>(null)
        private set

    /** Android 7 and older look for the board with a short scan (MainActivity.findBoard): busy while it runs. */
    fun scanStarted() { pairing = "scanning" }
    fun scanFoundNothing(message: String) { pairing = "none_found"; notice = message }
    var pointerMode by mutableStateOf(PointerModes.detect(application, app.store.get("board_name")))
        private set
    var mouseCal by mutableStateOf(app.mouseCalibration())
        private set
    var calibrating by mutableStateOf(false)
        private set

    /** Only the mouse fallback needs calibration; the pen (touch) lands where it points. */
    val needsCalibration get() = boardAddress != null && pointerMode == "mouse" && mouseCal == null

    /** Bonds with the picked board (in the app), then checks that Android connected its pointer and keyboard. */
    @SuppressLint("MissingPermission")
    fun pair(device: BluetoothDevice) {
        viewModelScope.launch {
            pairing = "bonding"
            if (!Pairing.bond(app, device)) { pairing = "declined"; return@launch }
            chooseBoard(device.address, device.name)
            pairing = "connecting"
            pairing = try {
                app.board.connect(device)
                // Older firmware has no `hid` in its status: take that as connected.
                if (Pairing.waitHid(app.board).let { it == null || it == "ok" }) "hid_ok" else "hid_off"
            } catch (e: Exception) {
                notice = e.message
                "failed"
            } finally {
                app.board.close()
            }
            refreshPointerMode()
        }
    }

    /** The board is connected as this phone's pointer and keyboard (checked on resume and after pairing). */
    var hidPresent by mutableStateOf(PointerModes.present(application, app.store.get("board_name")))
        private set

    /** Xiaomi: "Display pop-up windows while running in the background" is off, so the app can't open apps itself. */
    var miuiPopupsOff by mutableStateOf(false)
        private set

    /** A skin that can block that (BackgroundStart.asks): the one-time ask below is shown. */
    var popupsAsk by mutableStateOf(false)
        private set

    fun refreshMiuiPopups() {
        miuiPopupsOff = !ai.manina.agent.run.BackgroundStart.allowed(app)
        popupsAsk = ai.manina.agent.run.BackgroundStart.asks(app)
    }

    /** The one-time ask for that permission, shown once a board is paired (not in a run). */
    var miuiAsked by mutableStateOf(app.store.flag(MIUI_ASKED))
        private set

    fun markMiuiAsked() { app.store.setFlag(MIUI_ASKED, true); miuiAsked = true }

    /** The one-time tip about the Manina keyboard, shown on Home (never in a run) while it is off in Android. */
    var keyboardTipShown by mutableStateOf(app.store.flag(KEYBOARD_TIP))
        private set

    fun markKeyboardTip() { app.store.setFlag(KEYBOARD_TIP, true); keyboardTipShown = true }

    fun refreshPointerMode() {
        pointerMode = PointerModes.detect(app, boardName)
        mouseCal = app.mouseCalibration()
        hidPresent = PointerModes.present(app, boardName)
    }

    private val calClicks = mutableListOf<Pair<Float, Float>>()

    /**
     * Mouse calibration: corner + `move 100 100` + click, then corner + `move 300 300` + click. Both clicks land on the
     * calibration screen (onCalibrationClick), which gives pixels per unit and the offset.
     */
    fun calibrate() {
        if (calibrating) return
        val device = boardAddress?.let { BoardPicker.device(app, it) } ?: return
        calClicks.clear()
        calibrating = true
        notice = null
        viewModelScope.launch {
            try {
                app.board.connect(device)
                val profile = app.mouseProfile()
                fun checkMode() {
                    if (app.mouseProfile() != profile || PointerModes.active(app, boardName) != "mouse")
                        throw IllegalStateException(app.getString(R.string.calibration_failed))
                }
                for (u in MouseCalibration.UNITS) {
                    val before = calClicks.size
                    app.board.ok(HidCommands.HOME_CORNER)
                    app.board.ok(HidCommands.move(u, u))
                    checkMode()
                    app.board.ok(HidCommands.CLICK)
                    withTimeoutOrNull(3_000) { while (calClicks.size == before) delay(50) }
                        ?: throw IllegalStateException(app.getString(R.string.calibration_failed))
                }
                val c = MouseCalibration.from(calClicks[0], calClicks[1])
                android.util.Log.i("Manina", "calibration: ${MouseCalibration.encode(c)}")
                if (!c.plausible()) throw IllegalStateException(app.getString(R.string.calibration_failed))
                checkMode()
                app.saveMouseCalibration(c, profile)
                mouseCal = c
                if (route == Route.Calibrate) pop()
            } catch (e: Exception) {
                notice = e.message ?: e.toString()
            } finally {
                calibrating = false
                app.board.close()
            }
        }
    }

    fun onCalibrationClick(x: Float, y: Float) {
        if (calibrating) calClicks += x to y
        android.util.Log.i("Manina", "calibration click $x,$y (recording $calibrating)")
    }

    /** Sends a report from inside the app; [fallback] gets it when the endpoint refused (email). Returns via [sentId]. */
    var sentId by mutableStateOf<String?>(null)
    fun sendReport(d: Report.Draft, fallback: (Report.Draft) -> Unit) {
        viewModelScope.launch {
            if (app.api.report(d)) sentId = d.id else fallback(d)
        }
    }

    fun switchEnv(e: Env) {
        app.auth.env = e
        env = e
    }

    /**
     * Starts the CLI's handoff; [open] shows the sign-in page (a Custom Tab). Tapped again while it waits, it opens the
     * same page again: a new port and state would turn the page already open in the browser into a dead link.
     */
    fun signIn(open: (String) -> Unit) {
        val waiting = login
        if (signingIn && waiting != null && waiting.isOpen && signInJob?.isActive == true) { open(signInUrl(waiting)); return }
        cancelSignIn()
        val server = LoginServer().also { login = it }
        if (ai.manina.agent.BuildConfig.DEBUG) android.util.Log.d("Manina", "signin: port ${server.port} state ${server.state}")
        signingIn = true
        signInJob = viewModelScope.launch {
            try {
                val cb = server.await()
                app.auth.saveAccount(cb)
                credentials = app.auth.credentials()
                notice = null
                // Checks the token now, not at the first task. A refused one signs out again; a slow or unreachable
                // network keeps the account (the first task asks again): a request that hung used to leave the screen
                // saying "not signed in" although the account was saved.
                try { app.auth.bearer() } catch (e: ai.manina.agent.api.SignedOut) {
                    app.auth.signOut(); credentials = null; throw e
                } catch (e: java.io.IOException) { /* kept */ }
            } catch (e: Exception) {
                // Cancel closes the waiting server, which ends with "Socket closed": not an error to show.
                if (e !is kotlinx.coroutines.CancellationException && isActive) notice = e.message
            } finally {
                server.close()
                signingIn = false
            }
        }
        open(signInUrl(server))
    }

    private fun signInUrl(server: LoginServer) = server.url(env, ai.manina.agent.api.InstallSource.of(app),
        zh = java.util.Locale.getDefault().language == "zh")

    fun cancelSignIn() {
        signInJob?.cancel() // first, so the closed socket below reads as a cancel
        login?.close()
        signingIn = false
    }

    fun saveKey(key: String): Boolean {
        if (!Credentials.isKey(key.trim())) return false
        app.auth.saveKey(key.trim())
        credentials = app.auth.credentials()
        return true
    }

    fun signOut() {
        app.auth.signOut()
        credentials = null
    }

    init {
        viewModelScope.launch { app.trial.enrolled.collect { freeEnrolled = it } }
        // the system may have cleared the cache (demo runs live there) since the last launch
        if (demo) viewModelScope.launch { withContext(Dispatchers.IO) { ai.manina.agent.mock.MockRunner.seed(app) }; reloadRuns() }
    }

    override fun onCleared() {
        login?.close()
    }

    companion object {
        const val DISCLOSURE = "disclosure_v1"
        private const val ONBOARDED = "onboarded_v1"
        private const val MIUI_ASKED = "miui_popups_asked"
        private const val KEYBOARD_TIP = "keyboard_tip_shown"

        /** What a finished run means for the person, in their language. */
        fun describe(context: Context, status: String, message: String, steps: Int, error: ApiError? = null): String = when (status) {
            "running" -> context.getString(R.string.status_running)
            "done" -> context.getString(R.string.status_done)
            "stopped" -> context.getString(R.string.status_stopped)
            "needs" -> context.getString(R.string.status_needs, helpText(context, message))
            "max_steps" -> context.getString(R.string.status_max_steps, steps)
            "secure" -> context.getString(R.string.status_secure)
            "board" -> context.getString(R.string.status_board)
            "capture" -> context.getString(R.string.status_capture)
            else -> error?.let { describe(context, it) } ?: context.getString(R.string.status_error, message)
        }

        /** A free-line refusal (TrialWire codes), as iOS's TrialError / LLMError texts. */
        fun freeText(code: String) = when (code) {
            ai.manina.agent.trial.TrialWire.USED_UP -> R.string.free_used_up
            ai.manina.agent.trial.TrialWire.USED_UP_TODAY -> R.string.free_used_up_today
            ai.manina.agent.trial.TrialWire.COOLDOWN -> R.string.free_cooldown
            ai.manina.agent.trial.TrialWire.TIME_UP -> R.string.free_time_up
            ai.manina.agent.trial.TrialWire.INTERRUPTED -> R.string.free_interrupted
            ai.manina.agent.trial.TrialWire.RUN_ENDED -> R.string.free_run_ended
            ai.manina.agent.trial.TrialWire.PLATFORM_OFF, ai.manina.agent.trial.TrialWire.UNAVAILABLE -> (if (ai.manina.agent.BuildConfig.ACCOUNTS) R.string.free_unavailable else R.string.free_unavailable_own)
            ai.manina.agent.trial.TrialWire.OPTIMIZE_OFF -> R.string.free_optimize_off
            else -> R.string.free_busy
        }

        /** A help reason from RunLoop (English there) in the app's language; any other text as it is. */
        fun helpText(context: Context, msg: String): String {
            val key = RunLoop.WHY.entries.firstOrNull { it.value == msg }?.key
            val res = when (key) {
                "home" -> R.string.why_home; "wait" -> R.string.why_wait; "unsure" -> R.string.why_unsure
                "offscreen" -> R.string.why_offscreen; "lost" -> R.string.why_lost; "secure" -> R.string.why_secure; "blurred" -> R.string.why_blurred
                "pointer" -> R.string.why_pointer; "moving" -> R.string.why_moving; else -> null
            }
            if (res != null) return context.getString(res)
            if (msg == RunLoop.KEYBOARD_HINT) return context.getString(R.string.kb_hint_turn_on)
            if (msg == ai.manina.agent.run.BackToModel.NOT_TYPED) return context.getString(R.string.why_not_typed)
            if (msg == ai.manina.agent.run.TapCycle.STUCK) return context.getString(R.string.why_cycle)
            val step = msg.substringAfter(" (", "").removeSuffix(")")
            return when {
                msg.startsWith(RunLoop.TYPE_HELP + " (") -> context.getString(R.string.why_type, step)
                msg.startsWith(RunLoop.OPEN_HELP + " (") -> context.getString(R.string.why_open, step)
                else -> msg
            }
        }

        fun describe(context: Context, s: RunState) = describe(context, s.status, s.message, s.steps.size, s.error)

        fun describe(context: Context, e: ApiError): String = when (e.kind) {
            "signin" -> context.getString(R.string.err_signin)
            "topup" -> context.getString(R.string.err_topup)
            "billing" -> context.getString(R.string.err_billing)
            "limit" -> context.getString(R.string.err_limit)
            "soon" -> context.getString(R.string.err_soon)
            "input" -> context.getString(when (e.code) {
                "goal_too_long" -> R.string.err_goal_length
                "goal_invalid" -> R.string.err_goal_invalid
                "plan_invalid" -> R.string.err_plan_invalid
                else -> R.string.err_input
            })
            "content" -> context.getString(R.string.err_content)
            "rate_day" -> context.getString(if (e.code == ai.manina.agent.model.LlmClient.OPENROUTER) R.string.err_rate_day_openrouter else R.string.err_rate_day)
            "rate_minute" -> context.getString(if (e.code == ai.manina.agent.model.LlmClient.OPENROUTER) R.string.err_rate_minute_openrouter else R.string.err_rate_minute)
            "offline" -> context.getString(R.string.err_offline)
            ai.manina.agent.trial.TrialWire.KIND -> context.getString(freeText(e.code))
            "model" -> e.detail.ifBlank { context.getString(R.string.err_unavailable, e.status.toString()) } // your own provider's words
            else -> context.getString(R.string.err_unavailable, if (e.status > 0) e.status.toString() else e.code)
        }
    }
}
