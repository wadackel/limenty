package dev.wadackel.limenty.ui.hosts

import androidx.compose.ui.test.DeviceConfigurationOverride
import androidx.compose.ui.test.ForcedSize
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import com.google.common.truth.Truth.assertThat
import dev.wadackel.limenty.core.terminal.TerminalPalette
import dev.wadackel.limenty.data.HostProfile
import dev.wadackel.limenty.ui.theme.LimentyTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Where a host offers to be put on the home screen: after Edit in the card's menu and beside Edit in
 * the detail pane, and nowhere on a launcher that cannot pin.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w673dp-h841dp-420dpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AddToHomeScreenTest {
    @get:Rule
    val rule = createComposeRule()

    private val workstation = HostProfile(id = "a", name = "Workstation", hostname = "workstation.example", username = "someone")
    private val macbook = HostProfile(id = "b", name = "MacBook Air", hostname = "macbook.example", username = "someone")

    private val pinned = mutableListOf<HostProfile>()

    private fun show(width: Int, height: Int, canPin: Boolean = true, selectedId: String? = "b") {
        rule.setContent {
            LimentyTheme {
                DeviceConfigurationOverride(DeviceConfigurationOverride.ForcedSize(DpSize(width.dp, height.dp))) {
                    HostListScreen(
                        hosts = listOf(workstation, macbook),
                        statusOf = { if (it == macbook) HostStatus.Connected else HostStatus.Disconnected },
                        previewOf = { null },
                        palette = TerminalPalette.Default,
                        mono = FontFamily.Monospace,
                        found = emptyList(),
                        absent = { false },
                        onConnect = {},
                        onAddFound = {},
                        onEdit = {},
                        onDelete = {},
                        onDisconnect = {},
                        onAdd = {},
                        onOpenSettings = {},
                        onAddToHome = if (canPin) ({ pinned += it }) else null,
                        selectedHostId = selectedId,
                        onSelectHost = {},
                    )
                }
            }
        }
    }

    private fun top(text: String) = rule.onNodeWithText(text).fetchSemanticsNode().boundsInRoot.top

    private fun left(description: String) = rule.onNodeWithContentDescription(description).fetchSemanticsNode().boundsInRoot.left

    @Test
    fun `a host's menu offers Add to home screen between Edit and Disconnect, and pressing it hands over the host`() {
        show(width = 411, height = 841)
        rule.onNodeWithContentDescription("More for MacBook Air").performClick()

        assertThat(top("Edit")).isLessThan(top("Add to home screen"))
        assertThat(top("Add to home screen")).isLessThan(top("Disconnect"))

        rule.onNodeWithText("Add to home screen").performClick()
        assertThat(pinned).containsExactly(macbook)
        rule.onNodeWithText("Disconnect").assertDoesNotExist()
    }

    @Test
    fun `a host's menu offers nothing to add where the launcher cannot pin`() {
        show(width = 411, height = 841, canPin = false)
        rule.onNodeWithContentDescription("More for MacBook Air").performClick()

        rule.onNodeWithText("Edit").assertExists()
        rule.onNodeWithText("Add to home screen").assertDoesNotExist()
    }

    @Test
    fun `the detail pane has an Add to home screen button right after Edit`() {
        show(width = 933, height = 704)

        assertThat(left("Edit")).isLessThan(left("Add to home screen"))
        assertThat(left("Add to home screen")).isLessThan(left("Disconnect"))

        rule.onNodeWithContentDescription("Add to home screen").performClick()
        assertThat(pinned).containsExactly(macbook)
    }

    @Test
    fun `the detail pane has no such button where the launcher cannot pin`() {
        show(width = 933, height = 704, canPin = false)

        rule.onNodeWithContentDescription("Edit").assertExists()
        rule.onNodeWithContentDescription("Add to home screen").assertDoesNotExist()
    }
}
