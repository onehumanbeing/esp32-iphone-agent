package ai.manina.agent.dealradar

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID

/** Thin HTTPS client for NocoCRM `/api/secondhand/companion/bridge/*` with a scoped `drc_` Bearer token. */
class DealRadarApi(private val context: Context, private val config: DealRadarConfig) {

    class BridgeException(val code: Int, message: String) : Exception(message)

    private fun open(method: String, path: String): HttpURLConnection {
        val token = config.token?.takeIf { it.startsWith("drc_") } ?: throw BridgeException(401, "未配置 drc_ 伴侣 Token")
        val conn = URL(config.apiUrl(path)).openConnection() as HttpURLConnection
        conn.requestMethod = method
        conn.connectTimeout = 15_000
        conn.readTimeout = 60_000
        conn.setRequestProperty("Authorization", "Bearer $token")
        conn.setRequestProperty("Accept", "application/json")
        return conn
    }

    private suspend fun json(method: String, path: String, body: JSONObject?): JSONObject = withContext(Dispatchers.IO) {
        val conn = open(method, path)
        try {
            if (body != null) {
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            }
            val code = conn.responseCode
            val stream = if (code >= 400) conn.errorStream else conn.inputStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            val parsed = runCatching { JSONObject(text) }.getOrElse { JSONObject().put("raw", text.take(300)) }
            if (code >= 300) {
                val msg = parsed.optJSONObject("error")?.optString("message") ?: "HTTP $code"
                throw BridgeException(code, msg)
            }
            parsed.optJSONObject("data") ?: parsed
        } finally { conn.disconnect() }
    }

    suspend fun testConnection(): JSONObject = json("GET", "/secondhand/companion/bridge/snapshot?limit=1", null)

    suspend fun snapshot(since: String?): JSONObject {
        val q = buildString {
            append("/secondhand/companion/bridge/snapshot?limit=50")
            if (!since.isNullOrBlank()) append("&since=").append(java.net.URLEncoder.encode(since, "UTF-8"))
        }
        return json("GET", q, null)
    }

    suspend fun heartbeat(esp32Status: String, bleAddress: String?, bleName: String?): JSONObject {
        val body = JSONObject()
            .put("esp32Status", esp32Status)
            .put("bleDeviceAddress", bleAddress)
            .put("bleDeviceName", bleName)
        return json("POST", "/secondhand/companion/bridge/heartbeat", body)
    }

    suspend fun ackPush(id: String, action: String, note: String? = null): JSONObject =
        json("POST", "/secondhand/companion/bridge/push-queue/${Uri.encode(id)}/ack",
            JSONObject().put("action", action).apply { if (!note.isNullOrBlank()) put("note", note.take(200)) })

    suspend fun importShare(text: String, sourceUrl: String? = null): JSONObject =
        json("POST", "/secondhand/companion/bridge/share", JSONObject()
            .put("platform", if (text.contains("xianyu") || (sourceUrl?.contains("goofish") == true)) "xianyu" else "share")
            .put("text", text.take(3900))
            .apply { sourceUrl?.let { put("sourceUrl", it.take(900)) } }
            .put("clientRequestId", UUID.randomUUID().toString()))

    suspend fun uploadRecycleScreenshots(uris: List<Uri>, quoteChannel: String = "二手回收", category: String = "苹果在保", runOcr: Boolean = true): JSONObject {
        val batch = json("POST", "/secondhand/companion/bridge/recycle-captures", JSONObject()
            .put("quoteDate", DealRadarConfig.today())
            .put("quoteChannel", quoteChannel)
            .put("category", category)
            .put("note", "来自 ESP-ANDROID DealRadar 连接器"))
        val batchId = batch.optString("id").ifBlank { throw BridgeException(500, "创建报价批次未返回 id") }
        return uploadImages(batchId, uris, runOcr)
    }

    private suspend fun uploadImages(batchId: String, uris: List<Uri>, runOcr: Boolean): JSONObject = withContext(Dispatchers.IO) {
        val conn = open("POST", "/secondhand/companion/bridge/recycle-captures/${Uri.encode(batchId)}/images" + (if (runOcr) "?ocr=1" else ""))
        val boundary = "----DealRadar" + UUID.randomUUID().toString().replace("-", "")
        try {
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
            BufferedOutputStream(conn.outputStream).use { out ->
                for (uri in uris.take(20)) {
                    val mime = context.contentResolver.getType(uri) ?: "image/jpeg"
                    val ext = when { mime.contains("png") -> ".png"; mime.contains("webp") -> ".webp"; else -> ".jpg" }
                    val bytes = context.contentResolver.openInputStream(uri)?.use { input ->
                        val cap = 20 * 1024 * 1024
                        val buf = ByteArrayOutputStream()
                        val tmp = ByteArray(64 * 1024)
                        var total = 0
                        while (true) {
                            val n = input.read(tmp); if (n < 0) break
                            total += n; if (total > cap) throw BridgeException(413, "单张截图不能超过 20MB")
                            buf.write(tmp, 0, n)
                        }
                        buf.toByteArray()
                    } ?: continue
                    out.write("--$boundary\r\nContent-Disposition: form-data; name=\"file\"; filename=\"haixia-${UUID.randomUUID().toString().take(8)}$ext\"\r\nContent-Type: $mime\r\n\r\n".toByteArray(Charsets.UTF_8))
                    out.write(bytes)
                    out.write("\r\n".toByteArray(Charsets.UTF_8))
                }
                out.write("--$boundary--\r\n".toByteArray(Charsets.UTF_8))
            }
            val code = conn.responseCode
            val text = (if (code >= 400) conn.errorStream else conn.inputStream)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            val parsed = runCatching { JSONObject(text) }.getOrElse { JSONObject() }
            if (code >= 300) throw BridgeException(code, parsed.optJSONObject("error")?.optString("message") ?: "HTTP $code")
            parsed.optJSONObject("data") ?: parsed
        } finally { conn.disconnect() }
    }
}
