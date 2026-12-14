package dev.wadackel.limenty.lock

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class LockAfterTest {
    @Test
    fun `the choices are the five the settings offer, in order`() {
        assertThat(LockAfter.entries.map { it.label })
            .containsExactly("Immediately", "1 minute", "5 minutes", "15 minutes", "1 hour")
            .inOrder()
    }

    @Test
    fun `five minutes is the default`() {
        assertThat(LockAfter.Default).isEqualTo(LockAfter.FiveMinutes)
        assertThat(LockAfter.parse(null)).isEqualTo(LockAfter.FiveMinutes)
    }

    @Test
    fun `a stored name this build does not know falls back to the default, not to no lock`() {
        assertThat(LockAfter.parse("Never")).isEqualTo(LockAfter.Default)
    }

    @Test
    fun `a stored name is read back as it was written`() {
        LockAfter.entries.forEach { assertThat(LockAfter.parse(it.name)).isEqualTo(it) }
    }
}
