package dev.sebastiano.ciacola.studio

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import dev.sebastiano.ciacola.DeckEntry
import java.nio.file.Path
import org.jetbrains.jewel.ui.component.DefaultErrorBanner
import org.jetbrains.jewel.ui.component.DefaultInformationBanner
import org.jetbrains.jewel.ui.component.DefaultWarningBanner
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.component.banner.BannerIconActionScope
import org.jetbrains.jewel.ui.icons.AllIconsKeys

/**
 * A message for the banner under the App Bar: an error (a deck did not open), a warning (Studio
 * refused a command) or information (what a command changed besides what the stage shows).
 * [seq] tells two messages with the same text apart.
 */
@Immutable
data class StudioNotice(val seq: Long, val message: String, val kind: Kind) {
    enum class Kind { Error, Warning, Information }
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

/**
 * Stock Jewel banner for [notice], in a fixed place under the App Bar: it moves the panels down
 * instead of covering them, follows the light and dark themes, and stays until the author dismisses
 * it with its close button or a newer message replaces it.
 */
@Composable
internal fun StudioNoticeBanner(
    notice: StudioNotice?,
    onDismiss: (Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (notice == null) return
    // Jewel remembers banner actions from the first composition, so the action reads the latest values.
    val latestOnDismiss by rememberUpdatedState(onDismiss)
    val latestSeq by rememberUpdatedState(notice.seq)
    val dismiss: BannerIconActionScope.() -> Unit = {
        iconAction(AllIconsKeys.Actions.Close, StudioNoticeBannerLabels.DISMISS_DESCRIPTION, StudioNoticeBannerLabels.DISMISS) {
            latestOnDismiss(latestSeq)
        }
    }
    val bannerModifier = modifier.fillMaxWidth().testTag(StudioNoticeBannerLabels.TEST_TAG)
    // A new message is a new banner, even with the same text.
    key(notice.seq) {
        when (notice.kind) {
            StudioNotice.Kind.Error -> DefaultErrorBanner(modifier = bannerModifier, iconActions = dismiss) { Text(notice.message) }
            StudioNotice.Kind.Warning -> DefaultWarningBanner(modifier = bannerModifier, iconActions = dismiss) { Text(notice.message) }
            StudioNotice.Kind.Information ->
                DefaultInformationBanner(modifier = bannerModifier, iconActions = dismiss) { Text(notice.message) }
        }
    }
}
