package ai.manina.agent.act

import ai.manina.agent.data.AskMode

/**
 * The code's own check before a tap that pays or cannot be undone (iOS Agent/PayGuard.swift). The label under the
 * tap decides: 立即支付 / 提交订单 / Pay now ask in every mode but "Only what can't be undone"; 删除 / 卸载 / 同意 /
 * 挂断 ask in every mode. The person is asked; nothing is tapped until they say yes.
 */
object PayGuard {
    enum class Kind { Money, Irreversible }

    val money = listOf(
        "立即支付", "确认支付", "确认付款", "去支付", "去付款", "提交订单", "立即购买", "确认购买", "立即下单",
        "支付", "付款", "pay now", "place order", "buy now", "confirm payment", "complete purchase", "confirm and pay", "pay",
    )
    val irreversible = listOf(
        "彻底删除", "永久删除", "确认删除", "删除", "注销账号", "注销", "清空", "delete account", "delete", "erase", "remove",
        "卸载应用", "卸载", "uninstall", "同意", "批准", "驳回", "approve", "reject", "接听", "挂断", "decline", "end call",
    )
    /** A money yes covers the taps of the next few steps, not the rest of the run. */
    const val RECENT = 6

    /** What a short label (a button, not a sentence that mentions it) commits to. "支付方式" is not a payment. */
    fun kind(raw: String?): Kind? {
        val label = raw?.lowercase()?.trim() ?: return null
        if (label.length < 2) return null
        fun names(words: List<String>) = words.any { w ->
            if (label == w) return@any true
            if (label.startsWith(w) && label.drop(w.length).all { it in " ¥￥$.,:：" || it.isDigit() }) return@any true
            val long = if (w.all { it.code < 128 }) w.length >= 6 else w.length >= 3
            long && label.length <= w.length + 6 && label.contains(w)
        }
        if (names(money)) return Kind.Money
        return if (names(irreversible)) Kind.Irreversible else null
    }

    private val QUOTED = Regex("""[「"“'‘]([^」"”'’]{1,30})[」"”'’]""")
    private val VERB = Regex("""^\s*(?:\d+[.、]\s*)?(?:点按|点击|轻点|点|按|tap|click|press)\s*""", RegexOption.IGNORE_CASE)

    /** The button a step's words name: its quoted text, else the words after the verb ("点 立即支付"). */
    fun labels(step: String): List<String> = listOfNotNull(QUOTED.find(step)?.groupValues?.get(1), VERB.replace(step, "").trim())

    /** The first label that pays or cannot be undone. */
    fun guarded(labels: List<String?>): Pair<Kind, String>? {
        for (l in labels) {
            val label = l?.trim() ?: continue
            kind(label)?.let { return it to label }
        }
        return null
    }

    /**
     * Whether to ask, by the mode and what the person already said: a money yes within [RECENT] steps, or any delete
     * yes this run (a bulk delete). A no to the label is handled by the loop: that tap is never made.
     */
    fun asks(kind: Kind, mode: AskMode, yesAt: List<Pair<Kind, Int>>, step: Int): Boolean {
        if (kind == Kind.Money && mode == AskMode.Never) return false
        return yesAt.none { (k, at) -> k == kind && (kind == Kind.Irreversible || step - at <= RECENT) }
    }

    fun reason(kind: Kind, label: String) =
        if (kind == Kind.Money) "tap “$label”: this pays or places an order" else "tap “$label”: this deletes or cannot be undone"
}
