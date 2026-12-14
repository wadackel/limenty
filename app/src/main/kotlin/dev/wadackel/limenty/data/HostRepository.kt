package dev.wadackel.limenty.data

import android.content.Context
import dev.wadackel.limenty.core.common.log.LogTags
import dev.wadackel.limenty.core.common.log.TermLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** What became of a save, as far as the screen that asked for it needs to know. */
sealed interface SaveOutcome {
    data object Saved : SaveOutcome

    data class Failed(val cause: Throwable) : SaveOutcome
}

/**
 * Persists host profiles as a small JSON file.
 *
 * A handful of records with no querying does not justify a database; a file that can be read at
 * a glance is easier to reason about when a saved host misbehaves.
 */
class HostRepository(
    context: Context,
    private val credentials: CredentialStore,
    scope: CoroutineScope,
) {
    private val log = TermLog.logger(LogTags.STORAGE)

    // Resolved on first use, not here: `filesDir` creates the directory if it is missing, which
    // is a disk read and a disk write on the thread that built the container.
    private val file by lazy { File(context.filesDir, FILE_NAME) }

    /** One writer at a time, so two saves cannot each write the list the other started from. */
    private val mutex = Mutex()

    /**
     * Null until the file has been read, rather than an empty list.
     *
     * An empty list would be indistinguishable from "this device has no hosts", and a screen that
     * cannot tell the two apart draws the empty state over hosts that are about to appear.
     */
    private val _hosts = MutableStateFlow<List<HostProfile>?>(null)
    val hosts: StateFlow<List<HostProfile>?> = _hosts.asStateFlow()

    private val _loadFailed = MutableStateFlow(false)

    /**
     * Whether the file was there and could not be read. [hosts] is then an empty list, the same as
     * for a device with no hosts, and whoever must not mistake the one for the other asks here.
     */
    val loadFailed: StateFlow<Boolean> = _loadFailed.asStateFlow()

    // The hop to IO is inside the coroutine rather than on `async`, so a caller that hands over a
    // scope it controls can decide when the read is allowed to start. `async(Dispatchers.IO)`
    // would take that away, and the ordering below is the thing most worth being able to test.
    private val loading: Deferred<Unit> = scope.async {
        val stored = withContext(Dispatchers.IO) { load() }
        // Before the list is published, so that whoever sees the empty list can already ask why.
        _loadFailed.value = stored == null
        _hosts.value = stored.orEmpty()
        log.i("host.loaded", "hosts" to stored.orEmpty().size)
    }

    /**
     * Waits for the first read, so nothing writes a list it has not seen.
     *
     * Every mutation here is a read-modify-write over the published list. Without this a save
     * arriving before the read finished would persist a list of one and take every host already
     * on disk with it.
     */
    suspend fun awaitLoaded() {
        loading.await()
    }

    /**
     * Saves the profile, and forgets the stored password when the save says it must: [forgetPassword]
     * was asked for, the host now asks every time, or the destination changed.
     *
     * The rules live here rather than in the form so that no caller can save a new destination and
     * leave the old password bound to it. The password goes first: if the profile write then fails,
     * what is lost is a password the user can type again, and never an old password sitting beside
     * a destination it was not typed for. A password that cannot be removed fails the save.
     *
     * The published list changes only after the write succeeded. Publishing first left the list
     * showing a host that a restart could not find.
     */
    suspend fun upsert(host: HostProfile, forgetPassword: Boolean = false): SaveOutcome = withContext(Dispatchers.IO) {
        awaitLoaded()
        mutex.withLock {
            val updated = _hosts.value.orEmpty().toMutableList()
            val index = updated.indexOfFirst { it.id == host.id }
            val previous = updated.getOrNull(index)
            if (index >= 0) updated[index] = host else updated += host

            val mustForget = forgetPassword || !host.keepsPassword ||
                (previous != null && !host.sameDestinationAs(previous))
            if (mustForget) {
                val failure = credentials.forget(host.id).exceptionOrNull()
                if (failure != null) return@withLock SaveOutcome.Failed(failure)
            }

            val failure = persist(updated).exceptionOrNull()
            if (failure != null) {
                log.e(failure, "host.persistFailed", "hostId" to host.id)
                return@withLock SaveOutcome.Failed(failure)
            }
            // The file now holds this list, so what it held before is no longer something unread.
            _loadFailed.value = false
            _hosts.value = updated
            log.i("host.saved", "hostId" to host.id, "name" to host.name)
            SaveOutcome.Saved
        }
    }

    /**
     * Removes a host, or leaves it where it is and says so.
     *
     * The row staying in the list is most of what tells the user a delete did not happen, but the
     * caller needs the answer too: deletion takes the trusted host key with it, and dropping that
     * for a host still on the list would leave it asking about a fingerprint it had already been
     * told to trust.
     */
    suspend fun delete(hostId: String): Result<Unit> = withContext(Dispatchers.IO) {
        awaitLoaded()
        mutex.withLock {
            val remaining = _hosts.value.orEmpty().filterNot { it.id == hostId }
            val failure = persist(remaining).exceptionOrNull()
            if (failure != null) {
                log.e(failure, "host.persistFailed", "hostId" to hostId)
                return@withLock Result.failure(failure)
            }
            _loadFailed.value = false
            _hosts.value = remaining
            // The credential goes with the profile so a re-added host is genuinely new rather than
            // silently inheriting old trust.
            credentials.forget(hostId)
            log.i("host.deleted", "hostId" to hostId)
            Result.success(Unit)
        }
    }

    /** Hosts whose kept password was deleted because the screen lock changed, until they type one. */
    val lostPasswords: StateFlow<Set<String>> get() = credentials.lostHosts

    /**
     * What a connection may use, from the passwords the last unlock opened. The store takes its own
     * lock and checks the key before answering, which is why this is off the main thread — and why
     * only a connection reads it: a screen that shows a host never needs the password itself.
     */
    suspend fun passwordFor(hostId: String): StoredPassword = withContext(Dispatchers.IO) {
        credentials.load(hostId)
    }

    /** Whether a password is kept, read without decrypting it. */
    suspend fun isPasswordKept(hostId: String): Boolean = withContext(Dispatchers.IO) {
        credentials.isStored(hostId)
    }

    /**
     * Keeps a password that has just signed in at [dialled], or says why it could not.
     *
     * The host is read again here rather than trusted from the caller: a connection takes seconds,
     * and a host deleted, switched to asking, or moved elsewhere in that time must not get a
     * credential stored for it. The password was typed for [dialled]'s destination, so it is kept
     * only while the saved host still reaches the same one. The answer matters even though the
     * connection is already up, because a password that worked and failed to store is a prompt the
     * user will meet again, and nothing else says so.
     */
    suspend fun keepPassword(dialled: HostProfile, password: String): Result<Unit> = withContext(Dispatchers.IO) {
        awaitLoaded()
        mutex.withLock {
            val host = _hosts.value.orEmpty().firstOrNull { it.id == dialled.id }
            if (host == null || !host.keepsPassword || !host.sameDestinationAs(dialled) || password.isEmpty()) {
                return@withLock Result.success(Unit)
            }
            // Nothing can be kept without a screen lock to bind the key to, and the answer is not a
            // failure: the host was told as much when it asked, and a notice about a password that
            // could never have been kept would be the same message on every connection.
            if (!credentials.canKeep()) {
                log.i("credential.keepSkipped", "reason" to "noScreenLock")
                credentials.settleLostMark(host.id)
                return@withLock Result.success(Unit)
            }
            credentials.save(host.id, password).also { credentials.settleLostMark(host.id) }
        }
    }

    /** Drops a stored password the server has refused, so the next connection asks instead of failing again. */
    suspend fun forgetPassword(hostId: String): Result<Unit> = withContext(Dispatchers.IO) {
        mutex.withLock { credentials.forget(hostId) }
    }

    suspend fun host(hostId: String): HostProfile? {
        awaitLoaded()
        return _hosts.value.orEmpty().firstOrNull { it.id == hostId }
    }

    /** The saved hosts, or null when the file exists and could not be read. */
    private fun load(): List<HostProfile>? = runCatching {
        if (!file.exists()) return emptyList()
        val array = JSONArray(file.readText())
        (0 until array.length()).map { index ->
            val item = array.getJSONObject(index)
            HostProfile(
                id = item.getString("id"),
                name = item.getString("name"),
                hostname = item.getString("hostname"),
                username = item.getString("username"),
                port = item.optInt("port", HostProfile.DEFAULT_PORT),
                lan = item.optBoolean("lan", false),
                // Absent in a file written before the setting existed: those hosts already keep a
                // password, and asking instead would change what they do without being told.
                keepsPassword = item.optBoolean("keepsPassword", true),
            )
        }
    }.onFailure { log.e(it, "host.loadFailed") }.getOrNull()

    private fun persist(hosts: List<HostProfile>): Result<Unit> = runCatching {
        val array = JSONArray()
        hosts.forEach { host ->
            array.put(
                JSONObject()
                    .put("id", host.id)
                    .put("name", host.name)
                    .put("hostname", host.hostname)
                    .put("username", host.username)
                    .put("port", host.port)
                    .put("lan", host.lan)
                    .put("keepsPassword", host.keepsPassword),
            )
        }
        file.writeTextAtomically(array.toString())
    }

    private companion object {
        const val FILE_NAME = "hosts.json"
    }
}
