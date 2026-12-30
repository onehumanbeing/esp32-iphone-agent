// What a run needs from the phone: look (screen capture) and act. BoardPhone acts through the board (board/Board.kt:
// the BLE board's pointer and keyboard, or a test's simulated board) plus the app's own launcher intents; GuidePhone
// ("Try without a board") only tells the person what to do and waits for Next: no input of any kind.
package ai.manina.agent.run

import ai.manina.agent.act.appInText
import ai.manina.agent.act.matchInstalled
import ai.manina.agent.board.Board
import ai.manina.agent.board.BeforeWrite
import ai.manina.agent.board.BleBoard
import ai.manina.agent.board.BoardError
import ai.manina.agent.board.HidCommands
import ai.manina.agent.capture.StaleFrame
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import ai.manina.agent.board.Coords
import ai.manina.agent.capture.ScreenCapture
import ai.manina.agent.capture.Shot
import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import androidx.core.net.toUri
import android.content.pm.PackageManager
import android.os.Build
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

interface Phone {
    val frameNumber: Long get() = 0
    suspend fun after(receipt: Long): Shot = shot()
    fun checkReady() {}
    val precisePointer: Boolean get() = false
    suspend fun drag(s: Shot, path: ai.manina.agent.act.Drag) { throw CheckAction("An absolute pointer is required.") }
    suspend fun shot(): Shot
    /** A point on [s] (upload pixels); [what] is the step's text, for the guide. */
    suspend fun tap(s: Shot, x: Double, y: Double, what: String)
    suspend fun hold(s: Shot, x: Double, y: Double) { throw CheckAction("Long press unavailable.") }
    suspend fun swipe(s: Shot, direction: String)
    /** Where the board's mouse arrow was left by the last two moves (oldest first); empty without a mouse. */
    fun arrows(): List<ai.manina.agent.capture.Arrow> = emptyList()
    suspend fun back()
    /** A key the model asked for: only "enter" (submit a search or a form). */
    suspend fun key(name: String) { throw CheckAction("Tap the on-screen button instead of a key.") }
    suspend fun home()
    suspend fun type(text: String)
    /** A tap in Android's keyboard list, shown over Manina's own see-through screen; only the board's phone has one. */
    suspend fun tapKeyboardList(s: Shot, x: Double, y: Double) { throw StaleFrame() }
    /** Opens the app with this name; false when no installed app matches. */
    suspend fun open(app: String): Boolean
    /** Whether [app] came to the front, as Android's screen check reads it (waits briefly); null: no screen check. */
    suspend fun shows(app: String): Boolean? = null
    /** The launcher label of the installed app [app] names (what its icon reads), or null. */
    fun label(app: String): String? = null
    /** Whether the run checks on screen that an open showed something (the board's phone; a guided person opens it). */
    val checksLaunch: Boolean get() = false
    /** Whether Manina's own screen is in front: nothing the model picked on it is meant for it. */
    fun selfInFront(): Boolean = false
    fun appKey(app: String) = app.lowercase()
    fun isInstalled(app: String): Boolean
    /** The installed app [text] names (a goal), or "". */
    fun appIn(text: String): String = ""
    /** A planner clock line ("设置闹钟 07:30"): the clock's editor with that time; false when the phone can't. */
    suspend fun setClock(line: ClockLine): Boolean = false
    /** Lets go of everything the board holds (task end, stop, failure). */
    suspend fun reset()
}

/** Launcher apps, package to label (visible through the manifest's MAIN/LAUNCHER <queries>). */
fun launcherApps(context: Context): Map<String, String> {
    val pm = context.packageManager
    val query = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
    val list = if (Build.VERSION.SDK_INT >= 33) pm.queryIntentActivities(query, PackageManager.ResolveInfoFlags.of(0))
    else @Suppress("DEPRECATION") pm.queryIntentActivities(query, 0)
    return list.associate { it.activityInfo.packageName to it.loadLabel(pm).toString() }
}

/**
 * The ways [pkg] is started from the launcher, best first: its launch intent, then each of its MAIN/LAUNCHER
 * activities by name (for an app whose launch intent Android doesn't return, or whose start is refused). Empty: none.
 */
fun launchIntents(context: Context, pkg: String): List<Intent> {
    val pm = context.packageManager
    val query = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(pkg)
    val entries = runCatching {
        if (Build.VERSION.SDK_INT >= 33) pm.queryIntentActivities(query, PackageManager.ResolveInfoFlags.of(0))
        else @Suppress("DEPRECATION") pm.queryIntentActivities(query, 0)
    }.getOrDefault(emptyList())
    val byName = entries.map { Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setClassName(pkg, it.activityInfo.name) }
    return (listOfNotNull(pm.getLaunchIntentForPackage(pkg)) + byName).distinctBy { it.component }
}

/** The phone's default app per Android role ([ai.manina.agent.act.APP_ROLES]), among its launcher apps. */
fun roleApps(context: Context, launcher: Map<String, String>): Map<String, String> {
    val pm = context.packageManager
    return ai.manina.agent.act.APP_ROLES.keys.mapNotNull { role ->
        val query = Intent(Intent.ACTION_MAIN).addCategory(role)
        val list = runCatching {
            if (Build.VERSION.SDK_INT >= 33) pm.queryIntentActivities(query, PackageManager.ResolveInfoFlags.of(0))
            else @Suppress("DEPRECATION") pm.queryIntentActivities(query, 0)
        }.getOrDefault(emptyList())
        val found = list.map { it.activityInfo.packageName }.distinct().filter { it in launcher }
        (found.singleOrNull() ?: defaultFor(context, role)?.takeIf { it in found })?.let { role to it }
    }.toMap()
}

/**
 * The app the phone opens by default for [role] when several have it: for the browser the one web links open in. On
 * our test phone two browsers had the role, so "Browser" (or "Safari", the model's iPhone name) named no app and the
 * run stopped on "open the app".
 */
private fun defaultFor(context: Context, role: String): String? {
    val intent = if (role == Intent.CATEGORY_APP_BROWSER) Intent(Intent.ACTION_VIEW, "https://example.com".toUri())
        .addCategory(Intent.CATEGORY_BROWSABLE) else Intent(Intent.ACTION_MAIN).addCategory(role)
    val pm = context.packageManager
    val info = runCatching {
        if (Build.VERSION.SDK_INT >= 33) pm.resolveActivity(intent, PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_DEFAULT_ONLY.toLong()))
        else @Suppress("DEPRECATION") pm.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY)
    }.getOrNull() ?: return null
    return info.activityInfo?.packageName?.takeIf { it != "android" }
}

internal suspend fun goHome(
    foreground: Boolean,
    key: suspend () -> Boolean,
    changed: suspend () -> Boolean,
    allowed: () -> Boolean,
    launch: suspend () -> Unit,
    /** Android says the Home screen is in front (screen check or usage access); false when it can't say. */
    atHome: () -> Boolean = { false },
    /** With Manina in front: it went to the background after the key (its own screen animates, so pixels can't say). */
    left: suspend () -> Boolean = { false },
    /** With Manina in front: its own task moved to the back (starts nothing, so a phone can't drop it). */
    stepAside: suspend () -> Boolean = { false },
) {
    // Manina's own screen in front: the launcher is started (the board's key can't go out while that screen moves, and
    // Android sends Home only for an Alt+Escape the app in front doesn't use; on our test phone), and checked; a start
    // the phone dropped (some Android skins can) gets the board's Home key, and if Manina is still in front it steps
    // aside, then the key goes to the screen behind it. The model looks at the screen either way.
    if (foreground) {
        suspend fun quietly(block: suspend () -> Unit) = try { block() } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { }
        quietly { launch() }
        if (left()) return
        quietly { key() }
        if (left()) return
        if (stepAside()) quietly { key() }
        return
    }
    val sent = key()
    try {
        // Home pressed on the Home screen changes nothing: that is no failed key.
        if (sent && (changed() || atHome())) return
        if (!foreground && !allowed()) throw CheckAction("Open the Home screen.")
        launch()
    } catch (e: Exception) {
        if (!sent || e is kotlinx.coroutines.CancellationException) throw e
        throw BoardError("Check the Home screen.", uncertain = true)
    }
}

class BoardPhone(
    private val context: Context,
    initial: Board,
    private val capture: ScreenCapture,
    private val current: () -> Board = { initial },
) : Phone {
    private var apps: Map<String, String> = emptyMap()
        get() { if (field.isEmpty()) field = launcherApps(context); return field }
    private val roles: Map<String, String> by lazy { roleApps(context, apps) }
    override fun appKey(app: String) = matchInstalled(app, apps, roles) ?: app.lowercase()
    override fun label(app: String) = resolve(app)?.let { apps[it] }

    /** The package [app] names; the launcher list read again once when it isn't there (an app installed since). */
    private fun resolve(app: String): String? = matchInstalled(app, apps, roles) ?: run {
        apps = launcherApps(context)
        matchInstalled(app, apps, roles)
    }

    private fun checked(): Board = current().also { (it as? BleBoard)?.checkInput?.invoke() }

    private var verified: Shot? = null
    override val frameNumber get() = capture.frameCount
    override fun checkReady() {
        checked()
        verified?.let { capture.checkVisible(it) }
    }
    override val precisePointer get() = (checked() as? BleBoard)?.absolute == true

    override suspend fun drag(s: Shot, path: ai.manina.agent.act.Drag) {
        if (!precisePointer || !path.valid()) throw CheckAction("Check the stroke and pointer.")
        val w = (s.frameW - 1) / 1000.0
        val h = (s.frameH - 1) / 1000.0
        send(s, path.x1 to path.y1, path.x2 to path.y2) {
            it.swipe(path.x1 * w, path.y1 * h, path.x2 * w, path.y2 * h, s.frameW, s.frameH, s.rotation)
        }
    }
    override suspend fun after(receipt: Long) = capture.shot(receipt).also { checked(); verified = it }

    override suspend fun shot(): Shot {
        checked()
        return capture.shot().also { checked(); verified = it }
    }

    private suspend fun send(s: Shot? = null, point: Pair<Int, Int>? = null, end: Pair<Int, Int>? = null, own: Boolean = false,
                             action: suspend (Board) -> Unit) {
        currentCoroutineContext().ensureActive()
        val board = checked()
        val moving = MovingScreen.on()
        if (s != null) {
            val now = capture.shot()
            // a tap: the control under it (Shot.targetChanged), not the whole screen, which a game never holds still
            val moved = if (point != null) s.tapMoved(now, point.first, point.second) else !Shot.similar(s.gray, now.gray)
            if (!s.sameDisplay(now) || moved && !moving || !own && selfInFront()) throw StaleFrame()
        }
        var pressed = false
        try {
            withContext(BeforeWrite { command ->
                if (command != HidCommands.RELEASE) {
                    val pressing = command == HidCommands.PRESS || command.startsWith("press_for ")
                    checked()
                    if (s != null) {
                        if (command == HidCommands.CLICK || pressing || command.startsWith("key ") ||
                            command.startsWith("type ")) {
                            if (!own && selfInFront()) throw StaleFrame()
                            if (end != null) capture.checkTarget(s, end, null)
                            val reference = if (command.startsWith("type ") || command == HidCommands.PASTE)
                                verified ?: throw StaleFrame() else s
                            if (!s.sameDisplay(reference)) throw StaleFrame()
                            if (moving) capture.checkVisible(reference)
                            else capture.checkTarget(reference, point, (board as? BleBoard)?.mouseScale)
                        } else capture.checkVisible(s)
                    }
                    if (pressing || command.startsWith("type ")) pressed = true
                }
            }) { action(board) }
        } catch (e: Exception) {
            if (pressed && e !is kotlinx.coroutines.CancellationException && e !is CheckAction)
                throw BoardError("Input was interrupted.", uncertain = true)
            throw e
        }
    }

    override suspend fun tap(s: Shot, x: Double, y: Double, what: String) = tap(s, x, y, own = false)

    /** Android's keyboard list over Manina's own see-through screen (keyboard/KeyboardPicker.kt). */
    override suspend fun tapKeyboardList(s: Shot, x: Double, y: Double) = tap(s, x, y, own = true)

    override suspend fun hold(s: Shot, x: Double, y: Double) = tap(s, x, y, own = false, hold = true)

    private suspend fun tap(s: Shot, x: Double, y: Double, own: Boolean, hold: Boolean = false) {
        val (dx, dy) = s.toDevice(x, y)
        if (x !in 0.0..s.width.toDouble() || y !in 0.0..s.height.toDouble()) throw StaleFrame()
        val at = ai.manina.agent.act.tapAction(x, y, s.width.toDouble(), s.height.toDouble())
        send(s, at.x!! to at.y!!, own = own) {
            pointed(it, dx / s.frameW, dy / s.frameH)
            val px = dx.coerceAtMost(s.frameW - 1.0)
            val py = dy.coerceAtMost(s.frameH - 1.0)
            if (!hold) it.tap(px, py, s.frameW, s.frameH, s.rotation)
            else (it as? BleBoard ?: throw CheckAction("Long press unavailable.")).hold(px, py, s.frameW, s.frameH, s.rotation)
        }
    }

    override suspend fun swipe(s: Shot, direction: String) {
        val p = Coords.swipePath(direction) ?: throw IllegalArgumentException("unknown direction $direction")
        val w = (s.frameW - 1).toDouble()
        val h = (s.frameH - 1).toDouble()
        send(s, (p[0] * 1000).toInt() to (p[1] * 1000).toInt()) {
            pointed(it, p[2], p[3])
            it.swipe(p[0] * w, p[1] * h, p[2] * w, p[3] * h, s.frameW, s.frameH, s.rotation)
        }
    }

    private var arrowsLeft = listOf<ai.manina.agent.capture.Arrow>()

    /** The mouse arrow ends a move at its target: kept so the next change check leaves it out. */
    private fun pointed(board: Board, fx: Double, fy: Double) {
        val scale = (board as? BleBoard)?.mouseScale ?: run { arrowsLeft = emptyList(); return }
        arrowsLeft = (arrowsLeft + ai.manina.agent.capture.Arrow(fx, fy, scale)).takeLast(2)
    }

    override fun arrows() = arrowsLeft

    override suspend fun back() = send(verified ?: throw StaleFrame()) { it.back() }

    override suspend fun key(name: String) = send(verified ?: throw StaleFrame()) { it.key(name) }

    override suspend fun home() {
        val prior = verified ?: throw StaleFrame()
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        val foreground = inFront()
        goHome(
            foreground = foreground,
            key = {
                var sent = false
                // Home is meant for Manina's own screen too (to leave it): no frame check, which refuses Manina's screen.
                if (foreground) send(own = true) { sent = it.home() } else send(prior) { sent = it.home() }
                sent
            },
            changed = {
                val receipt = capture.frameCount
                delay(600)
                val now = after(receipt)
                if (!prior.sameDisplay(now)) throw StaleFrame()
                Shot.changed(prior.gray, now.gray)
            },
            allowed = { BackgroundStart.allowed(context) },
            launch = { startActivity(launcher) },
            atHome = { homePackage()?.let { it == frontPackage() } == true },
            left = { delay(600); !inFront() },
            stepAside = { SelfScreen.stepAside() && run { delay(600); !inFront() } },
        )
    }

    override suspend fun type(text: String) = send(verified ?: throw StaleFrame()) { it.type(text) }
    internal suspend fun pasteWords(text: String) = send(verified ?: throw StaleFrame()) { it.paste(text) }

    override fun isInstalled(app: String) = matchInstalled(app, apps, roles) != null
    override val checksLaunch: Boolean get() = true
    override fun selfInFront() = inFront()
    override fun appIn(text: String) = appInText(text, apps)

    override suspend fun open(app: String): Boolean {
        checked()
        capture.checkCurrent(verified ?: throw StaleFrame())
        val pkg = resolve(app) ?: return false
        // With the screen check on, the start is tried anyway (Android lets an app whose accessibility service is on
        // start activities from the background) and [shows] says whether it came up.
        if (!inFront() && !BackgroundStart.allowed(context) && ai.manina.agent.probe.ScreenProbe.source == null) return false
        // CLEAR_TASK: the app opens on its first page, as plans assume, not where it was left (Settings came back
        // scrolled down, "我的设备" wasn't there and the run handed back; Redmi Note 11, Android 12).
        // A start Android refuses (no such activity, not exported) tries the app's next launcher entry.
        for (intent in launchIntents(context, pkg)) {
            try {
                startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK))
                return true
            } catch (e: android.content.ActivityNotFoundException) {
            } catch (e: SecurityException) {
            }
        }
        return false
    }

    /** The app in front as Android reports it (screen check, else usage access), or null. */
    private fun frontPackage(): String? = ai.manina.agent.probe.ScreenProbe.read { it.foreground() } ?: ForegroundApp.current(context)

    private fun homePackage(): String? = context.packageManager.resolveActivity(
        Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName

    override suspend fun shows(app: String): Boolean? {
        // The screen check (GitHub build), else usage access where the person allowed it; neither: the pixel check.
        val probe = ai.manina.agent.probe.ScreenProbe.source != null
        if (!probe && !ForegroundApp.granted(context)) return null
        val pkg = resolve(app) ?: return null
        fun front() = if (probe) ai.manina.agent.probe.ScreenProbe.read { it.foreground() } else ForegroundApp.current(context)
        repeat(SHOWS_TRIES) {
            if (front() == pkg) { delay(SHOWS_SETTLE_MS); return true }
            delay(SHOWS_POLL_MS)
        }
        return false
    }

    /** Manina's screen is in front: its process is in the foreground and one of its activities is on screen (a
     *  foreground service alone can leave the process "foreground" on some phones while another app is shown). */
    private fun inFront(): Boolean {
        val info = ActivityManager.RunningAppProcessInfo()
        ActivityManager.getMyMemoryState(info)
        return info.importance == ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND && SelfScreen.visible
    }

    // OCR and intent resolution can outlive a static frame. Refresh before the first dispatch.
    private suspend fun <T> launchChecked(start: () -> T): T {
        val prior = verified ?: throw StaleFrame()
        val now = capture.shot(capture.frameCount)
        if (!prior.sameDisplay(now) || !Shot.similar(prior.gray, now.gray)) throw StaleFrame()
        return withContext(Dispatchers.Main) {
            currentCoroutineContext().ensureActive()
            checked()
            capture.checkTarget(now, null, null)
            start()
        }
    }

    private suspend fun startActivity(intent: Intent) = launchChecked {
        context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED))
    }

    override suspend fun setClock(line: ClockLine): Boolean {
        if (!BackgroundStart.allowed(context)) return false
        return launchChecked { line.start(context) }
    }

    override suspend fun reset() { runCatching { current().reset() } }

    private companion object {
        // An app comes to the front within ~1 s on our test phones; 3 s covers a slow cold start before the pixel check.
        const val SHOWS_TRIES = 20
        const val SHOWS_POLL_MS = 150L
        const val SHOWS_SETTLE_MS = 600L // its first page draws after the window is in front
    }
}

/**
 * "Try without a board": each action becomes an instruction for the person ([show]), and the run waits until they
 * did it and tapped Next ([awaitNext]). Nothing is tapped, typed or launched for them.
 */
class GuidePhone(
    private val context: Context,
    private val capture: ScreenCapture,
    private val show: (Instruction) -> Unit,
    private val awaitNext: suspend () -> Unit,
) : Phone {
    private val apps: Map<String, String> by lazy { launcherApps(context) }
    private val roles: Map<String, String> by lazy { roleApps(context, apps) }

    private suspend fun ask(kind: String, detail: String = "") {
        show(Instruction(kind, detail))
        awaitNext()
        show(Instruction("", ""))
        delay(600) // the notification shade or this app goes away before the next frame
    }

    override val frameNumber get() = capture.frameCount
    private var shown: Shot? = null
    override fun checkReady() { shown?.let { capture.checkVisible(it) } }
    override suspend fun after(receipt: Long) = capture.shot(receipt).also { shown = it }
    override suspend fun shot() = capture.shot().also { shown = it }
    override suspend fun tap(s: Shot, x: Double, y: Double, what: String) = ask("tap", what)
    override suspend fun swipe(s: Shot, direction: String) = ask("swipe", direction)
    override suspend fun back() = ask("back")
    override suspend fun key(name: String) = ask("key", name)
    override suspend fun home() = ask("home")
    override suspend fun type(text: String) = ask("type", text)
    override suspend fun open(app: String): Boolean { ask("open", app); return true }
    override fun isInstalled(app: String) = matchInstalled(app, apps, roles) != null
    override fun appIn(text: String) = appInText(text, apps)
    override suspend fun reset() {}
}

/** What the guide asks the person to do. kind: tap, swipe, back, home, type, open; "" for nothing pending. */
data class Instruction(val kind: String, val detail: String)
