package dev.wadackel.limenty.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import dev.wadackel.limenty.lock.LockAfter
import dev.wadackel.limenty.ui.components.LimentyDialog
import dev.wadackel.limenty.ui.components.LimentyDialogActions
import dev.wadackel.limenty.ui.components.LimentyTextButton
import dev.wadackel.limenty.ui.theme.LimentyColors
import dev.wadackel.limenty.ui.theme.LimentyShapes
import dev.wadackel.limenty.ui.theme.LimentyText

/** Said under the choices, wherever they are, because it is what makes `Immediately` mean less than it sounds. */
internal const val LOCK_AFTER_NOTE =
    "Limenty also locks when the phone locks. Opening it right after you unlock the phone needs no second unlock."

/** The five times the app may stay in the background before it locks, one of which is chosen. */
@Composable
internal fun LockAfterChoices(current: LockAfter, onChoose: (LockAfter) -> Unit, modifier: Modifier = Modifier) {
    Column(modifier = modifier) {
        LockAfter.entries.forEach { candidate ->
            val chosen = candidate == current
            Text(
                text = candidate.label,
                style = LimentyText.Body,
                color = if (chosen) LimentyColors.Accent else LimentyColors.Text,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(LimentyShapes.Surface)
                    .selectable(selected = chosen, role = Role.RadioButton, onClick = { onChoose(candidate) })
                    // Tall enough to press without aiming, and aligned with the heading it answers.
                    .padding(vertical = 14.dp),
            )
        }
    }
}

/** The section on the unfolded display: the choices, then what the app does regardless of them. */
@Composable
internal fun SecurityBody(current: LockAfter, onChoose: (LockAfter) -> Unit) {
    SettingsHeading("Lock after")
    SettingsGroup { LockAfterChoices(current, onChoose) }
    Text(
        LOCK_AFTER_NOTE,
        style = LimentyText.Secondary,
        color = LimentyColors.Text3,
        modifier = Modifier.padding(
            start = LocalSettingsFrame.current.margin + GROUP_TEXT_INSET,
            end = LocalSettingsFrame.current.margin + GROUP_TEXT_INSET,
            top = 10.dp,
        ),
    )
}

/** The choices on the folded display, in the box the other pickers there use. */
@Composable
internal fun LockAfterDialog(current: LockAfter, onChoose: (LockAfter) -> Unit, onDismiss: () -> Unit) {
    LimentyDialog(title = "Lock after", onDismissRequest = onDismiss) {
        LockAfterChoices(current, onChoose = {
            onChoose(it)
            onDismiss()
        })
        Text(LOCK_AFTER_NOTE, style = LimentyText.Secondary, color = LimentyColors.Text3)
        LimentyDialogActions {
            LimentyTextButton("Close", onDismiss, color = LimentyColors.Text2)
        }
    }
}
