package dev.wadackel.limenty.ui.components

import androidx.activity.ComponentActivity
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class InputCoverTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private var pressed = 0
    private var covered by mutableStateOf(true)

    private fun show() {
        compose.setContent {
            Box(Modifier.fillMaxSize()) {
                Text("Save", Modifier.clickable { pressed++ })
                if (covered) InputCover()
            }
        }
    }

    @Test
    fun `a press on what is under the cover goes nowhere`() {
        show()

        compose.onNodeWithText("Save").performClick()

        assertThat(pressed).isEqualTo(0)
    }

    @Test
    fun `taking the cover away lets the press through`() {
        show()
        covered = false
        compose.waitForIdle()

        compose.onNodeWithText("Save").performClick()

        assertThat(pressed).isEqualTo(1)
    }
}
