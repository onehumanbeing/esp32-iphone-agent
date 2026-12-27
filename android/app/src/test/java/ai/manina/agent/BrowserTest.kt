package ai.manina.agent

import ai.manina.agent.ui.Browser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BrowserTest {
    @Test fun chromeFirstWhenItOffersCustomTabs() {
        assertEquals("com.android.chrome", Browser.pick(setOf("com.android.chrome", "com.mi.globalbrowser"), "com.mi.globalbrowser"))
        assertEquals("com.chrome.beta", Browser.pick(setOf("com.chrome.beta"), "com.android.browser"))
    }

    @Test fun defaultBrowserTabWithoutChrome() {
        assertEquals("org.mozilla.firefox", Browser.pick(setOf("org.mozilla.firefox", "com.example.other"), "org.mozilla.firefox"))
    }

    @Test fun normalPageWhenNoCustomTabsBrowser() {
        assertNull(Browser.pick(emptySet(), "com.android.browser"))
        assertNull(Browser.pick(setOf("com.example.other"), "com.android.browser"))
        assertNull(Browser.pick(setOf("com.example.other"), null))
    }
}
