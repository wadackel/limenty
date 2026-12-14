package dev.wadackel.limenty.ui.components

import androidx.activity.ComponentActivity
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class InputCoverTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private var pressed = 0
    private var covered by mutableStateOf(true)

    private fun show() {
        compose.setContent {
            Box(Modifier.fillMaxSize()) {
                Text("Save", Modifier.clickable { pressed++ })
                if (covered) InputCover()
            }
        }
    }

    @Test
    fun `a press on what is under the cover goes nowhere`() {
        show()

        compose.onNodeWithText("Save").performClick()

        assertThat(pressed).isEqualTo(0)
    }

    @Test
    fun `taking the cover away lets the press through`() {
        show()
        covered = false
        compose.waitForIdle()

        compose.onNodeWithText("Save").performClick()

        assertThat(pressed).isEqualTo(1)
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class WithheldWhenTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private var withheld by mutableStateOf(true)

    private fun show() {
        compose.setContent {
            Box(Modifier.withheldWhen(withheld)) { Text("Save", Modifier.clickable { }) }
        }
    }

    @Test
    fun `a screen reader finds nothing to click under a withheld screen`() {
        show()

        compose.onNodeWithText("Save").assertDoesNotExist()
    }

    @Test
    fun `what was withheld is there again once it is not`() {
        show()
        withheld = false
        compose.waitForIdle()

        compose.onNodeWithText("Save").assertExists()
    }

    @Test
    fun `a dialog is not drawn while the app is locked and is when it is not`() {
        var locked by mutableStateOf(true)
        compose.setContent {
            CompositionLocalProvider(LocalAppLocked provides locked) {
                LimentyDialog(title = "Lock after", onDismissRequest = {}) { Text("Immediately") }
            }
        }
        compose.onNodeWithText("Immediately").assertDoesNotExist()

        locked = false
        compose.waitForIdle()

        compose.onNodeWithText("Immediately").assertExists()
    }

    @OptIn(ExperimentalTestApi::class)
    private fun showScrollingField(withheld: Boolean) {
        compose.setContent {
            Box(Modifier.withheldWhen(withheld)) {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    BasicTextField(value = "", onValueChange = {}, modifier = Modifier.testTag("field"))
                }
            }
        }
        compose.onRoot().performKeyInput { pressKey(Key.Tab) }
        compose.waitForIdle()
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun `the keyboard finds nothing to focus under a withheld screen that scrolls`() {
        showScrollingField(withheld = true)

        compose.onNodeWithTag("field", useUnmergedTree = true).assertIsNotFocused()
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun `the keyboard focuses the same field when the screen is not withheld`() {
        showScrollingField(withheld = false)

        compose.onNodeWithTag("field", useUnmergedTree = true).assertIsFocused()
    }
}
