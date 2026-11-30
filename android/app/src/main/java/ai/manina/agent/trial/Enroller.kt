// Anonymous enrollment of this install on the free line (iOS Trial.enrolledToken, with Play Integrity in place of App
// Attest): challenge -> Integrity token on the challenge -> register with a candidate token saved first. The device
// token it ends with is what /trial/status, /trial/leases, /v1/chat/completions, /trial/guides … take.
package ai.manina.agent.trial

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import java.io.IOException

/** One gateway answer. */
data class Reply(val status: Int, val body: String)

/** The gateway's HTTP: an IOException when no answer came back. */
fun interface Http {
    suspend fun send(method: String, path: String, headers: Map<String, String>, body: String?): Reply
}

/** Plain values and secrets (SecureStore in the app, maps in tests). */
class Kv(
    val get: (String) -> String?,
    val put: (String, String?) -> Unit,
    val secret: (String) -> String?,
    val putSecret: (String, String?) -> Unit,
)

/** Where enrollment stands; only [Enrolled] uses the gateway, every other answer keeps the Playground path. */
sealed class Enrollment {
    data class Enrolled(val token: String) : Enrollment()
    /** No attestor (oss flavor) or this phone can't attest (no Play Store / Play services). */
    data object Unsupported : Enrollment()
    /** Android enrollment is switched off on the gateway (503 busy/enrollment_off); asked again after [Enroller.OFF_RECHECK_MS]. */
    data object Off : Enrollment()
    /** Not now (Google gave no verdict, the network, the gateway busy): asked again at the next launch, Home or run. */
    data object Later : Enrollment()
    /** The gateway refused twice with a fresh challenge and token (401). */
    data object Refused : Enrollment()

    val usesGateway: Boolean get() = this is Enrolled
}

class Enroller(
    private val http: Http,
    private val attestor: Attestor?,
    private val kv: Kv,
    private val deviceModel: String?,
    private val random: (Int) -> ByteArray,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val lock = Mutex()
    /** A proof the gateway couldn't check yet (integrity_unavailable): resent while its challenge lives. Memory only. */
    private var pending: Proof? = null
    private var retryAt = 0L
    private var unsupported = false

    private class Proof(val challengeId: String, val attestation: String, val expiresAt: Long)

    val deviceId: String get() = kv.get(DEVICE_ID)?.takeIf { UUID_RE.matches(it) }
        ?: java.util.UUID.randomUUID().toString().lowercase().also { kv.put(DEVICE_ID, it) }

    /** 32 random bytes made once per install (not per attempt as App Attest's keys). */
    private val keyId: String get() = kv.get(KEY_ID) ?: TrialWire.keyId(random(32)).also { kv.put(KEY_ID, it) }

    val token: String? get() = kv.secret(TOKEN)?.ifEmpty { null }

    /** The last answer that wasn't a yes (an enrollment call's HTTP status and body, or Integrity's error), for diagnosis. */
    @Volatile var lastRefusal: String? = null
        private set

    /** Switched off on the gateway (enrollment_off before, platform_off after enrolling) and not rechecked yet. */
    val off: Boolean get() = now() < (kv.get(OFF_UNTIL)?.toLongOrNull() ?: 0L)

    /** The server no longer knows the token (401): forgotten, the next [ensure] enrolls again. */
    fun forget() { kv.putSecret(TOKEN, null) }

    /** The gateway switched Android off after this install enrolled (leases: busy/platform_off): Playground until rechecked. */
    fun switchedOff() { kv.put(OFF_UNTIL, (now() + OFF_RECHECK_MS).toString()) }

    suspend fun ensure(): Enrollment = lock.withLock {
        if (attestor == null || unsupported) return Enrollment.Unsupported
        if (off) return Enrollment.Off // before the token: platform_off holds an enrolled install off too
        token?.let { return Enrollment.Enrolled(it) }
        if (now() < retryAt) return Enrollment.Later
        try {
            enroll(attestor)
        } catch (e: IOException) {
            later()
        }
    }

    private suspend fun enroll(attestor: Attestor): Enrollment {
        var candidate = kv.secret(CANDIDATE).orEmpty()
        if (candidate.isEmpty()) {
            candidate = TrialWire.candidate(random(32))
            kv.putSecret(CANDIDATE, candidate)
            if (kv.secret(CANDIDATE) != candidate) return Enrollment.Unsupported // can't keep it: never register an unsaved token
        } else if (accepted(candidate)) return promote(candidate) // an earlier register went through, only its reply was lost
        var refusedOnce = false
        while (true) {
            val proof = pending?.takeIf { it.expiresAt > now() } ?: when (val p = prove(attestor)) {
                is Proof -> p
                is Enrollment -> return p
                else -> return later()
            }
            pending = null
            val reply = try {
                post("/trial/register", JSONObject().put("device_id", deviceId).put("key_id", keyId)
                    .put("challenge_id", proof.challengeId).put("attestation", proof.attestation).put("device_token", candidate))
            } catch (e: IOException) {
                pending = proof
                return if (accepted(candidate)) promote(candidate) else later()
            }
            when (TrialWire.enrollAnswer(reply.status, reply.body)) {
                TrialWire.EnrollAnswer.Ok -> {
                    val got = runCatching { JSONObject(reply.body).getString("device_token") }.getOrNull()
                    return if (got == candidate) promote(candidate) else later()
                }
                TrialWire.EnrollAnswer.Off -> return off()
                TrialWire.EnrollAnswer.IntegrityLater -> { pending = proof; return later() } // the challenge isn't used up
                TrialWire.EnrollAnswer.Busy -> return later()
                TrialWire.EnrollAnswer.Refused -> {
                    if (accepted(candidate)) return promote(candidate)
                    if (refusedOnce) { retryAt = now() + OFF_RECHECK_MS; return Enrollment.Refused }
                    refusedOnce = true // a new challenge and a new Integrity token, once
                }
            }
        }
    }

    /** A fresh challenge and its Integrity token: a [Proof], or the [Enrollment] to stop with. */
    private suspend fun prove(attestor: Attestor): Any {
        val reply = post("/trial/challenge", JSONObject().put("device_id", deviceId).put("key_id", keyId))
        when (TrialWire.enrollAnswer(reply.status, reply.body)) {
            TrialWire.EnrollAnswer.Ok -> Unit
            TrialWire.EnrollAnswer.Off -> return off()
            TrialWire.EnrollAnswer.Refused -> { retryAt = now() + OFF_RECHECK_MS; return Enrollment.Refused }
            else -> return later()
        }
        val j = runCatching { JSONObject(reply.body) }.getOrNull() ?: return later()
        val nonce = TrialWire.nonce(j.optString("challenge")) ?: return later()
        val id = j.optString("challenge_id").ifEmpty { return later() }
        val asked = now()
        val attestation = try {
            attestor.token(nonce)
        } catch (e: AttestFailed) {
            lastRefusal = e.message
            if (!e.transient) { unsupported = true; return Enrollment.Unsupported }
            return later()
        }
        return Proof(id, attestation, asked + CHALLENGE_MS)
    }

    private suspend fun post(path: String, body: JSONObject): Reply {
        val headers = mutableMapOf("X-Device-Platform" to TrialWire.PLATFORM, "Content-Type" to "application/json")
        deviceModel?.let { headers["X-Device-Model"] = it }
        return http.send("POST", path, headers, body.toString()).also {
            if (it.status !in 200..299) lastRefusal = "$path: HTTP ${it.status} ${it.body.take(300)}"
        }
    }

    /** HTTP 200 on /trial/status with the candidate proves it was enrolled (API.md lost-response recovery). */
    private suspend fun accepted(candidate: String): Boolean = try {
        http.send("GET", "/trial/status", mapOf("Authorization" to "Bearer $candidate", "X-Device-ID" to deviceId), null).status == 200
    } catch (e: IOException) { false }

    private fun promote(candidate: String): Enrollment {
        kv.putSecret(TOKEN, candidate)
        kv.putSecret(CANDIDATE, null)
        pending = null
        return Enrollment.Enrolled(candidate)
    }

    private fun off(): Enrollment { kv.put(OFF_UNTIL, (now() + OFF_RECHECK_MS).toString()); return Enrollment.Off }

    private fun later(): Enrollment { retryAt = now() + RETRY_GAP_MS; return Enrollment.Later }

    companion object {
        /** After enrollment_off / platform_off / a refusal: asked again at most once an hour (launch, Home, run start). */
        const val OFF_RECHECK_MS = 60 * 60_000L
        /** After a not-now answer: the next try no sooner than 30 s later (the gateway allows 12 attempts an hour per IP). */
        const val RETRY_GAP_MS = 30_000L
        /** A challenge lives 120 s on the gateway; a kept proof is resent 10 s short of that. */
        const val CHALLENGE_MS = 110_000L

        const val DEVICE_ID = "trial_device_id"
        const val KEY_ID = "trial_key_id"
        const val OFF_UNTIL = "trial_off_until"
        const val TOKEN = "trial_device_token"
        const val CANDIDATE = "trial_pending_token"
        private val UUID_RE = Regex("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$")
    }
}
