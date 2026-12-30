package ai.manina.agent.dealradar

import ai.manina.agent.App
import ai.manina.agent.board.BoardLink
import ai.manina.agent.service.TaskBus
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

/** Pure mapping helpers kept separate so they are unit-testable without Android framework calls. */
object DealRadarBridgeRules {
    data class PushItem(val id: String, val leadId: String, val shortCode: String, val title: String, val body: String, val score: Double?, val status: String)

    fun parsePushes(data: JSONObject): List<PushItem> {
        val arr = data.optJSONArray("pushes") ?: return emptyList()
        return buildList {
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val id = o.optString("id"); if (id.isBlank()) continue
                val code = if (o.isNull("shortCode")) "" else o.optString("shortCode")
                val body = if (o.isNull("body")) "" else o.optString("body")
                add(PushItem(id, o.optString("leadId"), code, o.optString("title"),
                    body, if (o.isNull("score")) null else o.optDouble("score"), o.optString("status")))
            }
        }
    }

    /** Only unacknowledged, unexpired pending pushes that are new to this phone get alerted. */
    fun newPending(current: List<PushItem>, seenIds: Set<String>, nowIso: String): List<PushItem> =
        current.filter { it.status == "pending" && it.id !in seenIds }

    fun sourceUrlOf(leads: JSONArray?, leadId: String): String? {
        if (leads == null) return null
        for (i in 0 until leads.length()) {
            val o = leads.optJSONObject(i) ?: continue
            if (o.optString("id") == leadId) {
                val u = o.optString("sourceUrl")
                if (u.startsWith("http")) return u
            }
        }
        return null
    }

    fun boardMoodFor(score: Double?): String = when {
        score == null -> "idle"
        score >= 85 -> "wink"
        score >= 70 -> "listening"
        else -> "idle"
    }

    /** Short OLED text (<= 80 bytes) for StopWatch boards; safe no-op for boards without `ui`. */
    fun oledLine(item: PushItem): String {
        val code = item.shortCode.ifBlank { "#" + item.id.takeLast(4) }
        val score = item.score?.let { " ${it.toInt()}分" } ?: ""
        val raw = "$code$score ${item.title}"
        val sb = StringBuilder()
        var n = 0
        for (ch in raw) {
            val w = ch.toString().toByteArray(Charsets.UTF_8).size
            if (n + w > 76) break
            n += w
            sb.append(ch)
        }
        return sb.toString()
    }

    /** Map an idle ESP32 button verb to a push ack; never steal buttons while a Manina task is active. */
    fun shouldAckWithButton(verb: String, autoAck: Boolean, hasActiveTaskRun: Boolean): String? {
        if (!autoAck || hasActiveTaskRun) return null
        return when (verb) {
            "continue", "unpause", "voice go" -> "acknowledged"
            "skip", "home", "pause" -> "dismissed"
            else -> null
        }
    }
}

/**
 * Connector singleton: bridges NocoCRM DealRadar <-> Android notifications / share sheet / BLE board buttons.
 * It never logs or persists the raw token outside SecureStore, and pauses OLED/button capture during Manina tasks.
 */
class DealRadarBridge(private val context: Context) {
    private val app = context.applicationContext as App
    private val config = DealRadarConfig(context)
    private val api = DealRadarApi(context, config)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val main = Handler(Looper.getMainLooper())
    private var workerJob: Job? = null
    private var buttonJob: Job? = null
    private val seenAlerted = LinkedHashSet<String>()
    private var activePushIds: List<String> = emptyList()

    @Volatile var statusLine: String = config.lastNote
        private set
    val listeners = java.util.concurrent.CopyOnWriteArrayList<() -> Unit>()
    private fun notifyChange(note: String? = null) {
        if (note != null) { statusLine = note; config.lastNote = note }
        main.post { listeners.forEach { it() } }
    }

    fun start() {
        if (!config.enabled || !config.configured) return
        if (workerJob?.isActive == true) return
        ensureChannels()
        workerJob = scope.launch {
            while (isActive) {
                runCatching { syncOnce() }.onFailure { notifyChange("连接失败：" + (it.message ?: "网络异常")) }
                var tick = 0
                while (tick < 20 && isActive) {
                    delay(1_000)
                    tick++
                    if (tick % 10 == 0) keepOledAwake()
                }
            }
        }
        buttonJob = scope.launch {
            app.board.buttonEvents.collect { verb ->
                val running = TaskBus.run.value?.status == "running" || TaskBus.paused.value
                val action = DealRadarBridgeRules.shouldAckWithButton(verb, config.autoAckByButton, running) ?: return@collect
                val id = activePushIds.firstOrNull() ?: return@collect
                runCatching {
                    api.ackPush(id, action, "ESP32 按键 $verb")
                    activePushIds = activePushIds.filter { it != id }
                    if (activePushIds.isEmpty()) { lastOledItem = null; runCatching { app.board.send("ui off") } }
                    notifyChange("ESP32 已回传${if (action == "acknowledged") "确认" else "忽略"}：$verb")
                }
            }
        }
    }

    fun stop() {
        workerJob?.cancel(); workerJob = null
        buttonJob?.cancel(); buttonJob = null
        scope.launch { runCatching { app.board.send("ui off") } }
    }

    fun restart() { stop(); start() }

    suspend fun testNow(): String {
        val data = api.testConnection()
        val pushes = DealRadarBridgeRules.parsePushes(data)
        notifyChange("连接成功，收到 ${pushes.size} 条推送样例")
        return statusLine
    }

    private suspend fun syncOnce() {
        val since = config.lastSyncAt.ifBlank { null }
        val data = api.snapshot(since)
        val nowIso = data.optString("serverTime").ifBlank { config.lastSyncAt }
        val pending = DealRadarBridgeRules.parsePushes(data).filter { it.status == "pending" }
        activePushIds = pending.map { it.id }

        val fresh = DealRadarBridgeRules.newPending(pending, seenAlerted, nowIso).take(3)
        for (item in fresh) {
            seenAlerted.add(item.id)
            if (seenAlerted.size > 300) seenAlerted.remove(seenAlerted.first())
            notifyDealPush(item, data.optJSONArray("leads"))
            pushOledIfSupported(item)
        }
        val ble = when (app.board.state.value) {
            BoardLink.State.Ready -> "ready"
            BoardLink.State.Connecting -> "pairing"
            BoardLink.State.Off -> "disconnected"
        }
        runCatching { api.heartbeat(ble, app.store.get("board"), app.store.get("board_name")) }
        if (nowIso.isNotBlank()) config.lastSyncAt = nowIso
        notifyChange("已同步 · 待处理推送 ${pending.size} 条 · ESP32 $ble")
    }

    private var lastOledItem: DealRadarBridgeRules.PushItem? = null

    @SuppressLint("MissingPermission")
    private suspend fun keepOledAwake() {
        val item = lastOledItem ?: return
        if (TaskBus.run.value?.status == "running") return
        pushOledIfSupported(item)
    }

    @SuppressLint("MissingPermission")
    private suspend fun pushOledIfSupported(item: DealRadarBridgeRules.PushItem) {
        if (!app.board.connected || TaskBus.run.value?.status == "running") return
        runCatching {
            val st = app.board.status.value
            if (st != null && st.contains("\"ui\":1")) {
                lastOledItem = item
                val line = JSONObject()
                    .put("m", DealRadarBridgeRules.boardMoodFor(item.score))
                    .put("p", "standby")
                    .put("t", DealRadarBridgeRules.oledLine(item))
                    .put("z", System.currentTimeMillis() / 1000 + java.util.TimeZone.getDefault().getOffset(System.currentTimeMillis()) / 1000)
                app.board.send("ui $line")
            }
        }
    }

    private fun ensureChannels() {
        if (Build.VERSION.SDK_INT < 26) return
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        nm.createNotificationChannel(NotificationChannel(CHANNEL_PUSH, "DealRadar 货源雷达提醒", NotificationManager.IMPORTANCE_HIGH))
        nm.createNotificationChannel(NotificationChannel(CHANNEL_STATUS, "DealRadar 连接器状态", NotificationManager.IMPORTANCE_LOW))
    }

    private fun notifyDealPush(item: DealRadarBridgeRules.PushItem, leads: JSONArray?) {
        ensureChannels()
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        val url = DealRadarBridgeRules.sourceUrlOf(leads, item.leadId)
        val openIntent: Intent = if (url != null) Intent(Intent.ACTION_VIEW, Uri.parse(url)) else Intent().apply {
            component = android.content.ComponentName(context, "ai.manina.agent.dealradar.DealRadarShareActivity")
            action = Intent.ACTION_VIEW; data = Uri.parse("dealradar://lead/${item.id}")
        }
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val pi = PendingIntent.getActivity(context, item.id.hashCode(), openIntent, flags)
        val b = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(context, CHANNEL_PUSH) else @Suppress("DEPRECATION") Notification.Builder(context)
        val score = item.score?.let { " · ${it.toInt()}分" }.orEmpty()
        @Suppress("DEPRECATION")
        b.setSmallIcon(ai.manina.agent.R.drawable.ic_notification)
            .setContentTitle("捡漏提醒${item.shortCode.let { if (it.isNotBlank()) " [$it]" else "" }}$score")
            .setContentText(item.title)
            .setStyle(Notification.BigTextStyle().bigText(if (item.body.isNotBlank()) "${item.title}\n${item.body}" else item.title))
            .setContentIntent(pi).setAutoCancel(true)
        if (Build.VERSION.SDK_INT < 26) @Suppress("DEPRECATION") b.setPriority(Notification.PRIORITY_HIGH)
        runCatching { nm.notify(item.id.hashCode() and 0xffff, b.build()) }
    }

    private val appContext get() = context

    fun shareText(text: String, onResult: (String) -> Unit) {
        scope.launch {
            try {
                val link = Regex("https?://[^\\s\\n，。]+").find(text)?.value
                api.importShare(text, link)
                main.post { onResult("已上传到货源雷达，后台解析中") }
            } catch (e: Exception) {
                main.post { onResult("上传失败：" + (e.message ?: "网络异常")) }
            }
        }
    }

    fun shareImages(uris: List<Uri>, onResult: (String) -> Unit) {
        scope.launch {
            try {
                api.uploadRecycleScreenshots(uris)
                main.post { onResult("已上传 ${uris.size} 张海峡报价截图，触发 OCR 识别") }
            } catch (e: Exception) {
                main.post { onResult("截图上传失败：" + (e.message ?: "网络异常")) }
            }
        }
    }

    private companion object {
        const val CHANNEL_PUSH = "dealradar_pushes"
        const val CHANNEL_STATUS = "dealradar_bridge"
    }
}
