package dev.sebastiano.ciacola.inspector.sync

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.DefaultButton
import org.jetbrains.jewel.ui.component.Icon
import org.jetbrains.jewel.ui.component.OutlinedButton
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.icons.AllIconsKeys

/** Title of the dialog window of [RefusedNotesDialog]. */
const val REFUSED_NOTES_TITLE = "Unsaved Speaker Notes"

/** Why typed speaker notes are lost when Studio leaves the deck. */
const val REFUSED_NOTES_REASON = "The deck can\u2019t be edited now, so the notes you typed are not in it. If you leave, they are lost."

/** Shown when the notes did not reach the clipboard. */
const val COPY_NOTES_FAILED = "The notes could not be copied. Try again."

object RefusedNotesTestTags {
    const val DIALOG = "refused-notes-dialog"
    const val BTN_STAY = "refused-notes-stay"
    const val BTN_LEAVE = "refused-notes-leave"
    const val BTN_COPY_AND_LEAVE = "refused-notes-copy-and-leave"
}

/**
 * Asks what to do with typed speaker notes that the deck refuses, before Studio leaves the deck. It looks
 * and works like [DocumentCloseGuardDialog]: `Esc`, Cancel and closing the dialog call [onStay].
 */
@Composable
fun RefusedNotesDialog(copyFailed: Boolean, onCopyAndLeave: () -> Unit, onLeave: () -> Unit, onStay: () -> Unit) {
    val scope = rememberCoroutineScope()
    val palette = rememberSyncBannerPalette()
    val baseTextStyle = JewelTheme.defaultTextStyle
    val buttonTextStyle = baseTextStyle.copy(fontSize = 11.sp)
    val stayFocusRequester = remember { FocusRequester() }
    val copyFocusRequester = remember { FocusRequester() }

    SyncDialog(
        title = REFUSED_NOTES_TITLE,
        size = RefusedNotesDialogSize,
        testTag = RefusedNotesTestTags.DIALOG,
        padding = 18.dp,
        onDismissRequest = onStay,
        initialFocusRequester = stayFocusRequester,
        onFocusWrapExit = { direction ->
            val target = if (direction == FocusDirection.Previous) copyFocusRequester else stayFocusRequester
            scope.launch { runCatching { target.requestFocus() } }
        },
        footer = {
            OutlinedButton(
                onClick = onStay,
                modifier = Modifier.focusRequester(stayFocusRequester).testTag(RefusedNotesTestTags.BTN_STAY),
            ) {
                Text("Cancel", style = buttonTextStyle)
            }
            OutlinedButton(onClick = onLeave, modifier = Modifier.testTag(RefusedNotesTestTags.BTN_LEAVE)) {
                Text("Leave Without Notes", style = buttonTextStyle)
            }
            DefaultButton(
                onClick = onCopyAndLeave,
                modifier = Modifier.focusRequester(copyFocusRequester).testTag(RefusedNotesTestTags.BTN_COPY_AND_LEAVE),
            ) {
                Text("Copy Notes and Leave", style = buttonTextStyle)
            }
        },
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(key = AllIconsKeys.General.Error, contentDescription = null, modifier = Modifier.size(16.dp))
            Text(
                text = "Your speaker notes couldn\u2019t be saved",
                style = baseTextStyle.copy(fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = palette.textNormal),
            )
        }
        Text(text = REFUSED_NOTES_REASON, style = baseTextStyle.copy(fontSize = 12.sp, color = palette.textNormal))
        if (copyFailed) {
            Text(text = COPY_NOTES_FAILED, style = baseTextStyle.copy(fontSize = 12.sp, color = JewelTheme.globalColors.text.error))
        }
    }
}

// The dialog fits its height to its text, up to this height.
private val RefusedNotesDialogSize = DpSize(520.dp, 420.dp)
