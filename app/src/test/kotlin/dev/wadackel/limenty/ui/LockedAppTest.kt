package dev.wadackel.limenty.ui

import android.app.KeyguardManager
import androidx.activity.ComponentActivity
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import dev.wadackel.limenty.LimentyApplication
import dev.wadackel.limenty.ui.theme.LimentyTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * The whole app over the real container, with Settings open when the app locks. A screen lock
 * appearing under an open app locks it; Robolectric has no Keystore, so the automatic unlock fails
 * and the app stays locked on the screen it was on, which is the state that takes no input.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w900dp-h700dp-420dpi")
@OptIn(ExperimentalTestApi::class)
class LockedAppTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val app = ApplicationProvider.getApplicationContext<LimentyApplication>()
    private val container get() = app.container

    private fun lockAfter() = container.settings.values.value?.lockAfter

    private fun openSecuritySettings() {
        compose.setContent { LimentyTheme { LimentyApp(container) } }
        compose.waitUntil(10_000) { compose.onAllNodesWithText("Settings").fetchSemanticsNodes().isNotEmpty() }
        compose.onAllNodesWithText("Settings")[0].performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Security").performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithText("1 hour").fetchSemanticsNodes().isNotEmpty() }
    }

    private fun lockUnderneath() {
        shadowOf(app.getSystemService(KeyguardManager::class.java)).setIsDeviceSecure(true)
        compose.runOnUiThread { container.lock.onForeground() }
        compose.waitForIdle()
        Thread.sleep(500)
        compose.waitForIdle()
        assertThat(container.lock.locked.value).isTrue()
    }

    private fun tabToAChoiceAndPress() {
        compose.onRoot().performKeyInput {
            repeat(TABS) { pressKey(Key.Tab) }
            pressKey(Key.Enter)
        }
        compose.waitForIdle()
    }

    @Test
    fun `a keyboard changes the lock time on an unlocked settings screen`() {
        openSecuritySettings()
        val before = lockAfter()

        tabToAChoiceAndPress()

        assertThat(lockAfter()).isNotEqualTo(before)
    }

    @Test
    fun `a keyboard changes nothing on the settings screen of a locked app`() {
        openSecuritySettings()
        lockUnderneath()
        val before = lockAfter()

        tabToAChoiceAndPress()

        assertThat(lockAfter()).isEqualTo(before)
    }

    @Test
    fun `a touch on a choice changes nothing on the settings screen of a locked app`() {
        openSecuritySettings()
        val choice = compose.onNodeWithText("1 hour").fetchSemanticsNode().boundsInRoot.center
        lockUnderneath()
        val before = lockAfter()

        compose.onRoot().performTouchInput { click(choice) }
        compose.waitForIdle()

        assertThat(lockAfter()).isEqualTo(before)
    }

    @Test
    fun `a screen sliding out after Back under the lock cannot be pressed or read`() {
        openSecuritySettings()
        val choice = compose.onNodeWithText("1 hour").fetchSemanticsNode().boundsInRoot.center
        lockUnderneath()
        val before = lockAfter()
        compose.mainClock.autoAdvance = false

        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        var reachable = 0
        repeat(12) { frame ->
            compose.mainClock.advanceTimeByFrame()
            reachable += compose.onAllNodesWithText("1 hour").fetchSemanticsNodes().size
            // The screen is still moving out over the middle of the window: a touch on where it was.
            if (frame == 3) compose.onRoot().performTouchInput { click(choice) }
        }

        assertThat(reachable).isEqualTo(0)
        assertThat(lockAfter()).isEqualTo(before)
    }

    private companion object {
        /** From a fresh Security pane, enough Tabs to land on a choice. */
        const val TABS = 8
    }
}
