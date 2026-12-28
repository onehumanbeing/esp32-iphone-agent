// Manina's own screen, from its activities' lifecycle: whether one is on screen, and a way to step it aside. Stepping
// aside (moveTaskToBack) starts nothing, so a phone that drops the app's starts (its launcher intent, the app the run
// opens) can't drop it: the screen behind Manina, usually Home, comes back.
package ai.manina.agent.run

import android.app.Activity
import android.app.Application
import android.os.Bundle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.lang.ref.WeakReference

object SelfScreen : Application.ActivityLifecycleCallbacks {
    @Volatile private var started = 0
    @Volatile private var top: WeakReference<Activity>? = null
    @Volatile private var installed = false

    fun install(app: Application) {
        if (installed) return
        installed = true
        app.registerActivityLifecycleCallbacks(this)
    }

    /** False once no Manina activity is started (none on screen); true where it can't tell (not installed). */
    val visible: Boolean get() = !installed || started > 0

    /** Manina's task to the back, from its activity on screen; false when none is or Android refused. */
    suspend fun stepAside(): Boolean = withContext(Dispatchers.Main) {
        val a = top?.get()?.takeIf { started > 0 && !it.isFinishing } ?: return@withContext false
        runCatching { a.moveTaskToBack(true) }.getOrDefault(false)
    }

    override fun onActivityStarted(activity: Activity) { started++; top = WeakReference(activity) }
    override fun onActivityStopped(activity: Activity) { started = (started - 1).coerceAtLeast(0) }
    override fun onActivityResumed(activity: Activity) { top = WeakReference(activity) }
    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
    override fun onActivityPaused(activity: Activity) {}
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
    override fun onActivityDestroyed(activity: Activity) {}
}
