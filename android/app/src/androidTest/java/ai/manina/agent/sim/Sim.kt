// What the instrumentation tests share: the app's state before launch, driving its screens and Android's dialogs with
// UiAutomator, screenshots for UI review, and waiting for a run. Every test starts from a fresh install's data
// (orchestrator clearPackageData, app/build.gradle.kts).
package ai.manina.agent.sim

import ai.manina.agent.App
import ai.manina.agent.MainActivity
import ai.manina.agent.api.Env
import ai.manina.agent.api.LoginCallback
import ai.manina.agent.board.Boards
import ai.manina.agent.run.RunState
import ai.manina.agent.service.TaskBus
import android.content.Intent
import android.os.Build
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.util.regex.Pattern

object Sim {
    /** Pushed by android/tools/simtest.sh, read by the tests (screenshots go here too); removed after the run. */
    const val DIR = "/data/local/tmp/manina-sim"
    const val SESSION = "$DIR/session.json"
    const val SHOTS = "$DIR/shots"

    /** What a board's Bluetooth name looks like (PointerModes.matchesBoard, looksLikeBoard). */
    const val BOARD_NAME = "Manina Sim"
    const val BOARD_ADDRESS = "02:00:00:00:5E:00"

    private const val UI_WAIT_MS = 10_000L

    val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    val device: UiDevice by lazy {
        // UiAutomation switches other accessibility services off unless told not to: the screen check must stay on.
        if (screenCheckOn) androidx.test.uiautomator.Configurator.getInstance().uiAutomationFlags =
            android.app.UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES
        UiDevice.getInstance(instrumentation)
    }

    /** `-e screenCheck true` (simtest.sh SCREEN_CHECK=1): runs with the GitHub build's screen check on (probe/ScreenProbe.kt). */
    val screenCheckOn get() = InstrumentationRegistry.getArguments().getString("screenCheck") == "true"

    /** `-e maninaKeyboard true` (simtest.sh MANINA_KEYBOARD=1): the Manina keyboard on in Android; off otherwise. */
    fun keyboard() {
        val id = ai.manina.agent.keyboard.ManinaIme.id(app)
        shell(if (InstrumentationRegistry.getArguments().getString("maninaKeyboard") == "true") "ime enable $id" else "ime disable $id")
    }

    /** Turns the screen check on when asked and waits for Android to connect it; off otherwise. */
    fun screenCheck() {
        val service = "$pkg/ai.manina.agent.probe.ScreenCheckService"
        if (!screenCheckOn) {
            if (ai.manina.agent.probe.ScreenProbe.source != null) shell("settings delete secure enabled_accessibility_services")
            return
        }
        device // the flags above, before anything else asks for UiAutomation
        shell("settings put secure enabled_accessibility_services $service")
        shell("settings put secure accessibility_enabled 1")
        val end = android.os.SystemClock.elapsedRealtime() + UI_WAIT_MS
        while (ai.manina.agent.probe.ScreenProbe.source == null) {
            check(android.os.SystemClock.elapsedRealtime() < end) { "the screen check didn't connect" }
            Thread.sleep(100)
        }
    }
    val app get() = instrumentation.targetContext.applicationContext as App
    val pkg: String get() = app.packageName

    fun str(id: Int, vararg args: Any): String = app.getString(id, *args)

    fun shell(cmd: String): String = device.executeShellCommand(cmd)

    /** The disclosure read and the onboarding seen, as after a first launch. */
    fun onboarded() {
        app.store.setFlag("disclosure_v1", true)
        app.store.setFlag("onboarded_v1", true)
    }

    /** A paired board that is the simulated one: what a run taps and types goes through [SimBoard]. */
    fun simBoard(): SimBoard {
        app.store.put("board", BOARD_ADDRESS)
        app.store.put("board_name", BOARD_NAME)
        return SimBoard(device).also { Boards.sim = it }
    }

    /**
     * Signs in with the harness's sandbox account (the debug build's sandbox environment), from the session file the
     * script pushed. False without one: the test that needs the model is skipped.
     */
    fun signIn(): Boolean {
        val text = shell("cat $SESSION").trim()
        if (!text.startsWith("{")) return false
        val s = JSONObject(text)
        app.auth.env = Env.SANDBOX
        app.auth.saveAccount(LoginCallback("harness", s.getString("apiKey"), s.getString("refreshToken")))
        return true
    }

    fun launch() {
        val i = Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        app.startActivity(i)
        check(device.wait(Until.hasObject(By.pkg(pkg).depth(0)), UI_WAIT_MS)) { "the app didn't open" }
        device.waitForIdle()
    }

    fun find(sel: BySelector, timeout: Long = UI_WAIT_MS): UiObject2 =
        device.wait(Until.findObject(sel), timeout) ?: run { shot("missing"); error("not on screen: $sel") }

    fun tapText(text: String, timeout: Long = UI_WAIT_MS) = find(By.text(text), timeout).click()

    fun has(sel: BySelector, timeout: Long = UI_WAIT_MS) = device.wait(Until.hasObject(sel), timeout)

    /** A PNG of the screen for UI review: <DIR>/shots/<name>.png on the device; simtest.sh pulls the folder. */
    fun shot(name: String) {
        shell("mkdir -p $SHOTS")
        shell("screencap -p $SHOTS/api${Build.VERSION.SDK_INT}-$name.png")
    }

    /**
     * Copies [bytes] to <DIR>/<path> through the shell's stdin (the app can't write to /data/local/tmp; simtest.sh and
     * Test Lab's --directories-to-pull fetch DIR). Android 12+ only (UiAutomation.executeShellCommandRw).
     */
    fun save(path: String, bytes: ByteArray) {
        if (Build.VERSION.SDK_INT < 31) return
        val dest = "$DIR/$path"
        shell("mkdir -p ${dest.substringBeforeLast('/')}")
        val (out, input) = instrumentation.uiAutomation.executeShellCommandRw("dd of=$dest")
        android.os.ParcelFileDescriptor.AutoCloseOutputStream(input).use { it.write(bytes) }
        android.os.ParcelFileDescriptor.AutoCloseInputStream(out).use { it.readBytes() } // until dd is done
    }

    /** Home: type the goal into the field and tap Start, then Start in the task consent. */
    fun startFromHome(goal: String) {
        find(By.clazz("android.widget.EditText")).text = goal
        device.waitForIdle()
        shot("home-goal")
        val start = str(ai.manina.agent.R.string.start)
        val homeButton = find(By.text(start)).visibleBounds
        tapText(start)
        find(By.text(str(ai.manina.agent.R.string.task_consent_title)))
        shot("task-consent")
        // The dialog's Start, not Home's (both read "Start").
        val inDialog = device.findObjects(By.text(start)).firstOrNull { it.visibleBounds != homeButton }
            ?: error("no Start in the task consent")
        inDialog.click()
    }

    /**
     * Android's screen-capture dialog, accepted for the whole screen. Android 10-13: "Start now". Android 14+: a
     * chooser that may start on "A single app" (16: "Share one app"): switch it to the entire screen, then the
     * positive button (Start / Share screen).
     */
    fun acceptCapture() {
        val entire = By.text(Pattern.compile("(?i)(share )?entire screen"))
        val single = By.text(Pattern.compile("(?i)(a single app|share one app|single app)"))
        val positive = By.res("android", "button1")
        check(device.wait(Until.hasObject(By.pkg(Pattern.compile("com\\.android\\.systemui|android")).hasDescendant(positive)), UI_WAIT_MS) ||
            device.hasObject(single) || device.hasObject(entire)) { shot("no-capture-dialog"); "no screen-capture dialog" }
        if (!device.hasObject(entire) && device.hasObject(single)) {
            device.findObject(single).click() // the chooser's current choice opens its list
            find(entire).click()
            device.waitForIdle()
        }
        shot("capture-dialog")
        val button = device.findObject(positive)
            ?: device.findObject(By.text(Pattern.compile("(?i)(start now|start|share screen)")))
            ?: run { shot("no-capture-button"); error("no button to start capture") }
        button.click()
    }

    /** Waits until the run that started ends (status other than running); when [timeoutMs] runs out, the run as it is then. */
    fun awaitRun(goal: String, timeoutMs: Long): RunState? = runBlocking {
        withTimeoutOrNull(timeoutMs) {
            TaskBus.run.first { it != null && it.goal == goal && it.status != "running" }
        }.also { Log.i("ManinaSim", "run ended: ${it?.status} ${it?.message} steps ${it?.steps?.size}") }
            ?: TaskBus.run.value.also { Log.w("ManinaSim", "run still going after $timeoutMs ms:\n${describe(it)}") }
    }

    /** One line per step, for the failure message. */
    fun describe(r: RunState?): String = r?.let { s ->
        "status=${s.status} message=${s.message} answer=${s.answer}\nplan:\n${s.plan}\nsteps:\n" + s.steps.joinToString("\n") { "  ${it.n} ${it.op} ${it.action} ${it.text}" }
    } ?: "no run"

    /**
     * The running task's screen capture told that the captured content is [width] x [height] (its size before a turn),
     * as when the system's report of the turn never comes. Reaches the private capture by reflection: test only.
     */
    fun holdContentSize(width: Int, height: Int) {
        val thread = Class.forName("android.app.ActivityThread").getMethod("currentActivityThread").invoke(null)
        val services = thread.javaClass.getDeclaredField("mServices").apply { isAccessible = true }.get(thread) as Map<*, *>
        val task = services.values.first { it is ai.manina.agent.service.TaskService }!!
        val capture = ai.manina.agent.service.TaskService::class.java.getDeclaredField("capture").apply { isAccessible = true }.get(task)!!
        val c = capture.javaClass
        val lock = c.getDeclaredField("lock").apply { isAccessible = true }.get(capture)!!
        synchronized(lock) {
            c.getDeclaredField("content").apply { isAccessible = true }.set(capture, width to height)
            c.getDeclaredMethod("configure", Boolean::class.java, Boolean::class.java).apply { isAccessible = true }.invoke(capture, false, false)
        }
        Log.i("ManinaSim", "content size held at ${width}x$height")
    }

    /** The app back in front, from wherever the run left the phone. */
    fun backToApp() {
        val i = Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        app.startActivity(i)
        device.wait(Until.hasObject(By.pkg(pkg).depth(0)), UI_WAIT_MS)
        device.waitForIdle()
    }
}
