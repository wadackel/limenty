package dev.wadackel.limenty.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import dev.wadackel.limenty.DeviceAuthentication
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Hosts are added, edited and removed, and survive a restart. The password rides along but
 * belongs to the keystore, so deleting a host must take it with them.
 */
@RunWith(AndroidJUnit4::class)
class HostRepositoryTest {
    @get:Rule
    val authentication = DeviceAuthentication()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val file = File(context.filesDir, "hosts.json")

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Opened the way the app is once the person has unlocked it, so what was kept can be read. */
    private fun openedStore() = CredentialStore(context).also {
        it.reconcile()
        check(it.unlock() is UnlockResult.Opened) { "the store did not open after authenticating" }
    }

    private fun newRepository() = HostRepository(context, openedStore(), scope)

    /** What a fresh process would see, once its repository has finished reading the file. */
    private fun storedHosts() = runBlocking {
        newRepository().also { it.awaitLoaded() }.hosts.value.orEmpty()
    }

    private fun profile(name: String, id: String = name) = HostProfile(id = id, name = name, hostname = "$name.example", username = "someone")

    @Before
    fun setUp() = clear()

    @After
    fun tearDown() {
        clear()
        scope.cancel()
    }

    private fun clear() {
        val credentials = CredentialStore(context).also { it.reconcile() }
        storedHosts().forEach { credentials.forget(it.id) }
        file.delete()
    }

    @Test
    fun aHostIsRememberedAcrossRestarts() {
        runBlocking {
            newRepository().upsert(profile("alpha"))

            // A fresh instance is what the next process launch sees.
            assertThat(storedHosts().map { it.name }).containsExactly("alpha")
        }
    }

    @Test
    fun editingReplacesRatherThanDuplicates() {
        runBlocking {
            val repository = newRepository()
            repository.upsert(profile("alpha"))
            repository.upsert(profile("alpha").copy(hostname = "moved.example", port = 2222))

            val hosts = storedHosts()
            assertThat(hosts).hasSize(1)
            assertThat(hosts.single().hostname).isEqualTo("moved.example")
            assertThat(hosts.single().port).isEqualTo(2222)
        }
    }

    @Test
    fun deletingRemovesTheHostAndItsPassword() {
        runBlocking {
            val repository = newRepository()
            repository.upsert(profile("alpha"))
            repository.keepPassword(profile("alpha"), "secret")
            assertThat(repository.passwordFor("alpha")).isEqualTo(StoredPassword.Present("secret"))

            repository.delete("alpha")

            assertThat(storedHosts()).isEmpty()
            assertThat(openedStore().load("alpha")).isEqualTo(StoredPassword.Absent)
        }
    }

    @Test
    fun theStoredFileNeverHoldsThePassword() {
        runBlocking {
            val repository = newRepository()
            repository.upsert(profile("alpha"))
            repository.keepPassword(profile("alpha"), "plaintext-secret")

            assertThat(file.readText()).doesNotContain("plaintext-secret")
        }
    }

    @Test
    fun aPasswordThatSignedInReplacesTheOneKeptBefore() {
        runBlocking {
            val repository = newRepository()
            repository.upsert(profile("alpha"))
            repository.keepPassword(profile("alpha"), "first")

            repository.keepPassword(profile("alpha"), "second")

            assertThat(repository.passwordFor("alpha")).isEqualTo(StoredPassword.Present("second"))
            assertThat(repository.host("alpha")?.hostname).isEqualTo("alpha.example")
        }
    }

    @Test
    fun aHostThatAsksEveryTimeNeverGainsAPassword() {
        runBlocking {
            val repository = newRepository()
            repository.upsert(profile("alpha").copy(keepsPassword = false))

            repository.keepPassword(profile("alpha"), "typed")

            assertThat(repository.passwordFor("alpha")).isEqualTo(StoredPassword.Absent)
        }
    }

    @Test
    fun severalHostsKeepTheirOwnDetails() {
        runBlocking {
            val repository = newRepository()
            repository.upsert(profile("alpha"))
            repository.upsert(profile("beta"))
            repository.keepPassword(profile("alpha"), "a")
            repository.keepPassword(profile("beta"), "b")

            val reloaded = newRepository().also { it.awaitLoaded() }
            assertThat(reloaded.hosts.value.orEmpty().map { it.name }).containsExactly("alpha", "beta")
            assertThat(reloaded.passwordFor("alpha")).isEqualTo(StoredPassword.Present("a"))
            assertThat(reloaded.passwordFor("beta")).isEqualTo(StoredPassword.Present("b"))
        }
    }

    @Test
    fun anUnreadableFileLeavesTheAppWithAnEmptyListRatherThanCrashing() {
        runBlocking {
            file.writeText("{ this is not the array it expects")

            assertThat(storedHosts()).isEmpty()
        }
    }

    @Test
    fun renamingAHostKeepsItsPassword() {
        runBlocking {
            val repository = newRepository()
            repository.upsert(profile("alpha"))
            repository.keepPassword(profile("alpha"), "keep me")

            repository.upsert(profile("alpha").copy(name = "renamed"))

            assertThat(repository.passwordFor("alpha")).isEqualTo(StoredPassword.Present("keep me"))
        }
    }

    @Test
    fun movingAHostForgetsItsPassword() {
        runBlocking {
            val repository = newRepository()
            repository.upsert(profile("alpha"))
            repository.keepPassword(profile("alpha"), "forget me")

            repository.upsert(profile("alpha").copy(username = "someone-else"))

            assertThat(repository.passwordFor("alpha")).isEqualTo(StoredPassword.Absent)
        }
    }

    @Test
    fun forgettingOnSaveRemovesThePasswordAndKeepsTheHost() {
        runBlocking {
            val repository = newRepository()
            repository.upsert(profile("alpha"))
            repository.keepPassword(profile("alpha"), "forget me")

            repository.upsert(profile("alpha"), forgetPassword = true)

            assertThat(repository.passwordFor("alpha")).isEqualTo(StoredPassword.Absent)
            assertThat(repository.host("alpha")).isNotNull()
        }
    }

    @Test
    fun aPasswordThatSignedInWhileTheWindowWasShutIsKeptAndOpensAtTheNextUnlock() {
        runBlocking {
            val repository = newRepository()
            repository.upsert(profile("alpha"))
            Thread.sleep((CredentialStore.WINDOW_SECONDS + 2) * 1_000L)

            assertThat(repository.keepPassword(profile("alpha"), "typed at the prompt").isSuccess).isTrue()

            DeviceAuthentication.authenticate()
            assertThat(newRepository().passwordFor("alpha")).isEqualTo(StoredPassword.Present("typed at the prompt"))
        }
    }

    @Test
    fun aPasswordThatSignedInOnADeviceWithoutAScreenLockIsNotKeptAndIsNotAFailure() {
        runBlocking {
            val repository = newRepository()
            repository.upsert(profile("alpha"))
            DeviceAuthentication.clear()

            try {
                assertThat(repository.keepPassword(profile("alpha"), "typed").isSuccess).isTrue()
                assertThat(repository.isPasswordKept("alpha")).isFalse()
            } finally {
                DeviceAuthentication.authenticate()
            }
        }
    }
}
