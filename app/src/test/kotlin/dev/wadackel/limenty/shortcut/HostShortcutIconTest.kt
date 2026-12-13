package dev.wadackel.limenty.shortcut

import android.app.Application
import android.graphics.Bitmap
import androidx.compose.ui.graphics.toArgb
import com.google.common.truth.Truth.assertThat
import dev.wadackel.limenty.ui.theme.LimentyColors
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import kotlin.math.abs

/**
 * The picture a shortcut shows: a letter in the accent on the chrome's dark surface, drawn into the
 * middle of an adaptive icon's canvas so that no launcher mask can cut it.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = Application::class, sdk = [35])
class HostShortcutIconTest {
    private val density = 2f
    private val canvasSide = (108 * density).toInt()

    private fun render(name: String): Bitmap = renderHostIcon(name, density).also { bitmap ->
        // Left for looking at: the images are read by eye as well as measured.
        val dir = File("build/outputs/shortcut-icons").apply { mkdirs() }
        File(dir, "icon-${name.codePoints().toArray().joinToString("-") { it.toString(16) }}.png")
            .outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun near(a: Int, b: Int, tolerance: Int = 40): Boolean = (0..2).all { channel ->
        abs(((a shr (channel * 8)) and 0xFF) - ((b shr (channel * 8)) and 0xFF)) <= tolerance
    }

    private fun Bitmap.lettered(): List<Pair<Int, Int>> {
        val ground = LimentyColors.Surface.toArgb()
        return (0 until height).flatMap { y -> (0 until width).map { x -> x to y } }
            .filter { (x, y) -> !near(getPixel(x, y), ground, tolerance = 12) }
    }

    @Test
    fun `the ground is the chrome's dark surface to the very corners`() {
        val bitmap = render("devbox")

        listOf(0 to 0, canvasSide - 1 to 0, 0 to canvasSide - 1, canvasSide - 1 to canvasSide - 1).forEach { (x, y) ->
            assertThat(bitmap.getPixel(x, y)).isEqualTo(LimentyColors.Surface.toArgb())
        }
    }

    @Test
    fun `the letter is drawn in the accent`() {
        val bitmap = render("devbox")

        val accent = bitmap.lettered().count { (x, y) -> near(bitmap.getPixel(x, y), LimentyColors.Accent.toArgb()) }

        assertThat(accent).isGreaterThan(40)
    }

    @Test
    fun `the letter stays inside the part of the canvas a launcher always shows`() {
        listOf("devbox", "homelab", "Zeta", "ホーム", "gypsy").forEach { name ->
            val bitmap = render(name)
            val inset = (18 * density).toInt()

            val outside = bitmap.lettered().filter { (x, y) ->
                x < inset || y < inset || x >= canvasSide - inset || y >= canvasSide - inset
            }

            assertThat(outside).isEmpty()
        }
    }

    @Test
    fun `the letter sits in the middle of the canvas, whether it has a descender or not`() {
        listOf("devbox", "gypsy", "Zeta").forEach { name ->
            val letter = render(name).lettered()
            val centreX = (letter.minOf { it.first } + letter.maxOf { it.first }) / 2f
            val centreY = (letter.minOf { it.second } + letter.maxOf { it.second }) / 2f

            assertThat(abs(centreX - canvasSide / 2f)).isLessThan(canvasSide * 0.02f)
            assertThat(abs(centreY - canvasSide / 2f)).isLessThan(canvasSide * 0.02f)
        }
    }

    @Test
    fun `the first letter is capitalised and an accented or emoji one is not cut in two`() {
        assertThat(firstLetterOf("devbox")).isEqualTo("D")
        assertThat(firstLetterOf("ホーム")).isEqualTo("ホ")
        assertThat(firstLetterOf("école")).isEqualTo("É")
        assertThat(firstLetterOf("🚀 rocket")).isEqualTo("🚀")
        assertThat(firstLetterOf("ßa")).isEqualTo("SS")
    }

    @Test
    fun `a name that starts with marks that draw nothing takes its letter from the first visible one`() {
        assertThat(firstLetterOf("\u200Bbox")).isEqualTo("B")
        assertThat(firstLetterOf("\uFEFF\u200F\u2060bيت")).isEqualTo("B")
        assertThat(firstLetterOf("\u200Fبيت")).isEqualTo("ب")
    }

    @Test
    fun `a name made only of marks that draw nothing still gets an icon`() {
        assertThat(firstLetterOf("\u200B\u200B")).isEqualTo("\u200B")
        assertThat(render("\u200B\u200B").width).isEqualTo(canvasSide)
    }
}
