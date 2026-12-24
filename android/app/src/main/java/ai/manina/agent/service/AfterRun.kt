// What a run starts from and what it leaves behind (iOS RunSession start, IntentLearner learnIntent/keepPlan): the
// saved plan for this intent or goal (Files › Plans), the intent's recorded steps to replay, and after the run the
// plan kept or dropped and, with Intents learn from runs on, the recorded steps learned from a finished run.
package ai.manina.agent.service

import ai.manina.agent.App
import ai.manina.agent.capture.Shot
import ai.manina.agent.data.IntentLearner
import ai.manina.agent.data.PlanJudge
import ai.manina.agent.data.SavedIntent
import ai.manina.agent.files.PlanCache
import ai.manina.agent.model.generalModel
import ai.manina.agent.run.Replay
import ai.manina.agent.run.ReplayStep
import ai.manina.agent.run.RunState
import android.graphics.BitmapFactory
import android.util.Log
import kotlinx.coroutines.launch

object AfterRun {
    private const val TAG = "Manina"

    /** Whose plan this run uses: the intent's, else the typed goal's. */
    class Owner(val id: String, val prompt: String, val name: String, val reuse: Boolean)

    fun owner(intent: SavedIntent?, goal: String) =
        intent?.let { Owner(it.id, it.prompt, it.name, it.planReuse) } ?: Owner(PlanCache.goalId(goal), goal, goal.lineSequence().first().take(60), true)

    /** The saved plan to start from; none when the person wrote the steps, or Reuse Plan is off. */
    fun cachedPlan(app: App, owner: Owner, steps: String): String =
        if (steps.isNotBlank() || !owner.reuse) "" else
            app.plans.entry(owner.id, owner.prompt)?.file?.plan.orEmpty().takeIf { !ai.manina.agent.act.planStopsShort(it, owner.prompt) }.orEmpty()

    /** The intent's recorded steps with their reference screens, for Replay. */
    fun replaySteps(app: App, intent: SavedIntent?): List<ReplayStep> = intent?.recorded.orEmpty().mapNotNull { r ->
        val action = Replay.parse(r.action) ?: return@mapNotNull null
        val gray = app.intents.frame(intent!!.id, r.frame)?.let { b ->
            BitmapFactory.decodeByteArray(b, 0, b.size)?.let { bmp -> Shot.thumbnail(bmp).also { bmp.recycle() } }
        }
        ReplayStep(action, r.sure, gray)
    }

    fun learn(app: App, s: RunState, intentId: String?, goal: String, firstPlan: String, usedCached: Boolean) {
        val intent = intentId?.let { id -> app.intents.list().firstOrNull { it.id == id } }
        val owner = owner(intent, goal)
        val learnOn = app.settings.learnFromRuns
        val outcome = IntentLearner.outcome(s.status)
        val cachedKept = app.plans.entry(owner.id, owner.prompt) != null
        when (val next = PlanJudge.next(owner.reuse, learnOn, firstPlan, usedCached, cachedKept, outcome, owner.prompt)) {
            PlanJudge.Next.Keep -> app.plans.save(firstPlan, owner.id, owner.name, owner.prompt, s.id).also { Log.i(TAG, "plan cache: run ${s.id} finished; plan kept") }
            PlanJudge.Next.Drop -> app.plans.drop(owner.id).also { Log.i(TAG, "plan cache: run ${s.id} used the saved plan and failed; dropped") }
            is PlanJudge.Next.Judge -> judge(app, owner, s, next.plan)
            PlanJudge.Next.Skip -> Unit
        }
        if (intent == null || !learnOn || !IntentLearner.shouldLearn(s.status, s.steps)) return
        val run = app.runs.get(s.id) ?: return
        val folder = app.intents.folder(intent.id) ?: return
        IntentLearner.learn(intent, run, folder)?.let {
            app.intents.upsert(it)
            Log.i(TAG, "intent \"${intent.name}\": ${it.recorded.size} steps learned from run ${s.id}")
        }
    }

    /** A run that didn't finish: a model decides whether its plan is still worth keeping (none on Manina AI Free: not kept). */
    /** Wrong on a run (iOS runVerdict): the plan kept from it goes, and an intent that learned its steps from it goes back. */
    fun wrong(app: App, runId: String) {
        app.plans.forgetRun(runId)
        app.intents.list().filter { it.learnedFrom == runId }.forEach { i ->
            app.intents.folder(i.id)?.let { IntentLearner.undo(i, it) }?.let(app.intents::upsert)
        }
    }

    private fun judge(app: App, owner: Owner, s: RunState, plan: String) {
        val model = generalModel(app) ?: return
        val notes = PlanJudge.notes(owner.prompt, plan, s.status, s.message, s.steps, s.plan)
        app.scope.launch {
            val reply = runCatching { model.ask(PlanJudge.PROMPT, notes) }
                .onFailure { Log.i(TAG, "plan cache: judging run ${s.id} failed (${it.message}); not kept") }.getOrNull() ?: return@launch
            val verdict = PlanJudge.verdict(reply)
            Log.i(TAG, "plan cache: run ${s.id} judged ${verdict?.first} (${verdict?.second})")
            if (verdict?.first == true && app.settings.learnFromRuns) app.plans.save(plan, owner.id, owner.name, owner.prompt, s.id)
        }
    }
}
