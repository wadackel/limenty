package dev.wadackel.limenty.lock

import android.content.Context
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import dev.wadackel.limenty.data.CredentialStore
import dev.wadackel.limenty.data.UnlockResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * The lock against the things that happen while it is being opened. There is no Keystore under
 * Robolectric, so the store answers "no secure screen lock" from a hook the test holds open; that
 * is the answer that leads to [LockController.unlock], which is where a device's `Opened` goes too.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AppLockTest {
    private var now = 0L
    private val entered = CountDownLatch(1)
    private val release = CountDownLatch(1)

    @Volatile
    private var hold = false
    private var whileHeld: () -> Unit = {}
    private val context: Context = ApplicationProvider.getApplicationContext()

    private val store = CredentialStore(context, deviceSecure = {
        if (hold) {
            hold = false
            entered.countDown()
            release.await(5, TimeUnit.SECONDS)
            whileHeld()
        }
        false
    })

    private val lock = AppLock(
        credentials = store,
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
        lockAfterMillis = { LockAfter.FiveMinutes.millis },
        deviceSecure = { true },
        clock = { now },
    )

    private fun settle() {
        val deadline = System.currentTimeMillis() + 3_000
        while (lock.locked.value && System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(20)
        }
        shadowOf(Looper.getMainLooper()).idle()
    }

    /** Starts an unlock and returns once the store is in the middle of it. */
    private fun unlockInFlight() {
        lock.start()
        hold = true
        lock.requestUnlock()
        assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue()
    }

    @Test
    fun `the screen going off while the store is being opened leaves the app locked`() {
        unlockInFlight()

        lock.onScreenOff()
        release.countDown()
        settle()

        assertThat(lock.locked.value).isTrue()
    }

    @Test
    fun `the screen going off while the store is being opened leaves no passwords held`() {
        unlockInFlight()

        lock.onScreenOff()
        release.countDown()
        settle()

        assertThat(store.isOpen).isFalse()
    }

    @Test
    fun `a lock that lands while the unlock waits for the store leaves no passwords held`() {
        lock.start()
        hold = true
        val busy = Thread { store.reconcile() }.apply { start() }
        assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue()

        lock.requestUnlock()
        // The unlock is on another thread by now, waiting for the store the reconcile holds.
        Thread.sleep(300)
        lock.onScreenOff()
        release.countDown()
        busy.join(5_000)
        Thread.sleep(300)
        settle()

        assertThat(lock.locked.value).isTrue()
        assertThat(store.isOpen).isFalse()
    }

    @Test
    fun `locking an open app closes the store`() {
        lock.start()
        lock.requestUnlock()
        settle()
        assertThat(store.isOpen).isTrue()

        lock.onScreenOff()

        assertThat(store.isOpen).isFalse()
    }

    @Test
    fun `leaving while the store is being opened still locks the app after the chosen time`() {
        unlockInFlight()

        lock.onBackground()
        release.countDown()
        settle()
        now += LockAfter.FiveMinutes.millis
        lock.onForeground()

        assertThat(lock.locked.value).isTrue()
    }

    @Test
    fun `a lock that lands while the store is being opened discards what it opened`() {
        var result: UnlockResult? = null
        whileHeld = { store.lock() }
        hold = true
        val opener = Thread { result = store.unlock() }.apply { start() }
        assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue()

        release.countDown()
        opener.join(5_000)

        assertThat(result).isEqualTo(UnlockResult.Relocked)
    }

    @Test
    fun `a request the app makes by itself after the screen went off does not open the lock`() {
        lock.start()
        lock.onScreenOff()
        var cancelled: Boolean? = null

        lock.requestUnlock(onCancelled = { cancelled = it }, automatic = true)
        shadowOf(Looper.getMainLooper()).idle()

        assertThat(cancelled).isFalse()
        assertThat(lock.locked.value).isTrue()
    }

    @Test
    fun `coming back after the screen went off lets the lock open again`() {
        lock.start()
        lock.onScreenOff()
        lock.onForeground()

        lock.requestUnlock(automatic = true)
        settle()

        assertThat(lock.locked.value).isFalse()
    }

    @Test
    fun `a press after the screen went off is a request from a person and opens the lock`() {
        lock.start()
        lock.onScreenOff()

        lock.requestUnlock()
        settle()

        assertThat(lock.locked.value).isFalse()
    }
}
