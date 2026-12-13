package dev.wadackel.limenty.lock

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** What locked the app, for the log: the answer to "why did it ask me again". */
enum class LockReason(val logName: String) {
    Start("start"),
    Background("background"),
    ScreenOff("screenOff"),
    ScreenLockAdded("screenLockAdded"),
}

/**
 * When the app is locked. Knows nothing about keys or prompts: it is told when the app leaves and
 * returns, when the screen goes off, and what the device's screen lock looks like, and it answers
 * whether the app is locked.
 *
 * The time is measured on a clock the caller supplies — in the app, the one that keeps counting
 * while the phone sleeps — and the lock is evaluated twice: by a timer started when the app leaves,
 * and again, synchronously, when it returns. The second is not redundant. A cached process can be
 * frozen by the system, and a frozen process runs no timer; without the check on return, an app
 * that was away for an hour would come back open.
 *
 * A device with no secure screen lock is never locked: there is nothing to authenticate with.
 */
class LockController(
    private val scope: CoroutineScope,
    private val clock: () -> Long,
    private val lockAfterMillis: () -> Long,
    /** Every time the app is locked, including when it already was: what holds secrets drops them. */
    private val onLock: () -> Unit = {},
    private val onLocked: (LockReason) -> Unit = {},
) {
    private val _locked = MutableStateFlow(false)
    val locked: StateFlow<Boolean> = _locked.asStateFlow()

    private val _foregrounds = MutableStateFlow(0)

    /** Counts every return to the foreground, so a screen can ask again once per return and not more. */
    val foregrounds: StateFlow<Int> = _foregrounds.asStateFlow()

    /**
     * Counts every time the app is locked, including when it already was. An unlock that began under
     * one count and lands under another was overtaken by a lock — the screen going off while the key
     * was being opened — and is refused, since the lock is the later fact.
     */
    @Volatile
    var epoch: Int = 0
        private set

    private var secure = false
    private var leftAt: Long? = null
    private var timer: Job? = null
    private var promptsOpen = 0

    /** The process has started: locked, if there is anything to lock with. */
    @Synchronized
    fun start(deviceSecure: Boolean) {
        secure = deviceSecure
        if (secure) lock(LockReason.Start)
    }

    @Synchronized
    fun onForeground(deviceSecure: Boolean) {
        // The app's own authentication sheet stops and restarts the activity on some devices, and
        // counting that as leaving would lock the app under the sheet that was opened to unlock it.
        if (promptsOpen > 0) {
            // Back under the sheet: not counted, but no longer away either, or the unlock the sheet
            // is for would count its time from when the app was left.
            leftAt = null
            return
        }
        timer?.cancel()
        timer = null
        followScreenLock(deviceSecure)
        val left = leftAt
        leftAt = null
        if (secure && !_locked.value && left != null && clock() - left >= lockAfterMillis()) {
            lock(LockReason.Background)
        }
        _foregrounds.value += 1
    }

    @Synchronized
    fun onBackground() {
        if (promptsOpen > 0) return
        val left = clock()
        leftAt = left
        if (!secure || _locked.value) return
        lockAfterLeaving(left)
    }

    /** Locks now when [left] is further back than the chosen time, and otherwise when it will be. */
    private fun lockAfterLeaving(left: Long) {
        val remaining = lockAfterMillis() - (clock() - left)
        if (remaining <= 0) {
            lock(LockReason.Background)
            return
        }
        timer?.cancel()
        timer = scope.launch {
            delay(remaining)
            synchronized(this@LockController) { lock(LockReason.Background) }
        }
    }

    /** The phone locked. Whatever the chosen time, the app goes with it. */
    @Synchronized
    fun onScreenOff() {
        if (secure) lock(LockReason.ScreenOff)
    }

    /**
     * The user authenticated; [since] is the [epoch] read before the key was opened. Says whether the
     * app is now unlocked: not when a lock came in between.
     *
     * An unlock that lands after the app was left is a return that never happened, so the time away
     * is kept and counted from when the app was left, not from now.
     */
    @Synchronized
    fun unlock(since: Int = epoch): Boolean {
        if (since != epoch) return false
        _locked.value = false
        val left = leftAt
        if (left != null && secure) lockAfterLeaving(left)
        return !_locked.value
    }

    /** The authentication sheet is up, so the stops and starts around it are not the app being left. */
    @Synchronized
    fun beginPrompt() {
        promptsOpen += 1
    }

    @Synchronized
    fun endPrompt() {
        promptsOpen = (promptsOpen - 1).coerceAtLeast(0)
    }

    private fun followScreenLock(deviceSecure: Boolean) {
        when {
            deviceSecure && !secure -> {
                // A screen lock set while the app was open: whoever held the phone then proved
                // nothing to this app, so it locks rather than carry on as if they had.
                secure = true
                lock(LockReason.ScreenLockAdded)
            }
            !deviceSecure && secure -> {
                secure = false
                timer?.cancel()
                timer = null
                _locked.value = false
            }
        }
    }

    private fun lock(reason: LockReason) {
        epoch += 1
        // Also when already locked: an unlock in flight began under that lock, and it must not be
        // allowed to publish what it opened over this one.
        onLock()
        timer?.cancel()
        timer = null
        if (_locked.value) return
        _locked.value = true
        onLocked(reason)
    }
}
