package dev.wadackel.limenty.data

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * When saving a host forgets the password kept for it. There is no Keystore under Robolectric, so
 * a kept password is seeded straight into the preferences file: whether one is stored and removing
 * it never touch the key, and that is all these rules do.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class HostPasswordRulesTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val credentials = CredentialStore(context, deviceSecure = { true })

    @After
    fun stopReading() {
        scope.cancel()
    }

    private fun repository() = HostRepository(context, credentials, scope)

    private val saved = HostProfile(id = "h1", name = "Dev box", hostname = "devbox", username = "ada", port = 22)

    private fun keep(hostId: String = "h1") {
        markCredentialFormatCurrent(context)
        context.getSharedPreferences("limenty-credentials", Context.MODE_PRIVATE)
            .edit().putString(hostId, "v2:AAAAAAAAAAAAAAAAAAAAAAAA").commit()
    }

    private suspend fun repositoryWithKeptPassword(profile: HostProfile = saved): HostRepository {
        val hosts = repository()
        hosts.upsert(profile)
        keep(profile.id)
        return hosts
    }

    @Test
    fun `renaming a host keeps its password`() = runTest {
        val hosts = repositoryWithKeptPassword()

        hosts.upsert(saved.copy(name = "Renamed"))

        assertThat(credentials.isStored("h1")).isTrue()
    }

    @Test
    fun `changing the hostname forgets the password`() = runTest {
        val hosts = repositoryWithKeptPassword()

        hosts.upsert(saved.copy(hostname = "elsewhere"))

        assertThat(credentials.isStored("h1")).isFalse()
    }

    @Test
    fun `changing the username forgets the password`() = runTest {
        val hosts = repositoryWithKeptPassword()

        hosts.upsert(saved.copy(username = "grace"))

        assertThat(credentials.isStored("h1")).isFalse()
    }

    @Test
    fun `changing the port forgets the password`() = runTest {
        val hosts = repositoryWithKeptPassword()

        hosts.upsert(saved.copy(port = 2222))

        assertThat(credentials.isStored("h1")).isFalse()
    }

    @Test
    fun `switching to ask every time forgets the password`() = runTest {
        val hosts = repositoryWithKeptPassword()

        hosts.upsert(saved.copy(keepsPassword = false))

        assertThat(credentials.isStored("h1")).isFalse()
    }

    @Test
    fun `pressing Forget forgets the password and nothing else changes`() = runTest {
        val hosts = repositoryWithKeptPassword()

        hosts.upsert(saved, forgetPassword = true)

        assertThat(credentials.isStored("h1")).isFalse()
        assertThat(hosts.host("h1")).isEqualTo(saved)
    }

    @Test
    fun `saving a host without a change keeps its password`() = runTest {
        val hosts = repositoryWithKeptPassword()

        hosts.upsert(saved)

        assertThat(credentials.isStored("h1")).isTrue()
    }

    @Test
    fun `a host saved before the setting existed keeps its password`() = runTest {
        File(context.filesDir, "hosts.json").writeText(
            """[{"id":"h1","name":"","hostname":"devbox","username":"ada","port":22}]""",
        )
        val hosts = repository()
        hosts.awaitLoaded()

        assertThat(hosts.host("h1")!!.keepsPassword).isTrue()
    }

    @Test
    fun `a host that asks every time is still one after a reload`() = runTest {
        repository().upsert(saved.copy(keepsPassword = false))

        val reloaded = repository()

        assertThat(reloaded.host("h1")!!.keepsPassword).isFalse()
    }

    @Test
    fun `a password that signed in is not kept for a host that asks every time`() = runTest {
        val hosts = repository()
        hosts.upsert(saved.copy(keepsPassword = false))

        // Keeping would fail here, there being no Keystore; success means nothing was attempted.
        assertThat(hosts.keepPassword(saved, "typed").isSuccess).isTrue()
        assertThat(credentials.isStored("h1")).isFalse()
    }

    @Test
    fun `a password that signed in is not kept for a host deleted while it connected`() = runTest {
        val hosts = repository()
        hosts.upsert(saved)
        hosts.delete("h1")

        assertThat(hosts.keepPassword(saved, "typed").isSuccess).isTrue()
        assertThat(credentials.isStored("h1")).isFalse()
    }

    @Test
    fun `a password that signed in is kept for a host that keeps it`() = runTest {
        val hosts = repository()
        hosts.upsert(saved)

        // The attempt is the observable part without a Keystore: it is made, and it fails.
        assertThat(hosts.keepPassword(saved, "typed").isFailure).isTrue()
    }

    @Test
    fun `a password that signed in is not kept for a host moved elsewhere while it connected`() = runTest {
        val hosts = repository()
        hosts.upsert(saved)
        // Saved with a new destination after the connection to `saved` began.
        hosts.upsert(saved.copy(port = 2222))

        // Keeping would fail here, there being no Keystore; success means nothing was attempted.
        assertThat(hosts.keepPassword(saved, "typed").isSuccess).isTrue()
        assertThat(credentials.isStored("h1")).isFalse()
    }

    @Test
    fun `whether a password is kept is known without decrypting it`() = runTest {
        val hosts = repository()
        assertThat(hosts.isPasswordKept("h1")).isFalse()

        keep()

        assertThat(hosts.isPasswordKept("h1")).isTrue()
    }

    @Test
    fun `a locked app reads a host's password as locked, never as absent`() = runTest {
        val hosts = repository()

        assertThat(hosts.passwordFor("h1")).isEqualTo(StoredPassword.Locked)
    }

    @Test
    fun `a device without a screen lock has nothing kept to read`() = runTest {
        val hosts = HostRepository(context, CredentialStore(context, deviceSecure = { false }), scope)

        assertThat(hosts.passwordFor("h1")).isEqualTo(StoredPassword.Absent)
    }

    @Test
    fun `a password the Keystore cannot open is unreadable, not absent`() = runTest {
        keep()

        // There is no Keystore under Robolectric, so whatever is stored cannot be opened.
        assertThat(repository().passwordFor("h1")).isEqualTo(StoredPassword.Unreadable)
    }

    @Test
    fun `a password that signed in on a device without a screen lock is not kept and nothing is said of it`() = runTest {
        val noLock = CredentialStore(context, deviceSecure = { false })
        val hosts = HostRepository(context, noLock, scope)
        hosts.upsert(saved)

        assertThat(hosts.keepPassword(saved, "typed").isSuccess).isTrue()
        assertThat(noLock.isStored("h1")).isFalse()
    }

    @Test
    fun `forgetting a refused password removes it`() = runTest {
        val hosts = repositoryWithKeptPassword()

        assertThat(hosts.forgetPassword("h1").isSuccess).isTrue()
        assertThat(credentials.isStored("h1")).isFalse()
    }
}
