package ai.manina.agent.dealradar

import ai.manina.agent.ui.BottomSpace
import ai.manina.agent.ui.ListRow
import ai.manina.agent.ui.Section
import ai.manina.agent.ui.SubPage
import ai.manina.agent.ui.TintedButton
import ai.manina.agent.ui.ToggleRow
import ai.manina.agent.ui.Type
import ai.manina.agent.ui.ValueRow
import ai.manina.agent.ui.fieldColors
import ai.manina.agent.ui.p
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.OutlinedTextField
import androidx.compose.foundation.layout.Row
import androidx.compose.ui.Alignment
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

@Composable
fun DealRadarSettingsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val appContext = context.applicationContext
    val config = remember { DealRadarConfig(appContext) }
    val bridge = remember { (appContext as ai.manina.agent.App).dealRadarBridge }
    val scope = rememberCoroutineScope()

    var baseUrl by remember { mutableStateOf(config.baseUrl) }
    var tokenInput by remember { mutableStateOf("") }
    var hasToken by remember { mutableStateOf(!config.token.isNullOrBlank()) }
    var enabled by remember { mutableStateOf(config.enabled) }
    var autoAck by remember { mutableStateOf(config.autoAckByButton) }
    var note by remember { mutableStateOf(bridge.statusLine.ifBlank { "尚未连接" }) }
    var busy by remember { mutableStateOf(false) }

    DisposableEffect(Unit) {
        val listener: () -> Unit = { mainHandlerPost { note = bridge.statusLine } }
        bridge.listeners.add(listener)
        onDispose { bridge.listeners.remove(listener) }
    }

    SubPage(title = "DealRadar 货源雷达连接器", onBack = onBack) {
        Section(
            header = "连接 NocoCRM",
            footer = "在 NocoCRM「货源雷达 → 设备与终端」绑定生成 drc_ Token。Token 用 Android Keystore 加密保存，仅有雷达操作权限。局域网 HTTP（如 http://192.168.x.x:13001）需在 network_security_config.xml 添加对应精确 IP 的 domain-config；公网请用 HTTPS。"
        ) {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                OutlinedTextField(
                    value = baseUrl,
                    onValueChange = { baseUrl = it; config.baseUrl = it },
                    label = { Text("NocoCRM 地址（推荐 https，如 https://crm.example.com）") },
                    singleLine = true,
                    colors = fieldColors(),
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = tokenInput,
                    onValueChange = { tokenInput = it },
                    label = { Text(if (hasToken) "已保存 Token（粘贴新 Token 可替换）" else "粘贴 drc_ 开头的设备 Token") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    colors = fieldColors(),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            ValueRow("Token 状态", if (hasToken) "已配置" else "未配置", first = true)
            ValueRow("最近状态", note)
            Column(Modifier.padding(16.dp)) {
                TintedButton(
                    text = if (busy) "正在测试…" else "保存 Token 并测试连接",
                    icon = null,
                    enabled = !busy && (baseUrl.startsWith("https://") || baseUrl.startsWith("http://")),
                    onClick = {
                        if (tokenInput.isNotBlank()) { config.token = tokenInput.trim(); tokenInput = ""; hasToken = true }
                        config.baseUrl = baseUrl
                        if (enabled) { config.enabled = false; enabled = false; DealRadarService.stop(appContext); bridge.stop() }
                        busy = true
                        scope.launch {
                            try { note = bridge.testNow() } catch (e: Exception) { note = "连接失败：" + (e.message ?: "网络异常") }
                            busy = false
                        }
                    },
                )
            }
        }

        Section(header = "移动终端能力", footer = "开启后每 20 秒拉取一次高分推送并发送系统通知；若连接的是带圆屏的 StopWatch 板（status 含 ui:1），高分提醒同步显示到 OLED；普通 ESP32-S3 板以手机通知与按键回执为主。") {
            ToggleRow("启用后台同步与通知", null, p.accent, enabled, { on ->
                enabled = on; config.enabled = on
                if (on) { bridge.start(); DealRadarService.start(appContext) }
                else { bridge.stop(); DealRadarService.stop(appContext) }
            }, first = true)
            ToggleRow("空闲时用 ESP32 按键确认/忽略推送", null, p.accent, autoAck, { on ->
                autoAck = on; config.autoAckByButton = on
            })
            ListRow(onClick = {
                config.clearToken(); hasToken = false; enabled = false
                bridge.stop(); DealRadarService.stop(appContext)
                note = "已删除本机 Token（服务器端请同步吊销）"
            }) {
                Text("删除本机 Token（解绑）", style = Type.body, color = p.stop, modifier = Modifier.padding(start = 16.dp).weight(1f))
            }
        }

        Section(header = "系统分享入口", footer = "在闲鱼商品页点「分享 → DealRadar」直接导入线索；在相册或微信里选中海峡回收报价截图点「分享 → DealRadar」自动创建当日批次、上传原图并触发 OCR。") {
            ValueRow("闲鱼/网页链接或文字", "分享 → DealRadar", first = true)
            ValueRow("海峡回收报价截图", "相册多选分享（触发 OCR）")
        }
        BottomSpace()
    }
}

private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())
private fun mainHandlerPost(block: () -> Unit) { mainHandler.post(block) }
