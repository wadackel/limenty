package dev.wadackel.limenty.ui.hosts

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.DeviceConfigurationOverride
import androidx.compose.ui.test.ForcedSize
import androidx.compose.ui.test.hasContentDescription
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
import dev.wadackel.limenty.offlineSession
import dev.wadackel.limenty.ui.theme.LimentyTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The host list while the app is locked: what it still says, what it no longer can, and that every
 * press asks first. Both displays, because the card and the detail pane are separate code.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w673dp-h841dp-420dpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LockedHostListTest {
    @get:Rule
    val rule = createComposeRule()

    private val idle = HostProfile(id = "a", name = "Workstation", hostname = "workstation.example", username = "someone")
    private val live = HostProfile(id = "b", name = "MacBook Air", hostname = "macbook.example", username = "someone")

    private val secret = "SECRET-OUTPUT-IN-THE-SESSION"
    private val windowTitle = "vim: private-notes.txt"

    private val connected = mutableListOf<HostProfile>()
    private val edited = mutableListOf<HostProfile>()
    private val disconnected = mutableListOf<HostProfile>()
    private val pinned = mutableListOf<HostProfile>()
    private var added = 0
    private var openedSettings = 0
    private var selected: String? = null

    /** What the screen was asked to do before the app was unlocked; run once it is. */
    private val waiting = mutableListOf<() -> Unit>()
    private var locked by mutableStateOf(true)
    private var reads = 0

    private fun show(width: Int = 933, height: Int = 704, selectedId: String? = "b") {
        rule.setContent {
            LimentyTheme {
                DeviceConfigurationOverride(DeviceConfigurationOverride.ForcedSize(DpSize(width.dp, height.dp))) {
                    HostListScreen(
                        hosts = listOf(idle, live),
                        statusOf = { if (it == live) HostStatus.Connected else HostStatus.Disconnected },
                        previewOf = { host ->
                            if (host != live) {
                                null
                            } else if (locked) {
                                SessionPreview(lines = emptyList(), meta = "2h 14m")
                            } else {
                                reads++
                                SessionPreview(listOf(secret), "$windowTitle · 2h 14m")
                            }
                        },
                        palette = TerminalPalette.Default,
                        mono = FontFamily.Monospace,
                        found = emptyList(),
                        absent = { false },
                        onConnect = { connected += it },
                        onAddFound = {},
                        onEdit = { edited += it },
                        onDelete = {},
                        onDisconnect = { disconnected += it },
                        onAddToHome = { pinned += it },
                        onAdd = { added++ },
                        onOpenSettings = { openedSettings++ },
                        selectedHostId = selectedId,
                        onSelectHost = { selected = it },
                        locked = locked,
                        ask = { action -> if (locked) waiting += action else action() },
                    )
                }
            }
        }
    }

    private fun unlock() {
        locked = false
        waiting.toList().also { waiting.clear() }.forEach { it() }
        rule.waitForIdle()
    }

    @Test
    fun `a locked card keeps the name, address and how long it has been connected, and shows Unlock`() {
        show(width = 411, height = 841)

        rule.onNodeWithText("MacBook Air").assertExists()
        rule.onNodeWithText("someone@macbook.example", substring = true).assertExists()
        rule.onNodeWithText("2h 14m").assertExists()
        rule.onNodeWithText("Unlock").assertExists()
        rule.onNodeWithText("Resume").assertDoesNotExist()
    }

    @Test
    fun `a locked card shows nothing the session printed, not even its window title`() {
        show(width = 411, height = 841)

        rule.onNodeWithText(secret, substring = true).assertDoesNotExist()
        rule.onNodeWithText(windowTitle, substring = true).assertDoesNotExist()
        assertThat(reads).isEqualTo(0)
    }

    @Test
    fun `a locked detail pane keeps the name and the uptime and shows nothing the session printed`() {
        show()

        rule.onNodeWithText("2h 14m").assertExists()
        rule.onNodeWithText("Unlock").assertExists()
        rule.onNodeWithText(secret, substring = true).assertDoesNotExist()
        rule.onNodeWithText(windowTitle, substring = true).assertDoesNotExist()
    }

    @Test
    fun `the locked preview of a session carries no line and no title of what it printed`() {
        val session = offlineSession()
        session.emulator.write("\u001b]0;$windowTitle\u0007$secret\r\n")
        var preview: SessionPreview? = null
        rule.setContent { preview = rememberLockedPreview(session) }
        rule.waitForIdle()

        assertThat(preview!!.lines).isEmpty()
        assertThat(preview!!.meta).doesNotContain("vim")
        assertThat(preview!!.meta).doesNotContain("SECRET")
    }

    @Test
    fun `a locked card is read out as locked, with how long it has been connected`() {
        show(width = 411, height = 841)

        rule.onNode(hasContentDescription("MacBook Air, connected 2h 14m, locked. Double tap to unlock."))
            .assertExists()
    }

    @Test
    fun `unlocking brings the preview back`() {
        show(width = 411, height = 841)

        unlock()

        rule.onNodeWithText(secret, substring = true).assertExists()
        rule.onNodeWithText("Resume").assertExists()
    }

    @Test
    fun `pressing a card does not connect until the app is unlocked`() {
        show(width = 411, height = 841)

        rule.onNodeWithText("MacBook Air").performClick()
        assertThat(connected).isEmpty()

        unlock()
        assertThat(connected).containsExactly(live)
    }

    @Test
    fun `pressing the more menu, Add host and Settings each ask first`() {
        show(width = 411, height = 841)

        rule.onNodeWithContentDescription("More for MacBook Air").performClick()
        rule.onNodeWithText("Add host").performClick()
        rule.onNodeWithText("Settings").performClick()

        assertThat(waiting).hasSize(3)
        assertThat(added).isEqualTo(0)
        assertThat(openedSettings).isEqualTo(0)
        rule.onNodeWithText("Edit").assertDoesNotExist()
    }

    @Test
    fun `pressing a host in the unfolded list asks first, and so do the detail pane's buttons`() {
        show(selectedId = "a")

        rule.onNodeWithText("MacBook Air").performClick()
        assertThat(selected).isNull()

        rule.onNodeWithContentDescription("Edit").performClick()
        assertThat(edited).isEmpty()
        assertThat(waiting).hasSize(2)

        unlock()
        assertThat(selected).isEqualTo("b")
        assertThat(edited).containsExactly(idle)
    }

    @Test
    fun `the detail pane's disconnect and Unlock ask first`() {
        show()

        rule.onNodeWithContentDescription("Disconnect").performClick()
        rule.onNodeWithText("Unlock").performClick()

        assertThat(disconnected).isEmpty()
        assertThat(connected).isEmpty()
        assertThat(waiting).hasSize(2)
    }

    @Test
    fun `beside a detail pane, Add host, Settings and Delete ask first too`() {
        show()

        rule.onNodeWithText("Add host").performClick()
        rule.onNodeWithText("Settings").performClick()
        rule.onNodeWithContentDescription("Delete").performClick()

        assertThat(waiting).hasSize(3)
        assertThat(added).isEqualTo(0)
        assertThat(openedSettings).isEqualTo(0)
        rule.onNodeWithText("Delete").assertDoesNotExist()
    }

    @Test
    fun `a menu left open when the app locks is closed, and its Edit would ask anyway`() {
        locked = false
        show(width = 411, height = 841)
        rule.onNodeWithContentDescription("More for MacBook Air").performClick()
        rule.onNodeWithText("Edit").assertExists()

        locked = true
        rule.waitForIdle()

        rule.onNodeWithText("Edit").assertDoesNotExist()
        assertThat(edited).isEmpty()
    }

    /**
     * Opens the menu by running what pressing `···` asked for, with the app still locked: the gate
     * on the menu's own buttons is then the only thing between them and the host.
     */
    private fun openMenuWhileLocked() {
        rule.onNodeWithContentDescription("More for MacBook Air").performClick()
        waiting.removeAt(0)()
        rule.waitForIdle()
        waiting.clear()
    }

    @Test
    fun `Edit in a host's menu asks first`() {
        show(width = 411, height = 841)
        openMenuWhileLocked()

        rule.onNodeWithText("Edit").performClick()

        assertThat(edited).isEmpty()
        assertThat(waiting).hasSize(1)
    }

    @Test
    fun `Disconnect in a host's menu asks first`() {
        show(width = 411, height = 841)
        openMenuWhileLocked()

        rule.onNodeWithText("Disconnect").performClick()

        assertThat(disconnected).isEmpty()
        assertThat(waiting).hasSize(1)
    }

    @Test
    fun `Add to home screen in a host's menu asks first`() {
        show(width = 411, height = 841)
        openMenuWhileLocked()

        rule.onNodeWithText("Add to home screen").performClick()

        assertThat(pinned).isEmpty()
        assertThat(waiting).hasSize(1)

        unlock()
        assertThat(pinned).containsExactly(live)
    }

    @Test
    fun `the detail pane's Add to home screen asks first`() {
        show()

        rule.onNodeWithContentDescription("Add to home screen").performClick()

        assertThat(pinned).isEmpty()
        assertThat(waiting).hasSize(1)

        unlock()
        assertThat(pinned).containsExactly(live)
    }

    @Test
    fun `an unlocked list asks nothing of anyone`() {
        locked = false
        show(width = 411, height = 841)

        rule.onNodeWithText("MacBook Air").performClick()

        assertThat(connected).containsExactly(live)
        assertThat(waiting).isEmpty()
    }
}
