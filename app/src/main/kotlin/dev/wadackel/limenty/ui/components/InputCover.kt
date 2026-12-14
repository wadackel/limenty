package dev.wadackel.limenty.ui.components

import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.clearAndSetSemantics

/**
 * Whether the app is locked, for the windows a screen raises of its own. A dialog or a sheet is a
 * window above the app's, so a cover over the screen does not reach it; those draw nothing while
 * this is true and come back when it is not. What the caller holds for them survives; what is
 * remembered inside their content, like a half-typed field, does not.
 */
val LocalAppLocked = compositionLocalOf { false }

/**
 * Draws nothing and takes every touch that lands on it, so what is under it stays where it is and
 * cannot be pressed. Put over a screen that must not be used for a while without being torn down.
 * Touch is not the only way in: [withheldWhen] closes the other two, the screen reader and a keyboard.
 */
@Composable
fun InputCover(modifier: Modifier = Modifier) {
    Box(
        modifier
            .fillMaxSize()
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) awaitPointerEvent().changes.forEach { it.consume() }
                }
            },
    )
}

/**
 * What is under an [InputCover] is also out of reach of a screen reader's click and of focus.
 * `canFocus = false` is not enough for the second: it reaches only the nearest focus target, and a
 * scrolling column inside is one, so focus is refused on the way in.
 */
@OptIn(ExperimentalComposeUiApi::class)
fun Modifier.withheldWhen(withheld: Boolean): Modifier = if (withheld) {
    clearAndSetSemantics { }
        .focusProperties { onEnter = { cancelFocusChange() } }
        .focusGroup()
} else {
    this
}
