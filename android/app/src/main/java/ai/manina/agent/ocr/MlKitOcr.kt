// The Ocr on ML Kit's bundled Chinese text recognizer (it reads Chinese and Latin). Bundled: the model ships in the
// APK and runs on the phone, so it works without Google Play services (the oss flavor, Android 6) and no screen
// leaves the phone for it. Reads the full-size frame when there is one: the 540-wide upload is small for 12 sp text.
package ai.manina.agent.ocr

import ai.manina.agent.capture.Shot
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.Closeable
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class MlKitOcr(
    /** The newest full-size frame (ScreenCapture.freshFrame), or null to read the Shot's own JPEG. */
    private val frame: suspend () -> Bitmap? = { null },
) : Ocr, Closeable {
    private val recognizer = TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())

    override suspend fun read(s: Shot): List<TextLine> {
        // the full frame only when it is still the same screen shape (not rotated since the Shot)
        val bitmap = frame()?.takeIf { kotlin.math.abs(it.width.toDouble() / it.height - s.width.toDouble() / s.height) < 0.02 }
            ?: BitmapFactory.decodeByteArray(s.jpeg, 0, s.jpeg.size)
            ?: return emptyList()
        val sx = s.width.toDouble() / bitmap.width
        val sy = s.height.toDouble() / bitmap.height
        val text = suspendCancellableCoroutine { cont ->
            recognizer.process(InputImage.fromBitmap(bitmap, 0))
                .addOnSuccessListener { cont.resume(it) }
                .addOnFailureListener { cont.resumeWithException(it) }
        }
        return text.textBlocks.flatMap { it.lines }.mapNotNull { line ->
            val b = line.boundingBox ?: return@mapNotNull null
            if (line.text.isBlank()) return@mapNotNull null
            TextLine(line.text, (b.left * sx).toInt(), (b.top * sy).toInt(), (b.right * sx).toInt(), (b.bottom * sy).toInt())
        }
    }

    override fun close() = recognizer.close()
}
