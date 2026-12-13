package dev.wadackel.limenty.ui.components

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** The pattern is the one thing the locked list says about a session, so it must say nothing. */
class RedactedLinesTest {
    @Test
    fun `a host always gets the same bars`() {
        assertThat(redactedBars("9a1f-host", 12)).isEqualTo(redactedBars("9a1f-host", 12))
    }

    @Test
    fun `two hosts get different bars`() {
        assertThat(redactedBars("9a1f-host", 12)).isNotEqualTo(redactedBars("3c70-host", 12))
    }

    @Test
    fun `a taller area extends the same pattern rather than redrawing it`() {
        val card = redactedBars("9a1f-host", 7)
        val pane = redactedBars("9a1f-host", 14)

        assertThat(pane.take(7)).isEqualTo(card)
    }

    @Test
    fun `bars run between a third and nine tenths of the width, with some lines left blank`() {
        val bars = redactedBars("9a1f-host", 200)

        val drawn = bars.filter { it > 0f }
        assertThat(drawn.min()).isAtLeast(0.36f)
        assertThat(drawn.max()).isAtMost(0.92f)
        assertThat(bars.count { it == 0f }).isGreaterThan(0)
        assertThat(drawn).isNotEmpty()
    }

    @Test
    fun `no area has more bars than lines`() {
        assertThat(redactedBars("9a1f-host", 0)).isEmpty()
        assertThat(redactedBars("9a1f-host", 9)).hasSize(9)
    }
}
