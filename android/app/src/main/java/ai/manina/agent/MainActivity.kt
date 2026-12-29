package ai.manina.agent

import ai.manina.agent.api.Credentials
import ai.manina.agent.api.Links
import ai.manina.agent.api.Report
import ai.manina.agent.board.BoardPicker
import ai.manina.agent.entry.AgentWidget
import ai.manina.agent.entry.Entries
import ai.manina.agent.entry.Entry
import ai.manina.agent.mock.MockRunner
import ai.manina.agent.entry.EntryRequest
import ai.manina.agent.service.RunNotices
import ai.manina.agent.service.TaskBus
import ai.manina.agent.service.TaskService
import ai.manina.agent.service.instructionText
import ai.manina.agent.ui.AppViewModel
import ai.manina.agent.ui.BoardItem
import ai.manina.agent.ui.HomeActions
import ai.manina.agent.ui.KeyDialog
import ai.manina.agent.ui.KeyOfferDialog
import ai.manina.agent.ui.ManinaTheme
import ai.manina.agent.ui.QuickAskDialog
import ai.manina.agent.ui.ReportDialog
import ai.manina.agent.ui.ReportSentDialog
import ai.manina.agent.ui.ReportTarget
import ai.manina.agent.ui.Root
import ai.manina.agent.ui.RootActions
import ai.manina.agent.ui.Route
import ai.manina.agent.ui.SettingsActions
import ai.manina.agent.ui.SetupActions
import ai.manina.agent.ui.SetupPage
import ai.manina.agent.ui.Tab
import ai.manina.agent.ui.TaskConsentDialog
import ai.manina.agent.ui.blocker
import ai.manina.agent.ui.openIntentFile
import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import ai.manina.agent.capture.wholeScreenIntent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Debug builds: the one keyboard test running (MainActivity.keyboardTest). */
private var kbTest: kotlinx.coroutines.Job? = null

/** The longest wait at a start for a paired board to come back as the pointer and keyboard (it reconnects shortly
 *  after the app opens); after it the board page shows as before. */
private const val HID_WAIT_MS = 5000L

@SuppressLint("MissingPermission") // Bluetooth calls run after the permission request below
class MainActivity : ComponentActivity() {
    private val vm: AppViewModel by viewModels()
    private val paired = mutableStateListOf<BoardItem>()
    private var keyEntry by mutableStateOf(false)
    private var consentFor by mutableStateOf<Boolean?>(null) // the task consent dialog; value = noBoard
    private var reporting by mutableStateOf<ReportTarget?>(null)
    private var quickAsk by mutableStateOf(false)
    private var offeredKey by mutableStateOf<String?>(null)
    private var afterPermissions: (() -> Unit)? = null
    private var pendingNoBoard = false
    private var pendingGoal = ""
    private var pendingSteps = ""
    private var pendingIntent: String? = null
    private var pendingPrevious: String? = null
    private var pendingResume: String? = null
    private var showInterrupted by mutableStateOf(true)

    private val permissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { granted ->
        val bt = Build.VERSION.SDK_INT < 31 || granted[Manifest.permission.BLUETOOTH_CONNECT] != false
        if (bt) afterPermissions?.invoke() else {
            showInterrupted = true
            vm.notice = getString(R.string.need_bluetooth)
        }
        afterPermissions = null
    }

    private val projection = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val data = r.data
        if (r.resultCode == Activity.RESULT_OK && data != null && pendingGoal.isNotBlank()) {
            hideKeyboard() // the task field's keyboard coming back would move the first frame
            TaskService.start(this, pendingGoal, pendingSteps, pendingNoBoard, r.resultCode, data, pendingIntent, pendingPrevious, pendingResume)
            // Without a board nothing can press Home for us, and the first frame must show the phone, not Manina.
            if (pendingNoBoard || pendingResume != null) moveTaskToBack(true)
        } else showInterrupted = true
        pendingResume = null
    }

    /** Sharing stopped mid-task and the person tapped "Share the screen again": the same task goes on. */
    private val reshareProjection = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val data = r.data
        if (r.resultCode == Activity.RESULT_OK && data != null) {
            TaskService.reshare(this, r.resultCode, data)
            moveTaskToBack(true) // back to the screen the task was on
        }
    }

    private fun reshare(intent: Intent?) {
        if (intent?.action != TaskService.ACTION_RESHARE) return
        intent.action = null
        reshareProjection.launch((getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager).wholeScreenIntent())
    }

    /** Record me doing it: a fresh capture token for this recording, then out of the way to the Home screen. */
    private val recordProjection = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val data = r.data
        if (r.resultCode == Activity.RESULT_OK && data != null) {
            ai.manina.agent.service.RecordService.start(this, r.resultCode, data)
            moveTaskToBack(true)
        }
    }

    /** Share screen with the computer: a fresh capture token for this sharing session (Settings › Board). */
    private val shareProjection = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val data = r.data
        if (r.resultCode == Activity.RESULT_OK && data != null) ai.manina.agent.service.ShareService.start(this, r.resultCode, data)
    }

    private fun startSharing() {
        if (vm.demo) { vm.notice = getString(R.string.demo_off_here); return }
        if (TaskBus.run.value?.status == "running" || ai.manina.agent.record.DemoRecorder.state.value.busy) return
        withPermissions(board = true) {
            shareProjection.launch((getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager).wholeScreenIntent())
        }
    }

    private fun startRecording() {
        if (vm.demo) return
        if (TaskBus.run.value?.status == "running" || ai.manina.agent.record.DemoRecorder.state.value.busy) return
        withPermissions(board = false) {
            ai.manina.agent.service.ShareService.stop(this, ai.manina.agent.service.ShareService.BUSY_TASK)
            recordProjection.launch((getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager).wholeScreenIntent())
        }
    }

    private val association = registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { r ->
        BoardPicker.fromAssociation(r.data)?.let { vm.pair(it) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null && !vm.onboarded && vm.route == null) vm.push(Route.Setup(SetupPage.Welcome, false))
        listPaired()
        ai.manina.agent.record.DemoRecorder.restore(application as App)
        harnessGoal(intent)
        if (savedInstanceState == null) openFile(intent)
        if (savedInstanceState == null) { entry(intent); reshare(intent) }
        val actions = RootActions(
            home = HomeActions(start = ::askToStart, stop = { if (vm.demo) MockRunner.stop() else TaskService.stop(this) },
                next = { moveTaskToBack(true); TaskBus.next.trySend(Unit) }, report = ::report,
                // The run looks at the screen again after these: it must see the phone, not Manina.
                answer = { if (it != "takeover") moveTaskToBack(true); TaskBus.answer.trySend(it) },
                steer = { TaskBus.steer.trySend(it); if (!TaskBus.paused.value && !vm.demo) moveTaskToBack(true) },
                pause = {
                    if (vm.demo) MockRunner.pause() else {
                        if (TaskBus.paused.value) moveTaskToBack(true)
                        startService(android.content.Intent(this, TaskService::class.java).setAction(TaskService.ACTION_PAUSE))
                    }
                },
                startIntent = { askToStart(it.goal(), it.steps, false, it.id) },
                continueRun = ::continueRun, record = ::startRecording,
                stopRecording = { ai.manina.agent.service.RecordService.stop(this) },
                cancelRecording = { ai.manina.agent.service.RecordService.cancel(this) }),
            settings = SettingsActions(
                signIn = { vm.signIn(::openTab) }, pasteKey = { keyEntry = true }, openUrl = ::openTab, email = ::emailSupport,
                language = if (Build.VERSION.SDK_INT >= 33) ({ openSettings(Settings.ACTION_APP_LOCALE_SETTINGS) }) else null,
                notifications = if (Build.VERSION.SDK_INT >= 26) ({ openSettings(Settings.ACTION_APP_NOTIFICATION_SETTINGS) }) else null,
                findBoard = ::findBoard, withBluetooth = { then -> withPermissions(board = true, then) },
                shareScreen = ::startSharing,
            ),
            setup = SetupActions(findBoard = ::findBoard, pairedBoards = paired, pick = { address ->
                BoardPicker.device(this, address)?.let { vm.pair(it) }
            }, signIn = { vm.signIn(::openTab) }, pasteKey = { keyEntry = true }, openUrl = ::openTab),
            report = ::report,
        )
        setContent {
            val run by TaskBus.run.collectAsState()
            val instruction by TaskBus.instruction.collectAsState()
            ManinaTheme {
                Root(vm, run, instruction, instructionText(this, instruction), actions)
                val app = application as App
                if (showInterrupted && !vm.demo && vm.route == null && consentFor == null) app.interrupted?.let { recovery ->
                    val saved = recovery.run
                    ai.manina.agent.ui.Alert(getString(R.string.restart_prompt), onDismiss = { moveTaskToBack(true) },
                        confirm = getString(R.string.restart_continue), onConfirm = {
                            showInterrupted = false
                            prepareStart(saved.goal, "", saved.noBoard, saved.intent, saved.previous, false, saved.id)
                        }, dismiss = getString(R.string.restart_end), onDismissButton = {
                            app.endInterrupted()
                            vm.reloadRuns()
                        }) {
                        val body = if (recovery.pending.isEmpty()) R.string.restart_detail else R.string.restart_check
                        Text(getString(body, saved.goal, saved.steps.size), Modifier.verticalScroll(rememberScrollState()))
                    }
                }
                consentFor?.let { noBoard ->
                    TaskConsentDialog(noBoard, onStart = { consentFor = null; capture(noBoard) }, onCancel = { consentFor = null; pendingResume = null; showInterrupted = true })
                }
                if (keyEntry) KeyDialog(onSave = { k -> vm.saveKey(k).also { if (it) keyEntry = false } }, onCancel = { keyEntry = false })
                reporting?.let { t ->
                    ReportDialog(t, hasShot = t.step != null && shotFor(t) != null, onSend = { reason, comment, withShot ->
                        reporting = null
                        val shot = if (withShot) shotFor(t) else null
                        vm.sendReport(Report.Draft(t.runId, t.step, t.goal, t.aiText, reason, comment, shot), ::emailReport)
                    }, onClose = { reporting = null })
                }
                vm.sentId?.let { ReportSentDialog(it) { vm.sentId = null } }
                if (quickAsk) QuickAskDialog(run?.takeIf { it.status == "running" }?.goal, Entry.ranked(vm.intents, vm.runs.map { it.goal }).take(6),
                    onSend = { text -> quickAsk = false; quickTask(text) },
                    onPick = { i -> quickAsk = false; vm.goal = i.prompt; askToStart(i.prompt, i.steps, vm.boardAddress == null) },
                    onClose = { quickAsk = false })
                offeredKey?.let { k -> KeyOfferDialog(k, onUse = { offeredKey = null; vm.saveKey(k) }, onCancel = { offeredKey = null }) }
            }
        }
    }

    /** Reports go to Manina's server: not from demo mode, where nothing is sent. */
    private fun report(t: ReportTarget) {
        if (vm.demo) vm.notice = getString(R.string.demo_off_here) else reporting = t
    }

    /** The step's frame: from the live run, else from the saved run on disk. */
    private fun shotFor(t: ReportTarget): ByteArray? {
        val n = t.step ?: return null
        if (TaskBus.run.value?.id == t.runId) TaskBus.shots[n]?.let { return it }
        return vm.run(t.runId)?.frame(n)?.takeIf { it.exists() }?.readBytes()
    }

    private fun openSettings(action: String) {
        val i = Intent(action).putExtra(Settings.EXTRA_APP_PACKAGE, packageName).setData(Uri.parse("package:$packageName"))
        runCatching { startActivity(i) }.onFailure { runCatching { startActivity(Intent(action).putExtra(Settings.EXTRA_APP_PACKAGE, packageName)) } }
    }

    override fun onResume() {
        super.onResume()
        ai.manina.agent.record.DemoRecorder.appVisible = true
        vm.refreshPointerMode()
        vm.refreshMiuiPopups()
        vm.reloadRuns()
        listPaired()
    }

    override fun onStop() {
        super.onStop()
        keyboardMode?.let { window.setSoftInputMode(it); keyboardMode = null }
    }

    private var keyboardMode: Int? = null

    /** Keeps Manina's own keyboard down while a run takes over the screen; the field's usual mode is back in onStop. */
    private fun hideKeyboard() {
        if (keyboardMode == null) keyboardMode = window.attributes.softInputMode
        window.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN or
            (window.attributes.softInputMode and android.view.WindowManager.LayoutParams.SOFT_INPUT_MASK_ADJUST))
        androidx.core.view.WindowCompat.getInsetsController(window, window.decorView).hide(androidx.core.view.WindowInsetsCompat.Type.ime())
        window.decorView.findFocus()?.clearFocus()
    }

    override fun onPause() {
        super.onPause()
        ai.manina.agent.record.DemoRecorder.appVisible = false
        Entries.refreshShortcuts(this)
        AgentWidget.update(this)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        harnessGoal(intent)
        openFile(intent)
        entry(intent)
        reshare(intent)
    }

    /** Tiles, shortcuts, the widget and manina:// links (iOS: controls, App Shortcuts, iphoneagent:// links). */
    private fun entry(intent: Intent?) {
        if (intent == null || intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return
        val req = Entry.from(intent.action, intent.dataString, intent.getStringExtra(Entry.EXTRA_GOAL), intent.getStringExtra(Entry.EXTRA_INTENT_ID),
            intent.getStringExtra(Entry.EXTRA_RUN_ID)) ?: return
        intent.action = null
        intent.data = null
        val current = TaskBus.run.value
        when (req) {
            EntryRequest.Quick -> { home(); quickAsk = true }
            is EntryRequest.Run -> { home(); runFromEntry(req) }
            is EntryRequest.Review -> when {
                current?.status == "running" && current.id == req.runId -> home()
                vm.run(req.runId) != null -> vm.push(Route.Review(req.runId))
                else -> { home(); vm.notice = getString(R.string.entry_run_gone) }
            }
            is EntryRequest.Retry, is EntryRequest.Continue -> {
                home()
                RunNotices.cancel(this, RunNotices.ID_FINISHED)
                when {
                    current?.status == "running" -> vm.notice = getString(R.string.entry_already_running, current.goal)
                    req is EntryRequest.Retry -> retryRun(req.runId)
                    req is EntryRequest.Continue -> continueRun(req.runId, "")
                }
            }
            is EntryRequest.Key -> if (!BuildConfig.ACCOUNTS) home() else if (Credentials.isKey(req.key)) offeredKey = req.key else { home(); vm.notice = getString(R.string.key_invalid) }
        }
    }

    /** The Agent tab with nothing pushed over it (setup, while it isn't finished, stays). */
    private fun home() {
        while (vm.route != null && vm.route !is Route.Setup) vm.pop()
        vm.tab = Tab.Agent
    }

    /** A run from outside asks as the Start button does: the consent dialog, then the system capture dialog. */
    private fun runFromEntry(r: EntryRequest.Run) {
        val current = TaskBus.run.value
        if (current?.status == "running") { vm.notice = getString(R.string.entry_already_running, current.goal); return }
        lifecycleScope.launch {
            // A shortcut's intent that was deleted since doesn't fall back to another one.
            val picked = r.goal?.let { it to "" } ?: (if (r.intentId != null) vm.intent(r.intentId)
                else withContext(Dispatchers.IO) { Entry.last(vm.intents, (application as App).runs.list().map { it.goal }) })
                ?.let { it.prompt to it.steps }
            if (picked == null) { vm.notice = getString(R.string.entry_no_intents); return@launch }
            vm.goal = picked.first
            askToStart(picked.first, picked.second, vm.boardAddress == null)
        }
    }

    /** The quick sheet's text: joins the running task (iOS steer), else starts one. */
    private fun quickTask(text: String) {
        if (TaskBus.run.value?.status == "running") {
            TaskBus.steer.trySend(text)
            vm.success(getString(R.string.entry_added))
        } else {
            vm.goal = text
            askToStart(text, "", vm.boardAddress == null)
        }
    }

    /**
     * Debug builds only: `am start ... --es goal "..." [--es steps "a\nb"] [--ez no_board true]` fills the goal (and the
     * person's own steps, lines split at a literal \n) and opens the task consent (android/harness/run.sh). The
     * disclosure and Android's capture dialog still need taps.
     */
    private fun harnessGoal(intent: Intent?) {
        if (BuildConfig.DEBUG) intent?.getStringExtra("kbtest")?.let { text -> intent.removeExtra("kbtest"); keyboardTest(text) }
        if (!BuildConfig.DEBUG || intent?.action == Entry.ACTION_RUN) return
        val goal = intent?.getStringExtra("goal") ?: return
        val noBoard = intent.getBooleanExtra("no_board", false)
        val steps = intent.getStringExtra("steps").orEmpty().replace("\\n", "\n")
        intent.removeExtra("goal"); intent.removeExtra("steps")
        vm.goal = goal
        window.decorView.post { askToStart(goal, steps, noBoard) }
    }

    /**
     * Debug builds only, the Manina keyboard without a board: `am start ... --es kbtest "text"`. Manina steps aside; in
     * the next 8 s the tester focuses a field in another app, then taps Manina's row when Android's keyboard list shows.
     * The outcome and the keyboard in use afterwards go to the log ("kbtest:").
     */
    private fun keyboardTest(text: String) {
        moveTaskToBack(true)
        if (kbTest?.isActive == true) return
        val kb = ai.manina.agent.keyboard.ManinaKeyboard(applicationContext)
        val byHand = object : ai.manina.agent.keyboard.ManinaKeyboard.Ui {
            override suspend fun pick(names: Set<String>, picked: () -> Boolean): Boolean {
                repeat(150) { if (picked()) return true; kotlinx.coroutines.delay(100) }
                return false
            }
            override suspend fun refocus() { android.util.Log.i("Manina", "kbtest refocus"); kotlinx.coroutines.delay(1500) }
        }
        kbTest = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Main).launch {
            kotlinx.coroutines.delay(8_000)
            val t0 = android.os.SystemClock.elapsedRealtime()
            val out = kb.type(text, byHand)
            android.util.Log.i("Manina", "kbtest: $out in ${android.os.SystemClock.elapsedRealtime() - t0} ms; keyboard now " + kb.currentId())
        }
    }

    /** A .intent file opened from another app (Files, mail, chat): its page, to pick what to add. */
    private fun openFile(intent: Intent?) {
        val uri = intent?.data?.takeIf { intent.action == Intent.ACTION_VIEW && it.scheme != "manina" } ?: return // manina:// is entry()'s
        intent.data = null
        vm.openIntentFile(uri)
    }

    /** Start (or ▶ on an intent, [intentId]): what is missing opens its fix; otherwise the per-task consent, then capture. */
    private fun askToStart(goal: String, steps: String, noBoard: Boolean, intentId: String? = null, previous: String? = null, waited: Boolean = false) {
        prepareStart(goal, steps, noBoard, intentId, previous, waited, null)
    }

    private fun prepareStart(goal: String, steps: String, noBoard: Boolean, intentId: String?, previous: String?, waited: Boolean, resume: String?) {
        if (!vm.demo && (application as App).interrupted?.run?.id != resume) {
            showInterrupted = true
            home()
            return
        }
        vm.notice = null
        // Never over a running task: nothing here starts one, and the board page isn't shown during a run.
        TaskBus.run.value?.takeIf { it.status == "running" }?.let { vm.notice = getString(R.string.entry_already_running, it.goal); return }
        if (vm.demo) { // the scripted run: no consent, capture or board, nothing is sent (MockRunner)
            if (goal.isBlank()) vm.notice = getString(R.string.need_goal) else { vm.tab = Tab.Agent; MockRunner.start(application as App, goal.trim()) }
            return
        }
        val block = blocker(vm, guide = noBoard)
        when {
            goal.isBlank() -> vm.notice = getString(R.string.need_goal)
            ai.manina.agent.record.DemoRecorder.state.value.busy -> vm.notice = getString(R.string.rec_finish_first)
            // Paired, but the board isn't back as the phone's pointer and keyboard yet (it reconnects a few seconds
            // after the app opens): waited for before the board page is shown, which a start right away landed on.
            block != null && block.text == R.string.input_missing && !waited -> lifecycleScope.launch {
                for (i in 0 until (HID_WAIT_MS / 250).toInt()) {
                    vm.refreshPointerMode()
                    if (vm.hidPresent) break
                    kotlinx.coroutines.delay(250)
                }
                prepareStart(goal, steps, noBoard, intentId, previous, true, resume)
            }
            block != null -> { block.fix(); showInterrupted = true }
            else -> { pendingResume = resume; pendingGoal = goal.trim(); pendingSteps = steps; pendingIntent = intentId; pendingPrevious = previous; consentFor = noBoard }
        }
    }

    /** Continue a finished run: the earlier goal plus the follow-up, as a new run linked to it (FollowUp). */
    private fun continueRun(runId: String, followUp: String) {
        val prev = vm.run(runId) ?: run { vm.notice = getString(R.string.entry_run_gone); return }
        val goal = ai.manina.agent.data.FollowUp.goal(prev.goal, followUp)
        vm.goal = goal
        askToStart(goal, "", vm.boardAddress == null, previous = prev.id)
    }

    /** The same task as a finished run: its intent's steps when it came from one, the same follow-up chain. */
    private fun retryRun(runId: String) {
        val prev = vm.run(runId) ?: run { vm.notice = getString(R.string.entry_run_gone); return }
        val intent = prev.intent?.let { id -> vm.intents.firstOrNull { it.id == id } }
        vm.goal = prev.goal
        askToStart(intent?.goal() ?: prev.goal, intent?.steps.orEmpty(), vm.boardAddress == null, intent?.id, prev.previous)
    }

    /** After the task consent: permissions, then Android's capture dialog (a fresh token for every task). */
    private fun capture(noBoard: Boolean) = withPermissions(board = !noBoard) {
        pendingNoBoard = noBoard
        ai.manina.agent.service.ShareService.stop(this, ai.manina.agent.service.ShareService.BUSY_TASK) // one capture at a time
        val mpm = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        projection.launch(mpm.wholeScreenIntent())
    }

    /** Asks for the Bluetooth permissions (when the board is used) and notifications (Android 13+), then runs [then]. */
    private fun withPermissions(board: Boolean, then: () -> Unit) {
        val needed = buildList {
            if (board && Build.VERSION.SDK_INT >= 31) { add(Manifest.permission.BLUETOOTH_CONNECT); add(Manifest.permission.BLUETOOTH_SCAN) }
            if (board && Build.VERSION.SDK_INT < 31) add(Manifest.permission.ACCESS_FINE_LOCATION) // BLE scan on Android 11 and older
            if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
        }.filter { ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED }
        if (needed.isEmpty()) return then()
        afterPermissions = then
        permissions.launch(needed.toTypedArray())
    }

    private fun listPaired() {
        paired.clear()
        runCatching { BoardPicker.bonded(this) }.getOrDefault(emptyList()).forEach { paired += BoardItem(it.address, it.name) }
    }

    /** Android 8+: the system's companion picker; older phones: a short read-only scan, pairing the first board found. */
    private fun findBoard() = withPermissions(board = true) {
        if (Build.VERSION.SDK_INT >= 26) {
            BoardPicker.associate(this, { association.launch(IntentSenderRequest.Builder(it).build()) }) { err ->
                runOnUiThread { vm.notice = err?.toString() ?: getString(R.string.none_found) }
            }
        } else {
            var picked = false
            vm.scanStarted() // the 8 s scan shows as busy; before, nothing on screen moved until it ended
            BoardPicker.scan(this, 8_000, { d -> runOnUiThread { if (!picked) { picked = true; vm.pair(d) } } }) {
                runOnUiThread { if (!picked) vm.scanFoundNothing(getString(R.string.none_found)) }
            }
        }
    }

    private fun openTab(url: String) = ai.manina.agent.ui.Browser.open(this, url)

    private fun email(subject: String, body: String) {
        val uri = Uri.parse("mailto:${Links.SUPPORT_EMAIL}?subject=${Uri.encode(subject)}&body=${Uri.encode(body)}")
        runCatching { startActivity(Intent(Intent.ACTION_SENDTO, uri)) }.onFailure { vm.notice = Links.SUPPORT_EMAIL }
    }

    /** The report endpoint refused: send the same report by email. */
    private fun emailReport(d: Report.Draft) = email(getString(R.string.report_subject, d.runId), d.emailBody() + deviceLine())

    private fun emailSupport() = email("Manina Android", "\n\n" + deviceLine())

    private fun deviceLine() = "App ${BuildConfig.VERSION_NAME}, Android ${Build.VERSION.RELEASE}, ${Build.MANUFACTURER} ${Build.MODEL}\n"
}
