// How the board points on this phone. The board exposes a pen digitizer (absolute, `abs X Y`) and a relative mouse
// (`move DX DY`, `home`). Linux 4.x+ kernels take the pen as a direct touch device: taps land where we say. Old
// kernels (Android 6's 3.10) take it as a touchpad, and only the mouse works: home to the top-left corner, then move
// by a calibrated number of units per pixel.
package ai.manina.agent.board

import android.content.Context
import android.hardware.input.InputManager
import android.util.Log
import android.view.InputDevice
import kotlin.math.roundToInt

/**
 * The mouse arrow can't be found on the screen (a game or a video can hide or cover it, or the calibration no longer
 * fits): the move stopped before any click or press, so nothing was sent to the app on screen.
 */
class PointerUnseen : Exception("Cannot verify the pointer. Check mouse calibration.")

/** Points in device pixels of the screen as it is now ([w] x [h] the real display size). */
interface PointerMode {
    val name: String
    suspend fun tap(x: Double, y: Double, w: Int, h: Int, rotation: Int, hold: Boolean = false)
    suspend fun swipe(x1: Double, y1: Double, x2: Double, y2: Double, w: Int, h: Int, rotation: Int)
}

/** The board releases the button itself, even if the task ends during a long press. */
private suspend fun BoardLink.click(hold: Boolean) {
    if (hold) {
        ok(HidCommands.pressFor(750))
        kotlinx.coroutines.delay(750)
    } else ok(HidCommands.CLICK)
}

private suspend fun releaseAfterFailure(board: BoardLink) {
    kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
        kotlinx.coroutines.withTimeoutOrNull(1000) { runCatching { board.ok(HidCommands.RELEASE) } }
    }
}

/** The pen: absolute X/Y in 0..32767. */
class AbsPointer(private val board: BoardLink) : PointerMode {
    override val name = "abs"

    override suspend fun tap(x: Double, y: Double, w: Int, h: Int, rotation: Int, hold: Boolean) {
        val (ax, ay) = Coords.toAbs(x, y, w, h, rotation)
        try {
            board.ok(HidCommands.abs(ax, ay))
            board.click(hold)
        } catch (e: Exception) {
            releaseAfterFailure(board)
            throw e
        }
    }

    override suspend fun swipe(x1: Double, y1: Double, x2: Double, y2: Double, w: Int, h: Int, rotation: Int) {
        val (ax1, ay1) = Coords.toAbs(x1, y1, w, h, rotation)
        val (ax2, ay2) = Coords.toAbs(x2, y2, w, h, rotation)
        try {
            HidCommands.swipe(ax1, ay1, ax2, ay2).forEach { board.ok(it) }
        } catch (e: Exception) {
            releaseAfterFailure(board) // never leave the pen down
            throw e
        }
    }
}

/**
 * Where the mouse pointer lands after `home` + `move U U`: pixel = offset + U * pxPerUnit on each axis (linear,
 * measured on the Mi Note at ~1.9 px/unit with a small offset). Two calibration clicks give both numbers.
 */
data class MouseCalibration(val pxPerUnitX: Double, val pxPerUnitY: Double, val offsetX: Double, val offsetY: Double) {
    fun unitsX(px: Double) = ((px - offsetX) / pxPerUnitX).roundToInt().coerceAtLeast(0)
    fun unitsY(px: Double) = ((px - offsetY) / pxPerUnitY).roundToInt().coerceAtLeast(0)

    fun plausible() = pxPerUnitX in 0.05..100.0 && pxPerUnitY in 0.05..100.0

    companion object {
        /** The two calibration moves from the corner, in mouse units. */
        val UNITS = listOf(100, 300)

        /** From the screen pixels where the clicks after `move 100 100` and `move 300 300` landed. */
        fun from(p1: Pair<Float, Float>, p2: Pair<Float, Float>): MouseCalibration {
            val span = (UNITS[1] - UNITS[0]).toDouble()
            val sx = (p2.first - p1.first) / span
            val sy = (p2.second - p1.second) / span
            return MouseCalibration(sx, sy, p1.first - UNITS[0] * sx, p1.second - UNITS[0] * sy)
        }

        fun encode(c: MouseCalibration) = "${c.pxPerUnitX},${c.pxPerUnitY},${c.offsetX},${c.offsetY}"
        fun decode(s: String?): MouseCalibration? {
            val v = s?.split(',')?.mapNotNull { part -> part.toDoubleOrNull() } ?: return null
            return if (v.size == 4) MouseCalibration(v[0], v[1], v[2], v[3]) else null
        }
    }
}

/** The mouse: `home` (top-left corner), then one paced `move` to the target (the firmware takes ~1000 units fine). */
class MousePointer(
    private val board: BoardLink,
    private val cal: MouseCalibration,
    /** A fresh full-size frame (ScreenCapture.freshFrame). */
    private val frame: suspend (Long) -> android.graphics.Bitmap?,
    private val frameNumber: () -> Long,
    /** The arrow's scale on this screen: densityDpi / 480. */
    internal val arrowScale: Float = 1f,
) : PointerMode {
    override val name = "mouse"

    override suspend fun tap(x: Double, y: Double, w: Int, h: Int, rotation: Int, hold: Boolean) {
        aim(x, y)
        try {
            board.click(hold)
        } catch (e: Exception) {
            releaseAfterFailure(board)
            throw e
        }
    }

    override suspend fun swipe(x1: Double, y1: Double, x2: Double, y2: Double, w: Int, h: Int, rotation: Int) {
        val before = aim(x1, y1)
        val dx = x2 - x1
        val dy = y2 - y1
        try {
            board.ok(HidCommands.PRESS)
            var seen = frameNumber()
            // Leave room for acceleration. Finish in the same direction using the measured travel.
            var ux = (dx * 0.72 / cal.pxPerUnitX).roundToInt()
            var uy = (dy * 0.72 / cal.pxPerUnitY).roundToInt()
            board.ok(HidCommands.move(ux, uy))
            for (pass in 1..4) {
                kotlinx.coroutines.delay(80)
                if (frameNumber() == seen) break
                val image = frame(seen) ?: break
                val tips = CursorFinder.candidates(image, arrowScale)
                val tip = CursorFinder.moved(before, tips, x2, y2, arrowScale) ?: break
                if (Math.abs(tip.x - x2) <= 7 * arrowScale && Math.abs(tip.y - y2) <= 7 * arrowScale) break
                // Small reports have less acceleration. Bound the final approach and never reverse.
                val scale = if (pass == 1) 0.66 else 0.90
                fun adjust(distance: Double, travel: Double, units: Int): Int =
                    if (pass > 2) finish(distance, travel, units)
                    else {
                        val bound = Math.abs(units)
                        (scale * remaining(distance, travel, units)).roundToInt().coerceIn(-bound, bound)
                    }
                val moreX = adjust(dx, tip.x - x1, ux)
                val moreY = adjust(dy, tip.y - y1, uy)
                val horizontal = moreX != 0 && Math.abs(tip.y - y1) <= 20 * arrowScale
                val vertical = moreY != 0 && Math.abs(tip.x - x1) <= 20 * arrowScale
                if (!horizontal && !vertical) break
                seen = frameNumber()
                if (pass > 2) board.ok(HidCommands.move(moreX, moreY, FIX_PACE))
                else board.ok(HidCommands.move(moreX, moreY))
                ux += moreX
                uy += moreY
            }
            board.ok(HidCommands.RELEASE)
        } catch (e: Exception) {
            releaseAfterFailure(board)
            throw e
        }
    }

    /**
     * [goTo], once more from a moved pointer when the arrow wasn't found: Android hides an idle arrow, and one already in
     * the corner gives no new frame there, so the first look can miss it (on our test phone a run stopped on "the
     * pointer can't be seen" over a plain white page). Nothing is clicked until the arrow is seen at the target.
     */
    private suspend fun aim(x: Double, y: Double): List<CursorFinder.Tip> = try {
        goTo(x, y)
    } catch (e: PointerUnseen) {
        Log.i("Manina", "mouse: arrow not seen; moving it and aiming again")
        board.ok(HidCommands.move(WAKE, WAKE, FIX_PACE))
        kotlinx.coroutines.delay(250)
        goTo(x, y)
    }

    /**
     * Corner, then the calibrated move, then up to [FIXES] slow corrections towards the target, measured on the
     * screen (CursorFinder). The corner frame is the "before": anything arrow-like already there isn't the pointer.
     */
    private suspend fun goTo(x: Double, y: Double): List<CursorFinder.Tip> {
        var seen = 0L
        suspend fun move(command: String) {
            seen = frameNumber()
            board.ok(command)
        }
        move(HidCommands.HOME_CORNER)
        fun missed(): Nothing = throw PointerUnseen()
        suspend fun grab(): android.graphics.Bitmap? {
            // A pointer update can arrive before the command reply. Allow the last report to settle.
            kotlinx.coroutines.delay(80)
            return frame(seen)
        }
        val before = CursorFinder.candidates(grab() ?: missed(), arrowScale)
        // In moves no longer than the calibration's: one long move fell short (Redmi Note 11: ~1,000 units down
        // stopped near y 1040 whatever the target), so bottom-row taps started from the wrong half of the screen.
        var restX = cal.unitsX(x)
        var restY = cal.unitsY(y)
        while (restX > 0 || restY > 0) {
            val mx = minOf(restX, MouseCalibration.UNITS.last())
            val my = minOf(restY, MouseCalibration.UNITS.last())
            move(HidCommands.move(mx, my))
            restX -= mx; restY -= my
        }
        var guessX = cal.offsetX + cal.unitsX(x) * cal.pxPerUnitX
        var guessY = cal.offsetY + cal.unitsY(y) * cal.pxPerUnitY
        // Slow moves get less acceleration than the calibration's: learn their pixels per unit from each fix.
        var gainX = cal.pxPerUnitX
        var gainY = cal.pxPerUnitY
        var last: CursorFinder.Tip? = null
        var lastUx = 0
        var lastUy = 0
        var nudged = false
        repeat(FIXES) {
            val f = grab() ?: missed()
            var tip = CursorFinder.moved(before, CursorFinder.candidates(f, arrowScale), guessX, guessY, arrowScale)
            if (tip == null && !nudged) {
                // The arrow on dark content (a calculator's digits) isn't found: a small move and one more look, not a
                // click where it stands (it typed into the display and scrambled the sum, Android 13).
                nudged = true
                move(HidCommands.move(NUDGE, NUDGE, FIX_PACE))
                guessX += NUDGE * cal.pxPerUnitX; guessY += NUDGE * cal.pxPerUnitY
                val g = grab() ?: missed()
                tip = CursorFinder.moved(before, CursorFinder.candidates(g, arrowScale), guessX, guessY, arrowScale)
            }
            if (tip == null) missed()
            last?.let { p ->
                if (Math.abs(lastUx) >= 4) gainX = ((tip.x - p.x) / lastUx.toDouble()).coerceIn(0.2 * cal.pxPerUnitX, 3 * cal.pxPerUnitX)
                if (Math.abs(lastUy) >= 4) gainY = ((tip.y - p.y) / lastUy.toDouble()).coerceIn(0.2 * cal.pxPerUnitY, 3 * cal.pxPerUnitY)
            }
            val ex = x - tip.x
            val ey = y - tip.y
            Log.i("Manina", "mouse: aim ${x.roundToInt()},${y.roundToInt()} arrow ${tip.x},${tip.y}")
            if (Math.abs(ex) <= CLOSE_PX * arrowScale && Math.abs(ey) <= CLOSE_PX * arrowScale) return before
            val ux = (ex / gainX).roundToInt()
            val uy = (ey / gainY).roundToInt()
            if (ux == 0 && uy == 0) missed()
            move(HidCommands.move(ux, uy, FIX_PACE))
            last = tip; lastUx = ux; lastUy = uy
            guessX = x
            guessY = y
        }
        missed()
    }

    companion object {
        internal fun finish(distance: Double, travel: Double, units: Int): Int {
            val left = remaining(distance, travel, units)
            if (left == 0 || left * distance <= 0) return 0
            return (left * 1.4).roundToInt().coerceIn(-28, 28)
        }

        internal fun remaining(distance: Double, travel: Double, units: Int): Int {
            if (distance == 0.0 || travel / distance !in 0.38..0.995) return 0
            return (units * (distance - travel) / travel).roundToInt()
        }

        const val FIXES = 6
        const val CLOSE_PX = 8.0
        const val FIX_PACE = 2
        /** Units of the one small move made when the arrow isn't found. */
        const val NUDGE = 20
        /** The move that wakes a hidden arrow before the second aim (MousePointer.aim). */
        const val WAKE = 60
    }
}

object PointerModes {
    /** Android has the board connected as an input device (its pointer and keyboard) right now. */
    fun present(context: Context, boardName: String?) = active(context, boardName) != null

    /**
     * Which path works on this phone: the board's input device with a touchscreen or stylus source is the pen as a
     * direct device (abs); only a mouse source means the mouse path. Unknown (not connected yet): abs.
     */
    fun detect(context: Context, boardName: String?): String = active(context, boardName) ?: "abs"

    fun active(context: Context, boardName: String?): String? {
        if (Boards.sim != null) return "abs" // the emulator tests' simulated board (it taps through UiAutomator)
        val im = context.getSystemService(Context.INPUT_SERVICE) as InputManager
        val sources = im.inputDeviceIds.toList().mapNotNull { im.getInputDevice(it) }
            .filter { matchesBoard(it.name, boardName) }.map { it.sources }
        return activeSource(sources)
    }

    fun activeSource(sources: List<Int>): String? {
        if (sources.none { it.has(InputDevice.SOURCE_TOUCHSCREEN) || it.has(InputDevice.SOURCE_STYLUS) ||
                it.has(InputDevice.SOURCE_MOUSE) }) return null
        return choose(sources)
    }

    fun choose(sources: List<Int>): String = when {
        sources.any { it.has(InputDevice.SOURCE_TOUCHSCREEN) || it.has(InputDevice.SOURCE_STYLUS) } -> "abs"
        sources.any { it.has(InputDevice.SOURCE_MOUSE) } -> "mouse"
        else -> "abs"
    }

    /** The HID device's name starts with the board's Bluetooth name ("Manina06 21DD", "ESP32 Agent 1A2B"). */
    fun matchesBoard(deviceName: String?, boardName: String?): Boolean {
        if (deviceName.isNullOrBlank() || boardName.isNullOrBlank()) return false
        if (deviceName == boardName || deviceName.startsWith("$boardName ") || boardName.startsWith("$deviceName ")) return true
        // Renamed in Bluetooth settings, or the name went back to the default after re-pairing: the default name keeps
        // the board's tag ("ESP32 Agent 21DD" for "Manina06 21DD"). Before, the board was then taken for a touch screen.
        val a = TAG.find(deviceName)?.groupValues?.get(1)?.uppercase()
        val b = TAG.find(boardName)?.groupValues?.get(1)?.uppercase()
        return a != null && a == b && (deviceName.startsWith(DEFAULT_NAME) || boardName.startsWith(DEFAULT_NAME))
    }

    private const val DEFAULT_NAME = "ESP32 Agent "
    private val TAG = Regex("""\b([0-9A-Fa-f]{4})\b(?:\s+(?:Mouse|Keyboard|Touch))?\s*$""")

    private fun Int.has(source: Int) = (this and source) == source
}
