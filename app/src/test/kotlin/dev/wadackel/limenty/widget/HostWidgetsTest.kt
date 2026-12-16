package dev.wadackel.limenty.widget

import android.app.Application
import com.google.common.truth.Truth.assertThat
import dev.wadackel.limenty.OfflineTransport
import dev.wadackel.limenty.core.session.SessionId
import dev.wadackel.limenty.core.session.TerminalSession
import dev.wadackel.limenty.core.transport.ConnectionState
import dev.wadackel.limenty.data.HostProfile
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * What each placed widget is given as hosts connect, disconnect, change and are deleted. How the
 * launcher then draws it is seen on the emulator.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
@OptIn(ExperimentalCoroutinesApi::class)
class HostWidgetsTest {
    private val alpha = HostProfile(id = "id-alpha", name = "alpha", hostname = "a.test", username = "u")
    private val bravo = HostProfile(id = "id-bravo", name = "bravo", hostname = "b.test", username = "u")

    private var placed = intArrayOf(7)

    /** Runs when the widgets are listed, which a refresh does after reading the state. */
    private var onIds: (() -> Unit)? = null
    private var refuse: IllegalStateException? = null
    private var refuseId: Int? = null

    /** Each drawing, as the widget id and the hosts it was given with their state. */
    private val drawn = mutableListOf<String>()

    private val platform = object : WidgetPlatform {
        override fun ids(): IntArray {
            onIds?.also { onIds = null }?.invoke()
            return placed
        }

        override fun show(id: Int, content: WidgetContent) {
            refuse?.let { throw it }
            if (id == refuseId) throw IllegalStateException("widget $id removed")
            drawn += "$id: " + when (content) {
                is WidgetContent.Hosts -> content.hosts.joinToString { "${it.name}${if (it.connected) "*" else ""}" }
                WidgetContent.Unreadable -> "unreadable"
            }
        }
    }

    private val dispatcher = UnconfinedTestDispatcher()
    private val scope = TestScope(dispatcher)
    private val hosts = MutableStateFlow<List<HostProfile>?>(null)
    private val loadFailed = MutableStateFlow(false)
    private val sessions = MutableStateFlow<List<TerminalSession>>(emptyList())
    private val states = MutableStateFlow<Map<SessionId, ConnectionState>>(emptyMap())

    private fun started(): HostWidgets = HostWidgets(
        platform = platform,
        hosts = hosts,
        loadFailed = loadFailed,
        sessions = sessions,
        sessionStates = states,
        scope = scope.backgroundScope,
        callDispatcher = dispatcher,
    ).also { it.start() }

    private fun sessionFor(host: HostProfile, id: String): TerminalSession {
        val session = TerminalSession(SessionId(id), host.id, host.displayName, OfflineTransport(), 40, 12)
        sessions.value = sessions.value + session
        return session
    }

    @Test
    fun `nothing is drawn before the host file has been read, and every host once it has`() {
        started()
        assertThat(drawn).isEmpty()

        hosts.value = listOf(alpha, bravo)

        assertThat(drawn).containsExactly("7: alpha, bravo")
    }

    @Test
    fun `a host's row changes when its session connects and again when it drops`() {
        hosts.value = listOf(alpha, bravo)
        started()
        val session = sessionFor(bravo, "s1")

        states.value = mapOf(session.id to ConnectionState.Connecting("b.test", 22))
        states.value = mapOf(session.id to ConnectionState.Authenticating)
        states.value = mapOf(session.id to ConnectionState.Connected)
        states.value = mapOf(session.id to ConnectionState.Disconnected())

        // Connecting and authenticating draw the same rows as before, so nothing is redrawn for them.
        assertThat(drawn).containsExactly("7: alpha, bravo", "7: alpha, bravo*", "7: alpha, bravo").inOrder()
    }

    @Test
    fun `a deleted host leaves the widget and a renamed one is shown by its new name, in the list's order`() {
        hosts.value = listOf(alpha, bravo)
        started()

        hosts.value = listOf(bravo)
        hosts.value = listOf(alpha.copy(name = "buildbox"), bravo)

        assertThat(drawn).containsExactly("7: alpha, bravo", "7: bravo", "7: buildbox, bravo").inOrder()
    }

    @Test
    fun `a host file that could not be read is not drawn as having no hosts`() {
        started()

        loadFailed.value = true
        hosts.value = emptyList()

        assertThat(drawn).containsExactly("7: unreadable")
    }

    @Test
    fun `every placed widget is drawn, and none when none is placed`() {
        placed = intArrayOf()
        hosts.value = listOf(alpha)
        started()
        assertThat(drawn).isEmpty()

        placed = intArrayOf(3, 4)
        hosts.value = listOf(alpha, bravo)

        assertThat(drawn).containsExactly("3: alpha, bravo", "4: alpha, bravo").inOrder()
    }

    @Test
    fun `a refresh draws the state as it is, even when nothing changed since the last drawing`() {
        hosts.value = listOf(alpha)
        val widgets = started()

        scope.backgroundScope.launch { widgets.refresh(intArrayOf(9), "refresh") }
        scope.backgroundScope.launch { widgets.refresh(null, "system") }

        assertThat(drawn).containsExactly("7: alpha", "9: alpha", "7: alpha").inOrder()
    }

    @Test
    fun `a change that lands while a refresh is drawing is drawn after it, so the widget ends on the newest state`() {
        hosts.value = listOf(alpha)
        val widgets = started()
        drawn.clear()
        onIds = { hosts.value = listOf(alpha, bravo) }

        // Off the unconfined dispatcher, so the change's drawing runs inside the refresh rather
        // than being queued behind it, as on a device where the refresh's call is the slow one.
        scope.backgroundScope.launch(StandardTestDispatcher(scope.testScheduler)) { widgets.refresh(null, "refresh") }
        scope.testScheduler.runCurrent()

        assertThat(drawn).containsExactly("7: alpha", "7: alpha, bravo").inOrder()
    }

    @Test
    fun `a refresh asked for before the hosts are known draws once they are`() {
        val widgets = started()

        scope.backgroundScope.launch { widgets.refresh(intArrayOf(9), "system") }
        assertThat(drawn).isEmpty()
        hosts.value = listOf(alpha)

        assertThat(drawn).containsExactly("7: alpha", "9: alpha")
    }

    @Test
    fun `a drawing the system refuses does not stop later changes being drawn`() {
        hosts.value = listOf(alpha)
        refuse = IllegalStateException("widget removed")
        started()
        refuse = null

        hosts.value = listOf(alpha, bravo)

        assertThat(drawn).containsExactly("7: alpha, bravo")
    }

    @Test
    fun `a widget the system refuses does not keep the others from being drawn`() {
        placed = intArrayOf(3, 4, 5)
        refuseId = 4
        hosts.value = listOf(alpha)

        started()

        assertThat(drawn).containsExactly("3: alpha", "5: alpha").inOrder()
    }
}
