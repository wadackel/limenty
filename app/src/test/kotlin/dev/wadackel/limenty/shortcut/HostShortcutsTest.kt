package dev.wadackel.limenty.shortcut

import android.app.Application
import android.content.Context
import android.content.pm.ShortcutInfo
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import dev.wadackel.limenty.OfflineTransport
import dev.wadackel.limenty.core.session.SessionId
import dev.wadackel.limenty.core.session.TerminalSession
import dev.wadackel.limenty.core.transport.ConnectionState
import dev.wadackel.limenty.data.HostProfile
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * What the launcher is told as hosts connect, are renamed and are deleted: the calls made on the
 * system and their arguments, in order. How the platform then ranks and caps them is its own, and
 * is seen on the emulator.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
@OptIn(ExperimentalCoroutinesApi::class)
class HostShortcutsTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    private val alpha = HostProfile(id = "id-alpha", name = "alpha", hostname = "a.test", username = "u")
    private val bravo = HostProfile(id = "id-bravo", name = "bravo", hostname = "b.test", username = "u")

    /** One line per call on the system, with the ids or the message it carried. */
    private val calls = mutableListOf<String>()

    /** The names an icon was drawn for, in order. */
    private val drawn = mutableListOf<String>()
    private val infos = mutableListOf<ShortcutInfo>()
    private var pinSupported = true
    private var refuse: IllegalStateException? = null

    private val platform = object : ShortcutPlatform {
        override fun canPin() = pinSupported

        override fun push(info: ShortcutInfo) = record("push ${info.id}", info)

        override fun update(infos: List<ShortcutInfo>) = record("update ${infos.joinToString { it.id }}", *infos.toTypedArray())

        override fun disable(ids: List<String>, message: String) = record("disable ${ids.joinToString()} '$message'")

        override fun removeDynamic(ids: List<String>) = record("removeDynamic ${ids.joinToString()}")

        override fun requestPin(info: ShortcutInfo) = record("pin ${info.id}", info)

        private fun record(call: String, vararg given: ShortcutInfo) {
            refuse?.let { throw it }
            calls += call
            infos += given
        }
    }

    private val dispatcher = UnconfinedTestDispatcher()
    private val scope = TestScope(dispatcher)
    private val hosts = MutableStateFlow<List<HostProfile>?>(null)
    private val sessions = MutableStateFlow<List<TerminalSession>>(emptyList())
    private val states = MutableStateFlow<Map<SessionId, ConnectionState>>(emptyMap())

    private fun started(): HostShortcuts = HostShortcuts(
        context = context,
        platform = platform,
        hosts = hosts,
        sessions = sessions,
        sessionStates = states,
        scope = scope.backgroundScope,
        callDispatcher = dispatcher,
        iconOf = { name ->
            drawn += name
            hostShortcutIcon(name, 1f)
        },
    ).also { it.start() }

    private fun sessionFor(host: HostProfile, id: String): TerminalSession {
        val session = TerminalSession(SessionId(id), host.id, host.displayName, OfflineTransport(), 40, 12)
        sessions.value = sessions.value + session
        return session
    }

    private fun states(vararg entries: Pair<TerminalSession, ConnectionState>) {
        states.value = entries.associate { (session, state) -> session.id to state }
    }

    @Test
    fun `a session that becomes connected is pushed once, however often the state is announced again`() {
        hosts.value = listOf(alpha, bravo)
        started()
        val first = sessionFor(alpha, "s1")
        val second = sessionFor(bravo, "s2")

        states(first to ConnectionState.Connected)
        states(first to ConnectionState.Connected, second to ConnectionState.Connected)
        states(first to ConnectionState.Connected, second to ConnectionState.Connected)

        assertThat(calls).containsExactly("push id-alpha", "push id-bravo").inOrder()
    }

    @Test
    fun `a connection that is still being made or that failed puts nothing on the launcher`() {
        hosts.value = listOf(alpha)
        started()
        val session = sessionFor(alpha, "s1")

        states(session to ConnectionState.Connecting("a.test", 22))
        states(session to ConnectionState.Authenticating)
        states(session to ConnectionState.Disconnected())

        assertThat(calls).isEmpty()
    }

    @Test
    fun `a host that connects again after its session ended is pushed again`() {
        hosts.value = listOf(alpha, bravo)
        started()
        val first = sessionFor(alpha, "s1")
        val second = sessionFor(bravo, "s2")
        states(first to ConnectionState.Connected)
        states(first to ConnectionState.Connected, second to ConnectionState.Connected)

        states(first to ConnectionState.Disconnected(), second to ConnectionState.Connected)
        states(first to ConnectionState.Connected, second to ConnectionState.Connected)

        assertThat(calls).containsExactly("push id-alpha", "push id-bravo", "push id-alpha").inOrder()
    }

    @Test
    fun `the shortcut carries the host id in an intent for the alias and nothing else`() {
        hosts.value = listOf(alpha)
        started()
        val session = sessionFor(alpha, "s1")

        states(session to ConnectionState.Connected)

        val shortcut = infos.single()
        val intent = shortcut.intent!!
        assertThat(intent.action).isEqualTo(ACTION_OPEN_HOST)
        assertThat(intent.component!!.className).isEqualTo(OPEN_HOST_ALIAS)
        assertThat(intent.extras!!.keySet()).containsExactly(EXTRA_HOST_ID)
        assertThat(intent.getStringExtra(EXTRA_HOST_ID)).isEqualTo("id-alpha")
        assertThat(shortcut.shortLabel.toString()).isEqualTo("alpha")
        assertThat(shortcut.longLabel.toString()).isEqualTo("alpha")
    }

    @Test
    fun `a host that leaves the saved list is disabled with the deleted message and loses its recent entry`() {
        hosts.value = listOf(alpha, bravo)
        started()

        hosts.value = listOf(bravo)

        assertThat(calls).containsExactly(
            "disable id-alpha '$DELETED_HOST_MESSAGE'",
            "removeDynamic id-alpha",
        ).inOrder()
        assertThat(DELETED_HOST_MESSAGE).isEqualTo("This host was deleted from Limenty.")
    }

    @Test
    fun `the list the first read publishes disables nothing, even an empty one from a file that could not be read`() {
        started()

        hosts.value = emptyList()
        hosts.value = listOf(alpha)

        assertThat(calls).isEmpty()
    }

    @Test
    fun `a rename changes the label and the letter together, an edit of the address changes nothing`() {
        hosts.value = listOf(alpha, bravo)
        started()

        hosts.value = listOf(alpha.copy(hostname = "elsewhere.test"), bravo)
        assertThat(calls).isEmpty()
        hosts.value = listOf(alpha.copy(name = "buildbox"), bravo)

        assertThat(calls).containsExactly("update id-alpha")
        assertThat(infos.single().shortLabel.toString()).isEqualTo("buildbox")
        assertThat(infos.single().longLabel.toString()).isEqualTo("buildbox")
        assertThat(drawn).containsExactly("buildbox")
    }

    @Test
    fun `pinning offers the host's own shortcut, so a host already in the recent list is pinned as that one`() {
        hosts.value = listOf(alpha)
        val shortcuts = started()

        shortcuts.requestPin(alpha)

        assertThat(calls).containsExactly("pin id-alpha")
        assertThat(infos.single().intent!!.getStringExtra(EXTRA_HOST_ID)).isEqualTo("id-alpha")
    }

    @Test
    fun `the launcher's refusal after the user went Home does not stop later connections being pushed`() {
        hosts.value = listOf(alpha, bravo)
        started()
        val first = sessionFor(alpha, "s1")
        val second = sessionFor(bravo, "s2")

        refuse = IllegalStateException("rate limit")
        states(first to ConnectionState.Connected)
        refuse = null
        states(first to ConnectionState.Connected, second to ConnectionState.Connected)

        assertThat(calls).containsExactly("push id-bravo")
    }

    @Test
    fun `pinning is offered only where the launcher can pin`() {
        val shortcuts = started()
        assertThat(shortcuts.canPin()).isTrue()

        pinSupported = false

        assertThat(shortcuts.canPin()).isFalse()
    }
}
