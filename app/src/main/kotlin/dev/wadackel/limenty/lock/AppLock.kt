package dev.wadackel.limenty.lock

import android.os.SystemClock
import dev.wadackel.limenty.core.common.log.LogTags
import dev.wadackel.limenty.core.common.log.TermLog
import dev.wadackel.limenty.data.CredentialStore
import dev.wadackel.limenty.data.UnlockResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume

/** What the system's authentication sheet came to. */
sealed interface Authentication {
    data object Succeeded : Authentication

    /** Cancelled, dismissed, locked out, or unavailable; [code] is the platform's error code. */
    data class Declined(val code: Int) : Authentication {
        /**
         * Whether a person turned the sheet down, as opposed to the system taking it away because
         * the app went to the background or another one opened. Only the first is an answer.
         */
        val byUser: Boolean get() = code != ERROR_CANCELED_BY_SYSTEM

        private companion object {
            /** `BiometricPrompt.BIOMETRIC_ERROR_CANCELED`. */
            const val ERROR_CANCELED_BY_SYSTEM = 5
        }
    }
}

/**
 * Shows the system's authentication sheet. Implemented by the activity, which is what the platform
 * needs to put it over: the lock lives in the container, which has no window.
 */
interface UnlockPrompt {
    /** Calls [onResult] exactly once, on the main thread. */
    fun authenticate(onResult: (Authentication) -> Unit)
}

/**
 * The app lock: [LockController]'s answer to "is it locked", the passwords held while it is not,
 * and the way back in.
 *
 * One lock for the whole app. A press that needs the app open asks [requestUnlock] and carries on
 * with what was pressed once it is, so there is no second prompt for the second host.
 */
class AppLock(
    private val credentials: CredentialStore,
    private val scope: CoroutineScope,
    lockAfterMillis: () -> Long,
    private val deviceSecure: () -> Boolean,
    clock: () -> Long = SystemClock::elapsedRealtime,
) {
    private val log = TermLog.logger(LogTags.LIFECYCLE)

    private val controller = LockController(
        scope = scope,
        clock = clock,
        lockAfterMillis = lockAfterMillis,
        onLock = credentials::lock,
        onLocked = { reason -> log.i("lock.locked", "reason" to reason.logName) },
    )

    val locked: StateFlow<Boolean> = controller.locked
    val foregrounds: StateFlow<Int> = controller.foregrounds

    private val _hasScreenLock = MutableStateFlow(deviceSecure())

    /** Whether the device has a secure screen lock, as of the last time the app came to the front. */
    val hasScreenLock: StateFlow<Boolean> = _hasScreenLock.asStateFlow()

    /** Set by the activity that can show the sheet, and cleared when it goes. */
    @Volatile
    var prompt: UnlockPrompt? = null

    private class Waiter(val onUnlocked: () -> Unit, val onCancelled: (byUser: Boolean) -> Unit)

    /** How a request ended. */
    private sealed interface Outcome {
        data object Unlocked : Outcome

        data class Stayed(val byUser: Boolean) : Outcome
    }

    private val waiters = ArrayList<Waiter>()
    private var running = false

    /**
     * The screen went off and the app has not come back since. The activity is still resumed for a
     * moment after the broadcast, and a request made then would open the lock the broadcast just
     * closed, whenever the device had authenticated in the last minute.
     */
    @Volatile
    private var screenIsOff = false

    fun start() {
        controller.start(deviceSecure())
    }

    fun onForeground() {
        screenIsOff = false
        _hasScreenLock.value = deviceSecure().also { controller.onForeground(it) }
        // The screen lock may have been set or removed while the app was away, and a key lost to that
        // is deleted along with its passwords as soon as it is seen rather than at the next connection.
        scope.launch(Dispatchers.IO) {
            runCatching { credentials.reconcile() }.onFailure { log.e(it, "credential.reconcileFailed") }
        }
    }

    fun onBackground() = controller.onBackground()

    fun onScreenOff() {
        screenIsOff = true
        controller.onScreenOff()
    }

    /**
     * Runs [onUnlocked] once the app is unlocked, on the main thread: at once when it already is,
     * otherwise after trying the key and, if the device has not just authenticated, the system's
     * sheet. [onCancelled] runs instead when it stays locked, with whether a person said no. A
     * request made while another is in flight joins it, so one sheet answers both.
     *
     * A request the app makes on its own ([automatic]) is not made between the screen going off and
     * the app coming back; one a press makes is, since the screen being pressed is on.
     */
    fun requestUnlock(
        onUnlocked: () -> Unit = {},
        onCancelled: (byUser: Boolean) -> Unit = {},
        automatic: Boolean = false,
    ) {
        if (!automatic) screenIsOff = false
        val since: Int
        synchronized(waiters) {
            if (screenIsOff && locked.value) {
                scope.launch(Dispatchers.Main.immediate) { onCancelled(false) }
                return
            }
            if (!locked.value) {
                scope.launch(Dispatchers.Main.immediate) { onUnlocked() }
                return
            }
            waiters += Waiter(onUnlocked, onCancelled)
            if (running) return
            running = true
            // Read with the decision to unlock, not when the coroutine gets to run: a lock in
            // between is the later fact.
            since = controller.epoch
        }
        scope.launch {
            val outcome = try {
                unlock(since)
            } catch (failure: Exception) {
                log.e(failure, "lock.unlockFailed")
                Outcome.Stayed(byUser = false)
            }
            val joined = synchronized(waiters) {
                running = false
                waiters.toList().also { waiters.clear() }
            }
            withContext(Dispatchers.Main.immediate) {
                joined.forEach {
                    when (outcome) {
                        Outcome.Unlocked -> it.onUnlocked()
                        is Outcome.Stayed -> it.onCancelled(outcome.byUser)
                    }
                }
            }
        }
    }

    private suspend fun unlock(since: Int): Outcome {
        var via = "window"
        var result = withContext(Dispatchers.IO) { credentials.unlock() }
        if (result == UnlockResult.NeedsAuthentication) {
            when (val outcome = authenticate()) {
                Authentication.Succeeded -> Unit
                is Authentication.Declined -> {
                    log.i("lock.promptDeclined", "code" to outcome.code, "byUser" to outcome.byUser)
                    return Outcome.Stayed(outcome.byUser)
                }
            }
            via = "prompt"
            result = withContext(Dispatchers.IO) { credentials.unlock() }
        }
        return when (result) {
            is UnlockResult.Opened -> {
                if (controller.unlock(since)) {
                    log.i("lock.unlocked", "via" to via, "passwords" to result.count)
                    Outcome.Unlocked
                } else {
                    superseded()
                }
            }
            UnlockResult.NoScreenLock -> {
                if (controller.unlock(since)) {
                    log.i("lock.unlocked", "via" to "noScreenLock")
                    Outcome.Unlocked
                } else {
                    superseded()
                }
            }
            UnlockResult.Relocked -> superseded()
            // Authenticated, and the key still refused: staying locked is the only safe answer.
            UnlockResult.NeedsAuthentication, UnlockResult.Failed -> {
                log.w("lock.unlockRefused", "via" to via)
                Outcome.Stayed(byUser = false)
            }
        }
    }

    /** The app was locked again while it was being unlocked, and the later fact stands. */
    private fun superseded(): Outcome {
        // The store may have read its own count after the lock that overtook this, and then it
        // published what it opened; the lock is the later fact there too.
        credentials.lock()
        log.i("lock.unlockSuperseded")
        return Outcome.Stayed(byUser = false)
    }

    private suspend fun authenticate(): Authentication {
        val sheet = prompt ?: return Authentication.Declined(NO_PROMPT)
        controller.beginPrompt()
        return try {
            withContext(Dispatchers.Main.immediate) {
                suspendCancellableCoroutine { continuation -> sheet.authenticate { continuation.resume(it) } }
            }
        } finally {
            controller.endPrompt()
        }
    }

    private companion object {
        /** No activity to show the sheet over. Not one of the platform's error codes. */
        const val NO_PROMPT = -1
    }
}
