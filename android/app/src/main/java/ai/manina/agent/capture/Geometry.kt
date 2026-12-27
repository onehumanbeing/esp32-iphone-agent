package ai.manina.agent.capture

import android.content.Context
import android.hardware.display.DisplayManager
import android.util.DisplayMetrics
import android.view.Display

internal data class Geometry(val width: Int, val height: Int, val rotation: Int, val density: Int) {
    // Only full-display projection has a known origin. Bars inside this rectangle belong to the display.
    fun matches(content: Pair<Int, Int>?) = content == null || content == (width to height)

    /** [lagged]: the content size has disagreed with the display for a while (a turn only half reported): the display's size counts. */
    fun ready(content: Pair<Int, Int>?, sdk: Int, lagged: Boolean = false) = (sdk < 34 || content != null) && (matches(content) || lagged)

    // The display can report its new dimensions during the rotation animation.
    fun settled(now: Long, epochStart: Long, readerStart: Long) =
        now - epochStart >= 650 && now - readerStart >= 150

    companion object {
        @Suppress("DEPRECATION")
        fun read(context: Context): Geometry {
            val display = context.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)
            val m = DisplayMetrics()
            display.getRealMetrics(m)
            return Geometry(m.widthPixels, m.heightPixels, display.rotation, m.densityDpi)
        }
    }
}

internal class StaleFrame : Exception("The screen changed before the gesture.")
