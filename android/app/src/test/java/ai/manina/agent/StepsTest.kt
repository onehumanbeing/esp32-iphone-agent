package ai.manina.agent

import ai.manina.agent.act.appFromStep
import ai.manina.agent.act.appPackages
import ai.manina.agent.act.matchInstalled
import ai.manina.agent.act.textFromStep
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class StepsTest {
    @Test fun appsFromSteps() {
        assertEquals("设置", appFromStep("3. 打开设置"))
        assertEquals("Settings", appFromStep("Open Settings"))
        assertEquals("", appFromStep("打开 某个不存在的应用"))
        assertEquals("某个应用", appFromStep("打开某个应用") { it == "某个应用" })
        assertEquals("com.tencent.mm", appPackages("微信").first())
    }

    @Test fun textFromSteps() {
        assertEquals("你好", textFromStep("输入\"你好\""))
        assertEquals("hello world", textFromStep("Type hello world"))
        assertEquals("", textFromStep("点输入框"))
    }

    @Test fun installedByLabel() {
        val installed = mapOf("com.android.settings" to "Settings", "com.example.notes" to "My Notes", "com.foo.calc" to "计算器")
        assertEquals("com.android.settings", matchInstalled("设置", installed))
        assertEquals("com.example.notes", matchInstalled("My Notes", installed))
        assertEquals("com.foo.calc", matchInstalled("打开计算器", installed))
        assertNull(matchInstalled("WeChat", installed))
    }
}
