// Manina AI Free on the gateway for an enrolled Android install (iOS Trial/Trial.swift): enroll once (Enroller), hold
// one lease per run with a keep-alive, put its headers on model calls, give it back with why the run ended. Phones
// that can't enroll (oss flavor, no Play services, failed integrity, the switch off) keep the Playground path.
package ai.manina.agent.trial

import ai.manina.agent.BuildConfig
import ai.manina.agent.api.ApiError
import ai.manina.agent.api.SecureStore
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** What a model call on the free line needs from it (LlmClient). */
interface FreeLine {
    /** The run's lease headers; throws the run's ApiError once the server ended the lease. */
    fun headers(): Map<String, String>
    /** A final refusal of a model call ([TrialWire.finalRefusal]): the token or the lease is gone. */
    fun refused(error: ApiError)
}

class Trial(private val store: SecureStore, attestor: Attestor?, private val scope: CoroutineScope, private val http: Http = UrlHttp) : FreeLine {
    private val model = TrialWire.deviceModel(android.os.Build.MANUFACTURER, android.os.Build.MODEL)
    private val enroller = Enroller(http, attestor, Kv(store::get, store::put, store::secret, store::putSecret), model,
        random = { n -> ByteArray(n).also { java.security.SecureRandom().nextBytes(it) } })

    /** This build can enroll at all (play flavor). */
    val available = attestor != null
    private val _enrolled = MutableStateFlow(available && enroller.token != null && !enroller.off)
    /** Has a device token: Manina AI Free runs on the gateway, no sign-in needed. */
    val enrolled: StateFlow<Boolean> = _enrolled

    private class Lease(val id: String, val token: String, val run: String, val generation: Int?) {
        val held = HeldLease(id, token, android.os.Process.myPid(), System.currentTimeMillis(), run = run, generation = generation)
        var savedEnd: String? = null
    }
    private val leaseLock = Any()
    @Volatile private var lease: Lease? = null
    @Volatile private var lost: ApiError? = null
    private var keepAlive: Job? = null

    /** Why enrollment last didn't go through (Enroller.lastRefusal), null when nothing was refused. */
    val lastRefusal: String? get() = enroller.lastRefusal
    /** This install's id on the free line, for a deletion request (Settings › Privacy). */
    val deviceId: String? get() = if (available && enroller.token != null) enroller.deviceId else null

    /** Enrolls when it can; quick once enrolled. Never throws: anything but Enrolled keeps the Playground path. */
    suspend fun ensure(): Enrollment {
        if (!available) return Enrollment.Unsupported
        val e = enroller.ensure()
        _enrolled.value = e.usesGateway
        if (!e.usesGateway) Log.i(TAG, "trial: not enrolled: ${e.javaClass.simpleName} ${enroller.lastRefusal ?: ""}")
        return e
    }

    /** At launch: give back a lease the previous process still held, then enroll in the background ([enroll]: the
     *  person accepted the disclosure; nothing is sent before). [lastExit]: how that process ended (App.lastExit). */
    fun attach(enroll: Boolean, lastExit: (Int, Long) -> String?, resume: String? = null) {
        if (!available) return
        val held = HeldLease.decode(store.secret(LEFTOVER))
        scope.launch {
            if (held != null && (resume == null || !held.resumable(resume))) releaseLeftover(held, lastExit)
            if (enroll) ensure()
        }
    }

    private fun deviceHeaders(token: String) = buildMap {
        put("Authorization", "Bearer $token")
        put("X-Device-ID", enroller.deviceId)
        model?.let { put("X-Device-Model", it) }
    }

    /** Device authentication for no-lease routes (guides, optimize); null when not enrolled. Never enrolls. */
    fun deviceHeaders(): Map<String, String>? = enroller.token?.let(::deviceHeaders)

    // ---- the run's lease

    /**
     * Claims the run's lease (one free run). Waits in line as often as the server says (retry_after_ms, 0.5-10 s each,
     * no overall limit: Stop cancels it); a dropped connection is asked again 5 times, 1 s apart. Throws ApiError.
     * [run]: the app's own run id, so the gateway's journal and the app's run and trace name the same run.
     */
    suspend fun begin(run: String = java.util.UUID.randomUUID().toString()) {
        end(null)
        var token = enroller.token ?: throw unavailable()
        var dropped = 0
        var enrolledAgain = false
        val body = JSONObject().put("run_id", run).put("consent_version", TrialWire.CONSENT_VERSION).toString()
        while (true) {
            val reply = try {
                http.send("POST", "/trial/leases", deviceHeaders(token) + ("Content-Type" to "application/json"), body)
            } catch (e: IOException) {
                if (++dropped > 5) throw ApiError(0, "offline", "network")
                delay(1_000); continue
            }
            if (reply.status in 200..299) {
                val j = JSONObject(reply.body)
                val l = Lease(j.getString("lease_id"), j.getString("lease_token"), run, if (j.has("generation")) j.optInt("generation") else null)
                synchronized(leaseLock) {
                    lease = l; lost = null
                    store.put(LEFTOVER_STEPS, null)
                    store.commitSecret(LEFTOVER, l.held.encode())
                }
                startKeepAlive(l, token)
                return
            }
            if (reply.status == 401 && !enrolledAgain) { // the token isn't known any more: enroll again, once
                enrolledAgain = true
                enroller.forget()
                token = (ensure() as? Enrollment.Enrolled)?.token ?: throw unavailable()
                continue
            }
            if (reply.status == 503 && TrialWire.status(reply.body) == "waiting") {
                val ms = runCatching { JSONObject(reply.body).optLong("retry_after_ms", 2000) }.getOrDefault(2000)
                delay(ms.coerceIn(500, 10_000)); continue
            }
            val refusal = TrialWire.refusal(reply.status, reply.body)
            Log.i(TAG, "trial: no lease: HTTP ${reply.status} ${TrialWire.reason(reply.body) ?: "-"}")
            if (refusal.code == TrialWire.PLATFORM_OFF) { enroller.switchedOff(); _enrolled.value = false }
            throw refusal
        }
    }

    /** Reuse only an active lease. No new claim, queue entry or fallback when this check fails. */
    internal suspend fun resume(run: String) {
        val held = HeldLease.decode(store.secret(LEFTOVER))?.takeIf { it.resumable(run) } ?: throw unavailable()
        val generation = held.generation ?: throw unavailable()
        val token = enroller.token ?: throw unavailable()
        val body = JSONObject().put("generation", generation).toString()
        val headers = deviceHeaders(token) + mapOf("X-Lease-Token" to held.token, "Content-Type" to "application/json")
        val result = try {
            http.send("POST", "/trial/leases/${held.id}/action", headers, body)
        } catch (_: IOException) { throw ApiError(0, "offline", "network") }
        if (result.status !in 200..299) throw TrialWire.refusal(result.status, result.body)
        if (!held.permits(run, JSONObject(result.body))) throw unavailable()
        val active = Lease(held.id, held.token, run, generation)
        synchronized(leaseLock) {
            check(lease == null)
            store.commitSecret(LEFTOVER, active.held.encode())
            lease = active
            lost = null
        }
        startKeepAlive(active, token)
    }

    /** Every 10 s off the run's thread; the server ending the lease (lease_*, admin_paused) ends the run's next call. */
    private fun startKeepAlive(l: Lease, token: String) {
        keepAlive?.cancel()
        val generation = l.generation ?: return
        val body = JSONObject().put("generation", generation).toString()
        keepAlive = scope.launch {
            while (isActive) {
                delay(10_000)
                val reply = runCatching {
                    http.send("POST", "/trial/leases/${l.id}/action", deviceHeaders(token) + mapOf("X-Lease-Token" to l.token, "Content-Type" to "application/json"), body)
                }.getOrNull() ?: continue
                if (reply.status in 200..299) continue
                val reason = TrialWire.reason(reply.body)
                Log.i(TAG, "trial: keep-alive refused: HTTP ${reply.status} ${reason ?: "-"}")
                if (TrialWire.runEnded(reason) && lease === l) {
                    lost = TrialWire.finalRefusal(reply.status, reply.body)
                    return@launch
                }
            }
        }
    }

    override fun headers(): Map<String, String> {
        val l = lease ?: throw unavailable()
        lost?.let { throw it }
        val token = enroller.token ?: throw unavailable()
        return deviceHeaders(token) + mapOf("X-Lease-ID" to l.id, "X-Lease-Token" to l.token, "X-Run-ID" to l.run,
            "X-Request-ID" to java.util.UUID.randomUUID().toString())
    }

    /** The install's own headers, with no lease (a flow's compile after the run gave its lease back); null when not enrolled. */
    fun deviceAuth(): Map<String, String>? = enroller.token?.takeIf { available }?.let { deviceHeaders(it) }

    override fun refused(error: ApiError) {
        if (error.status == 401) { enroller.forget(); _enrolled.value = false } // the next run enrolls again
        if (error.code == TrialWire.PLATFORM_OFF) { enroller.switchedOff(); _enrolled.value = false }
        if (lease != null && lost == null) lost = error
    }

    /** Save the outcome before board cleanup or a delayed DELETE can be interrupted. */
    fun finishing(state: ai.manina.agent.run.RunState) {
        val l = lease ?: return
        saveEnd(l, TrialWire.runEnd(state.status, state.steps.size, BuildConfig.VERSION_NAME, state.message,
            state.fault, state.error?.kind))
    }

    private fun saveEnd(l: Lease, end: JSONObject) = synchronized(leaseLock) {
        val encoded = end.toString()
        if (lease === l && l.savedEnd != encoded &&
            runCatching { store.commitSecret(LEFTOVER, l.held.encode(encoded)) }.getOrDefault(false)) {
            l.savedEnd = encoded
        }
    }

    /** After the run: gives the lease back with why the run ended ([status]: RunState.status), in the app's scope. */
    fun end(status: String?, steps: Int = 0, message: String? = null, fault: String = "", apiKind: String? = null) {
        keepAlive?.cancel(); keepAlive = null
        val l = lease ?: return
        val result = TrialWire.runEnd(status, steps, BuildConfig.VERSION_NAME, message, fault, apiKind)
        saveEnd(l, result)
        lease = null
        val token = enroller.token ?: return // refused: it idles out on the server
        val body = JSONObject().put("run_end", result).toString()
        scope.launch { release(l.id, l.token, token, body) }
    }

    /** DELETE, once more after 1 s if the connection dropped; a refusal is final (the server's idle end does the rest). */
    private suspend fun release(id: String, leaseToken: String, token: String, body: String) {
        for (attempt in 0..1) {
            try {
                val r = http.send("DELETE", "/trial/leases/$id", deviceHeaders(token) + mapOf("X-Lease-Token" to leaseToken, "Content-Type" to "application/json"), body)
                Log.i(TAG, "trial: lease ${id.take(8)} released: HTTP ${r.status}")
                break
            } catch (e: IOException) {
                if (attempt == 0) delay(1_000)
            }
        }
        synchronized(leaseLock) {
            if (HeldLease.decode(store.secret(LEFTOVER))?.id == id) store.commitSecret(LEFTOVER, null)
        }
    }

    /** The steps of the run holding the lease so far, kept for [releaseLeftover] should this process end mid-run. */
    fun progress(steps: Int) {
        if (lease != null) store.put(LEFTOVER_STEPS, steps.toString())
    }

    /** Declining a restart settles the original lease even when no new model call was made. */
    fun abandon(state: ai.manina.agent.run.RunState) {
        if (lease != null) return // A successful restore is settled by TaskService.
        val held = HeldLease.decode(store.secret(LEFTOVER))?.takeIf { it.resumable(state.id) } ?: return
        val token = enroller.token ?: return
        val end = TrialWire.runEnd(state.status, state.steps.size, BuildConfig.VERSION_NAME, state.message,
            state.fault, state.error?.kind)
        store.commitSecret(LEFTOVER, held.encode(end.toString()))
        scope.launch { release(held.id, held.token, token, JSONObject().put("run_end", end).toString()) }
    }

    fun alreadyEnded(run: String): Boolean {
        val held = HeldLease.decode(store.secret(LEFTOVER)) ?: return false
        return held.run == run && !held.resumable(run)
    }

    private suspend fun releaseLeftover(expected: HeldLease, lastExit: (Int, Long) -> String?) {
        val (held, token, steps) = synchronized(leaseLock) {
            if (lease != null) return
            val item = HeldLease.decode(store.secret(LEFTOVER))?.takeIf { it.id == expected.id } ?: return
            val device = enroller.token ?: run { store.commitSecret(LEFTOVER, null); return }
            Triple(item, device, store.get(LEFTOVER_STEPS)?.toIntOrNull() ?: 0)
        }
        val end = held.outcome(steps, BuildConfig.VERSION_NAME, lastExit)
        release(held.id, held.token, token, JSONObject().put("run_end", end).toString())
    }

    // ---- Optimize with AI: a job on the gateway (iOS Trial.optimize), off until the gateway turns it on

    suspend fun optimizeOn(): Boolean {
        val h = deviceHeaders() ?: return false
        val r = runCatching { http.send("GET", "/trial/optimize", h, null) }.getOrNull() ?: return false
        return r.status == 200 && runCatching { JSONObject(r.body).optBoolean("on") }.getOrDefault(false)
    }

    /** Submits and polls as the server says (retry_after_ms, at least 1 s; 3 s without one) until done or failed. */
    suspend fun optimize(system: String, input: String): String {
        val h = deviceHeaders() ?: throw unavailable()
        fun check(r: Reply): JSONObject { if (r.status !in 200..299) throw TrialWire.refusal(r.status, r.body); return JSONObject(r.body) }
        val net = { e: IOException -> ApiError(0, "offline", "network", e.message.orEmpty()) }
        val id = try {
            check(http.send("POST", "/trial/optimize", h + ("Content-Type" to "application/json"),
                JSONObject().put("system", system).put("input", input).toString())).getString("id")
        } catch (e: IOException) { throw net(e) }
        while (true) {
            val j = try { check(http.send("GET", "/trial/optimize/$id", h, null)) } catch (e: IOException) { throw net(e) }
            when (j.optString("status")) {
                "done" -> return j.optString("text").ifEmpty { throw unavailable() }
                "failed" -> throw unavailable()
                else -> delay(j.optLong("retry_after_ms", 3000).coerceAtLeast(1000))
            }
        }
    }

    private fun unavailable() = ApiError(0, TrialWire.KIND, TrialWire.UNAVAILABLE)

    companion object {
        private const val TAG = "Manina"
        private const val LEFTOVER = "trial_held_lease"
        private const val LEFTOVER_STEPS = "trial_held_steps"
    }
}

/** HttpURLConnection to [TrialWire.ORIGIN]: 10 s to connect, 20 s to read (iOS's 10 / 20). */
object UrlHttp : Http {
    override suspend fun send(method: String, path: String, headers: Map<String, String>, body: String?): Reply = withContext(Dispatchers.IO) {
        val conn = URL(TrialWire.ORIGIN + path).openConnection() as HttpURLConnection
        try {
            conn.requestMethod = method
            conn.connectTimeout = 10_000
            conn.readTimeout = 20_000
            conn.setRequestProperty("User-Agent", "manina-android/${BuildConfig.VERSION_NAME}")
            headers.forEach { (k, v) -> conn.setRequestProperty(k, v) }
            if (body != null) {
                conn.doOutput = true
                conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            }
            val code = conn.responseCode
            val text = (if (code >= 400) conn.errorStream else conn.inputStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
            Reply(code, text)
        } finally {
            conn.disconnect()
        }
    }
}
