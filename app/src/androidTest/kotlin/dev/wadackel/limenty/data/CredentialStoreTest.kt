package dev.wadackel.limenty.data

import android.content.Context
import android.util.Base64
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import dev.wadackel.limenty.DeviceAuthentication
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A password may be kept for one-tap connect, but never in a form that is readable without the
 * device's own authentication. Runs on a device because the key lives in the Android Keystore and
 * is bound to the screen lock.
 */
@RunWith(AndroidJUnit4::class)
class CredentialStoreTest {
    @get:Rule
    val authentication = DeviceAuthentication()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private lateinit var store: CredentialStore

    private val hosts = listOf("host-a", "host-b", "host-c")

    private fun stored(hostId: String): String? = context
        .getSharedPreferences("limenty-credentials", Context.MODE_PRIVATE)
        .getString(hostId, null)

    private fun unlocked(): CredentialStore = store.also { assertThat(it.unlock()).isInstanceOf(UnlockResult.Opened::class.java) }

    @Before
    fun setUp() {
        store = CredentialStore(context)
        store.reconcile()
        hosts.forEach { store.forget(it) }
    }

    @After
    fun tearDown() {
        // A test that removed the screen lock leaves the emulator as the next one expects it.
        if (!DeviceAuthentication.isSecure) DeviceAuthentication.authenticate()
        store = CredentialStore(context)
        store.reconcile()
        hosts.forEach { store.forget(it) }
    }

    @Test
    fun aSavedPasswordComesBackIntactOnceTheAppIsUnlocked() {
        store.save("host-a", "correct horse battery staple")

        assertThat(unlocked().load("host-a")).isEqualTo(StoredPassword.Present("correct horse battery staple"))
    }

    @Test
    fun aStoredPasswordIsLockedNotAbsentUntilTheAppIsUnlocked() {
        store.save("host-a", "secret")
        store.lock()

        assertThat(store.load("host-a")).isEqualTo(StoredPassword.Locked)
        assertThat(store.isStored("host-a")).isTrue()
    }

    @Test
    fun aHostThatWasNeverSavedIsAbsentRatherThanUnreadable() {
        assertThat(unlocked().load("host-b")).isEqualTo(StoredPassword.Absent)
        assertThat(store.isStored("host-b")).isFalse()
    }

    @Test
    fun forgettingRemovesIt() {
        store.save("host-a", "secret")
        unlocked()
        assertThat(store.forget("host-a").isSuccess).isTrue()

        assertThat(store.load("host-a")).isEqualTo(StoredPassword.Absent)
        assertThat(store.isStored("host-a")).isFalse()
    }

    @Test
    fun theStoredFormIsNotThePassword() {
        val password = "plaintext-would-show-here"
        store.save("host-a", password)

        val raw = stored("host-a")

        assertThat(raw).isNotNull()
        assertThat(raw).startsWith("v2:")
        assertThat(raw).doesNotContain(password)
        // Base64 of the plaintext would be a leak too, so rule out the obvious encoding.
        assertThat(raw).doesNotContain(Base64.encodeToString(password.toByteArray(), Base64.NO_WRAP))
    }

    /** A repeated GCM nonce would reveal that two hosts share a password. */
    @Test
    fun theSamePasswordStoredTwiceLooksDifferentEachTime() {
        store.save("host-a", "shared")
        store.save("host-b", "shared")

        assertThat(stored("host-a")).isNotEqualTo(stored("host-b"))
        unlocked()
        assertThat(store.load("host-a")).isEqualTo(StoredPassword.Present("shared"))
        assertThat(store.load("host-b")).isEqualTo(StoredPassword.Present("shared"))
    }

    @Test
    fun eachHostKeepsItsOwnPassword() {
        store.save("host-a", "alpha")
        store.save("host-b", "beta")

        unlocked()
        assertThat(store.load("host-a")).isEqualTo(StoredPassword.Present("alpha"))
        assertThat(store.load("host-b")).isEqualTo(StoredPassword.Present("beta"))
    }

    @Test
    fun aTamperedPayloadIsRefusedRatherThanReturnedWrong() {
        store.save("host-a", "secret")
        val payload = Base64.decode(stored("host-a")!!.removePrefix("v2:"), Base64.NO_WRAP)
        payload[payload.size - 1] = (payload[payload.size - 1] + 1).toByte()
        context.getSharedPreferences("limenty-credentials", Context.MODE_PRIVATE)
            .edit()
            .putString("host-a", "v2:" + Base64.encodeToString(payload, Base64.NO_WRAP))
            .commit()

        // The GCM tag fails; a failed decrypt must not become a wrong password on the wire, and
        // must not read as "nothing is kept" either: the first is asked about, the second is not.
        assertThat(unlocked().load("host-a")).isEqualTo(StoredPassword.Unreadable)
        assertThat(store.isStored("host-a")).isTrue()
    }

    @Test
    fun aPasswordOfNonAsciiCharactersSurvives() {
        store.save("host-c", "パスワード🔐ß")

        assertThat(unlocked().load("host-c")).isEqualTo(StoredPassword.Present("パスワード🔐ß"))
    }

    @Test
    fun aPayloadTooShortToHoldAKeyAndAnIvIsUnreadableNotAbsent() {
        context.getSharedPreferences("limenty-credentials", Context.MODE_PRIVATE)
            .edit()
            .putString("host-c", "v2:" + Base64.encodeToString(ByteArray(4), Base64.NO_WRAP))
            .commit()

        assertThat(unlocked().load("host-c")).isEqualTo(StoredPassword.Unreadable)
    }

    /**
     * The whole of the window: a password can be kept at any time, and opening the store needs the
     * device to have authenticated in the last [CredentialStore.WINDOW_SECONDS]. One test, because
     * the only way to see the window shut is to wait for it.
     */
    @Test
    fun keepingNeedsNoAuthenticationButOpeningNeedsOneInsideTheWindow() {
        store.save("host-a", "kept before the window lapsed")
        Thread.sleep((CredentialStore.WINDOW_SECONDS + 2) * 1_000L)

        assertThat(store.save("host-b", "kept after it lapsed").isSuccess).isTrue()
        assertThat(store.unlock()).isEqualTo(UnlockResult.NeedsAuthentication)
        assertThat(store.load("host-a")).isEqualTo(StoredPassword.Locked)

        DeviceAuthentication.authenticate()

        assertThat(store.unlock()).isEqualTo(UnlockResult.Opened(2))
        assertThat(store.load("host-a")).isEqualTo(StoredPassword.Present("kept before the window lapsed"))
        assertThat(store.load("host-b")).isEqualTo(StoredPassword.Present("kept after it lapsed"))
    }

    @Test
    fun removingTheScreenLockDeletesWhatWasKeptAndRemembersWhichHostsLostIt() {
        store.save("host-a", "secret")
        store.save("host-b", "secret")

        DeviceAuthentication.clear()
        store.reconcile()

        assertThat(store.isStored("host-a")).isFalse()
        assertThat(store.isStored("host-b")).isFalse()
        assertThat(store.lostHosts.value).containsAtLeast("host-a", "host-b")
        assertThat(store.load("host-a")).isEqualTo(StoredPassword.Lost)
        assertThat(store.canKeep()).isFalse()
    }

    @Test
    fun aLostPasswordStaysLostWhenTheScreenLockIsSetAgain() {
        store.save("host-a", "secret")
        DeviceAuthentication.clear()
        store.reconcile()

        DeviceAuthentication.authenticate()
        val afterwards = CredentialStore(context)
        afterwards.reconcile()

        assertThat(afterwards.lostHosts.value).contains("host-a")
        assertThat(afterwards.unlock()).isInstanceOf(UnlockResult.Opened::class.java)
        assertThat(afterwards.load("host-a")).isEqualTo(StoredPassword.Lost)
    }

    @Test
    fun aPasswordTypedAfterTheLossSettlesIt() {
        store.save("host-a", "secret")
        DeviceAuthentication.clear()
        store.reconcile()
        DeviceAuthentication.authenticate()
        store.reconcile()

        assertThat(store.save("host-a", "typed again").isSuccess).isTrue()

        assertThat(store.lostHosts.value).doesNotContain("host-a")
        assertThat(unlocked().load("host-a")).isEqualTo(StoredPassword.Present("typed again"))
    }

    @Test
    fun withoutAScreenLockNothingCanBeKept() {
        DeviceAuthentication.clear()

        val saved = store.save("host-a", "secret")

        assertThat(saved.isFailure).isTrue()
        assertThat(store.isStored("host-a")).isFalse()
        assertThat(store.unlock()).isEqualTo(UnlockResult.NoScreenLock)
    }

    @Test
    fun passwordsFromTheFormatBeforeTheLockAreDeletedOnceAndNotMarkedLost() {
        context.getSharedPreferences("limenty-credentials-state", Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences("limenty-credentials", Context.MODE_PRIVATE)
            .edit().putString("host-a", "AAAAAAAAAAAAAAAAAAAAAAAA").commit()
        val fresh = CredentialStore(context)

        fresh.reconcile()

        assertThat(fresh.isStored("host-a")).isFalse()
        assertThat(fresh.lostHosts.value).doesNotContain("host-a")
        assertThat(fresh.save("host-a", "typed").isSuccess).isTrue()
        fresh.reconcile()
        assertThat(fresh.isStored("host-a")).isTrue()
    }
}
