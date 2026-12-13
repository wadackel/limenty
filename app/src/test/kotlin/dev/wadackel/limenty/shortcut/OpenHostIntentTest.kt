package dev.wadackel.limenty.shortcut

import android.content.Intent
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * When an intent that reaches the activity is a request to open a host. Each rule here is the only
 * thing between a launcher icon, a Recents card, a notification or another app and a connection
 * nobody asked for.
 */
class OpenHostIntentTest {
    private fun read(
        action: String? = ACTION_OPEN_HOST,
        component: String? = OPEN_HOST_ALIAS,
        hostId: String? = "host-1",
        flags: Int = 0,
        freshStart: Boolean = true,
    ) = readOpenHost(action, component, hostId, flags, freshStart)

    @Test
    fun `a shortcut's intent through the alias opens the host it names`() {
        assertThat(read()).isEqualTo(OpenHostIntent.Open("host-1"))
    }

    @Test
    fun `the launcher icon and the keep-alive notification are not requests`() {
        assertThat(read(action = Intent.ACTION_MAIN, component = "dev.wadackel.limenty.MainActivity", hostId = null))
            .isEqualTo(OpenHostIntent.NotARequest)
        assertThat(read(action = null, component = "dev.wadackel.limenty.MainActivity", hostId = null))
            .isEqualTo(OpenHostIntent.NotARequest)
    }

    @Test
    fun `the action sent to the exported activity itself is turned away as foreign`() {
        assertThat(read(component = "dev.wadackel.limenty.MainActivity"))
            .isEqualTo(OpenHostIntent.Ignored(IgnoredOpen.Foreign))
        assertThat(read(component = null)).isEqualTo(OpenHostIntent.Ignored(IgnoredOpen.Foreign))
    }

    @Test
    fun `the intent Recents delivers again after the process died opens nothing`() {
        assertThat(read(flags = Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY or Intent.FLAG_ACTIVITY_NEW_TASK))
            .isEqualTo(OpenHostIntent.Ignored(IgnoredOpen.History))
    }

    @Test
    fun `an activity restored with the intent it was created from opens nothing`() {
        assertThat(read(freshStart = false)).isEqualTo(OpenHostIntent.Ignored(IgnoredOpen.Recreated))
    }

    @Test
    fun `a request without a host id opens nothing`() {
        assertThat(read(hostId = null)).isEqualTo(OpenHostIntent.NotARequest)
        assertThat(read(hostId = "  ")).isEqualTo(OpenHostIntent.NotARequest)
    }
}
