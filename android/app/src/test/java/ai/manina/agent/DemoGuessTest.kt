package ai.manina.agent

import ai.manina.agent.record.Change
import ai.manina.agent.record.DemoGuess
import ai.manina.agent.record.DemoLine
import ai.manina.agent.record.DemoVision
import ai.manina.agent.record.Words
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The Mi Note recording of 2026-11-30: Bluetooth page → Home → Settings → Back → Home → Weather (splash, animated page). */
class DemoGuessTest {
    private val apps = setOf("天气", "相册", "音乐", "主题壁纸", "游戏中心", "小米视频", "阅读", "设置", "应用商店", "安全中心", "系统工具")
    private fun col(vararg l: Pair<String, Int>, x: Int = 300) = l.map { (t, y) -> DemoLine(t, x, y) }

    private val bluetooth = col("开启蓝牙" to 130, "手机名称" to 200, "已配对的设备" to 260, "Manina06 21DD" to 320, "HC-06" to 410)
    private val home = listOf(DemoLine("7:37", 120, 70)) +
        listOf("天气", "相册", "音乐", "主题壁纸").mapIndexed { i, t -> DemoLine(t, 150 + i * 230, 545) } +
        listOf("游戏中心", "小米视频", "阅读", "设置").mapIndexed { i, t -> DemoLine(t, 150 + i * 230, 683) } +
        listOf("应用商店", "安全中心", "系统工具").mapIndexed { i, t -> DemoLine(t, 150 + i * 230, 820) }
    private val settings = col("设置" to 62, "搜索系统设置项" to 125, "我的设备" to 208, "双卡和移动网络" to 350, "WLAN" to 425,
        "蓝牙" to 500, "个人热点" to 575, "显示" to 783, "壁纸" to 858)
    private fun weather(aqi: Int, days: Int) = col("昌平区 42公里绿道" to 70, "空气良 $aqi" to 580, "降水预报" to 580, "今天·晴" to 670,
        "明天·晴转多云" to 765, "周三·多云" to 858, "查看近${days}日天气" to 945)

    @Test fun theRecordingBecomesFourSteps() {
        val lines = listOf(bluetooth, home, settings, home, weather(78, 14), weather(68, 15), weather(68, 15))
        val changes = listOf(Change.NewScreen, Change.NewScreen, Change.NewScreen, Change.NewScreen, Change.Small(894, 143), Change.Small(377, 758))
        val d = DemoGuess.guess(changes, DemoGuess.Screens(lines, { a, b -> setOf(a, b) == setOf(1, 3) }, { it in apps }))
        assertEquals(listOf("home", "open", "home", "open"), d.steps.map { it.name })
        assertEquals("设置", d.steps[1].action.optString("app"))
        assertTrue(d.steps[1].sure) // the new screen's title is the app's name
        assertEquals("天气", d.steps[3].action.optString("app"))
        assertFalse(d.steps[3].sure) // only inside 查看近14日天气
        assertEquals(listOf(0, 1, 2, 3), d.steps.map { it.frame })
        assertEquals("Repeat these steps: go Home, open \"设置\", go Home, open \"天气\"", d.prompt)
    }

    @Test fun aReturnToAnEarlierScreenIsBack() {
        val list = col("Inbox" to 100, "Alice" to 300, "Bob" to 400)
        val mail = col("From Alice" to 100, "Hello there" to 300)
        val d = DemoGuess.guess(listOf(Change.Small(300, 300), Change.NewScreen),
            DemoGuess.Screens(listOf(list, mail, list), { a, b -> setOf(a, b) == setOf(0, 2) }, { false }))
        assertEquals(listOf("tap", "back"), d.steps.map { it.name })
    }

    @Test fun wordsFollowTheLanguage() {
        val zh = Words(unknown = "画面里看不出的一步", title = "重复这些步骤：%s", sep = "，", open = "打开“%s”", home = "回到主屏幕")
        val d = DemoGuess.guess(listOf(Change.NewScreen, Change.NewScreen),
            DemoGuess.Screens(listOf(col("A1" to 100, "B2" to 200), col("C3" to 100, "D4" to 200), home), { _, _ -> false }, { it in apps }), zh)
        assertEquals("画面里看不出的一步", d.steps[0].action.optString("text"))
        assertEquals("重复这些步骤：回到主屏幕", d.prompt)
    }

    @Test fun animationsAreNoSteps() {
        assertTrue(DemoGuess.sameWords(weather(78, 14), weather(68, 15)))
        assertFalse(DemoGuess.sameWords(weather(78, 14), settings))
    }

    @Test fun blankSplashScreens() {
        val w = DemoVision.W
        val h = DemoVision.H
        val white = ByteArray(w * h) { i -> if (i / w < h * 5 / 100) 0 else 250.toByte() } // status bar drawn, the rest white
        assertTrue(DemoVision.blank(white))
        val page = white.copyOf().also { for (y in 50..150) for (x in 10..80) it[y * w + x] = 60 }
        assertFalse(DemoVision.blank(page))
    }
}
