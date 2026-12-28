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
    // The phone's app store: a plan says "App Store" the way an iPhone does. Makers' stores have no Android role
    // (APP_MARKET resolves to nothing on our test phone), so they are listed; Google Play only by its own names, so a
    // phone with both opens the maker's store for "App Store".
    listOf("com.xiaomi.market", "应用商店", "App Store", "应用市场", "GetApps", "Mi App Store"),
    listOf("com.huawei.appmarket", "应用市场", "App Store", "AppGallery", "华为应用市场"),
    listOf("com.heytap.market", "软件商店", "App Store", "应用商店"),
    listOf("com.oppo.market", "软件商店", "App Store", "应用商店"),
    listOf("com.bbk.appstore", "应用商店", "App Store"),
    listOf("com.sec.android.app.samsungapps", "Galaxy Store", "App Store"),
    listOf("com.android.vending", "Play Store", "Google Play", "Play 商店", "Google Play 商店"),
)

/**
 * A phone's own apps by Android role (Intent.CATEGORY_APP_*), with the names a plan gives them in common languages:
 * the role finds the phone's default app whatever its label (a calculator labelled in the phone's language, a
 * maker's own gallery), where the known table above only knows some packages.
 */
val APP_ROLES: Map<String, List<String>> = mapOf(
    "android.intent.category.APP_CALCULATOR" to listOf("Calculator", "Calculadora", "Calculatrice", "Rechner", "Calcolatrice",
        "Kalkulator", "Hesap Makinesi", "Калькулятор", "计算器", "計算機", "電卓", "계산기"),
    "android.intent.category.APP_GALLERY" to listOf("Gallery", "Photos", "Galería", "Galeria", "Fotos", "Galerie", "Foto",
        "Галерея", "相册", "图库", "ギャラリー", "갤러리"),
    "android.intent.category.APP_MESSAGING" to listOf("Messages", "Messaging", "SMS", "Mensajes", "Mensagens", "Nachrichten",
        "Messaggi", "Pesan", "Сообщения", "短信", "信息", "メッセージ", "메시지"),
    "android.intent.category.APP_CONTACTS" to listOf("Contacts", "Contactos", "Contatos", "Kontakte", "Contatti", "Kontak",
        "Контакты", "联系人", "連絡先", "연락처"),
    "android.intent.category.APP_BROWSER" to listOf("Browser", "Internet", "Navegador", "Navigateur", "浏览器", "Safari"),
    "android.intent.category.APP_EMAIL" to listOf("Email", "E-mail", "Mail", "Correo", "邮件", "电子邮件"),
    "android.intent.category.APP_MAPS" to listOf("Maps", "Mapas", "Cartes", "Karten", "Mappe", "地图"),
    "android.intent.category.APP_MUSIC" to listOf("Music", "Música", "Musique", "Musik", "Musica", "音乐"),
    "android.intent.category.APP_FILES" to listOf("Files", "My Files", "Archivos", "Arquivos", "Fichiers", "Dateien", "文件管理"),
)

/** The Android role ([APP_ROLES]) a name means, or null. */
fun appRole(name: String): String? {
    val wanted = cleanAppName(name).ifEmpty { return null }
    return APP_ROLES.entries.firstOrNull { (_, names) -> names.any { cleanAppName(it) == wanted } }?.key
}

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
 * Preserve literal names first. A leading English article is optional only for a unique exact match. [roles]: the
 * phone's default app per role (Android role to package, see [APP_ROLES]), the last way a name is found.
 */
fun matchInstalled(name: String, installed: Map<String, String>, roles: Map<String, String> = emptyMap()): String? {
    val raw = name.trim().trim('「', '」', '"', '“', '”')
    if (raw.isBlank()) return null
    fun exact(text: String): List<String> {
        val packages = installed.keys.filter { it.equals(text, ignoreCase = true) }
        if (packages.isNotEmpty()) return packages
        val labels = installed.filterValues { it.trim().equals(text, ignoreCase = true) }.keys
        if (labels.isNotEmpty()) return labels.toList()
        fun keyOf(value: String) = cleanAppName(value).map { variants[it] ?: it }.joinToString("")
        val key = keyOf(text)
        val found = (installed.filterValues { keyOf(it) == key }.keys +
            knownPackages(key).first.filter { it in installed }).toList()
        if (found.isNotEmpty()) return found
        return listOfNotNull(appRole(text)?.let { roles[it] }?.takeIf { it in installed })
    }
    val direct = exact(raw)
    if (direct.isNotEmpty()) return direct.singleOrNull()
    val subject = OPEN_PREFIX.replaceFirst(raw, "")
    val stripped = Regex("""(?i)^(?:the|an|a)\s+""").replaceFirst(subject, "")
    if (stripped != subject) exact(stripped).let { if (it.isNotEmpty()) return it.singleOrNull() }
    return withoutMaker(subject, installed)
}

/** A maker's name before an app's ("Galaxy Store", "Samsung Notes"), dropped when comparing names as a last way. */
private val MAKER = Regex("""(?i)^(?:samsung|galaxy|google|xiaomi|mi|redmi|huawei|honor|oppo|vivo|realme|oneplus|motorola|moto|sony|lg|asus|nokia)\s+""")

/** The one installed app whose label is [name] once a maker's name is dropped from either ("Notes", "Samsung Notes"). */
private fun withoutMaker(name: String, installed: Map<String, String>): String? {
    fun bare(v: String) = cleanAppName(MAKER.replaceFirst(v.trim(), ""))
    val wanted = bare(name)
    if (wanted.codePointCount(0, wanted.length) < 3) return null
    return installed.filterValues { bare(it) == wanted }.keys.singleOrNull()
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

/** What follows an app's name when a line does more than open it: "Settings and show …", "设置并查看…". */
private val MORE_THAN_OPEN = Regex("""(?i)[，,。；;:：]|\s(?:and|then|to|for|in|on|with|›|>)\s|并|然后|然後|再|查看|看看""")

/** The app a line that only opens one names ("Open Settings", "打开设置"), or null: nothing comes after the name. */
fun onlyOpens(line: String): String? {
    val name = OPEN_STEP.find(line.trim())?.groupValues?.get(1)?.trim()?.trimEnd('」', '"', '”') ?: return null
    return name.takeIf { it.isNotEmpty() && !MORE_THAN_OPEN.containsMatchIn(it) }
}

/**
 * A plan with nothing past opening an app: every line only opens one. Kept and reused, it left the next run of the task
 * with no line past the open (on our test phone two Settings tasks then swiped about until the step limit).
 */
fun planOnlyOpens(plan: String): Boolean = planLines(plan).let { lines -> lines.isNotEmpty() && lines.all { onlyOpens(it) != null } }

/** [plan] stops at opening the app while [goal] asks for more than that ("Open Pebble" as the whole task is complete). */
fun planStopsShort(plan: String, goal: String): Boolean = planOnlyOpens(plan) && !planOnlyOpens(goal)

/** The plan runs out with [opened] just opened: its last line only opens that app. */
fun planEndsWithOpen(plan: String, opened: String, key: (String) -> String = { it.lowercase() }): Boolean {
    val app = planLines(plan).lastOrNull()?.let(::onlyOpens) ?: return false
    return opened.isNotBlank() && key(app) == key(opened)
}

/** The text a step like 输入"你好" / Type "hello" quotes; unquoted only at the start. */
fun textFromStep(step: String): String {
    val text = STEP_NUMBER.replace(step.trim(), "")
    QUOTED_TEXT.find(text)?.let { return it.groupValues[1] }
    LEADING_TEXT.find(text)?.let { return it.groupValues[1].trim() }
    return ""
}

