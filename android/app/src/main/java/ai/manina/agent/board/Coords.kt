// Screenshot pixels to the board's absolute pointer range.
package ai.manina.agent.board

import kotlin.math.roundToInt

object Coords {
    /**
     * Android maps an absolute HID pointer like a touchscreen: in the display's natural (portrait) orientation, and
     * rotates it itself. Set false if a hardware test shows the pointer follows the rotated screen instead.
     */
    var absInNaturalOrientation = true

    /**
     * A point on the screenshot ([x], [y] in an image [width] x [height], as the screen looks now) to the board's
     * `abs` X/Y. [rotation] is Display.getRotation(): 0, 1 (90°), 2 (180°), 3 (270°).
     */
    fun toAbs(x: Double, y: Double, width: Int, height: Int, rotation: Int = 0): Pair<Int, Int> {
        val fx = (x / maxOf(1, width - 1)).coerceIn(0.0, 1.0)
        val fy = (y / maxOf(1, height - 1)).coerceIn(0.0, 1.0)
        val (nx, ny) = if (absInNaturalOrientation) natural(fx, fy, rotation) else fx to fy
        return scale(nx) to scale(ny)
    }

    /** A fraction of the rotated screen to a fraction of the natural one. */
    fun natural(fx: Double, fy: Double, rotation: Int): Pair<Double, Double> = when (rotation and 3) {
        1 -> (1 - fy) to fx       // 90°: the natural top edge is on the screen's left
        2 -> (1 - fx) to (1 - fy)
        3 -> fy to (1 - fx)
        else -> fx to fy
    }

    private fun scale(f: Double) = (f * HidCommands.ABS_MAX).roundToInt().coerceIn(0, HidCommands.ABS_MAX)

    /** A swipe across the middle of the screen, as fractions x1, y1, x2, y2 ("up" moves the content up). CLI's swipePath. */
    fun swipePath(direction: String): DoubleArray? = when (direction) {
        "up" -> doubleArrayOf(0.5, 0.72, 0.5, 0.3)
        "down" -> doubleArrayOf(0.5, 0.3, 0.5, 0.72)
        "left" -> doubleArrayOf(0.8, 0.5, 0.2, 0.5)
        "right" -> doubleArrayOf(0.2, 0.5, 0.8, 0.5)
        // From the top edge: the notification shade, on the left where a skin splits it from its control centre
        "shade" -> doubleArrayOf(0.3, 0.0, 0.3, 0.6)
        "quick" -> doubleArrayOf(0.75, 0.0, 0.75, 0.6) // quick settings / control centre: the right half
        else -> null
    }

    private val quick = Regex("""(?i)quick settings|control cent(er|re)|控制中心|快捷(设置|开关)""")
    private val shade = Regex("""(?i)notification (shade|panel|cent(er|re)|bar|drawer|list)|status bar|(pull|swipe|drag) down (the )?notifications|通知(栏|中心|面板)|下拉通知|状态栏""")

    /** A SWIPE_DOWN whose step names the notification shade or quick settings starts at the top edge; others scroll. */
    fun downFor(step: String): String = when {
        quick.containsMatchIn(step) -> "quick"
        shade.containsMatchIn(step) -> "shade"
        else -> "down"
    }
}
