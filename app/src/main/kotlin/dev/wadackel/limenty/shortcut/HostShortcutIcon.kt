package dev.wadackel.limenty.shortcut

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.Icon
import androidx.compose.ui.graphics.toArgb
import dev.wadackel.limenty.ui.theme.LimentyColors
import java.text.BreakIterator
import java.util.Locale
import kotlin.math.ceil

/** The side of an adaptive icon's canvas, of which the launcher shows the middle 72dp. */
private const val ADAPTIVE_CANVAS_DP = 108

/** The letter's height against the canvas: 26 of the mock-up's 60px icon, whose visible part is 72 of these 108dp. */
private const val LETTER_SIZE_OF_CANVAS = 26f / 60f * 72f / ADAPTIVE_CANVAS_DP

/**
 * The first character of [displayName] as one a person sees: an emoji or a letter with its
 * accent is one unit, which cutting at the first code point would split. Units for which [draws]
 * is false are passed over, because a name can start with characters that leave no ink (a
 * zero-width space, a variation selector, a Hangul filler) and survive a `trim()`. Which ones do
 * depends on the font, so the caller measures instead of this keeping a list of them.
 */
internal fun firstLetterOf(displayName: String, draws: (String) -> Boolean): String {
    val breaks = BreakIterator.getCharacterInstance()
    breaks.setText(displayName)
    var start = 0
    var end = breaks.next()
    val first = if (end == BreakIterator.DONE) displayName else displayName.substring(0, end)
    while (end != BreakIterator.DONE) {
        val unit = displayName.substring(start, end)
        if (draws(unit)) return unit.uppercase(Locale.ROOT)
        start = end
        end = breaks.next()
    }
    return first.uppercase(Locale.ROOT)
}

/**
 * The shortcut's picture: the host's first letter in the accent on the chrome's dark surface. The
 * launcher masks it to its own shape and adds the app badge, so none is drawn here.
 */
internal fun renderHostIcon(displayName: String, density: Float): Bitmap {
    val side = ceil(ADAPTIVE_CANVAS_DP * density).toInt()
    val bitmap = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    canvas.drawColor(LimentyColors.Surface.toArgb())
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = LimentyColors.Accent.toArgb()
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        textSize = side * LETTER_SIZE_OF_CANVAS
    }
    val bounds = Rect()
    val letter = firstLetterOf(displayName) { unit ->
        paint.getTextBounds(unit, 0, unit.length, bounds)
        !bounds.isEmpty
    }
    // Centred on the glyph's own bounds: centring on the baseline sits a lowercase letter low.
    paint.getTextBounds(letter, 0, letter.length, bounds)
    canvas.drawText(letter, side / 2f - bounds.exactCenterX(), side / 2f - bounds.exactCenterY(), paint)
    return bitmap
}

internal fun hostShortcutIcon(displayName: String, density: Float): Icon = Icon.createWithAdaptiveBitmap(renderHostIcon(displayName, density))
