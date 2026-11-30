// The run's low-fps video for the review's Video view (iOS App/RunSession.swift startVideo): the screen capture the
// run already holds, saved at ~2 fps into the run folder as video/<ms since 1970>.jpg, each frame written at once so a
// run that ends early still has its video. Debug builds only, as on iOS (Henry 2026-11-19: a release build keeps each
// step's screenshot, not the stream). Frames while the run is paused are the person's, not the run's: none are kept.
package ai.manina.agent.service

import ai.manina.agent.capture.ScreenCapture
import android.graphics.Bitmap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File

object RunVideo {
    const val DIR = "video"
    /** iOS throttles the stream to one frame per 500 ms. */
    private const val EVERY_MS = 500L
    /** Frames are scaled to this long side: the review shows them phone-sized, and full-size frames would be ~4x the disk. */
    private const val SIDE = 960

    fun record(scope: CoroutineScope, capture: ScreenCapture, dir: File, paused: () -> Boolean): Job = scope.launch(Dispatchers.IO) {
        dir.mkdirs()
        var seen = -1L
        while (isActive) {
            delay(EVERY_MS)
            val count = capture.frameCount
            if (paused() || count == seen) continue // an unchanged screen: the last frame stands for it
            seen = count
            val b = capture.latestBitmap() ?: continue
            runCatching { File(dir, "${System.currentTimeMillis()}.jpg").outputStream().use { scaled(b).compress(Bitmap.CompressFormat.JPEG, 70, it) } }
        }
    }

    private fun scaled(b: Bitmap): Bitmap {
        val side = maxOf(b.width, b.height)
        if (side <= SIDE) return b
        return Bitmap.createScaledBitmap(b, b.width * SIDE / side, b.height * SIDE / side, true)
    }

    /** A run folder's video frames, oldest first, with their times in seconds since 1970 (iOS Run.video). */
    fun frames(runDir: File): List<Pair<File, Double>> =
        (File(runDir, DIR).listFiles() ?: emptyArray()).mapNotNull { f -> f.nameWithoutExtension.toDoubleOrNull()?.let { f to it / 1000 } }
            .sortedBy { it.second }
}
