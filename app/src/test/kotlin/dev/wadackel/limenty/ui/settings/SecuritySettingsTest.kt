package dev.wadackel.limenty.ui.settings

import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.google.common.truth.Truth.assertThat
import dev.wadackel.limenty.data.TerminalPreferences
import dev.wadackel.limenty.lock.LockAfter
import dev.wadackel.limenty.terminal.TerminalTypefaces
import dev.wadackel.limenty.ui.theme.LimentyTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Where the lock time is chosen, on each display, and what it says about the phone's own lock. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w475dp-h751dp-420dpi")
class SecuritySettingsTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private var preferences by mutableStateOf(TerminalPreferences())

    private fun show(section: SettingsSection? = null) {
        compose.setContent {
            LimentyTheme {
                SettingsScreen(
                    preferences = preferences,
                    typefaces = TerminalTypefaces(compose.activity),
                    section = section,
                    onSelectSection = {},
                    onChange = { change -> preferences = change(preferences) },
                    onBack = {},
                    version = "0.1.0",
                    about = {},
                )
            }
        }
    }

    private fun choice(after: LockAfter) = hasText(after.label) and SemanticsMatcher("is a radio button") {
        it.config.getOrNull(SemanticsProperties.Role) == Role.RadioButton
    }

    @Test
    fun `the settings index shows the lock time, five minutes until it is changed`() {
        show()

        compose.onNodeWithText("Security").assertExists()
        compose.onNodeWithText("Lock after").assertExists()
        compose.onNodeWithText("5 minutes").assertExists()
    }

    @Test
    fun `choosing a time in the dialog saves it and closes the dialog`() {
        show()

        compose.onNodeWithText("Lock after").performClick()
        compose.onNode(choice(LockAfter.Immediately)).performClick()

        assertThat(preferences.lockAfter).isEqualTo(LockAfter.Immediately)
        compose.onNodeWithText("Close").assertDoesNotExist()
    }

    @Test
    fun `the dialog offers the five times, marks the current one and says the phone locking locks the app`() {
        preferences = preferences.copy(lockAfter = LockAfter.OneHour)
        show()

        compose.onNodeWithText("Lock after").performClick()

        LockAfter.entries.forEach { compose.onNode(choice(it)).assertExists() }
        compose.onNode(choice(LockAfter.OneHour)).assertIsSelected()
        compose.onNode(choice(LockAfter.FiveMinutes)).assertIsNotSelected()
        compose.onNodeWithText(LOCK_AFTER_NOTE).assertExists()
    }

    @Test
    fun `Close leaves the time as it was`() {
        show()

        compose.onNodeWithText("Lock after").performClick()
        compose.onNodeWithText("Close").performClick()

        assertThat(preferences.lockAfter).isEqualTo(LockAfter.Default)
    }

    @Test
    @Config(qualifiers = "w933dp-h704dp-420dpi")
    fun `the unfolded display lists Security in the sidebar and shows the choices in its pane`() {
        show(section = SettingsSection.Security)

        compose.onNodeWithText("Lock after: 5 minutes").assertExists()
        compose.onNode(choice(LockAfter.Immediately)).performClick()
        assertThat(preferences.lockAfter).isEqualTo(LockAfter.Immediately)
        compose.onNodeWithText(LOCK_AFTER_NOTE).assertExists()
    }
}
