// Proof that this is the Play-signed app on a genuine phone: a classic Play Integrity token. Only the play flavor
// has one (src/play/.../Attestors.kt); the oss flavor has none (no Google Play services), so it keeps the
// Playground path (sign-in) for Manina AI Free.
package ai.manina.agent.trial

fun interface Attestor {
    /** A classic Integrity token for [nonce] (base64url, no padding). Throws [AttestFailed]. */
    suspend fun token(nonce: String): String
}

/** [transient]: worth asking again later (network, Google busy); else this phone can't attest (no Play Store …). */
class AttestFailed(val transient: Boolean, val code: Int = 0) : Exception("integrity ${if (transient) "transient" else "unsupported"} ($code)")
