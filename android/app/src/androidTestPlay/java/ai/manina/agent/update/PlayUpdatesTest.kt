package ai.manina.agent.update

import ai.manina.agent.update.UpdateState.Phase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.android.play.core.appupdate.testing.FakeAppUpdateManager
import com.google.android.play.core.install.model.AppUpdateType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

// Google Play's own fake: the update flow as Play would run it, without the Play Store. On a device or emulator: the
// fake's update types need a real Context. Play's answers run in place so each step is visible right away.
@RunWith(AndroidJUnit4::class)
class PlayUpdatesTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val fake = FakeAppUpdateManager(context)
    private val u = PlayUpdates(fake) { it.run() }

    @Test fun noUpdateNoBanner() {
        u.check()
        assertEquals(UpdateState(), u.state.value)
    }

    @Test fun flexibleUpdateIsOfferedThenRestartsIntoIt() {
        fake.setUpdateAvailable(40, AppUpdateType.FLEXIBLE)
        u.check()
        assertEquals(Phase.Available, u.state.value.phase)
        assertTrue(UpdatePolicy.prompt(u.state.value, running = false, asked = u.asked))

        u.prompt(launcher = NoLauncher)
        assertTrue(fake.isConfirmationDialogVisible)
        assertEquals(AppUpdateType.FLEXIBLE, fake.typeForUpdateInProgress)
        fake.userAcceptsUpdate()
        fake.downloadStarts()
        assertEquals(Phase.Downloading, u.state.value.phase)
        fake.downloadCompletes()
        assertEquals(Phase.Ready, u.state.value.phase)

        u.open(context, NoLauncher)
        assertTrue(fake.isInstallSplashScreenVisible)
    }

    @Test fun declinedDialogLeavesTheBanner() {
        fake.setUpdateAvailable(40, AppUpdateType.FLEXIBLE)
        u.check()
        u.prompt(NoLauncher)
        fake.userRejectsUpdate()
        u.check()
        assertEquals(Phase.Available, UpdatePolicy.banner(u.state.value, running = false))
    }

    @Test fun failedDownloadCanBeStartedAgain() {
        fake.setUpdateAvailable(40, AppUpdateType.FLEXIBLE)
        u.check()
        u.prompt(NoLauncher)
        fake.userAcceptsUpdate()
        fake.downloadStarts()
        fake.downloadFails()
        assertEquals(UpdateState(Phase.Available, promptable = true), u.state.value)
    }

    @Test fun immediateOnlyUpdateIsNotForced() {
        fake.setUpdateAvailable(40, AppUpdateType.IMMEDIATE)
        u.check()
        assertEquals(UpdateState(), u.state.value)
        assertFalse(fake.isConfirmationDialogVisible)
    }

    @Test fun readyUpdateWaitsWhileATaskRuns() {
        fake.setUpdateAvailable(40, AppUpdateType.FLEXIBLE)
        u.check(); u.prompt(NoLauncher); fake.userAcceptsUpdate(); fake.downloadStarts(); fake.downloadCompletes()
        assertEquals(null, UpdatePolicy.banner(u.state.value, running = true))
        assertFalse(fake.isInstallSplashScreenVisible)
    }

    private object NoLauncher : androidx.activity.result.ActivityResultLauncher<androidx.activity.result.IntentSenderRequest>() {
        override val contract get() = throw UnsupportedOperationException()
        override fun launch(input: androidx.activity.result.IntentSenderRequest, options: androidx.core.app.ActivityOptionsCompat?) = Unit
        override fun unregister() = Unit
    }
}
