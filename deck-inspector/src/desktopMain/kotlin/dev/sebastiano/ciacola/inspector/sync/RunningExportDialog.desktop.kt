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

/** Title of the dialog window of [RunningExportDialog]. */
const val RUNNING_EXPORT_TITLE = "Export in Progress"

/** What the author does that stops a running export, and how [RunningExportDialog] says it. */
enum class ExportStoppingLeave(val consequence: String, val stopLabel: String) {
    CloseDeck(
        consequence = "If you close the deck, the export stops and its file is not saved. $OLDER_FILE_STAYS",
        stopLabel = "Stop Export and Close Deck",
    ),
    Quit(
        consequence = "If you quit, the export stops and its file is not saved. $OLDER_FILE_STAYS",
        stopLabel = "Stop Export and Quit",
    ),
}

// Every exporter writes a temporary file, and gives it the final name only when it is complete.
private const val OLDER_FILE_STAYS = "An older file with the same name stays as it was."

object RunningExportTestTags {
    const val DIALOG = "running-export-dialog"
    const val BTN_STOP = "running-export-stop"
    const val BTN_KEEP = "running-export-keep"
}

/**
 * Asks before [leave] stops a running export. It looks and works like [RefusedNotesDialog]: `Esc` and closing the
 * dialog call [onKeepExporting], the safe choice, which also has the keyboard first.
 */
@Composable
fun RunningExportDialog(leave: ExportStoppingLeave, onStopAndLeave: () -> Unit, onKeepExporting: () -> Unit) {
    val scope = rememberCoroutineScope()
    val palette = rememberSyncBannerPalette()
    val baseTextStyle = JewelTheme.defaultTextStyle
    val buttonTextStyle = baseTextStyle.copy(fontSize = 11.sp)
    val stopFocusRequester = remember { FocusRequester() }
    val keepFocusRequester = remember { FocusRequester() }

    SyncDialog(
        title = RUNNING_EXPORT_TITLE,
        size = RunningExportDialogSize,
        testTag = RunningExportTestTags.DIALOG,
        padding = 18.dp,
        onDismissRequest = onKeepExporting,
        initialFocusRequester = keepFocusRequester,
        onFocusWrapExit = { direction ->
            val target = if (direction == FocusDirection.Previous) keepFocusRequester else stopFocusRequester
            scope.launch { runCatching { target.requestFocus() } }
        },
        footer = {
            OutlinedButton(
                onClick = onStopAndLeave,
                modifier = Modifier.focusRequester(stopFocusRequester).testTag(RunningExportTestTags.BTN_STOP),
            ) {
                Text(leave.stopLabel, style = buttonTextStyle)
            }
            DefaultButton(
                onClick = onKeepExporting,
                modifier = Modifier.focusRequester(keepFocusRequester).testTag(RunningExportTestTags.BTN_KEEP),
            ) {
                Text("Keep Exporting", style = buttonTextStyle)
            }
        },
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(key = AllIconsKeys.General.Warning, contentDescription = null, modifier = Modifier.size(16.dp))
            Text(
                text = "An export is still running",
                style = baseTextStyle.copy(fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = palette.textNormal),
            )
        }
        Text(text = leave.consequence, style = baseTextStyle.copy(fontSize = 12.sp, color = palette.textNormal))
    }
}

// The dialog fits its height to its text, up to this height.
private val RunningExportDialogSize = DpSize(480.dp, 360.dp)
