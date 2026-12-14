package dev.wadackel.limenty.shortcut

import android.app.Application
import android.graphics.Bitmap
import androidx.compose.ui.graphics.toArgb
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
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
        val any = { _: String -> true }
        assertThat(firstLetterOf("devbox", any)).isEqualTo("D")
        assertThat(firstLetterOf("ホーム", any)).isEqualTo("ホ")
        assertThat(firstLetterOf("école", any)).isEqualTo("É")
        assertThat(firstLetterOf("🚀 rocket", any)).isEqualTo("🚀")
        assertThat(firstLetterOf("ßa", any)).isEqualTo("SS")
    }

    @Test
    fun `a unit that draws nothing is passed over and a name of only those keeps its first unit`() {
        val inksLetters = { unit: String -> unit.all { it.isLetter() } }
        assertThat(firstLetterOf("\u200Bbox", inksLetters)).isEqualTo("B")
        assertThat(firstLetterOf("\u200B\u200B", inksLetters)).isEqualTo("\u200B")
    }

    @Test
    fun `a name that starts with characters that leave no ink gets the icon of the name without them`() {
        val plain = render("box")
        listOf(
            "\u200B" to "zero-width space",
            "\uFEFF\u200F" to "byte-order mark and direction mark",
            "\uFE0F" to "variation selector",
            "\u034F" to "combining grapheme joiner",
            "\u3164" to "Hangul filler",
            "\u115F" to "Hangul choseong filler",
            "\u2800" to "braille blank",
            "\u180B" to "Mongolian free variation selector",
        ).forEach { (prefix, what) ->
            assertWithMessage("a name starting with a $what").that(render(prefix + "box").sameAs(plain)).isTrue()
        }
    }

    @Test
    fun `an emoji, an accented letter and a right-to-left name keep the letter they had`() {
        assertThat(render("🚀 rocket").sameAs(render("🚀"))).isTrue()
        assertThat(render("école").sameAs(render("É"))).isTrue()
        assertThat(render("\u200Fبيت").sameAs(render("بيت"))).isTrue()
        assertThat(render("بيت").sameAs(render("box"))).isFalse()
    }

    @Test
    fun `a name made only of characters that leave no ink still gets an icon`() {
        assertThat(render("\u200B\u200B").width).isEqualTo(canvasSide)
    }
}
