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
import android.content.pm.PackageManager
import android.os.Build
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

interface Phone {
    suspend fun shot(): Shot
    /** A point on [s] (upload pixels); [what] is the step's text, for the guide. */
    suspend fun tap(s: Shot, x: Double, y: Double, what: String)
    suspend fun swipe(s: Shot, direction: String)
    suspend fun back()
    suspend fun home()
    suspend fun type(text: String)
    /** Types [text] again over the field's own text (select all first); [paste]: through the clipboard. */
    suspend fun retype(text: String, paste: Boolean) = type(text)
    /** Opens the app with this name; false when no installed app matches. */
    suspend fun open(app: String): Boolean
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

class BoardPhone(
    private val context: Context,
    initial: Board,
    private val capture: ScreenCapture,
    private val current: () -> Board = { initial },
) : Phone {
    private val apps: Map<String, String> by lazy { launcherApps(context) }
    override fun appKey(app: String) = matchInstalled(app, apps) ?: app.lowercase()

    private fun checked(): Board = current().also { (it as? BleBoard)?.checkInput?.invoke() }

    override suspend fun shot(): Shot {
        checked()
        return capture.shot().also { checked() }
    }

    private suspend fun send(s: Shot? = null, point: Pair<Int, Int>? = null, action: suspend (Board) -> Unit) {
        currentCoroutineContext().ensureActive()
        val board = checked()
        if (s != null) {
            val now = capture.shot()
            if (!s.sameDisplay(now) || !Shot.similar(s.gray, now.gray) ||
                (point != null && s.targetChanged(now, point.first, point.second)) || selfInFront()
            ) throw StaleFrame()
        }
        var pressed = false
        try {
            withContext(BeforeWrite { command ->
                if (command != HidCommands.RELEASE) {
                    checked()
                    if (s != null) {
                        if (command == HidCommands.CLICK || command == HidCommands.PRESS) {
                            if (selfInFront()) throw StaleFrame()
                            capture.checkTarget(s, point)
                        } else capture.checkCurrent(s)
                    }
                    if (command == HidCommands.PRESS || command.startsWith("type ")) pressed = true
                }
            }) { action(board) }
        } catch (e: Exception) {
            if (pressed && (e is BoardError || e is StaleFrame))
                throw BoardError("Input was interrupted.", uncertain = true)
            throw e
        }
    }

    override suspend fun tap(s: Shot, x: Double, y: Double, what: String) {
        val (dx, dy) = s.toDevice(x, y)
        if (x !in 0.0..s.width.toDouble() || y !in 0.0..s.height.toDouble()) throw StaleFrame()
        val at = ai.manina.agent.act.tapAction(x, y, s.width.toDouble(), s.height.toDouble())
        send(s, at.x!! to at.y!!) {
            it.tap(dx.coerceAtMost(s.frameW - 1.0), dy.coerceAtMost(s.frameH - 1.0), s.frameW, s.frameH, s.rotation)
        }
    }

    override suspend fun swipe(s: Shot, direction: String) {
        val p = Coords.swipePath(direction) ?: throw IllegalArgumentException("unknown direction $direction")
        val w = (s.frameW - 1).toDouble()
        val h = (s.frameH - 1).toDouble()
        send(s, (p[0] * 1000).toInt() to (p[1] * 1000).toInt()) { it.swipe(p[0] * w, p[1] * h, p[2] * w, p[3] * h, s.frameW, s.frameH, s.rotation) }
    }

    override suspend fun back() = send { it.back() }

    override suspend fun home() {
        // Manina itself in front (a run's start): start the launcher, no key. Its own text field may have the
        // keyboard up, and the keyboard can take a key before the system does.
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        if (inFront()) { startActivity(launcher); return }
        // Alt+Escape, then the launcher too wherever this app may start activities: some vendor skins don't map
        // Alt+Escape to Home, and the key going through says nothing about that. A second Home on the Home Screen is
        // harmless. Where background starts are off (MIUI) the key is all there is.
        var sent = false
        send { sent = it.home() }
        if (sent && !Miui.backgroundStartAllowed(context)) return
        startActivity(launcher)
    }

    override suspend fun type(text: String) = send { it.type(text) }
    override suspend fun retype(text: String, paste: Boolean) = send { board ->
        board.selectAll()
        if (paste) board.paste(text) else board.type(text)
    }

    override fun isInstalled(app: String) = matchInstalled(app, apps) != null
    override val checksLaunch: Boolean get() = true
    override fun selfInFront() = inFront()
    override fun appIn(text: String) = appInText(text, apps)

    override suspend fun open(app: String): Boolean {
        checked()
        val pkg = matchInstalled(app, apps) ?: return false
        if (!Miui.backgroundStartAllowed(context)) return false // dropped silently: the run goes Home and finds the icon
        val intent = context.packageManager.getLaunchIntentForPackage(pkg) ?: return false
        // CLEAR_TASK: the app opens on its first page, as plans assume, not where it was left (Settings came back
        // scrolled down, "我的设备" wasn't there and the run handed back; Redmi Note 11, Android 12).
        startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK))
        return true
    }

    private fun inFront(): Boolean {
        val info = ActivityManager.RunningAppProcessInfo()
        ActivityManager.getMyMemoryState(info)
        return info.importance == ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND
    }

    private suspend fun startActivity(intent: Intent) = withContext(Dispatchers.Main) {
        context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED))
    }

    override suspend fun setClock(line: ClockLine): Boolean {
        if (!Miui.backgroundStartAllowed(context)) return false
        return withContext(Dispatchers.Main) { line.start(context) }
    }

    override suspend fun reset() { runCatching { current().reset() } }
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

    private suspend fun ask(kind: String, detail: String = "") {
        show(Instruction(kind, detail))
        awaitNext()
        show(Instruction("", ""))
        delay(600) // the notification shade or this app goes away before the next frame
    }

    override suspend fun shot() = capture.shot()
    override suspend fun tap(s: Shot, x: Double, y: Double, what: String) = ask("tap", what)
    override suspend fun swipe(s: Shot, direction: String) = ask("swipe", direction)
    override suspend fun back() = ask("back")
    override suspend fun home() = ask("home")
    override suspend fun type(text: String) = ask("type", text)
    override suspend fun open(app: String): Boolean { ask("open", app); return true }
    override fun isInstalled(app: String) = matchInstalled(app, apps) != null
    override fun appIn(text: String) = appInText(text, apps)
    override suspend fun reset() {}
}

/** What the guide asks the person to do. kind: tap, swipe, back, home, type, open; "" for nothing pending. */
data class Instruction(val kind: String, val detail: String)
