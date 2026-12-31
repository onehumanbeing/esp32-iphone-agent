// What a run starts from and what it leaves behind (iOS RunSession start, IntentLearner learnIntent/keepPlan): the
// saved plan for this intent or goal (Files › Plans), the intent's recorded steps to replay, and after the run the
// plan kept or dropped and, with Intents learn from runs on, the recorded steps learned from a finished run.
package ai.manina.agent.service

import ai.manina.agent.App
import ai.manina.agent.capture.Shot
import ai.manina.agent.data.AppSettings
import ai.manina.agent.data.IntentLearner
import ai.manina.agent.data.PlanJudge
import ai.manina.agent.data.RunReview
import ai.manina.agent.data.SavedIntent
import ai.manina.agent.files.PlanCache
import ai.manina.agent.model.generalModel
import ai.manina.agent.run.Flow
import ai.manina.agent.run.Replay
import ai.manina.agent.run.ReplayStep
import ai.manina.agent.run.RunState
import android.graphics.BitmapFactory
import android.util.Log
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Tracks in-flight flow compilations and runs rejected by the user (deleted, marked wrong, or cleared), so a compile
 * reply returning later never saves a flow for a discarded run.
 */
internal class FlowCompileGate {
    private val lock = Any()
    private val rejected = mutableSetOf<String>()
    private val jobs = mutableMapOf<String, Job>()

    /** Registers [job] for [runId]; returns false (and cancels [job]) if [runId] was already rejected. */
    fun track(runId: String, job: Job): Boolean {
        val drop = synchronized(lock) {
            if (runId in rejected) true else { jobs[runId] = job; false }
        }
        if (drop) job.cancel()
        return !drop
    }

    fun untrack(runId: String, job: Job) {
        synchronized(lock) {
            if (jobs[runId] === job) jobs.remove(runId)
        }
    }

    /** Rejects [runId], cancels any in-flight compile for it, and runs [afterReject] once rejected. */
    fun reject(runId: String, afterReject: () -> Unit = {}) {
        val job = synchronized(lock) {
            rejected += runId
            jobs.remove(runId)
        }
        job?.cancel()
        afterReject()
    }

    /** Rejects every currently compiling run for which [exists] returns false (after bulk delete). */
    fun rejectMissing(exists: (String) -> Boolean) {
        val gone = synchronized(lock) {
            val ids = jobs.keys.filterNot(exists)
            ids.forEach { rejected += it }
            ids.mapNotNull { jobs.remove(it) }
        }
        gone.forEach { it.cancel() }
    }

    /** Rejects and cancels all currently in-flight compilations (e.g. when Learned repeats is turned off). */
    fun rejectAll() {
        val all = synchronized(lock) {
            rejected += jobs.keys
            jobs.values.toList().also { jobs.clear() }
        }
        all.forEach { it.cancel() }
    }

    /** Atomically verifies [runId] was not rejected and [stillAllowed] holds, then runs [save]. */
    fun commit(runId: String, stillAllowed: () -> Boolean, save: () -> Unit): Boolean = synchronized(lock) {
        if (runId in rejected || !stillAllowed()) return false
        save()
        true
    }
}

object AfterRun {
    private const val TAG = "Manina"
    internal val flowGate = FlowCompileGate()

    /** Both Learned repeats (opt-in) and Learn from runs must be on before uploading or saving a compiled flow. */
    internal fun canLearnRepeats(settings: AppSettings): Boolean = settings.learnedRepeats && settings.learnFromRuns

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

    /** A run's learned flow, whether it may be learned, and the learned run's end screen. */
    class Repeat(val learned: ai.manina.agent.run.Learned?, val learnable: Boolean, val end: ByteArray? = null)

    /** A run that didn't finish: a model decides whether its plan is still worth keeping (none on Manina AI Free: not kept). */
    /** Wrong on a run (iOS runVerdict): the plan kept from it goes, and an intent that learned its steps from it goes back. */

    /**
     * Learned repeats (run/Flow.kt) for this run: the goal's saved flow, or whether the run may be learned (the same goal
     * ran on this phone before and none is saved). Off with the switch, on a resumed run, an own model, a goal that
     * pays, sends or deletes, and an intent whose recorded steps go first.
     */
    fun flowFor(app: App, brain: ai.manina.agent.run.Brain, goal: String, steps: String, intent: SavedIntent?, resuming: Boolean): Repeat {
        if (!app.settings.learnedRepeats || resuming || brain.flows == null || app.demo || Flow.risky(goal) || !intent?.recorded.isNullOrEmpty())
            return Repeat(null, false)
        val saved = app.flows.find(goal, steps)
        if (saved != null) return Repeat(saved.takeIf { Flow.usable(it) }, false, saved.takeIf { Flow.usable(it) }?.let { endOf(app, it.runId) })
        if (!app.settings.learnFromRuns) return Repeat(null, false)
        val again = runCatching { app.runs.list().any { Flow.normal(it.goal) == Flow.normal(goal) } }.getOrDefault(false)
        return Repeat(null, again)
    }

    /** The checked end screen of the run a flow was learned from (its last frame), or null when that run is gone. */
    private fun endOf(app: App, runId: String): ByteArray? = runCatching {
        val run = app.runs.get(runId) ?: return null
        val n = run.steps.lastOrNull { it.n > 0 }?.n ?: return null
        BitmapFactory.decodeFile(run.frame(n).takeIf { it.exists() }?.path ?: return null)?.let { ai.manina.agent.capture.Shot.thumbnail(it) }
    }.getOrNull()

    /**
     * After a run: a learnable one that ended with a checked DONE is compiled in the background and kept; a run on a
     * saved flow that failed forgets it (the next repeat learns again). A compile that fails changes nothing.
     */
    fun flow(app: App, loop: ai.manina.agent.run.RunLoop, s: RunState, goal: String, steps: String) {
        loop.flowUsed?.let { f ->
            Log.i(TAG, "flow: run ${s.id} ${s.status}: ${f.calls} flow steps, ${f.hits} hits, ${f.recovered} recovered, ${f.local} made here, ${f.skipped} swipes left out${if (f.over) "" else ", still on it"}")
            if (s.status !in setOf("done", "stopped")) app.flows.forget(goal, steps)
        }
        if (!loop.learnable || !canLearnRepeats(app.settings)) return
        Flow.unlearnable(s.status, goal, s.steps, loop.doneChecked)?.let { Log.i(TAG, "flow: run ${s.id} not learned: $it"); return }
        val flows = loop.brain.flows ?: return
        val run = app.runs.get(s.id) ?: return
        val first = s.steps.firstOrNull { it.action == "open" }?.value.orEmpty()
        val job = app.scope.launch(start = CoroutineStart.LAZY) {
            val me = coroutineContext[Job]!!
            try {
                // A detour (back to a screen the run had shown) is left out: the replay goes the straight way.
                val thumbs = s.steps.filter { it.n > 0 && it.action in setOf("open", "tap", "type", "swipe", "back", "done") && !Flow.idle(it) }
                    .map { it.n }.distinct().mapNotNull { n ->
                        run.frame(n).takeIf { it.exists() }?.let { f -> BitmapFactory.decodeFile(f.path)?.let { n to ai.manina.agent.capture.Shot.thumbnail(it) } }
                    }
                val cut = Flow.detours(thumbs)
                if (cut.isNotEmpty()) Log.i(TAG, "flow: run ${s.id}: a detour left out (steps ${cut.sorted().joinToString(",")})")
                val compiled = Flow.compileSteps(s.steps.filterNot { it.n in cut }, goal) { n ->
                    run.frame(n).takeIf { it.exists() }?.readBytes()?.let { b ->
                        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                        BitmapFactory.decodeByteArray(b, 0, b.size, o)
                        android.util.Base64.encodeToString(b, android.util.Base64.NO_WRAP) to (o.outWidth to o.outHeight)
                    }
                }
                if (compiled == null) { Log.i(TAG, "flow: run ${s.id}: no steps to send; not learned"); return@launch }
                val (sent, local) = compiled
                val t0 = System.currentTimeMillis()
                val body = org.json.JSONObject().put("goal", goal).put("platform", "android").put("run_id", s.id).put("steps", sent)
                if (first.isNotEmpty()) body.put("app", first)
                val reply = runCatching { flows.flow("compile", body, s.id) }
                    .onFailure { Log.i(TAG, "flow: compiling run ${s.id} failed (${it.message}); not kept") }.getOrNull() ?: return@launch
                val learned = Flow.learned(reply, goal, steps, first, sent.length(), local, s.id)
                val why = if (learned == null) "not a flow this phone can run" else Flow.unusable(learned)
                if (learned == null || why != null) {
                    Log.i(TAG, "flow: run ${s.id} compiled in ${System.currentTimeMillis() - t0} ms but isn't usable ($why; ${Flow.taps(sent, reply)}); not kept")
                    return@launch
                }
                val kept = flowGate.commit(s.id, stillAllowed = {
                    canLearnRepeats(app.settings) &&
                        app.runs.get(s.id)?.let { live -> RunReview.load(live).none { it.verdict == false } } == true
                }) {
                    app.flows.save(learned)
                }
                if (kept) {
                    Log.i(TAG, "flow: run ${s.id} learned, ${learned.flow.size} steps (${learned.flow.joinToString(" ") { it.kind + ":" + it.op }}), check rate ${learned.rate}, ${System.currentTimeMillis() - t0} ms")
                } else {
                    Log.i(TAG, "flow: run ${s.id} compiled in ${System.currentTimeMillis() - t0} ms but skipped (turned off, deleted or marked wrong)")
                }
            } finally {
                flowGate.untrack(s.id, me)
            }
        }
        if (flowGate.track(s.id, job)) job.start()
    }

    fun wrong(app: App, runId: String) {
        flowGate.reject(runId) { app.flows.forgetRun(runId) }
        app.plans.forgetRun(runId)
        app.intents.list().filter { it.learnedFrom == runId }.forEach { i ->
            app.intents.folder(i.id)?.let { IntentLearner.undo(i, it) }?.let(app.intents::upsert)
        }
    }

    /** Called when the user deletes a run so an in-flight compile for it cannot save a flow afterwards. */
    fun deleted(runId: String) {
        flowGate.reject(runId)
    }

    /** Called after bulk run deletion so any in-flight compile for a removed run cannot save a flow afterwards. */
    fun deletedMissing(app: App) {
        flowGate.rejectMissing { app.runs.get(it) != null }
    }

    /** Called when the user turns off Learned repeats so in-flight compilations cannot write back after clear(). */
    fun cancelAllFlows() {
        flowGate.rejectAll()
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
