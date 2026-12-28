package dev.sebastiano.ciacola.studio

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import dev.sebastiano.ciacola.DeckEntry
import dev.sebastiano.ciacola.inspector.design.revealInFileManager
import dev.sebastiano.ciacola.inspector.design.revealInFileManagerLabel
import java.nio.file.Path
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.jetbrains.jewel.ui.component.DefaultErrorBanner
import org.jetbrains.jewel.ui.component.DefaultInformationBanner
import org.jetbrains.jewel.ui.component.DefaultSuccessBanner
import org.jetbrains.jewel.ui.component.DefaultWarningBanner
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.component.Tooltip
import org.jetbrains.jewel.ui.component.banner.BannerIconActionScope
import org.jetbrains.jewel.ui.component.banner.BannerLinkActionScope
import org.jetbrains.jewel.ui.icons.AllIconsKeys

/**
 * A message for the banner under the App Bar: an error (a deck did not open), a warning (Studio
 * refused a command), information (what a command changed besides what the stage shows) or a success
 * (an export is ready). [seq] tells two messages with the same text apart. The banner of a success has
 * a link that shows [file] in the file manager.
 */
@Immutable
data class StudioNotice(val seq: Long, val message: String, val kind: Kind, val file: Path? = null) {
    enum class Kind { Error, Warning, Information, Success }
}

/** Test tags and text of [StudioNoticeBanner], shared with tests. */
object StudioNoticeBannerLabels {
    const val TEST_TAG = "ciacola-studio-notice-banner"
    const val DISMISS = "Dismiss"
    const val DISMISS_DESCRIPTION = "Dismiss message"
}

/** The error message for a deck switch that failed: which deck, and the reason [error] gives. */
internal fun deckOpenFailedMessage(deckTitle: String, error: Throwable): String {
    val detail = error.message?.takeIf { it.isNotBlank() } ?: error::class.simpleName.orEmpty()
    return if (detail.isEmpty()) "Could not open “$deckTitle”." else "Could not open “$deckTitle”: $detail"
}

/** Shows that the deck [deckTitle] did not open, as an error banner that stays until dismissed. */
fun StudioWorkspaceController.showDeckOpenFailed(deckTitle: String, error: Throwable) {
    showNotice(deckOpenFailedMessage(deckTitle, error), StudioNotice.Kind.Error)
}

/**
 * The deck of the [file] the author chose to open, or `null`, with a banner that says why, when it is not a deck file.
 * [entry] is what [externalDeckEntryFor] gave. It reads the file, so on the UI thread always pass it.
 */
fun StudioWorkspaceController.chosenDeckEntry(file: Path, entry: DeckEntry? = externalDeckEntryFor(file)): DeckEntry? =
    entry ?: null.also {
        showNotice("Could not open “${file.fileName}”: $DECK_FILE_ENDINGS_TEXT", StudioNotice.Kind.Error)
    }

/** Says that an export wrote [file]. The message stays until the author dismisses it, also after more edits. */
internal fun StudioWorkspaceController.showExported(file: Path) {
    showNotice("Exported “${file.fileName}”.", StudioNotice.Kind.Success, file)
}

/** Removes the message of [showExported], and no other one. */
internal fun StudioWorkspaceController.dismissExportNotice() {
    notice?.takeIf { it.file != null }?.let { dismissNotice(it.seq) }
}

/**
 * Stock Jewel banner for [notice], in a fixed place under the App Bar: it moves the panels down
 * instead of covering them, follows the light and dark themes, and stays until the author dismisses
 * it with its close button or a newer message replaces it.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun StudioNoticeBanner(
    notice: StudioNotice?,
    onDismiss: (Long) -> Unit,
    modifier: Modifier = Modifier,
    onShowFile: (Path) -> Unit = ::revealInFileManager,
) {
    if (notice == null) return
    val scope = rememberCoroutineScope()
    // Jewel remembers banner actions from the first composition, so the action reads the latest values.
    val latestOnDismiss by rememberUpdatedState(onDismiss)
    val latestSeq by rememberUpdatedState(notice.seq)
    val dismiss: BannerIconActionScope.() -> Unit = {
        iconAction(AllIconsKeys.Actions.Close, StudioNoticeBannerLabels.DISMISS_DESCRIPTION, StudioNoticeBannerLabels.DISMISS) {
            latestOnDismiss(latestSeq)
        }
    }
    val latestOnShowFile by rememberUpdatedState(onShowFile)
    val showFile: (BannerLinkActionScope.() -> Unit)? = notice.file?.let { file ->
        // The file system can be slow to answer.
        { action(revealInFileManagerLabel(), onClick = { scope.launch(Dispatchers.IO) { latestOnShowFile(file) } }) }
    }
    val bannerModifier = modifier.fillMaxWidth().testTag(StudioNoticeBannerLabels.TEST_TAG)
    // A new message is a new banner, even with the same text.
    key(notice.seq) {
        when (notice.kind) {
            StudioNotice.Kind.Error -> DefaultErrorBanner(modifier = bannerModifier, iconActions = dismiss) { Text(notice.message) }
            StudioNotice.Kind.Warning -> DefaultWarningBanner(modifier = bannerModifier, iconActions = dismiss) { Text(notice.message) }
            StudioNotice.Kind.Information ->
                DefaultInformationBanner(modifier = bannerModifier, iconActions = dismiss) { Text(notice.message) }
            StudioNotice.Kind.Success ->
                DefaultSuccessBanner(modifier = bannerModifier, linkActions = showFile, iconActions = dismiss) {
                    // A file name can be long, and the link must stay in view.
                    Tooltip(tooltip = { Text(notice.file?.toString() ?: notice.message) }) {
                        Text(notice.message, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
        }
    }
}
