@file:OptIn(ExperimentalFoundationApi::class)

package dev.sebastiano.ciacola.inspector.sync

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import dev.bnorm.storyboard.easel.LocalPresentingFullscreen
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DocumentIssue
import dev.sebastiano.ciacola.document.HistoryActionNames
import org.jetbrains.jewel.ui.component.DefaultErrorBanner
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.component.Tooltip
import org.jetbrains.jewel.ui.icons.AllIconsKeys

/** Test tag and text of the refused-edit banner, shared with tests. */
object RejectedEditBannerLabels {
    const val TEST_TAG = "ciacola-rejected-edit-banner"
    const val DISMISS = "Dismiss"
    const val DISMISS_DESCRIPTION = "Dismiss refused change message"
}

/** Short plain reasons for the load errors an edit most often runs into. */
private val PlainEditErrorReasons = mapOf(
    "DUPLICATE_NODE_ID" to "two elements on the slide would share one id",
    "BLANK_NODE_ID" to "an element would have no id",
    "DUPLICATE_SLIDE_ID" to "two slides would share one id",
    "BLANK_SLIDE_ID" to "a slide would have no id",
    "INVALID_PAYLOAD_COUNT" to "an element would have no content type, or more than one",
    "OPACITY_OUT_OF_RANGE" to "an opacity would be outside 0 to 100%",
)

/**
 * One plain sentence for a refused edit: what was refused and the first reason. The node and slide
 * names come from [document], never from raw ids, and the edit is named as in Edit > Undo.
 */
fun rejectedEditMessage(label: String?, errors: List<DocumentIssue>, document: DeckDocument?): String {
    val what = HistoryActionNames.actionName(label)?.let { "“$it”" } ?: "This change"
    val first = errors.firstOrNull() ?: return "$what was not applied."
    val reason = PlainEditErrorReasons[first.code] ?: plainDeckErrorMessage(first).trimEnd('.').replaceFirstChar { it.lowercase() }
    val where = plainDeckErrorLocation(first, document)
    val more = if (errors.size > 1) " (and ${errors.size - 1} more)" else ""
    return "$what was not applied: $reason ($where)$more."
}

/**
 * Stock Jewel error banner shown above the stage after the store refuses an edit because its result
 * would not load (`DeckDocumentStore.lastRejectedEditErrors`). It stays until the next accepted
 * edit, undo or redo, or until the author dismisses it. Hidden while presenting to the audience.
 */
@Composable
fun DocumentRejectedEditBanner(
    store: DeckDocumentStore,
    modifier: Modifier = Modifier,
    isAudiencePresenting: Boolean = false,
) {
    val errors = store.lastRejectedEditErrors
    if (errors.isEmpty() || isAudiencePresenting || LocalPresentingFullscreen.current) return
    // Jewel 0.42 remembers banner actions from the first composition, so the action reads the store through state.
    val latestStore by rememberUpdatedState(store)
    val message = rejectedEditMessage(store.lastRejectedEditLabel, errors, store.committedDocument)
    val detail = errors.joinToString("\n") { plainDeckErrorMessage(it) }
    // A new refusal is a new banner, even with the same text.
    key(store.rejectedEditCount) {
        DefaultErrorBanner(
            modifier = modifier.fillMaxWidth().testTag(RejectedEditBannerLabels.TEST_TAG),
            iconActions = {
                iconAction(AllIconsKeys.Actions.Close, RejectedEditBannerLabels.DISMISS_DESCRIPTION, RejectedEditBannerLabels.DISMISS) {
                    latestStore.dismissRejectedEdit()
                }
            },
        ) {
            Tooltip(tooltip = { Text(detail) }) {
                Text(text = message, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}
