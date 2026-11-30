// The yes a run with the person's own provider needs (iOS Services/AIConsent.swift and JevConsent in Agent/Deciders.swift):
// nothing goes to a model endpoint until the person agrees to send screenshots and the task to that host, per host; and
// nothing goes to Jev until a separate yes for its target. Both are withdrawn in Settings › Privacy. Android asks in
// every build (iOS only in App Store builds): Play's user-data policy wants the prominent disclosure everywhere.
// Manina AI Free is covered by the setup disclosure (AppViewModel.disclosureAccepted), not here.
package ai.manina.agent.model

import ai.manina.agent.api.SecureStore

class AIConsent(private val get: (String) -> String?, private val put: (String, String?) -> Unit) {
    val grantedHost: String? get() = get(KEY)

    fun granted(baseUrl: String) = grantedHost?.let(::service) == service(host(baseUrl))
    fun grant(baseUrl: String) = put(KEY, host(baseUrl))
    fun revoke() = put(KEY, null)

    /** Jev on the person's own TypeSafe key (Android has no other Jev target yet). */
    val jevGranted: Boolean get() = get(JEV_KEY) == "$JEV_VERSION $JEV_TARGET"
    fun grantJev() = put(JEV_KEY, "$JEV_VERSION $JEV_TARGET")

    /** Withdrawing Jev's yes also turns Jev off for own-model runs. */
    fun revokeJev(deciders: JevSettings) {
        put(JEV_KEY, null)
        deciders.deciders = deciders.deciders.set(Decider.Jev, on = false)
    }

    companion object {
        const val KEY = "aiConsentHost"
        const val JEV_KEY = "jevConsentVersion"
        const val JEV_VERSION = "2026-11-06"
        const val JEV_TARGET = "api.typesafe.ai"
        /** One service under its old and new name: a yes to one holds for the other. */
        private val SAME_SERVICE = mapOf("llm.handsy.tech" to "llm.manina.ai")

        fun host(baseUrl: String): String = runCatching { java.net.URI(baseUrl.trim()).host }.getOrNull()?.ifEmpty { null } ?: baseUrl.trim()
        fun service(host: String) = SAME_SERVICE[host.lowercase()] ?: host.lowercase()
        fun of(store: SecureStore) = AIConsent(store::get, store::put)
    }
}

/** Thrown before a request to a provider the person has not agreed to send to (kind "model": shown with its text). */
fun consentError(host: String) = ai.manina.agent.api.ApiError(0, "model", "consent",
    "Allow sending screenshots and your task to $host first (Settings › Model).")
