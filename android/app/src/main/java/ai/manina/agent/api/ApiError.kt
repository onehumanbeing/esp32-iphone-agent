// A refused Manina call, with what the person can do about it. Same kinds as the CLI's api.Error, plus "content".
package ai.manina.agent.api

import org.json.JSONObject

class ApiError(val status: Int, val kind: String, val code: String = "", val detail: String = "") :
    Exception("$kind ($status${if (code.isNotEmpty()) " $code" else ""})") {

    companion object {
        /** Kinds: signin, topup, billing, limit, soon, input, content, unavailable. */
        fun from(status: Int, body: String): ApiError {
            val err = runCatching { JSONObject(body).optJSONObject("error") }.getOrNull()
            val code = err?.optString("code").orEmpty()
            val message = err?.optString("message").orEmpty()
            val kind = when {
                CONTENT.containsMatchIn(code) -> "content"
                // the paid line can't charge this account (not "busy": waiting doesn't help)
                code.contains("billing_unavailable") -> "billing"
                status == 401 || status == 410 -> "signin" // 410: the account was deleted
                status == 402 -> "topup"
                status == 429 || status == 409 -> "limit"
                status == 404 -> "soon"
                status == 400 || status == 413 -> "input"
                else -> "unavailable"
            }
            return ApiError(status, kind, code, message)
        }

        private val CONTENT = Regex("content|filter|safety|moderation|policy")
    }
}
