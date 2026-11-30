// A text-only question to a general model, for what isn't a run step: judging a plan, checking an intent's steps after
// its instruction changed, Optimize with AI. iOS asks its planner client (or, on the free line, a job on the gateway's
// /trial/optimize). On Android it is the person's own model (its planner model); on Manina AI Free only Optimize has
// one, the gateway's job ([freeOptimizer], an enrolled install, while the gateway has it on), and the rest is null.
package ai.manina.agent.model

import ai.manina.agent.App

fun interface GeneralModel {
    suspend fun ask(system: String, text: String): String
}

fun generalModel(app: App): GeneralModel? {
    val settings = ModelSettings.of(app.store)
    if (!settings.ownModelReady) return null
    val cfg = settings.config()
    val client = LlmClient(cfg.baseUrl, cfg.apiKey, cfg.extraBody, cfg.tokenParam)
    val consent = AIConsent.of(app.store)
    return GeneralModel { system, text ->
        if (!consent.granted(cfg.baseUrl)) throw consentError(AIConsent.host(cfg.baseUrl)) // nothing goes out before the yes
        client.chat(cfg.plannerModel, system, text, null).text
    }
}

/** A model that looks at screens: the reader (actor model) and the checker (planner model) of RECORD runs and recordings. */
class Lookers(val reader: ai.manina.agent.run.Looker, val planner: ai.manina.agent.run.Looker,
              val several: suspend (system: String, text: String, images: List<String>) -> String)

/** The person's own model as [Lookers]; null on Manina AI Free (its API has only the planner and /act, as iOS's free line can't record). */
fun lookers(app: App): Lookers? {
    val settings = ModelSettings.of(app.store)
    if (!settings.ownModelReady) return null
    val cfg = settings.config()
    val client = LlmClient(cfg.baseUrl, cfg.apiKey, cfg.extraBody, cfg.tokenParam)
    return Lookers(
        reader = { system, text, image -> client.chat(cfg.actorModel, system, text, image).text },
        planner = { system, text, image -> client.chat(cfg.plannerModel, system, text, image).text },
        several = { system, text, images -> client.chat(cfg.actorModel, system, text, images).text },
    )
}

/** Optimize with AI on Manina AI Free: the gateway's job for an enrolled install; null when not enrolled. */
fun freeOptimizer(app: App): GeneralModel? {
    if (!app.trial.enrolled.value) return null
    return GeneralModel { system, text ->
        if (!app.trial.optimizeOn()) throw ai.manina.agent.api.ApiError(0, ai.manina.agent.trial.TrialWire.KIND, ai.manina.agent.trial.TrialWire.OPTIMIZE_OFF)
        app.trial.optimize(system, text)
    }
}
