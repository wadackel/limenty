package dev.wadackel.limenty.lock

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Test

/**
 * When the app is locked, with a clock the test moves and a scheduler it runs by hand. The system
 * calls — an activity stopping and starting, the screen going off — are the controller's inputs, so
 * every rule of the lock is a sequence of them.
 */
class LockControllerTest {
    private val fiveMinutes = LockAfter.FiveMinutes.millis

    private class Fixture(private val scope: TestScope, var lockAfter: LockAfter = LockAfter.FiveMinutes) {
        private var now = 0L
        val reasons = mutableListOf<LockReason>()
        var lockEvents = 0
        val controller = LockController(
            scope = scope.backgroundScope,
            clock = { now },
            lockAfterMillis = { lockAfter.millis },
            onLock = { lockEvents += 1 },
            onLocked = { reasons += it },
        )

        /** Time passing as it does for a running process: the clock moves and its timers fire. */
        fun pass(millis: Long) {
            now += millis
            scope.testScheduler.advanceTimeBy(millis)
            scope.testScheduler.runCurrent()
        }

        /** Time passing for a frozen process: the clock moves and nothing runs. */
        fun passFrozen(millis: Long) {
            now += millis
        }
    }

    private fun TestScope.fixture(lockAfter: LockAfter = LockAfter.FiveMinutes) = Fixture(this, lockAfter)

    @Test
    fun `the app starts locked`() = runTest {
        val app = fixture()

        app.controller.start(deviceSecure = true)

        assertThat(app.controller.locked.value).isTrue()
        assertThat(app.reasons).containsExactly(LockReason.Start)
    }

    @Test
    fun `a device with no secure screen lock is never locked`() = runTest {
        val app = fixture(LockAfter.Immediately)

        app.controller.start(deviceSecure = false)
        app.controller.onBackground()
        app.controller.onScreenOff()
        app.pass(fiveMinutes * 2)
        app.controller.onForeground(deviceSecure = false)

        assertThat(app.controller.locked.value).isFalse()
        assertThat(app.reasons).isEmpty()
    }

    @Test
    fun `leaving for less than the chosen time stays unlocked`() = runTest {
        val app = fixture()
        app.controller.start(deviceSecure = true)
        app.controller.unlock()

        app.controller.onBackground()
        app.pass(fiveMinutes - 1)
        app.controller.onForeground(deviceSecure = true)

        assertThat(app.controller.locked.value).isFalse()
    }

    @Test
    fun `staying away for the chosen time locks the app without anyone coming back`() = runTest {
        val app = fixture()
        app.controller.start(deviceSecure = true)
        app.controller.unlock()
        app.reasons.clear()

        app.controller.onBackground()
        app.pass(fiveMinutes)

        assertThat(app.controller.locked.value).isTrue()
        assertThat(app.reasons).containsExactly(LockReason.Background)
    }

    @Test
    fun `coming back before the time cancels the timer`() = runTest {
        val app = fixture()
        app.controller.start(deviceSecure = true)
        app.controller.unlock()
        app.reasons.clear()

        app.controller.onBackground()
        app.pass(fiveMinutes - 1)
        app.controller.onForeground(deviceSecure = true)
        app.pass(fiveMinutes * 2)

        assertThat(app.controller.locked.value).isFalse()
        assertThat(app.reasons).isEmpty()
    }

    /** A frozen process runs no timer; the check on return is what catches an hour away. */
    @Test
    fun `a return after a timer that never ran locks the app before anything is drawn`() = runTest {
        val app = fixture()
        app.controller.start(deviceSecure = true)
        app.controller.unlock()
        app.reasons.clear()
        app.controller.onBackground()

        app.passFrozen(fiveMinutes + 1)
        app.controller.onForeground(deviceSecure = true)

        assertThat(app.controller.locked.value).isTrue()
        assertThat(app.reasons).containsExactly(LockReason.Background)
    }

    @Test
    fun `immediately locks as soon as the app is left`() = runTest {
        val app = fixture(LockAfter.Immediately)
        app.controller.start(deviceSecure = true)
        app.controller.unlock()
        app.reasons.clear()

        app.controller.onBackground()

        assertThat(app.controller.locked.value).isTrue()
        assertThat(app.reasons).containsExactly(LockReason.Background)
    }

    @Test
    fun `the phone locking locks the app whatever time was chosen`() = runTest {
        val app = fixture(LockAfter.OneHour)
        app.controller.start(deviceSecure = true)
        app.controller.unlock()
        app.reasons.clear()

        app.controller.onScreenOff()

        assertThat(app.controller.locked.value).isTrue()
        assertThat(app.reasons).containsExactly(LockReason.ScreenOff)
    }

    @Test
    fun `the app's own authentication sheet is not the app being left`() = runTest {
        val app = fixture(LockAfter.Immediately)
        app.controller.start(deviceSecure = true)
        app.controller.unlock()
        app.reasons.clear()

        app.controller.beginPrompt()
        app.controller.onBackground()
        app.controller.onForeground(deviceSecure = true)
        app.controller.endPrompt()

        assertThat(app.controller.locked.value).isFalse()
        assertThat(app.reasons).isEmpty()
    }

    /** Counting it would ask again under the sheet that is already asking. */
    @Test
    fun `a return under the authentication sheet is not counted as a return`() = runTest {
        val app = fixture()
        app.controller.start(deviceSecure = true)
        val before = app.controller.foregrounds.value

        app.controller.beginPrompt()
        app.controller.onForeground(deviceSecure = true)
        app.controller.endPrompt()

        assertThat(app.controller.foregrounds.value).isEqualTo(before)
    }

    @Test
    fun `the screen going off while the key is being opened keeps the app locked`() = runTest {
        val app = fixture()
        app.controller.start(deviceSecure = true)
        val before = app.controller.epoch

        app.controller.onScreenOff()
        val unlocked = app.controller.unlock(since = before)

        assertThat(unlocked).isFalse()
        assertThat(app.controller.locked.value).isTrue()
    }

    @Test
    fun `a lock while the app is already locked still tells whatever holds secrets`() = runTest {
        val app = fixture()
        app.controller.start(deviceSecure = true)
        val before = app.lockEvents

        app.controller.onScreenOff()

        assertThat(app.lockEvents).isEqualTo(before + 1)
        assertThat(app.reasons).containsExactly(LockReason.Start)
    }

    @Test
    fun `coming back under the authentication sheet ends the time away`() = runTest {
        val app = fixture()
        app.controller.start(deviceSecure = true)
        app.controller.onBackground()
        app.controller.beginPrompt()
        app.controller.onForeground(deviceSecure = true)

        app.controller.unlock()
        app.pass(fiveMinutes)

        assertThat(app.controller.locked.value).isFalse()
    }

    @Test
    fun `an unlock that began after the last lock is accepted`() = runTest {
        val app = fixture()
        app.controller.start(deviceSecure = true)
        app.controller.onScreenOff()

        assertThat(app.controller.unlock(since = app.controller.epoch)).isTrue()
        assertThat(app.controller.locked.value).isFalse()
    }

    @Test
    fun `an unlock that lands after the app was left still locks once the chosen time has passed`() = runTest {
        val app = fixture()
        app.controller.start(deviceSecure = true)

        app.controller.onBackground()
        app.controller.unlock()
        app.pass(fiveMinutes)

        assertThat(app.controller.locked.value).isTrue()
        assertThat(app.reasons).contains(LockReason.Background)
    }

    @Test
    fun `an unlock that lands after the app was left counts the time from when it was left`() = runTest {
        val app = fixture()
        app.controller.start(deviceSecure = true)
        app.controller.onBackground()
        app.pass(fiveMinutes - 1_000)

        app.controller.unlock()
        app.pass(1_000)

        assertThat(app.controller.locked.value).isTrue()
    }

    @Test
    fun `an unlock that lands after the app was left with immediately locks at once`() = runTest {
        val app = fixture(LockAfter.Immediately)
        app.controller.start(deviceSecure = true)
        app.controller.onBackground()

        val unlocked = app.controller.unlock()

        assertThat(unlocked).isFalse()
        assertThat(app.controller.locked.value).isTrue()
    }

    @Test
    fun `a screen lock set while the app was open locks it`() = runTest {
        val app = fixture()
        app.controller.start(deviceSecure = false)
        app.controller.onForeground(deviceSecure = false)

        app.controller.onForeground(deviceSecure = true)

        assertThat(app.controller.locked.value).isTrue()
        assertThat(app.reasons).containsExactly(LockReason.ScreenLockAdded)
    }

    @Test
    fun `removing the screen lock leaves nothing to unlock with, so the app opens`() = runTest {
        val app = fixture()
        app.controller.start(deviceSecure = true)

        app.controller.onForeground(deviceSecure = false)

        assertThat(app.controller.locked.value).isFalse()
    }

    @Test
    fun `every return is counted, so a screen asks once per return`() = runTest {
        val app = fixture()
        app.controller.start(deviceSecure = true)
        val before = app.controller.foregrounds.value

        app.controller.onForeground(deviceSecure = true)
        app.controller.onForeground(deviceSecure = true)

        assertThat(app.controller.foregrounds.value).isEqualTo(before + 2)
    }

    @Test
    fun `a time chosen after the app left applies to the return`() = runTest {
        val app = fixture(LockAfter.OneHour)
        app.controller.start(deviceSecure = true)
        app.controller.unlock()
        app.controller.onBackground()

        app.lockAfter = LockAfter.OneMinute
        app.passFrozen(LockAfter.OneMinute.millis + 1)
        app.controller.onForeground(deviceSecure = true)

        assertThat(app.controller.locked.value).isTrue()
    }
}
