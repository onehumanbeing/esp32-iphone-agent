// The GitHub build's read-only accessibility service (Settings › Screen check). While a task runs, the app asks it
// which app is in front, which field has focus and what it holds, and whether a keyboard is up, instead of
// guessing those from screenshots (probe/ScreenProbe.kt). It performs no gesture, no click and no text action: the
// board does all taps and typing. It keeps nothing and sends nothing; reads happen only when a task asks.
package ai.manina.agent.probe

import android.accessibilityservice.AccessibilityService
import android.os.Build
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo

class ScreenCheckService : AccessibilityService(), ScreenProbe.Source {
    override fun onServiceConnected() {
        super.onServiceConnected()
        ScreenProbe.source = this
    }

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        if (ScreenProbe.source === this) ScreenProbe.source = null
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        if (ScreenProbe.source === this) ScreenProbe.source = null
        super.onDestroy()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}

    private fun appWindows() = windows.filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }

    override fun foreground(): String? {
        // The focused or active app window; Android lists windows top first.
        val w = appWindows().let { list -> list.firstOrNull { it.isFocused } ?: list.firstOrNull { it.isActive } ?: list.firstOrNull() }
        return w?.root?.packageName?.toString() ?: rootInActiveWindow?.packageName?.toString()
    }

    override fun focused(): ScreenProbe.Field? {
        val n = findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: return null
        // The service listens to few events, so Android's node cache can hold an older text: read the field again.
        if (!n.refresh()) return null
        val pkg = n.packageName?.toString().orEmpty()
        val hint = if (Build.VERSION.SDK_INT >= 26) n.hintText?.toString().orEmpty() else ""
        val showingHint = Build.VERSION.SDK_INT >= 26 && n.isShowingHintText
        val text = if (showingHint || n.isPassword) "" else n.text?.toString().orEmpty()
        return ScreenProbe.Field(pkg, text, hint, n.isPassword, n.isEditable)
    }

    override fun keyboardShown() = windows.any { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }

    override fun switchKeyboard(id: String): Boolean =
        Build.VERSION.SDK_INT >= 30 && softKeyboardController.switchToInputMethod(id)
}
