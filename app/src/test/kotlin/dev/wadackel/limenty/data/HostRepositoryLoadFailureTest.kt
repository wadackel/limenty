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
 * A hosts file that cannot be read publishes an empty list, which looks like a device with no hosts.
 * Whoever must tell the two apart (a shortcut that finds none of its host) asks [HostRepository.loadFailed].
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class HostRepositoryLoadFailureTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val file = File(context.filesDir, "hosts.json")

    @After
    fun stopReading() {
        scope.cancel()
        file.delete()
    }

    private suspend fun loaded(): HostRepository = HostRepository(context, CredentialStore(context, deviceSecure = { true }), scope)
        .also { it.awaitLoaded() }

    @Test
    fun `a file that is not a list of hosts is reported as unreadable, with the list empty`() = runTest {
        file.writeText("not json")

        val hosts = loaded()

        assertThat(hosts.hosts.value).isEmpty()
        assertThat(hosts.loadFailed.value).isTrue()
    }

    @Test
    fun `a device with no hosts file has nothing unreadable`() = runTest {
        file.delete()

        val hosts = loaded()

        assertThat(hosts.hosts.value).isEmpty()
        assertThat(hosts.loadFailed.value).isFalse()
    }

    @Test
    fun `a file that was read is not reported as unreadable`() = runTest {
        file.writeText("""[{"id":"h1","name":"A","hostname":"a.test","username":"u"}]""")

        val hosts = loaded()

        assertThat(hosts.hosts.value.orEmpty().map { it.id }).containsExactly("h1")
        assertThat(hosts.loadFailed.value).isFalse()
    }

    @Test
    fun `saving over an unreadable file leaves nothing unread`() = runTest {
        file.writeText("not json")
        val hosts = loaded()

        hosts.upsert(HostProfile(id = "h2", name = "B", hostname = "b.test", username = "u"))

        assertThat(hosts.loadFailed.value).isFalse()
    }
}
