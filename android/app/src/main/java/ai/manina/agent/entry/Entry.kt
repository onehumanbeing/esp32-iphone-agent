// Ways into the app from outside it (iOS: widgets, Control Center controls, App Shortcuts, iphoneagent:// links):
// manina:// links, Quick Settings tiles, app shortcuts and the home-screen widget. The pure parts live here.
package ai.manina.agent.entry

import ai.manina.agent.data.SavedIntent
import ai.manina.agent.run.RunState
import java.net.URI
import java.net.URLDecoder

sealed interface EntryRequest {
    /** The quick task sheet (iOS QuickAskSheet): type a task or pick an intent. */
    data object Quick : EntryRequest
    /** Start a run: [goal], else the saved intent [intentId], else the intent that ran last. */
    data class Run(val goal: String?, val intentId: String?) : EntryRequest
    data class Review(val runId: String) : EntryRequest
    /** A finished run's notification: the same task again, or a follow-up that picks up where it ended. */
    data class Retry(val runId: String) : EntryRequest
    data class Continue(val runId: String) : EntryRequest
    /** A Manina key handed over by manina.ai; used only after the person confirms. */
    data class Key(val key: String) : EntryRequest
}

object Entry {
    const val SCHEME = "manina"
    /** Only brings the app forward: the sign-in's "Signed in" page and manina.ai link back with it. */
    const val OPEN_LINK = "$SCHEME://open"
    const val ACTION_RUN = "ai.manina.agent.RUN"
    const val ACTION_QUICK = "ai.manina.agent.QUICK"
    const val EXTRA_GOAL = "goal"
    const val EXTRA_INTENT_ID = "intent_id"
    const val ACTION_RETRY = "ai.manina.agent.RETRY"
    const val ACTION_CONTINUE = "ai.manina.agent.CONTINUE"
    const val EXTRA_RUN_ID = "run_id"
    private val RUN_ID = Regex("^[A-Za-z0-9_-]+$") // a folder name under runs/: no dots, no slashes

    /** An activity intent's action, data and extras; null when it isn't an entry request. */
    fun from(action: String?, data: String?, goal: String?, intentId: String?, runId: String? = null): EntryRequest? = when (action) {
        ACTION_QUICK -> EntryRequest.Quick
        ACTION_RUN -> EntryRequest.Run(goal?.trim()?.ifEmpty { null }, intentId?.ifEmpty { null })
        ACTION_RETRY -> runId?.takeIf { RUN_ID.matches(it) }?.let { EntryRequest.Retry(it) }
        ACTION_CONTINUE -> runId?.takeIf { RUN_ID.matches(it) }?.let { EntryRequest.Continue(it) }
        else -> data?.let(::parse)
    }

    /** manina://quick, manina://run/<id>, manina://key?k=hsk_…; manina://open (and any other) only opens the app: null. */
    fun parse(link: String): EntryRequest? {
        val uri = runCatching { URI(link) }.getOrNull() ?: return null
        if (uri.scheme != SCHEME) return null
        return when (uri.host) {
            "quick" -> EntryRequest.Quick
            "run" -> uri.path.orEmpty().trim('/').takeIf { RUN_ID.matches(it) }?.let { EntryRequest.Review(it) }
            "key" -> query(uri.rawQuery, "k")?.let { EntryRequest.Key(it.trim()) }
            else -> null
        }
    }

    fun reviewLink(runId: String) = "$SCHEME://run/$runId"

    private fun query(raw: String?, name: String): String? = raw?.split('&')
        ?.map { it.split('=', limit = 2) }?.firstOrNull { it[0] == name }?.getOrNull(1)
        ?.let { URLDecoder.decode(it, "UTF-8") }

    /** Saved intents, the most run first (a run counts when its task is the intent's prompt), else in list order. */
    fun ranked(intents: List<SavedIntent>, runGoals: List<String>): List<SavedIntent> {
        val counts = runGoals.groupingBy { it.trim() }.eachCount()
        return intents.sortedByDescending { counts[it.prompt.trim()] ?: 0 }
    }

    /** The intent whose task ran most recently ([runGoals] newest first), else the first saved one. */
    fun last(intents: List<SavedIntent>, runGoals: List<String>): SavedIntent? =
        runGoals.firstNotNullOfOrNull { g -> intents.firstOrNull { it.prompt.trim() == g.trim() } } ?: intents.firstOrNull()
}

/** What the widget shows (iOS AgentStatusWidget): needs setup, ready (with the last run), or running at a step. */
data class WidgetState(val kind: Kind, val step: Int = 0, val goal: String = "", val lastOk: Boolean? = null) {
    enum class Kind { Setup, Ready, Running }

    companion object {
        /** [current]: this process's run (TaskBus); [lastStatus]/[lastGoal]: the newest saved run when there is none. */
        fun of(signedIn: Boolean, current: RunState?, lastStatus: String?, lastGoal: String?): WidgetState = when {
            current?.status == "running" -> WidgetState(Kind.Running, current.steps.count { it.n > 0 }, current.goal)
            !signedIn -> WidgetState(Kind.Setup)
            current != null -> WidgetState(Kind.Ready, goal = current.goal, lastOk = current.status == "done")
            lastStatus != null -> WidgetState(Kind.Ready, goal = lastGoal.orEmpty(), lastOk = lastStatus == "done")
            else -> WidgetState(Kind.Ready)
        }
    }
}
