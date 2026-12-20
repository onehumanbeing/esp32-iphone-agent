// The Manina keyboard: an input method the person turns on in Android's settings (Settings › Keyboard in the app).
// A run's typing step switches to it, it puts the exact text into the field (any script: Chinese, emoji, mixed),
// reads the field back and switches to the keyboard the person had. It never takes keys from the person and never
// inserts into a password field. Shown outside a run's step, it gives the person's keyboard back at once.
package ai.manina.agent.keyboard

import ai.manina.agent.R
import android.content.ComponentName
import android.content.Context
import android.inputmethodservice.InputMethodService
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

class ManinaIme : InputMethodService(), KeyboardBridge.Ime {
    private val main = Handler(Looper.getMainLooper())

    override fun onCreate() {
        super.onCreate()
        KeyboardBridge.ime = this
    }

    override fun onDestroy() {
        if (KeyboardBridge.ime === this) KeyboardBridge.ime = null
        KeyboardBridge.attached(null)
        super.onDestroy()
    }

    override fun onEvaluateFullscreenMode() = false

    override fun onCreateInputView(): View {
        val pad = (12 * resources.displayMetrics.density).toInt()
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(pad, pad, pad, pad)
            setBackgroundColor(0xFFF2F2F7.toInt())
            addView(TextView(context).apply {
                text = getString(R.string.kb_ime_note)
                setTextColor(0xFF3C3C43.toInt())
                gravity = Gravity.CENTER
            })
            addView(Button(context).apply {
                text = getString(R.string.kb_ime_back)
                setOnClickListener { giveBack(KeyboardBridge.storedPrevious(this@ManinaIme)) }
            })
        }
    }

    override fun onStartInput(attribute: EditorInfo?, restarting: Boolean) {
        super.onStartInput(attribute, restarting)
        val pkg = attribute?.packageName.orEmpty()
        val type = attribute?.inputType ?: InputType.TYPE_NULL
        KeyboardBridge.attached(if (type == InputType.TYPE_NULL || pkg.isEmpty() || pkg == packageName) null
            else KeyboardBridge.Field(pkg, type, SystemClock.elapsedRealtime(), isPassword(type)))
        // Not in a run's typing step (the person picked it, or a run ended or died mid-step): their keyboard back.
        if (KeyboardBridge.session.let { it == null || !KeyboardBridge.live(it.token) })
            main.post { giveBack(KeyboardBridge.storedPrevious(this)) }
    }

    override fun onFinishInput() {
        KeyboardBridge.attached(null)
        super.onFinishInput()
    }

    override fun insert(text: String): KeyboardBridge.Inserted {
        val field = KeyboardBridge.field.value ?: return KeyboardBridge.Inserted(false, null, "no field has focus")
        if (field.password) return KeyboardBridge.Inserted(false, null, "a password field")
        val ic = currentInputConnection ?: return KeyboardBridge.Inserted(false, null, "no field has focus")
        ic.beginBatchEdit()
        val sent = ic.commitText(text, 1)
        ic.endBatchEdit()
        if (!sent) return KeyboardBridge.Inserted(false, null, "the field did not take the text")
        // Read back what now ends at the cursor; null when the field doesn't say (some web and custom fields).
        val back = ic.getTextBeforeCursor(text.length + 200, 0)?.toString()
        return KeyboardBridge.Inserted(back == null || back.endsWith(text), back)
    }

    override fun giveBack(previous: String?): Boolean {
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        val me = id(this)
        val enabled = imm.enabledInputMethodList.map { it.id }
        val target = previous?.takeIf { it != me && it in enabled } ?: enabled.firstOrNull { it != me }
        return runCatching {
            if (Build.VERSION.SDK_INT >= 28) {
                if (target != null) { switchInputMethod(target); true } else switchToPreviousInputMethod()
            } else {
                val token = window?.window?.attributes?.token ?: return false
                @Suppress("DEPRECATION")
                if (target != null) { imm.setInputMethod(token, target); true } else imm.switchToLastInputMethod(token)
            }
        }.onFailure { android.util.Log.w("Manina", "keyboard: switch back failed: $it") }.getOrDefault(false)
    }

    companion object {
        fun id(context: Context): String = ComponentName(context, ManinaIme::class.java).flattenToShortString()

        fun isPassword(type: Int): Boolean {
            val cls = type and InputType.TYPE_MASK_CLASS
            val variation = type and InputType.TYPE_MASK_VARIATION
            return cls == InputType.TYPE_CLASS_TEXT && variation in setOf(InputType.TYPE_TEXT_VARIATION_PASSWORD,
                InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD, InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD) ||
                cls == InputType.TYPE_CLASS_NUMBER && variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD
        }
    }
}
