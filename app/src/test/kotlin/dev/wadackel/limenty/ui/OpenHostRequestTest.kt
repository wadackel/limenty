package dev.wadackel.limenty.ui

import android.app.KeyguardManager
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import dev.wadackel.limenty.AppContainer
import dev.wadackel.limenty.LimentyApplication
import dev.wadackel.limenty.data.HostProfile
import dev.wadackel.limenty.shortcut.DELETED_HOST_MESSAGE
import dev.wadackel.limenty.shortcut.OpenHostRequest
import dev.wadackel.limenty.ui.theme.LimentyTheme
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * What the app does with a shortcut's request to open a host, over the real container: a host that
 * is saved opens as a tap on it does, one that is gone or unreadable says so and connects nothing,
 * and a locked app connects nothing before it is unlocked.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w900dp-h700dp-420dpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class OpenHostRequestTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val app = ApplicationProvider.getApplicationContext<LimentyApplication>()
    private val requests = MutableStateFlow<OpenHostRequest?>(null)
    private val taken = mutableListOf<OpenHostRequest>()

    /** Every session the container ever held: a connection opened and closed again would leave no other trace. */
    private val sessionsEverHeld = mutableSetOf<String>()

    private val devbox = HostProfile(id = "id-devbox", name = "devbox", hostname = "devbox.test", username = "ada")

    private fun show(container: AppContainer = app.container) {
        container.scope.launch {
            container.connections.sessions.collect { list -> synchronized(sessionsEverHeld) { sessionsEverHeld += list.map { it.hostId } } }
        }
        compose.setContent {
            LimentyTheme {
                LimentyApp(
                    container = container,
                    openHostRequests = requests,
                    onOpenHostRequestTaken = { request ->
                        taken += request
                        requests.compareAndSet(request, null)
                    },
                )
            }
        }
    }

    private fun request(hostId: String, token: Long = 1) {
        requests.value = OpenHostRequest(hostId, token)
        compose.waitUntil(10_000) { taken.any { it.hostId == hostId && it.token == token } }
        compose.waitForIdle()
    }

    private fun save(container: AppContainer, host: HostProfile) = runBlocking { container.hosts.upsert(host) }

    @Test
    fun `a saved host is opened the way tapping it opens it`() {
        save(app.container, devbox)
        show()

        request("id-devbox")

        assertThat(app.container.connections.sessionFor("id-devbox")).isNotNull()
    }

    @Test
    fun `a host that was deleted says so and connects nothing`() {
        save(app.container, devbox)
        show()

        request("id-gone")

        assertThat(app.container.notice.value).isEqualTo(DELETED_HOST_MESSAGE)
        assertThat(DELETED_HOST_MESSAGE).isEqualTo("This host was deleted from Limenty.")
        assertThat(sessionsEverHeld).isEmpty()
    }

    @Test
    fun `a host the unreadable file cannot vouch for is not called deleted`() {
        File(app.filesDir, "hosts.json").writeText("not json")
        val container = AppContainer(app)
        show(container)

        request("id-devbox")

        assertThat(container.notice.value).isEqualTo("Could not read the saved hosts, so this shortcut cannot open its host.")
        assertThat(sessionsEverHeld).isEmpty()
    }

    @Test
    fun `a locked app connects nothing for a shortcut before it is unlocked`() {
        save(app.container, devbox)
        show()
        shadowOf(app.getSystemService(KeyguardManager::class.java)).setIsDeviceSecure(true)
        compose.runOnUiThread { app.container.lock.onForeground() }
        compose.waitForIdle()
        Thread.sleep(500)
        compose.waitForIdle()
        assertThat(app.container.lock.locked.value).isTrue()

        request("id-devbox")

        assertThat(sessionsEverHeld).isEmpty()
    }

    @Test
    fun `two taps on the same shortcut are two requests`() {
        save(app.container, devbox)
        show()

        request("id-gone", token = 1)
        request("id-gone", token = 2)

        assertThat(taken.map { it.token }).containsExactly(1L, 2L).inOrder()
    }
}
