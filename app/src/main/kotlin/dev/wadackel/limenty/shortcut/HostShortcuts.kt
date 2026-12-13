package dev.wadackel.limenty.shortcut

import android.content.Context
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.drawable.Icon
import dev.wadackel.limenty.core.common.log.LogTags
import dev.wadackel.limenty.core.common.log.TermLog
import dev.wadackel.limenty.core.session.SessionId
import dev.wadackel.limenty.core.session.TerminalSession
import dev.wadackel.limenty.core.transport.ConnectionState
import dev.wadackel.limenty.data.HostProfile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What a shortcut says when its host is gone; the app says the same when it is handed an id it does not know. */
const val DELETED_HOST_MESSAGE = "This host was deleted from Limenty."

/** The calls [HostShortcuts] makes on the system, apart so a test can see their arguments. */
interface ShortcutPlatform {
    fun canPin(): Boolean

    fun push(info: ShortcutInfo)

    fun update(infos: List<ShortcutInfo>)

    fun disable(ids: List<String>, message: String)

    fun removeDynamic(ids: List<String>)

    fun requestPin(info: ShortcutInfo)
}

/** The platform's own [ShortcutManager]; a device without one gets a platform that offers nothing. */
class SystemShortcuts(private val manager: ShortcutManager?) : ShortcutPlatform {
    override fun canPin() = manager?.isRequestPinShortcutSupported == true

    override fun push(info: ShortcutInfo) {
        manager?.pushDynamicShortcut(info)
    }

    override fun update(infos: List<ShortcutInfo>) {
        manager?.updateShortcuts(infos)
    }

    override fun disable(ids: List<String>, message: String) {
        manager?.disableShortcuts(ids, message)
    }

    override fun removeDynamic(ids: List<String>) {
        manager?.removeDynamicShortcuts(ids)
    }

    override fun requestPin(info: ShortcutInfo) {
        manager?.requestPinShortcut(info, null)
    }
}

/**
 * Keeps the launcher's shortcuts in step with the hosts, and is the only code that calls
 * [ShortcutManager].
 *
 * It watches the app's own state rather than being called by what changes it, so a path that
 * connects or deletes a host cannot forget it:
 * - a session that becomes connected puts its host first in the dynamic shortcuts, which is the
 *   list the launcher shows when the icon is held. The platform keeps the order and the cap, so
 *   there is no list of ours to store or to migrate;
 * - a host that leaves the saved list takes its dynamic shortcut with it and disables the pinned
 *   one, which stays where the owner put it and says why when it is tapped;
 * - a host renamed gets its label and its letter changed together, wherever it is shown.
 *
 * A shortcut's id is the host's id, so one host is one shortcut however many places it is shown.
 */
class HostShortcuts(
    private val context: Context,
    private val platform: ShortcutPlatform,
    private val hosts: StateFlow<List<HostProfile>?>,
    private val sessions: StateFlow<List<TerminalSession>>,
    private val sessionStates: StateFlow<Map<SessionId, ConnectionState>>,
    private val scope: CoroutineScope,
    // Every call is an IPC to the system, which strict mode flags on the main thread.
    private val callDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val iconOf: (displayName: String) -> Icon = { hostShortcutIcon(it, context.resources.displayMetrics.density) },
) {
    private val log = TermLog.logger(LogTags.SHORTCUT)

    fun start() {
        scope.launch { watchConnections() }
        scope.launch { watchHosts() }
    }

    /** Whether the launcher can pin a shortcut, which decides whether the menu offers to. */
    fun canPin(): Boolean = platform.canPin()

    /** Asks the launcher to pin [host]; its own confirmation is the only feedback. */
    fun requestPin(host: HostProfile) {
        scope.launch {
            if (attempt("requestPinShortcut") { platform.requestPin(info(host)) }) {
                log.i("shortcut.pinRequested", "host" to host.displayName)
            }
        }
    }

    // A session that was already connected when this started is not a new connection, and one that
    // reconnects under the same id is, so the ids are forgotten as soon as they stop being connected.
    private suspend fun watchConnections() {
        val announced = mutableSetOf<SessionId>()
        sessionStates.collect { states ->
            announced.retainAll { states[it] is ConnectionState.Connected }
            val arrived = states.filter { (id, state) -> state is ConnectionState.Connected && id !in announced }.keys
            arrived.forEach { id ->
                announced += id
                val hostId = sessions.value.firstOrNull { it.id == id }?.hostId ?: return@forEach
                val host = hosts.value?.firstOrNull { it.id == hostId } ?: return@forEach
                push(host)
            }
        }
    }

    // The first list is only the baseline. A host file that could not be read publishes an empty
    // list, and taking that for "every host was deleted" would grey out every pinned shortcut.
    private suspend fun watchHosts() {
        var previous: List<HostProfile>? = null
        hosts.filterNotNull().collect { current ->
            val before = previous
            previous = current
            if (before == null) return@collect
            val remaining = current.mapTo(mutableSetOf()) { it.id }
            val gone = before.map { it.id }.filter { it !in remaining }
            val renamed = current.filter { host ->
                before.firstOrNull { it.id == host.id }?.let { it.displayName != host.displayName } == true
            }
            if (gone.isNotEmpty()) remove(gone)
            if (renamed.isNotEmpty()) update(renamed)
        }
    }

    private suspend fun push(host: HostProfile) {
        if (attempt("pushDynamicShortcut") { platform.push(info(host)) }) {
            log.i("shortcut.pushed", "host" to host.displayName)
        }
    }

    private suspend fun update(renamed: List<HostProfile>) {
        // Label and letter in one call: a new name over the old letter would read as another host.
        if (attempt("updateShortcuts") { platform.update(renamed.map(::info)) }) {
            log.i("shortcut.updated", "count" to renamed.size)
        }
    }

    private suspend fun remove(ids: List<String>) {
        if (attempt("disableShortcuts") { platform.disable(ids, DELETED_HOST_MESSAGE) }) {
            log.i("shortcut.disabled", "count" to ids.size)
        }
        // After the disabling, which is what turns a pinned copy grey; the recent entry goes either way.
        attempt("removeDynamicShortcuts") { platform.removeDynamic(ids) }
    }

    private fun info(host: HostProfile): ShortcutInfo = ShortcutInfo.Builder(context, host.id)
        .setShortLabel(host.displayName)
        .setLongLabel(host.displayName)
        .setIcon(iconOf(host.displayName))
        .setIntent(openHostIntent(context, host.id))
        .build()

    /**
     * Runs [call] off the main thread and keeps a refusal from reaching the connection that caused
     * it: the platform throws when an app in the background has used up its calls, which a
     * connection finishing after the user went Home can do.
     */
    private suspend fun attempt(name: String, call: () -> Unit): Boolean = try {
        withContext(callDispatcher) { call() }
        true
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Exception) {
        log.w(failure, "shortcut.publishFailed", "call" to name)
        false
    }
}
