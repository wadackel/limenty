package dev.wadackel.limenty.ui.components

import android.animation.ValueAnimator
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.wadackel.limenty.core.terminal.TerminalPalette
import dev.wadackel.limenty.ui.theme.LimentyMotion
import kotlin.random.Random

/**
 * Which lines of a redacted area hold a bar, and how far across each runs: a fraction of the width,
 * with zero for a blank line.
 *
 * Derived from [seed] alone, which is the host's id. It must never be derived from the session:
 * bars that followed the content — a short line, a long one, a gap — would show its outline to
 * whoever is holding the phone, which is what hiding it was for. Two hosts get different patterns
 * and one host always gets the same, so the area is recognisable without saying anything.
 */
internal fun redactedBars(seed: String, lines: Int): List<Float> {
    val random = Random(seed.hashCode())
    return List(lines) {
        val blank = random.nextFloat() < BLANK_SHARE
        val width = MIN_WIDTH + random.nextFloat() * (MAX_WIDTH - MIN_WIDTH)
        if (blank) 0f else width
    }
}

private const val BLANK_SHARE = 0.18f
private const val MIN_WIDTH = 0.36f
private const val MAX_WIDTH = 0.92f

/** Drawn at the terminal theme's foreground, so a coloured or a light theme keeps it legible. */
private const val BAR_ALPHA = 0.16f
private const val GLYPH_ALPHA = 0.7f

/**
 * What stands in for terminal text while the app is locked: one bar per line the text would have
 * taken, on the theme's own background, with a lock in the top-right corner.
 *
 * It keeps the size of what it replaces, so unlocking moves nothing. [locked] false fades it out
 * over what is underneath, which is composed only from then on: while locked, the caller composes
 * no content to fade to, and nothing under the bars is hidden by them.
 */
@Composable
fun RedactedCover(
    locked: Boolean,
    seed: String,
    palette: TerminalPalette,
    lineHeight: Dp,
    modifier: Modifier = Modifier,
    /** Where the text this stands in for would start, so the bars line up with it. */
    contentPadding: PaddingValues = PaddingValues(),
    glyphInset: Dp = 8.dp,
) {
    // Read where it is drawn rather than remembered: the setting can change while the app is open.
    val animate = ValueAnimator.areAnimatorsEnabled()
    val coverAlpha by animateFloatAsState(
        targetValue = if (locked) 1f else 0f,
        animationSpec = if (animate) tween(LimentyMotion.TRANSITION_MILLIS) else snap(),
        label = "redaction",
    )
    if (coverAlpha <= 0f) return
    val foreground = Color(palette.foreground)
    Box(
        modifier = modifier
            .graphicsLayer { alpha = coverAlpha }
            .background(Color(palette.background)),
    ) {
        Canvas(modifier = Modifier.fillMaxSize().padding(contentPadding)) {
            val step = lineHeight.toPx()
            if (step <= 0f) return@Canvas
            val lines = (size.height / step).toInt()
            val barHeight = step / 2f
            val corner = CornerRadius(3.dp.toPx())
            redactedBars(seed, lines).forEachIndexed { index, fraction ->
                if (fraction <= 0f) return@forEachIndexed
                drawRoundRect(
                    color = foreground.copy(alpha = BAR_ALPHA),
                    topLeft = Offset(0f, index * step + (step - barHeight) / 2f),
                    size = Size(size.width * fraction, barHeight),
                    cornerRadius = corner,
                )
            }
        }
        LockGlyph(
            color = foreground.copy(alpha = GLYPH_ALPHA),
            modifier = Modifier.align(Alignment.TopEnd).padding(glyphInset),
        )
    }
}

/** A padlock drawn from 24-unit path data, like the other glyphs: there is no icon library. */
@Composable
fun LockGlyph(color: Color, modifier: Modifier = Modifier, size: Dp = 14.dp) {
    val paths = remember { LockPaths.map { PathParser().parsePathString(it).toPath() } }
    Canvas(modifier = modifier.size(size)) {
        scale(this.size.width / GLYPH_UNITS, pivot = Offset.Zero) {
            val stroke = Stroke(width = GLYPH_STROKE, cap = StrokeCap.Round, join = StrokeJoin.Round)
            paths.forEach { drawPath(it, color, style = stroke) }
        }
    }
}

private const val GLYPH_UNITS = 24f
private const val GLYPH_STROKE = 2f
private val LockPaths = listOf(
    "M5 11h14a2 2 0 0 1 2 2v7a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2v-7a2 2 0 0 1 2-2z",
    "M7 11V7a5 5 0 0 1 10 0v4",
)
