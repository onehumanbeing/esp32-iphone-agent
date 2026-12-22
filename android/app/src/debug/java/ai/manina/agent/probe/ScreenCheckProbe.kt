// Debug builds only: checks the screen check from adb while Manina is in the background, as during a run.
//   adb shell am broadcast -n ai.manina.agent.debug/ai.manina.agent.probe.ScreenCheckProbe --es do read
//   ... --es do open --es pkg com.android.settings     (a launch from the background, then what's in front)
//   ... --es do ime --es id <ime id>                    (switch keyboard through the service)
// Results go to logcat, tag ManinaProbe. No field text is logged, only its length and whether it equals --es expect.
package ai.manina.agent.probe

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log

class ScreenCheckProbe : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val src = ScreenProbe.source
        fun log(s: String) = Log.i("ManinaProbe", s)
        if (src == null && intent.getStringExtra("do") != "open") { log("screen check: off"); return }
        when (intent.getStringExtra("do")) {
            "read" -> {
                val f = src!!.focused()
                val expect = intent.getStringExtra("expect")
                log("front=${src.foreground()} keyboard=${src.keyboardShown()} field=${f?.let { "pkg=${it.pkg} len=${it.text.length} hint=${it.hint.isNotEmpty()} password=${it.password} editable=${it.editable} equals=${expect?.let { e -> it.text == e }}" }} ime=${Settings.Secure.getString(context.contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)}")
            }
            "open" -> {
                val pkg = intent.getStringExtra("pkg") ?: return
                val before = src?.foreground()
                val i = ai.manina.agent.run.launchIntents(context, pkg).firstOrNull() ?: run { log("open: no launcher entry"); return }
                var overlay: android.view.View? = null
                val a11y = intent.getBooleanExtra("a11yOverlay", false) && src is Context
                val host: Context = if (a11y) src as Context else context.applicationContext
                val wm = host.getSystemService(android.view.WindowManager::class.java)
                if (intent.getBooleanExtra("overlay", false) || a11y) runCatching {
                    val v = android.view.View(host)
                    wm.addView(v, android.view.WindowManager.LayoutParams(1, 1,
                        if (a11y) android.view.WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY else android.view.WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                        android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
                        android.graphics.PixelFormat.TRANSLUCENT))
                    overlay = v
                }.onFailure { log("overlay: ${it.javaClass.simpleName}") }
                val from = if (intent.getBooleanExtra("service", false)) (src as? Context ?: context) else context
                val r = runCatching { from.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)) }
                log("open: before=$before started=${r.isSuccess} ${r.exceptionOrNull()?.javaClass?.simpleName ?: ""} miuiAllowed=${ai.manina.agent.run.Miui.backgroundStartAllowed(context)}")
                Handler(Looper.getMainLooper()).postDelayed({ log("open: after 2 s front=${src?.foreground()} wanted=$pkg overlay=${overlay != null}"); overlay?.let { wm.removeView(it) } }, 2000)
            }
            "ime" -> {
                val id = intent.getStringExtra("id") ?: return
                val ok = src!!.switchKeyboard(id)
                Handler(Looper.getMainLooper()).postDelayed({
                    log("ime: switch=$ok now=${Settings.Secure.getString(context.contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)}")
                }, 800)
            }
        }
    }
}
