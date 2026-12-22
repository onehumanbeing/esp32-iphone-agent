package ai.manina.agent.update

import ai.manina.agent.update.UpdateState.Phase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppUpdatesTest {
    @Test fun versionsCompareByNumberNotText() {
        assertTrue(AppVersion.newer("0.2.10", "0.2.9"))
        assertTrue(AppVersion.newer("0.3.0", "0.2.28"))
        assertTrue(AppVersion.newer("1.0", "0.9.9"))
        assertFalse(AppVersion.newer("0.2.9", "0.2.10"))
        assertFalse(AppVersion.newer("0.2.28", "0.2.28"))
        assertFalse(AppVersion.newer("0.2.28", "0.2.28.0"))
        assertTrue(AppVersion.newer("0.2.28.1", "0.2.28"))
    }

    @Test fun suffixesAndPrefixesAreIgnored() {
        assertFalse(AppVersion.newer("0.2.28", "0.2.28-debug"))
        assertTrue(AppVersion.newer("v0.2.29", "0.2.28-devrun"))
        assertEquals(listOf(0, 3, 22), AppVersion.parse(" 0.3.22 "))
    }

    @Test fun unreadableVersionsNeverOfferAnUpdate() {
        assertNull(AppVersion.parse("latest"))
        assertNull(AppVersion.parse(""))
        assertNull(AppVersion.parse(null))
        assertFalse(AppVersion.newer("latest", "0.2.28"))
        assertFalse(AppVersion.newer("0.2.29", "dev"))
    }

    private val available = UpdateState(Phase.Available, promptable = true)

    @Test fun playsDialogComesOnceBetweenRuns() {
        assertTrue(UpdatePolicy.prompt(available, running = false, asked = false))
        assertFalse(UpdatePolicy.prompt(available, running = true, asked = false))
        assertFalse(UpdatePolicy.prompt(available, running = false, asked = true))
    }

    @Test fun noDialogWithoutAFlexibleUpdate() {
        assertFalse(UpdatePolicy.prompt(UpdateState(), running = false, asked = false))
        assertFalse(UpdatePolicy.prompt(UpdateState(Phase.Available, "0.2.29", "https://example.com/a.apk"), running = false, asked = false))
        assertFalse(UpdatePolicy.prompt(UpdateState(Phase.Downloading, promptable = true), running = false, asked = false))
        assertFalse(UpdatePolicy.prompt(UpdateState(Phase.Ready, promptable = true), running = false, asked = false))
    }

    @Test fun bannerHidesWhileATaskRuns() {
        for (phase in listOf(Phase.Available, Phase.Downloading, Phase.Ready)) {
            assertEquals(phase, UpdatePolicy.banner(UpdateState(phase), running = false))
            assertNull(UpdatePolicy.banner(UpdateState(phase), running = true))
        }
        assertNull(UpdatePolicy.banner(UpdateState(), running = false))
    }

    private fun release(tag: String, apk: String? = "manina-ai-android-${tag.removePrefix("android-app-")}-oss.apk",
                        draft: Boolean = false, prerelease: Boolean = false) = """
        {"tag_name":"$tag","draft":$draft,"prerelease":$prerelease,"html_url":"https://github.com/o/r/releases/tag/$tag",
         "assets":[${apk?.let { """{"name":"$it","browser_download_url":"https://github.com/o/r/releases/download/$tag/$it"}""" } ?: ""}]}
    """

    @Test fun newestAndroidReleaseIsPicked() {
        val json = "[" + listOf(release("cli-0.9.0"), release("android-app-0.2.9"), release("android-app-0.2.10"),
            release("firmware-0.3.0", apk = null), release("android-app-0.2.8")).joinToString(",") + "]"
        val r = GitHubReleases.newest(json)!!
        assertEquals("0.2.10", r.version)
        assertEquals("https://github.com/o/r/releases/download/android-app-0.2.10/manina-ai-android-0.2.10-oss.apk", r.url)
    }

    @Test fun draftsPrereleasesAndOddTagsAreSkipped() {
        val json = "[" + listOf(release("android-app-0.3.0", draft = true), release("android-app-0.2.99", prerelease = true),
            release("android-app-next"), release("android-app-0.2.28")).joinToString(",") + "]"
        assertEquals("0.2.28", GitHubReleases.newest(json)!!.version)
    }

    @Test fun releaseWithoutAnApkLinksItsPage() {
        val r = GitHubReleases.newest("[" + release("android-app-0.2.30", apk = "notes.txt") + "]")!!
        assertEquals("https://github.com/o/r/releases/tag/android-app-0.2.30", r.url)
    }

    @Test fun unexpectedRepliesGiveNothing() {
        assertNull(GitHubReleases.newest("""{"message":"API rate limit exceeded"}"""))
        assertNull(GitHubReleases.newest("[]"))
        assertNull(GitHubReleases.newest("not json"))
    }
}
