@file:OptIn(ExperimentalFoundationApi::class)

package dev.sebastiano.ciacola.inspector.sync

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.PopupProperties
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DocumentIssue
import dev.sebastiano.ciacola.ui.clipDisabledFilter
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.Orientation
import org.jetbrains.jewel.ui.component.DefaultButton
import org.jetbrains.jewel.ui.component.DefaultErrorBanner
import org.jetbrains.jewel.ui.component.Divider
import org.jetbrains.jewel.ui.component.IconActionButton
import org.jetbrains.jewel.ui.component.Link
import org.jetbrains.jewel.ui.component.OutlinedButton
import org.jetbrains.jewel.ui.component.PopupContainer
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.component.Tooltip
import org.jetbrains.jewel.ui.icons.AllIconsKeys
import dev.sebastiano.ciacola.ui.shortcut.EscapeHoldLatch
import org.jetbrains.jewel.ui.typography

object InvalidJsonBannerTestTags {
    const val BANNER = "sync-invalid-json-banner"
    const val DETAILS_POPUP = "sync-invalid-json-details"
    const val LOCATION = "sync-invalid-json-location"
    const val MESSAGE = "sync-invalid-json-message"
    const val RAW_MESSAGE = "sync-invalid-json-raw-message"
    const val FILE_PATH = "sync-invalid-json-file-path"
    const val BTN_COPY_FOR_AGENT = "sync-copy-error-for-agent"
    const val BTN_SEND_TO_AGENT = "sync-send-error-to-agent"
    const val HANDOFF_DONE = "sync-copy-error-copied"
    const val OVERWRITE_CONFIRMATION = "sync-overwrite-confirmation"
    const val BTN_OVERWRITE_CONFIRM = "sync-overwrite-confirm"
    const val BTN_OVERWRITE_CANCEL = "sync-overwrite-cancel"
}

object InvalidJsonBannerLabels {
    const val RELOAD = "Reload"
    const val DETAILS = "Details…"
    const val COPY_TOOLTIP = "Copy the full error for an agent"
    const val SEND_TO_AGENT = "Send to Agent"
    const val SEND_TOOLTIP = "Ask the connected agent to fix this"
    const val OVERWRITE = "Overwrite with Studio’s Version…"
    const val OVERWRITE_QUESTION =
        "Replace the file on disk with Studio’s last valid version? Studio first saves the invalid file as a recovery copy."
}

/**
 * Stock Jewel edge-to-edge error banner shown while the deck file on disk is not valid JSON: one
 * line of text plus **Reload** (re-reads the file) and **Details…** (opens [InvalidJsonDetailsPopup]
 * with the location, the parser message, the agent hand-off, and the less common recovery actions).
 */
@Composable
fun DocumentInvalidJsonBanner(
    filePath: String,
    errors: List<DocumentIssue>,
    isBusy: Boolean,
    onReload: () -> Unit,
    onOverwrite: () -> Unit,
    onOpenRecovery: () -> Unit,
    modifier: Modifier = Modifier,
    document: DeckDocument? = null,
    handoff: DeckErrorAgentHandoff = LocalDeckErrorAgentHandoff.current,
    initiallyShowDetails: Boolean = false,
    /** The file that a coding agent must fix. For a `.ciacola` document, it is the unpacked deck file. */
    fileForAgent: String = filePath,
) {
    var detailsOpen by remember { mutableStateOf(initiallyShowDetails) }
    // Jewel 0.42 remembers banner link actions from the first composition only, so the actions
    // read the latest values through state.
    val currentIsBusy by rememberUpdatedState(isBusy)
    val currentOnReload by rememberUpdatedState(onReload)
    // Agent presence is only worth polling while the error is on screen.
    handoff.TrackPresence()
    Box(modifier = modifier.fillMaxWidth()) {
        DefaultErrorBanner(
            text = INVALID_JSON_BANNER_TEXT,
            modifier = Modifier
                .fillMaxWidth()
                .testTag(InvalidJsonBannerTestTags.BANNER),
            linkActions = {
                action(InvalidJsonBannerLabels.RELOAD) { if (!currentIsBusy) currentOnReload() }
                action(InvalidJsonBannerLabels.DETAILS) { detailsOpen = true }
            },
        )
        if (detailsOpen) {
            InvalidJsonDetailsPopup(
                filePath = filePath,
                errors = errors,
                document = document,
                isBusy = isBusy,
                handoff = handoff,
                onOverwrite = onOverwrite,
                onOpenRecovery = {
                    detailsOpen = false
                    onOpenRecovery()
                },
                onDismiss = { detailsOpen = false },
                fileForAgent = fileForAgent,
            )
        }
    }
}

/** Compact stock Jewel popup, anchored under the banner's right edge, with the full error details. */
@Composable
internal fun InvalidJsonDetailsPopup(
    filePath: String,
    errors: List<DocumentIssue>,
    document: DeckDocument?,
    isBusy: Boolean,
    handoff: DeckErrorAgentHandoff,
    onOverwrite: () -> Unit,
    onOpenRecovery: () -> Unit,
    onDismiss: () -> Unit,
    fileForAgent: String = filePath,
) {
    val escapeLatch = remember { EscapeHoldLatch() }
    PopupContainer(
        onDismissRequest = { _ -> onDismiss() },
        horizontalAlignment = Alignment.End,
        popupProperties = PopupProperties(focusable = true),
        modifier = Modifier
            .width(440.dp)
            .testTag(InvalidJsonBannerTestTags.DETAILS_POPUP),
        // On the key-up, so a held Esc does not go on to clear the selection in the window under it.
        onPreviewKeyEvent = { event -> escapeLatch.closeOnRelease(event, onDismiss) },
    ) {
        InvalidJsonDetailsContent(
            filePath = filePath,
            errors = errors,
            document = document,
            isBusy = isBusy,
            handoff = handoff,
            onOverwrite = onOverwrite,
            onOpenRecovery = onOpenRecovery,
            fileForAgent = fileForAgent,
        )
    }
}

@Composable
internal fun InvalidJsonDetailsContent(
    filePath: String,
    errors: List<DocumentIssue>,
    document: DeckDocument?,
    isBusy: Boolean,
    handoff: DeckErrorAgentHandoff,
    onOverwrite: () -> Unit,
    onOpenRecovery: () -> Unit,
    modifier: Modifier = Modifier,
    fileForAgent: String = filePath,
) {
    val first = errors.firstOrNull()
    val infoColor = JewelTheme.globalColors.text.info
    var handoffResult by remember { mutableStateOf<DeckErrorHandoffResult?>(null) }
    var sending by remember { mutableStateOf(false) }
    var confirmingOverwrite by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(handoffResult) {
        if (handoffResult != null) {
            delay(2_000)
            handoffResult = null
        }
    }
    val sendReport: () -> Unit = {
        if (!sending) {
            sending = true
            scope.launch {
                try {
                    handoffResult = handoff.send(
                        formatInvalidJsonAgentReport(fileForAgent, errors, document),
                        deckErrorSlideId(first, document),
                    )
                } finally {
                    sending = false
                }
            }
        }
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = "Invalid JSON in the deck file",
                style = JewelTheme.typography.regular.copy(fontWeight = FontWeight.SemiBold),
                modifier = Modifier.weight(1f),
            )
            handoffResult?.let { result ->
                Text(
                    text = when (result) {
                        DeckErrorHandoffResult.SentToAgent -> "Sent"
                        DeckErrorHandoffResult.Copied -> "Copied"
                        DeckErrorHandoffResult.Failed -> "Could not copy"
                    },
                    color = infoColor,
                    modifier = Modifier.testTag(InvalidJsonBannerTestTags.HANDOFF_DONE),
                )
            }
            if (handoff.isAgentConnected) {
                Tooltip(tooltip = { Text(InvalidJsonBannerLabels.SEND_TOOLTIP) }) {
                    OutlinedButton(
                        onClick = sendReport,
                        modifier = Modifier.testTag(InvalidJsonBannerTestTags.BTN_SEND_TO_AGENT),
                    ) {
                        Text(InvalidJsonBannerLabels.SEND_TO_AGENT)
                    }
                }
            } else {
                IconActionButton(
                    key = AllIconsKeys.Actions.Copy,
                    contentDescription = InvalidJsonBannerLabels.COPY_TOOLTIP,
                    onClick = sendReport,
                    modifier = Modifier.testTag(InvalidJsonBannerTestTags.BTN_COPY_FOR_AGENT).clipDisabledFilter(),
                    tooltip = { Text(InvalidJsonBannerLabels.COPY_TOOLTIP) },
                )
            }
        }

        DetailRow("Where", plainDeckErrorLocation(first, document), InvalidJsonBannerTestTags.LOCATION)
        DetailRow(
            "Problem",
            first?.let(::plainDeckErrorMessage) ?: "The file could not be read.",
            InvalidJsonBannerTestTags.MESSAGE,
        )
        // The full message, JSON input included, is in the copied report.
        first?.let { DetailRow("Parser", it.message.substringBefore("\nJSON input:").trim(),InvalidJsonBannerTestTags.RAW_MESSAGE, muted = true, maxLines = 4) }
        DetailRow("File", filePath, InvalidJsonBannerTestTags.FILE_PATH, muted = true, maxLines = 2)
        val extra = errors.size - 1
        if (extra > 0) {
            Text(
                text = "$extra more ${if (extra == 1) "error is" else "errors are"} in the full report.",
                color = infoColor,
            )
        }

        Divider(orientation = Orientation.Horizontal, modifier = Modifier.fillMaxWidth())

        if (!confirmingOverwrite) {
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                Link(
                    text = "Open Recovery Copy…",
                    onClick = onOpenRecovery,
                    enabled = !isBusy,
                    modifier = Modifier.testTag(SyncUiTestTags.BTN_OPEN_RECOVERY),
                )
                Link(
                    text = InvalidJsonBannerLabels.OVERWRITE,
                    onClick = { confirmingOverwrite = true },
                    enabled = !isBusy,
                    modifier = Modifier.testTag(SyncUiTestTags.BTN_OVERWRITE_INVALID),
                )
            }
        } else {
            Column(
                modifier = Modifier.testTag(InvalidJsonBannerTestTags.OVERWRITE_CONFIRMATION),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(InvalidJsonBannerLabels.OVERWRITE_QUESTION)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                ) {
                    OutlinedButton(
                        onClick = { confirmingOverwrite = false },
                        modifier = Modifier.testTag(InvalidJsonBannerTestTags.BTN_OVERWRITE_CANCEL),
                    ) {
                        Text("Cancel")
                    }
                    DefaultButton(
                        onClick = {
                            confirmingOverwrite = false
                            onOverwrite()
                        },
                        enabled = !isBusy,
                        modifier = Modifier.testTag(InvalidJsonBannerTestTags.BTN_OVERWRITE_CONFIRM),
                    ) {
                        Text("Overwrite")
                    }
                }
            }
        }
    }
}

@Composable
private fun DetailRow(
    label: String,
    value: String,
    tag: String,
    muted: Boolean = false,
    maxLines: Int = 3,
) {
    val infoColor = JewelTheme.globalColors.text.info
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(text = label, color = infoColor, modifier = Modifier.width(56.dp))
        Text(
            text = value,
            color = if (muted) infoColor else JewelTheme.globalColors.text.normal,
            maxLines = maxLines,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .weight(1f)
                .testTag(tag),
        )
    }
}
