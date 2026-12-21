// Reading plan lines: the app a step opens, the text it types. A port of the CLI's internal/act/steps.go.
package ai.manina.agent.act

/** Android apps by package, for OPEN: the name the planner gives ("微信", "Settings") to the package. */
val KNOWN_APPS: List<List<String>> = listOf(
    listOf("com.android.settings", "设置", "Settings"),
    listOf("com.tencent.mm", "微信", "WeChat"),
    listOf("com.tencent.mobileqq", "QQ"),
    listOf("com.eg.android.AlipayGphone", "支付宝", "Alipay"),
    listOf("com.taobao.taobao", "淘宝", "Taobao"),
    listOf("com.ss.android.ugc.aweme", "抖音", "Douyin"),
    listOf("com.xingin.xhs", "小红书", "RED", "Xiaohongshu"),
    listOf("com.sankuai.meituan", "美团", "Meituan"),
    listOf("me.ele", "饿了么"),
    listOf("com.autonavi.minimap", "高德地图", "高德", "Amap"),
    listOf("com.baidu.BaiduMap", "百度地图"),
    listOf("com.baidu.searchbox", "百度"),
    listOf("tv.danmaku.bili", "哔哩哔哩", "B站", "bilibili"),
    listOf("com.sina.weibo", "微博", "Weibo"),
    listOf("com.jingdong.app.mall", "京东", "JD"),
    listOf("com.xunmeng.pinduoduo", "拼多多"),
    listOf("com.ximalaya.ting.android", "喜马拉雅"),
    listOf("com.netease.cloudmusic", "网易云音乐"),
    listOf("com.tencent.qqmusic", "QQ音乐"),
    listOf("com.android.chrome", "Chrome", "谷歌浏览器"),
    listOf("com.android.browser", "浏览器", "Browser"),
    listOf("com.miui.calculator", "计算器", "Calculator"),
    listOf("com.android.deskclock", "时钟", "Clock"),
    listOf("com.miui.notes", "便签", "Notes"),
    listOf("com.miui.weather2", "天气", "Weather"),
    // "Photos" too: a plan names the gallery the way an iPhone does ("Open Photos").
    listOf("com.miui.gallery", "相册", "Gallery", "Photos"),
    listOf("com.android.gallery3d", "图库", "相册", "Gallery", "Photos"),
    listOf("com.sec.android.gallery3d", "相册", "Gallery", "Photos"),
    listOf("com.coloros.gallery3d", "相册", "Gallery", "Photos"),
    listOf("com.vivo.gallery", "相册", "Gallery", "Photos"),
    listOf("com.huawei.photos", "图库", "Gallery", "Photos"),
    listOf("com.android.camera", "相机", "Camera"),
    listOf("com.android.contacts", "电话", "联系人", "Phone", "Contacts"),
    listOf("com.android.mms", "短信", "Messages"),
    listOf("com.android.fileexplorer", "文件管理", "Files"),
    listOf("com.xiaomi.smarthome", "米家", "Mi Home"),
    listOf("com.xiaomi.shop", "小米商城"),
    listOf("com.duokan.reader", "多看阅读", "多看"),
    listOf("com.google.android.youtube", "YouTube"),
    listOf("com.google.android.apps.maps", "Google Maps", "谷歌地图"),
    listOf("com.google.android.gm", "Gmail"),
)

private val OPEN_PREFIX = Regex("""(?i)^(?:(?:打开|打開|启动|啟動|開啟)\s*|(?:open|launch)\s+)""")
private val variants = mapOf(
    '啟' to '启',
    '圖' to '图',
    '應' to '应',
    '時' to '时',
    '曆' to '历',
    '書' to '书',
    '樂' to '乐',
    '機' to '机',
    '檔' to '档',
    '氣' to '气',
    '絡' to '络',
    '網' to '网',
    '聯' to '联',
    '視' to '视',
    '計' to '计',
    '訊' to '讯',
    '設' to '设',
    '郵' to '邮',
    '錄' to '录',
    '鐘' to '钟',
    '開' to '开',
    '頁' to '页',
    '頻' to '频',
    '鬧' to '闹',
)

private val QUOTES = Regex("""[「」"“”'‘’\s]""")

fun cleanAppName(name: String): String = QUOTES.replace(OPEN_PREFIX.replace(name.trim(), ""), "").lowercase()

/** The packages that may be the app with this name, best first (from the known table). */
fun appPackages(name: String): List<String> = knownPackages(name).let { it.first + it.second }

/** Known packages named exactly [name], and those whose names only overlap it. */
private fun knownPackages(name: String): Pair<List<String>, List<String>> {
    val wanted = cleanAppName(name)
    if (wanted.isEmpty()) return emptyList<String>() to emptyList()
    val exact = mutableListOf<String>()
    val partial = mutableListOf<String>()
    for (row in KNOWN_APPS) {
        val pkg = row[0]
        var hit = pkg.lowercase() == wanted
        var near = false
        for (n in row.drop(1)) {
            val form = cleanAppName(n)
            hit = hit || form == wanted
            near = near || (form.codePointCount(0, form.length) > 1 && (wanted.contains(form) || form.contains(wanted)))
        }
        if (hit) exact += pkg else if (near) partial += pkg
    }
    return exact to partial
}

/**
 * Preserve literal names first. A leading English article is optional only for a unique exact match.
 */
fun matchInstalled(name: String, installed: Map<String, String>): String? {
    val raw = name.trim().trim('「', '」', '"', '“', '”')
    if (raw.isBlank()) return null
    fun exact(text: String): List<String> {
        val packages = installed.keys.filter { it.equals(text, ignoreCase = true) }
        if (packages.isNotEmpty()) return packages
        val labels = installed.filterValues { it.trim().equals(text, ignoreCase = true) }.keys
        if (labels.isNotEmpty()) return labels.toList()
        fun keyOf(value: String) = cleanAppName(value).map { variants[it] ?: it }.joinToString("")
        val key = keyOf(text)
        return (installed.filterValues { keyOf(it) == key }.keys +
            knownPackages(key).first.filter { it in installed }).toList()
    }
    val direct = exact(raw)
    if (direct.isNotEmpty()) return direct.singleOrNull()
    val subject = OPEN_PREFIX.replaceFirst(raw, "")
    val stripped = Regex("""(?i)^(?:the|an|a)\s+""").replaceFirst(subject, "")
    if (stripped != subject) return exact(stripped).singleOrNull()
    return null
}

/**
 * The installed app a text names ("Open the Clock app and ..."): the longest label found in it as a word, at
 * least 3 characters (CJK: 2), or "".
 */
fun appInText(text: String, installed: Map<String, String>): String {
    val t = text.lowercase()
    return installed.values.map { it.trim() }.filter { label ->
        val l = label.lowercase()
        val cjk = l.any(::isCjk)
        if (l.length < (if (cjk) 2 else 3)) return@filter false
        if (cjk) t.contains(l) else Regex("""(?<![\p{L}\p{N}])${Regex.escape(l)}(?![\p{L}\p{N}])""").containsMatchIn(t)
    }.maxByOrNull { it.length }.orEmpty()
}

/** Kana, CJK ideographs, Hangul: labels written without spaces between words (Character.UnicodeScript needs API 24). */
private fun isCjk(c: Char) = c in '\u3040'..'\u30ff' || c in '\u3400'..'\u9fff' || c in '\uac00'..'\ud7af' || c in '\uf900'..'\ufaff'

private val OPEN_STEP = Regex("""(?i)^(?:\d+\.\s*)?(?:打开|打開|启动|啟動|開啟|open|launch)\s*(?:the\s+)?[「"“]?(.+?)[」"”]?(?:\s+app)?[.!。]?$""")
private val QUOTED_TEXT = Regex("""(?i)(?:输入|輸入|键入|鍵入|写上|寫上|type|enter)\s*[「"“'](.+?)[」"”']""")
private val LEADING_TEXT = Regex("""(?i)^(?:输入|輸入|键入|鍵入|写上|寫上|type|enter)[:：]?\s*(\S.*)$""")
private val STEP_NUMBER = Regex("""^\d+\.\s*""")

/** The app a step like "打开设置" / "Open Settings" names, when it is one we know (or [isInstalled]); else "". */
fun appFromStep(step: String, isInstalled: (String) -> Boolean = { false }): String {
    val m = OPEN_STEP.find(step.trim()) ?: return ""
    // "打开X，进入Y" / "Open X, then ...": the app is the part before the first comma or full stop
    val whole = m.groupValues[1].trim()
    return listOf(STEP_REST.split(whole, 2)[0].trim().trimEnd('」', '"', '”'), whole).distinct().firstOrNull {
        it.isNotEmpty() && (knownPackages(it).first.isNotEmpty() || isInstalled(it))
    }.orEmpty()
}

internal fun openSubject(step: String) = OPEN_STEP.find(step.trim())?.groupValues?.get(1)
    ?.let { STEP_REST.split(it, 2)[0].trim().trimEnd('」', '"', '”') }.orEmpty()

private val STEP_REST = Regex("""[，,。；;]""")

/** The text a step like 输入"你好" / Type "hello" quotes; unquoted only at the start. */
fun textFromStep(step: String): String {
    val text = STEP_NUMBER.replace(step.trim(), "")
    QUOTED_TEXT.find(text)?.let { return it.groupValues[1] }
    LEADING_TEXT.find(text)?.let { return it.groupValues[1].trim() }
    return ""
}

