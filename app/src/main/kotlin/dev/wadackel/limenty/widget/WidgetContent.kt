package dev.wadackel.limenty.widget

import dev.wadackel.limenty.core.session.SessionId
import dev.wadackel.limenty.core.session.TerminalSession
import dev.wadackel.limenty.core.transport.ConnectionState
import dev.wadackel.limenty.data.HostProfile

/** One host as the widget shows it: who it is and whether it is connected, nothing of its session. */
data class WidgetHost(
    val id: String,
    val name: String,
    val address: String,
    val connected: Boolean,
)

sealed interface WidgetContent {
    /** The saved hosts in the host list's order; empty on a device with none. */
    data class Hosts(val hosts: List<WidgetHost>) : WidgetContent

    /** The host file is there and could not be read, which must not read as "no hosts". */
    data object Unreadable : WidgetContent
}

/**
 * What the widget shows for the app's state.
 *
 * A host is connected when one of its sessions is; a session still connecting, or one that dropped,
 * is not. Taken from the same lists the host list draws from, so the two cannot disagree.
 */
fun widgetContent(
    hosts: List<HostProfile>,
    loadFailed: Boolean,
    sessions: List<TerminalSession>,
    states: Map<SessionId, ConnectionState>,
): WidgetContent {
    if (loadFailed && hosts.isEmpty()) return WidgetContent.Unreadable
    val connectedHosts = sessions
        .filter { states[it.id] is ConnectionState.Connected }
        .mapTo(mutableSetOf()) { it.hostId }
    return WidgetContent.Hosts(
        hosts.map { host ->
            WidgetHost(
                id = host.id,
                name = host.displayName,
                address = if (host.username.isEmpty()) host.hostname else "${host.username}@${host.hostname}",
                connected = host.id in connectedHosts,
            )
        },
    )
}
