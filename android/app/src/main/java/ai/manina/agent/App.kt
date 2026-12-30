package ai.manina.agent

import ai.manina.agent.api.ApiClient
import ai.manina.agent.api.Auth
import ai.manina.agent.api.SecureStore
import ai.manina.agent.board.BoardLink
import ai.manina.agent.board.MouseCalibration
import ai.manina.agent.data.IntentStore
import ai.manina.agent.data.RunStore
import ai.manina.agent.files.AgentFiles
import ai.manina.agent.files.MemoryStore
import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

/** The app's single objects: settings and secrets, sign-in, the API and the board link. */
class App : Application() {
    val store by lazy { SecureStore(this) }
    val auth by lazy { Auth(store, BuildConfig.DEBUG) }
    val api by lazy { ApiClient(auth) }
    /** A manina.ai sign-in waiting for the browser (website build): outlives the screen and a restart. */
    val login by lazy {
        ai.manina.agent.api.LoginWait({ store.secret(LOGIN) }, { store.putSecret(LOGIN, it) }, scope, ::signedIn,
            { on -> ai.manina.agent.service.LoginService.set(this, on) })
    }
    /** Manina AI Free on the gateway (play build: Play Integrity enrollment); unavailable in the oss build. */
    val trial by lazy { ai.manina.agent.trial.Trial(store, ai.manina.agent.trial.Attestors.create(this), scope) }
    val board by lazy { BoardLink(this) }
    /** Board firmware updates (Settings › Board): app-wide so an update outlives the page. */
    val firmware by lazy { ai.manina.agent.board.FirmwareUpdater(this) }
    /** A newer app (Home's banner): Google Play in-app updates on the play build, GitHub releases on oss. */
    val updates by lazy { ai.manina.agent.update.StoreUpdates.create(this, scope) }
    /** The person's runs; [runs] is the demo's own store while demo mode is on (MockRunner), so the two never mix. */
    val realRuns by lazy { RunStore(filesDir) }
    private val demoRuns by lazy { RunStore(ai.manina.agent.mock.MockRunner.root(cacheDir)) }
    val runs: RunStore get() = if (demo) demoRuns else realRuns
    @Volatile private var demoOn = false
    /** Demo mode (Setup › Board, Settings › Developer): a scripted run, no board, no model, nothing sent. Kept across launches. */
    var demo: Boolean
        get() = demoOn
        set(v) { demoOn = v; store.setFlag(DEMO, v) }
    /** The agent's memory, <filesDir>/Documents/memory/MEMORY.md. */
    val memory by lazy { MemoryStore(AgentFiles.memoryFile) }
    /** Saved plans, Files › Plans (PlanCache). */
    val plans by lazy { ai.manina.agent.files.PlanCache(java.io.File(AgentFiles.root, ai.manina.agent.files.FilesLayout.PLANS)) }
    /** Learned repeat flows (run/Flow.kt), Settings › Learned repeats. */
    val flows by lazy { ai.manina.agent.data.FlowStore(java.io.File(filesDir, "flows.json")) }
    /** Work that outlives a screen or the task service (judging a plan after a run). */
    val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO)
    val settings by lazy { ai.manina.agent.data.AppSettings.of(this) }
    val intents by lazy {
        val prefs = getSharedPreferences("intents", MODE_PRIVATE)
        IntentStore({ prefs.getString("list", null) }, { prefs.edit().putString("list", it).apply() }, java.io.File(filesDir, "intent-frames"))
    }

    internal var interrupted by androidx.compose.runtime.mutableStateOf<ai.manina.agent.data.InterruptedRun?>(null)

    internal fun endInterrupted() {
        val saved = interrupted ?: return
        val run = saved.run
        realRuns.save(saved.state().copy(status = "stopped"), run.startedAt, run.noBoard, run.intent, run.previous)
        realRuns.clearCheckpoint()
        trial.abandon(saved.state().copy(status = "stopped"))
        interrupted = null
    }

    override fun onCreate() {
        super.onCreate()
        ai.manina.agent.run.SelfScreen.install(this) // Manina's own screen on or off, for runs (BoardPhone)
        AgentFiles.init(filesDir)
        demoOn = store.flag(DEMO)
        ai.manina.agent.service.RemoteLog.start(this) // polls only once Settings › Developer › Remote debug log is set
        ai.manina.agent.net.ExtraRoots.install(this) // Android 6 only; 7+ reads res/xml/network_security_config.xml
        if (BuildConfig.ACCOUNTS) login.resume()
        interrupted = realRuns.interrupted()?.takeUnless { trial.alreadyEnded(it.run.id) }
        trial.attach(enroll = store.flag(ai.manina.agent.ui.AppViewModel.DISCLOSURE), lastExit = ::lastExit, resume = interrupted?.run?.id)
    }

    /**
     * The page's answer: the account saved and its token checked now, not at the first task. A refused one signs out
     * again; a slow or unreachable network keeps the account (the first task asks again).
     */
    private suspend fun signedIn(cb: ai.manina.agent.api.LoginCallback) {
        auth.saveAccount(cb)
        try { auth.bearer() } catch (e: ai.manina.agent.api.SignedOut) { auth.signOut(); throw e } catch (e: java.io.IOException) { /* kept */ }
    }

    /** How this app's previous process ended (Android 11+), for a lease it left mid-run (Trial.attach). */
    private fun lastExit(pid: Int, since: Long): String? {
        if (android.os.Build.VERSION.SDK_INT < 30) return null
        val am = getSystemService(android.app.ActivityManager::class.java) ?: return null
        val info = runCatching {
            am.getHistoricalProcessExitReasons(packageName, pid, 1).firstOrNull { it.timestamp >= since }
        }.getOrNull()
        return ai.manina.agent.trial.TrialWire.exitKind(info?.reason)
    }

    /** Mouse path: the in-app calibration (MouseCalibration); null until calibrated. */
    fun mouseProfile(): String {
        val g = ai.manina.agent.capture.Geometry.read(this)
        return listOf("mouse", store.get("board"), g.width, g.height, g.rotation, g.density).joinToString("_")
    }
    fun mouseCalibration(profile: String = mouseProfile()) =
        MouseCalibration.decode(store.get(profile))?.takeIf { it.plausible() }
    fun saveMouseCalibration(c: MouseCalibration, profile: String) = store.put(profile, MouseCalibration.encode(c))

    private companion object {
        private const val LOGIN = "login_pending"
        const val DEMO = "demo_mode_v1"
    }
}
