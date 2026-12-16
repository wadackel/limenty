package dev.wadackel.limenty.widget

import com.google.common.truth.Truth.assertThat
import dev.wadackel.limenty.OfflineTransport
import dev.wadackel.limenty.core.session.SessionId
import dev.wadackel.limenty.core.session.TerminalSession
import dev.wadackel.limenty.core.transport.ConnectionState
import dev.wadackel.limenty.data.HostProfile
import org.junit.Test

class WidgetContentTest {
    private val alpha = HostProfile(id = "id-alpha", name = "alpha", hostname = "a.example.ts.net", username = "ada")
    private val bravo = HostProfile(id = "id-bravo", name = "", hostname = "bravo.example.ts.net", username = "")

    private fun session(host: HostProfile, id: String) = TerminalSession(SessionId(id), host.id, host.displayName, OfflineTransport(), 40, 12)

    @Test
    fun `hosts keep the list's order and show the name the list shows, with the whole address`() {
        val content = widgetContent(listOf(bravo, alpha), loadFailed = false, sessions = emptyList(), states = emptyMap())

        assertThat(content).isEqualTo(
            WidgetContent.Hosts(
                listOf(
                    WidgetHost("id-bravo", "bravo", "bravo.example.ts.net", connected = false),
                    WidgetHost("id-alpha", "alpha", "ada@a.example.ts.net", connected = false),
                ),
            ),
        )
    }

    @Test
    fun `a host is connected only while one of its sessions is`() {
        val connected = session(alpha, "s1")
        val dropped = session(alpha, "s2")
        val connecting = session(bravo, "s3")

        val content = widgetContent(
            listOf(alpha, bravo),
            loadFailed = false,
            sessions = listOf(connected, dropped, connecting),
            states = mapOf(
                connected.id to ConnectionState.Connected,
                dropped.id to ConnectionState.Disconnected(),
                connecting.id to ConnectionState.Connecting("bravo.example.ts.net", 22),
            ),
        ) as WidgetContent.Hosts

        assertThat(content.hosts.map { it.connected }).containsExactly(true, false).inOrder()
    }

    @Test
    fun `an unreadable host file is told apart from a device with no hosts`() {
        assertThat(widgetContent(emptyList(), loadFailed = true, sessions = emptyList(), states = emptyMap()))
            .isEqualTo(WidgetContent.Unreadable)
        assertThat(widgetContent(emptyList(), loadFailed = false, sessions = emptyList(), states = emptyMap()))
            .isEqualTo(WidgetContent.Hosts(emptyList()))
    }
}
