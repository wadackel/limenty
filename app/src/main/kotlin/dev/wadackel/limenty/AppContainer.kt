package dev.wadackel.limenty

import android.app.KeyguardManager
import android.content.Context
import android.content.pm.ShortcutManager
import dev.wadackel.limenty.core.common.log.LogTags
import dev.wadackel.limenty.core.common.log.TermLog
import dev.wadackel.limenty.core.session.ConnectionManager
import dev.wadackel.limenty.core.session.SessionId
import dev.wadackel.limenty.core.transport.SshTransport
import dev.wadackel.limenty.data.AndroidKnownHostsStore
import dev.wadackel.limenty.data.CredentialStore
import dev.wadackel.limenty.data.HostRepository
import dev.wadackel.limenty.data.LanDiscovery
import dev.wadackel.limenty.data.TerminalSettings
import dev.wadackel.limenty.lock.AppLock
import dev.wadackel.limenty.lock.LockAfter
import dev.wadackel.limenty.shortcut.HostShortcuts
import dev.wadackel.limenty.shortcut.SystemShortcuts
import dev.wadackel.limenty.widget.HostWidgets
import dev.wadackel.limenty.widget.SystemWidgets
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Manual dependency wiring.
 *
 * A DI framework would add annotation processing and a build-time indirection for a graph that is
 * this small and this stable; the container is read once at startup and never mutated.
 *
 * It is held by the Application, not by an Activity, because the connection manager must outlive
 * every screen.
 */
class AppContainer(context: Context) {
    private val applicationContext = context.applicationContext

    /**
     * Where work that must not die with a screen runs: reading the stores at startup, fetching a
     * password before a handshake, saving and deleting a host.
     *
     * Nothing cancels it, and nothing should. A composition's scope was what these used to run on,
     * and an activity destroyed between the Keystore read and the handshake left a session that
     * never connected behind an overlay that never resolved.
     */
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val _notice = MutableStateFlow<String?>(null)

    /**
     * The last failure worth telling the user about, until they dismiss it.
     *
     * It lives here rather than in a composable's state because the work that produces it runs on
     * [scope]: a failure raised while no screen is composed would otherwise be published to
     * nobody, which is the silence these messages exist to end.
     */
    val notice: StateFlow<String?> = _notice.asStateFlow()

    fun report(message: String) {
        _notice.value = message
    }

    fun dismissNotice() {
        _notice.value = null
    }

    private val _awaitingPassword = MutableStateFlow<Set<SessionId>>(emptySet())

    /**
     * The sessions that were never dialled because a password has to be typed first.
     *
     * Such a session is still Idle, which is also what one about to connect looks like, so the
     * state alone cannot tell the screen to draw the question and not the progress. It lives here
     * rather than in the screen because a fold or a rotation recreates the activity, and a session
     * left Idle with no record of why would sit behind the connecting overlay for good.
     */
    val awaitingPassword: StateFlow<Set<SessionId>> = _awaitingPassword.asStateFlow()

    fun awaitPassword(id: SessionId) {
        _awaitingPassword.update { it + id }
    }

    fun stopAwaitingPassword(id: SessionId) {
        _awaitingPassword.update { it - id }
    }

    val credentials = CredentialStore(applicationContext)
    val hosts = HostRepository(applicationContext, credentials, scope)
    val settings = TerminalSettings(applicationContext, scope)

    /**
     * Held here rather than by a screen: it has to outlive every one of them, and it is the one
     * place that decides whether a password can be read or a session shown.
     *
     * The lock time is read from the loaded settings and falls back to the default until they have
     * arrived, so that returning to the app never waits on the disk to decide whether it is locked.
     */
    val lock = AppLock(
        credentials = credentials,
        scope = scope,
        lockAfterMillis = { (settings.values.value?.lockAfter ?: LockAfter.Default).millis },
        deviceSecure = { applicationContext.getSystemService(KeyguardManager::class.java).isDeviceSecure },
    )
    val knownHosts = AndroidKnownHostsStore(applicationContext)
    val lan = LanDiscovery(applicationContext, scope)
    val typefaces = dev.wadackel.limenty.terminal.TerminalTypefaces(applicationContext)
    val hostKeyPrompt = HostKeyPrompt()

    init {
        lock.start()
        // Before anything reads: the old format and its key go, a key lost to a changed screen lock
        // is noticed, and the hosts that owe an explanation are known by the time one is asked.
        scope.launch(Dispatchers.IO) {
            runCatching { credentials.reconcile() }
                .onFailure { TermLog.logger(LogTags.STORAGE).e(it, "credential.reconcileFailed") }
        }
    }

    val connections = ConnectionManager(
        transportFactory = { session, _ -> SshTransport(hostKeyPrompt.forConnection(session.value), knownHosts) },
    )

    /** Watches the hosts and the connections, so nothing that changes either has to remember to tell it. */
    val shortcuts = HostShortcuts(
        context = applicationContext,
        platform = SystemShortcuts(applicationContext.getSystemService(ShortcutManager::class.java)),
        hosts = hosts.hosts,
        sessions = connections.sessions,
        sessionStates = connections.sessionStates,
        scope = scope,
    ).also { it.start() }

    /** The same watch for the home-screen widgets; its first drawing is what a start of the app corrects. */
    val widgets = HostWidgets(
        platform = SystemWidgets(applicationContext),
        hosts = hosts.hosts,
        loadFailed = hosts.loadFailed,
        sessions = connections.sessions,
        sessionStates = connections.sessionStates,
        scope = scope,
    ).also { it.start() }
}
