package dev.wadackel.limenty.ui.terminal

import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import com.google.common.truth.Truth.assertThat
import dev.wadackel.limenty.data.TerminalPreferences
import dev.wadackel.limenty.offlineSession
import dev.wadackel.limenty.terminal.TerminalTypefaces
import dev.wadackel.limenty.terminal.TerminalView
import dev.wadackel.limenty.ui.theme.LimentyTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The terminal while the app is locked: nothing that could take input or show the session is there. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w393dp-h841dp-420dpi")
class LockedTerminalTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private var locked by mutableStateOf(true)
    private var left = 0

    private fun show(awaiting: Boolean = false) {
        val session = offlineSession()
        compose.setContent {
            LimentyTheme {
                TerminalScreen(
                    session = session,
                    preferences = TerminalPreferences(),
                    typefaces = TerminalTypefaces(compose.activity),
                    onFontSizeChanged = {},
                    onKeySetSwitched = {},
                    onBack = { left++ },
                    onReconnect = {},
                    passwordPrompt = PasswordPromptContext("ada@devbox", keepsPassword = true, awaiting = awaiting),
                    onConnectWithPassword = {},
                    onCancelConnect = {},
                    onNotice = {},
                    locked = locked,
                )
            }
        }
        compose.waitForIdle()
    }

    private fun terminalViews(): List<TerminalView> {
        val found = mutableListOf<TerminalView>()
        fun walk(view: View) {
            if (view is TerminalView) found += view
            if (view is ViewGroup) (0 until view.childCount).forEach { walk(view.getChildAt(it)) }
        }
        walk(compose.activity.window.decorView)
        return found
    }

    @Test
    fun `a locked terminal has no view to type into or select from`() {
        show()

        assertThat(terminalViews()).isEmpty()
    }

    @Test
    fun `an unlocked terminal has its view`() {
        locked = false
        show()

        assertThat(terminalViews()).hasSize(1)
    }

    @Test
    fun `unlocking brings the view back and locking again takes it away`() {
        show()

        locked = false
        compose.waitForIdle()
        assertThat(terminalViews()).hasSize(1)

        locked = true
        compose.waitForIdle()
        assertThat(terminalViews()).isEmpty()
    }

    @Test
    fun `a locked terminal has no key bar`() {
        show()

        compose.onNodeWithText("Esc").assertDoesNotExist()
    }

    @Test
    fun `a locked terminal asks for no password, whatever the session is waiting for`() {
        show(awaiting = true)

        compose.onNodeWithText("Connect").assertDoesNotExist()
        compose.onNodeWithText("Password").assertDoesNotExist()
    }

    @Test
    fun `system back from a locked terminal leaves it`() {
        show()

        compose.activity.onBackPressedDispatcher.onBackPressed()
        compose.waitForIdle()

        assertThat(left).isEqualTo(1)
    }
}
