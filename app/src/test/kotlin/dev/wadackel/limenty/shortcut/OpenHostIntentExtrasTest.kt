package dev.wadackel.limenty.shortcut

import android.app.Application
import android.content.ComponentName
import android.content.Intent
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The activity that takes the shortcut is exported, so any app can send it an intent whose extras
 * this process cannot unparcel. Reading one throws, and an intent that is going to be ignored must
 * not be able to take the process down.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class OpenHostIntentExtrasTest {
    private class Unreadable(action: String?, className: String) : Intent(action) {
        var read = false

        init {
            component = ComponentName("dev.wadackel.limenty.debug", className)
        }

        override fun getStringExtra(name: String?): String? {
            read = true
            throw IllegalStateException("cannot unparcel")
        }
    }

    @Test
    fun `an intent from another sender is ignored without its extras being read`() {
        val intent = Unreadable(ACTION_OPEN_HOST, "dev.wadackel.limenty.MainActivity")

        assertThat(intent.toOpenHost(freshStart = true)).isEqualTo(OpenHostIntent.Ignored(IgnoredOpen.Foreign))
        assertThat(intent.read).isFalse()
    }

    @Test
    fun `the launcher icon's intent is not a request and its extras are not read`() {
        val intent = Unreadable(Intent.ACTION_MAIN, "dev.wadackel.limenty.MainActivity")

        assertThat(intent.toOpenHost(freshStart = true)).isEqualTo(OpenHostIntent.NotARequest)
        assertThat(intent.read).isFalse()
    }

    @Test
    fun `a shortcut's extra that cannot be read is not a request instead of a crash`() {
        val intent = Unreadable(ACTION_OPEN_HOST, OPEN_HOST_ALIAS)

        assertThat(intent.toOpenHost(freshStart = true)).isEqualTo(OpenHostIntent.NotARequest)
    }
}
