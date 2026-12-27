// Android lets only the app in front open its keyboard list, so a typing step brings up this see-through screen for a
// moment: it opens the list, the board taps the Manina keyboard in it, and the screen closes again. The field the
// agent tapped gets its focus back with the Manina keyboard attached.
package ai.manina.agent.keyboard

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.inputmethod.InputMethodManager
import kotlinx.coroutines.flow.MutableStateFlow

class KeyboardPicker : Activity() {
    private var asked = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        current.value?.finish()
        current.value = this
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus) return
        if (!asked) {
            asked = true
            // Asked at once, Android 13 ignored it: the system hadn't yet made this screen its focused one (our Android 13 test phone).
            window.decorView.postDelayed({
                if (hasWindowFocus()) (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).showInputMethodPicker()
            }, ASK_DELAY_MS)
        } else finish() // the list closed (a keyboard was picked, or it was dismissed): back to the field
    }

    override fun onDestroy() {
        if (current.value === this) current.value = null
        super.onDestroy()
    }

    override fun finish() {
        super.finish()
        overridePendingTransition(0, 0)
    }

    companion object {
        const val ASK_DELAY_MS = 250L

        /** The picker screen while it is up. */
        val current = MutableStateFlow<KeyboardPicker?>(null)

        fun open(context: Context) {
            context.startActivity(Intent(context, KeyboardPicker::class.java).addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION or Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS))
        }

        fun close() { current.value?.finish() }
    }
}
