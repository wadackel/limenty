package dev.wadackel.limenty.ui.terminal

import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextInput
import com.google.common.truth.Truth.assertThat
import dev.wadackel.limenty.data.TerminalPreferences
import dev.wadackel.limenty.offlineSession
import dev.wadackel.limenty.terminal.TerminalTypefaces
import dev.wadackel.limenty.ui.theme.LimentyTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w393dp-h841dp-420dpi")
class PasswordPromptTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private var connected: Int = 0
    private var backed: Int = 0

    private fun showPrompt(keeps: Boolean = true, rejected: Boolean = false) {
        compose.setContent {
            LimentyTheme {
                var typed by remember { mutableStateOf("") }
                PasswordPromptOverlay(
                    account = "ada@devbox",
                    keepsPassword = keeps,
                    rejected = rejected,
                    password = typed,
                    onPasswordChange = { typed = it },
                    onConnect = { connected++ },
                    onBack = { backed++ },
                )
            }
        }
    }

    private fun top(text: String) = compose.onNodeWithText(text).fetchSemanticsNode().positionInRoot.y

    @Test
    fun `Connect is off until something is typed`() {
        showPrompt()

        compose.onNodeWithText("Connect").assertIsNotEnabled()
        compose.onNode(hasSetTextAction()).performTextInput("hunter2")
        compose.onNodeWithText("Connect").assertIsEnabled()
    }

    @Test
    fun `the field is focused as soon as the prompt appears`() {
        showPrompt()

        compose.onNode(hasSetTextAction()).assertIsFocused()
    }

    @Test
    fun `the password is hidden until Show is pressed`() {
        showPrompt()
        compose.onNode(hasSetTextAction()).performTextInput("hunter2")

        compose.onNode(hasSetTextAction()).assertTextEquals("Password", "•••••••")
        compose.onNodeWithText("Show").performClick()
        compose.onNode(hasSetTextAction()).assertTextEquals("Password", "hunter2")
    }

    @Test
    fun `the go key on the keyboard connects once there is something typed`() {
        showPrompt()

        compose.onNode(hasSetTextAction()).performImeAction()
        assertThat(connected).isEqualTo(0)

        compose.onNode(hasSetTextAction()).performTextInput("hunter2")
        compose.onNode(hasSetTextAction()).performImeAction()
        assertThat(connected).isEqualTo(1)
    }

    @Test
    fun `the note says whether the password will be kept`() {
        showPrompt(keeps = true)
        compose.onNodeWithText("Kept on this device once it signs in.").assertExists()
        compose.onNodeWithText("Not kept. This host asks every time.").assertDoesNotExist()
    }

    @Test
    fun `the note for a host that asks every time says nothing is kept`() {
        showPrompt(keeps = false)
        compose.onNodeWithText("Not kept. This host asks every time.").assertExists()
        compose.onNodeWithText("Kept on this device once it signs in.").assertDoesNotExist()
    }

    @Test
    fun `a first question has no error line`() {
        showPrompt(rejected = false)

        compose.onNodeWithText("That password did not work.").assertDoesNotExist()
    }

    @Test
    fun `a refused password is said so between the account and the field`() {
        showPrompt(rejected = true)

        assertThat(top("ada@devbox")).isLessThan(top("That password did not work."))
        assertThat(top("That password did not work.")).isLessThan(top("Show"))
    }

    @Test
    fun `the prompt names the account under its title`() {
        showPrompt()

        compose.onNodeWithText("ada@devbox").assertExists()
        // The title and the field's label are both "Password"; the title is the upper one.
        val titleTop = compose.onAllNodesWithText("Password").fetchSemanticsNodes().minOf { it.positionInRoot.y }
        assertThat(titleTop).isLessThan(top("ada@devbox"))
    }

    private var left: String? = null

    private fun showTerminal(awaiting: Boolean) {
        val session = offlineSession()
        compose.setContent {
            LimentyTheme {
                TerminalScreen(
                    session = session,
                    preferences = TerminalPreferences(),
                    typefaces = TerminalTypefaces(compose.activity),
                    onFontSizeChanged = {},
                    onKeySetSwitched = {},
                    onBack = { left = "back" },
                    onReconnect = {},
                    passwordPrompt = PasswordPromptContext("ada@devbox", keepsPassword = true, awaiting = awaiting),
                    onConnectWithPassword = {},
                    onCancelConnect = { left = "cancel" },
                    onNotice = {},
                )
            }
        }
        compose.waitForIdle()
    }

    @Test
    fun `system back from a password prompt leaves it the way its Back does`() {
        showTerminal(awaiting = true)

        compose.onNodeWithText("Connect").assertExists()
        compose.activity.onBackPressedDispatcher.onBackPressed()
        compose.waitForIdle()

        assertThat(left).isEqualTo("cancel")
    }

    @Test
    fun `the prompt's own Back closes the session that was never dialled`() {
        showTerminal(awaiting = true)

        compose.onNodeWithText("Back").performClick()

        assertThat(left).isEqualTo("cancel")
    }

    @Test
    fun `an idle session that is not waiting for a password shows connecting, not the prompt`() {
        showTerminal(awaiting = false)

        compose.onNodeWithText("Connecting").assertExists()
        compose.onNodeWithText("Connect").assertDoesNotExist()
    }
}
