package dev.wadackel.limenty.ui.hosts

import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import com.google.common.truth.Truth.assertThat
import dev.wadackel.limenty.data.HostProfile
import dev.wadackel.limenty.ui.theme.LimentyTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** What the form says and sends about the password: it chooses, and never takes or shows one. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w393dp-h1200dp-420dpi")
class HostFormPasswordTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val devbox = HostProfile(id = "devbox", name = "Dev box", hostname = "devbox", username = "ada")
    private var saved: Pair<HostProfile, Boolean>? = null

    private fun show(initial: HostProfile?, passwordKept: Boolean = false, screenLock: Boolean = true) {
        compose.setContent {
            LimentyTheme {
                HostFormScreen(
                    initial = initial,
                    passwordKept = passwordKept,
                    screenLock = screenLock,
                    onSave = { profile, forget -> saved = profile to forget },
                    onCancel = {},
                )
            }
        }
    }

    private fun field(index: Int) = compose.onAllNodes(hasSetTextAction())[index]

    private fun top(text: String) = compose.onNodeWithText(text).fetchSemanticsNode().positionInRoot.y

    @Test
    fun `a new host lays out destination, password, then label, with keeping preselected`() {
        show(initial = null)

        assertThat(top("Destination")).isLessThan(top("Password"))
        assertThat(top("Password")).isLessThan(top("Label"))
        compose.onNodeWithText("Keep it once it works").assertIsSelected()
    }

    @Test
    fun `without a screen lock keeping is disabled and says why, and asking every time is selected`() {
        show(initial = null, screenLock = false)

        compose.onNodeWithText("Needs a screen lock on this device.").assertExists()
        compose.onNodeWithText("Keep it once it works").assertIsNotEnabled()
        compose.onNodeWithText("Ask every time").assertIsSelected()
        compose.onNodeWithText("Keep it once it works").assertIsNotSelected()
        compose.onNodeWithText(
            "Set a screen lock in Android settings to keep passwords. Limenty locks with it.",
        ).assertExists()
    }

    @Test
    fun `without a screen lock the note sits under the two options`() {
        show(initial = null, screenLock = false)

        assertThat(top("Ask every time")).isLessThan(
            top("Set a screen lock in Android settings to keep passwords. Limenty locks with it."),
        )
        assertThat(
            top("Set a screen lock in Android settings to keep passwords. Limenty locks with it."),
        ).isLessThan(top("Label"))
    }

    @Test
    fun `a host saved without a screen lock is saved as asking every time, as the form showed`() {
        show(initial = devbox, screenLock = false)
        field(1).performTextReplacement("grace")

        compose.onNodeWithText("Save").performScrollTo().performClick()

        assertThat(saved!!.first.keepsPassword).isFalse()
    }

    @Test
    fun `with a screen lock keeping is enabled and the notes about a missing lock are absent`() {
        show(initial = null, screenLock = true)

        compose.onNodeWithText("Keep it once it works").assertIsEnabled()
        compose.onNodeWithText("Needs a screen lock on this device.").assertDoesNotExist()
        compose.onNodeWithText(
            "Set a screen lock in Android settings to keep passwords. Limenty locks with it.",
        ).assertDoesNotExist()
    }

    @Test
    fun `the form has no field that takes a password`() {
        show(initial = devbox, passwordKept = true)

        val passwordFields = compose.onAllNodes(
            SemanticsMatcher.keyIsDefined(SemanticsProperties.Password),
        ).fetchSemanticsNodes()
        assertThat(passwordFields).isEmpty()
        // Hostname, username and name; the old password field would have made it four.
        assertThat(compose.onAllNodes(hasSetTextAction()).fetchSemanticsNodes()).hasSize(3)
    }

    @Test
    fun `an edit with a kept password says so and offers Forget`() {
        show(initial = devbox, passwordKept = true)

        compose.onNodeWithText("A password is kept on this device.").assertExists()
        compose.onNodeWithText("Forget").assertExists()
    }

    @Test
    fun `no kept password means no row about one`() {
        show(initial = devbox, passwordKept = false)

        compose.onNodeWithText("A password is kept on this device.").assertDoesNotExist()
        compose.onNodeWithText("Forget").assertDoesNotExist()
    }

    @Test
    fun `Forget turns into Forgotten when you save with Undo, and Save carries it`() {
        show(initial = devbox, passwordKept = true)

        compose.onNodeWithText("Forget").performClick()
        compose.onNodeWithText("Forgotten when you save.").assertExists()
        compose.onNodeWithText("A password is kept on this device.").assertDoesNotExist()
        compose.onNodeWithText("Save").performScrollTo().performClick()

        assertThat(saved!!.second).isTrue()
    }

    @Test
    fun `Undo takes Forget back`() {
        show(initial = devbox, passwordKept = true)

        compose.onNodeWithText("Forget").performClick()
        compose.onNodeWithText("Undo").performClick()
        compose.onNodeWithText("Save").performScrollTo().performClick()

        compose.onNodeWithText("A password is kept on this device.").assertExists()
        assertThat(saved!!.second).isFalse()
    }

    @Test
    fun `editing the username swaps the kept row for the warning, and reverting brings it back`() {
        show(initial = devbox, passwordKept = true)

        field(1).performTextReplacement("grace")
        compose.onNodeWithText(DESTINATION_WARNING).assertExists()
        compose.onNodeWithText("Forget").assertDoesNotExist()
        compose.onNodeWithText("A password is kept on this device.").assertDoesNotExist()

        field(1).performTextReplacement("ada")
        compose.onNodeWithText(DESTINATION_WARNING).assertDoesNotExist()
        compose.onNodeWithText("Forget").assertExists()
    }

    @Test
    fun `editing the hostname warns as well`() {
        show(initial = devbox, passwordKept = true)

        field(0).performTextReplacement("elsewhere")

        compose.onNodeWithText(DESTINATION_WARNING).assertExists()
    }

    @Test
    fun `changing only the name does not warn`() {
        show(initial = devbox, passwordKept = true)

        field(2).performTextReplacement("Renamed")

        compose.onNodeWithText(DESTINATION_WARNING).assertDoesNotExist()
        compose.onNodeWithText("Forget").assertExists()
    }

    @Test
    fun `the warning only shows where a password is kept`() {
        show(initial = devbox, passwordKept = false)

        field(1).performTextReplacement("grace")

        compose.onNodeWithText(DESTINATION_WARNING).assertDoesNotExist()
    }

    @Test
    fun `choosing to ask every time is what Save sends`() {
        show(initial = devbox, passwordKept = true)

        compose.onNodeWithText("Ask every time").performClick()
        compose.onNodeWithText("Save").performScrollTo().performClick()

        assertThat(saved!!.first.keepsPassword).isFalse()
    }

    private companion object {
        const val DESTINATION_WARNING =
            "Saving forgets the kept password, because the destination changed. " +
                "You will be asked for it when you connect."
    }
}
