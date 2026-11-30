// The play build's attestor: a classic Play Integrity token (gateway play_integrity.py decodes it with Google). The
// oss build's twin returns none (src/oss/.../Attestors.kt).
package ai.manina.agent.trial

import android.content.Context
import com.google.android.play.core.integrity.IntegrityManagerFactory
import com.google.android.play.core.integrity.IntegrityServiceException
import com.google.android.play.core.integrity.IntegrityTokenRequest
import com.google.android.play.core.integrity.model.IntegrityErrorCode
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

object Attestors {
    /** The Google Cloud project number Play links for Integrity. */
    const val CLOUD_PROJECT_NUMBER = 212575693913L

    fun create(context: Context): Attestor = PlayIntegrity(context.applicationContext)
}

private class PlayIntegrity(private val context: Context) : Attestor {
    override suspend fun token(nonce: String): String = suspendCancellableCoroutine { cont ->
        val request = IntegrityTokenRequest.builder().setNonce(nonce).setCloudProjectNumber(Attestors.CLOUD_PROJECT_NUMBER).build()
        val task = try {
            IntegrityManagerFactory.create(context).requestIntegrityToken(request)
        } catch (e: Exception) {
            cont.resumeWithException(AttestFailed(transient = false)); return@suspendCancellableCoroutine
        }
        task.addOnSuccessListener { cont.resume(it.token()) }
        task.addOnFailureListener { e ->
            val code = (e as? IntegrityServiceException)?.errorCode ?: IntegrityErrorCode.INTERNAL_ERROR
            cont.resumeWithException(AttestFailed(code in TRANSIENT, code))
        }
    }

    private companion object {
        /** Worth asking again later; every other code means this phone can't attest (no Play Store, old Play services …). */
        val TRANSIENT = setOf(
            IntegrityErrorCode.NETWORK_ERROR, IntegrityErrorCode.TOO_MANY_REQUESTS, IntegrityErrorCode.GOOGLE_SERVER_UNAVAILABLE,
            IntegrityErrorCode.INTERNAL_ERROR, IntegrityErrorCode.CLIENT_TRANSIENT_ERROR, IntegrityErrorCode.CANNOT_BIND_TO_SERVICE,
        )
    }
}
