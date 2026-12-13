package dev.wadackel.limenty.data

import java.util.UUID

/**
 * A saved connection target.
 *
 * This is deliberately small: no folders, ordering, favourites or tags, because the
 * expected host count is a handful and every one of those would be a feature to maintain.
 * The password lives in [CredentialStore], never here.
 */
data class HostProfile(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val hostname: String,
    val username: String,
    val port: Int = DEFAULT_PORT,
    /**
     * Whether [hostname] is the Bonjour name of an `_ssh._tcp` service rather than a DNS name or an
     * address. Such a host is looked up on the current network at every connection, so the
     * address DHCP happens to give it today is never what is saved.
     */
    val lan: Boolean = false,
    /**
     * Whether a password that signed in is kept on the device. Off, the host asks for it at every
     * connection and nothing is ever stored for it.
     */
    val keepsPassword: Boolean = true,
) {
    /**
     * What the list calls this host.
     *
     * A blank name falls back to the machine's own part of the address rather than the whole of
     * it: the form shows that short form as the name it will use, and a tailnet's suffix repeated
     * on the line below is not a name anyone chose. A service name is already the name someone
     * chose, and cutting it at a dot turned `alice.smith’s Mac` into `alice`.
     */
    val displayName: String get() = name.ifBlank { machineName }.ifBlank { hostname }

    /** The part of [hostname] that names the machine. */
    val machineName: String get() = if (lan) hostname else shortHostName(hostname)

    companion object {
        const val DEFAULT_PORT = 22
    }
}

/**
 * Whether [other] reaches the same account at the same place, which is what a password belongs
 * to. The name is a label and is not part of it.
 */
fun HostProfile.sameDestinationAs(other: HostProfile): Boolean = hostname == other.hostname && username == other.username && port == other.port

/**
 * The other saved hosts that reach the same hostname and port as [host], and so share its trusted
 * key: keys are remembered per address, not per profile.
 */
fun List<HostProfile>.sharingTrustedKeyWith(host: HostProfile): List<HostProfile> = filter { it.id != host.id && it.hostname == host.hostname && it.port == host.port }

/**
 * The machine's own part of [hostname]: its first label for a DNS name, the whole of it for an IP
 * literal. An address has no part that names the machine, and cutting `10.0.2.2` at its first dot
 * named the host `10`.
 */
fun shortHostName(hostname: String): String {
    val literal = ':' in hostname || hostname.all { it.isDigit() || it == '.' }
    return if (literal) hostname else hostname.substringBefore('.')
}
