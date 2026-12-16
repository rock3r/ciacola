package dev.sebastiano.ciacola.studio

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.ui.inspectorBodyStyle
import dev.sebastiano.ciacola.ui.inspectorCaptionStyle
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.HorizontalProgressBar
import org.jetbrains.jewel.ui.component.Icon
import org.jetbrains.jewel.ui.component.InlineErrorBanner
import org.jetbrains.jewel.ui.component.InlineWarningBanner
import org.jetbrains.jewel.ui.component.OutlinedButton
import org.jetbrains.jewel.ui.component.PopupContainer
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.icons.AllIconsKeys

/** Window titles and test tags of the font sheets. */
object FontSheetTags {
    const val BROWSE_TITLE: String = "Browse Google Fonts"
    const val PAIR_TITLE: String = "Pair Fonts"

    const val BROWSE: String = "ciacola-font-browse"
    const val BROWSE_CLOSE: String = "ciacola-font-browse-close"
    const val BROWSE_SEARCH: String = "ciacola-font-browse-search"
    const val BROWSE_CATEGORY: String = "ciacola-font-browse-category"
    const val BROWSE_FILTER: String = "ciacola-font-browse-filter"
    const val BROWSE_VARIABLE_ONLY: String = "ciacola-font-browse-variable-only"
    const val BROWSE_MULTI_AXIS: String = "ciacola-font-browse-multi-axis"
    const val BROWSE_LIST: String = "ciacola-font-browse-list"
    const val BROWSE_EMPTY: String = "ciacola-font-browse-empty"
    const val BROWSE_STATUS: String = "ciacola-font-browse-status"

    /** A Browse row; the row's Google Fonts slug follows, as in `ciacola-font-browse-row-bitter`. */
    const val BROWSE_ROW: String = "ciacola-font-browse-row-"

    const val PAIR: String = "ciacola-font-pair"
    const val PAIR_CANCEL: String = "ciacola-font-pair-cancel"
    const val PAIR_USE: String = "ciacola-font-pair-use"
    const val PAIR_SHUFFLE: String = "ciacola-font-pair-shuffle"
    const val PAIR_OPTIONS: String = "ciacola-font-pair-options"
    const val PAIR_STYLE_RANGE: String = "ciacola-font-pair-style-range"
    const val PAIR_PREFER_VARIABLE: String = "ciacola-font-pair-prefer-variable"
    const val PAIR_SHOW_DETAILS: String = "ciacola-font-pair-show-details"
    const val PAIR_AUDITION: String = "ciacola-font-pair-audition"
    const val PAIR_AUDITION_NAMES: String = "ciacola-font-pair-audition-names"
    const val PAIR_MESSAGE: String = "ciacola-font-pair-message"
    const val PAIR_STATUS: String = "ciacola-font-pair-status"

    /** A suggested kit; its index (0 to 3) follows. */
    const val PAIR_KIT: String = "ciacola-font-pair-kit-"

    /** A role's dropdown and lock; the role in lower case follows, as in `ciacola-font-pair-lock-display`. */
    const val PAIR_FAMILY: String = "ciacola-font-pair-family-"
    const val PAIR_LOCK: String = "ciacola-font-pair-lock-"
}

/**
 * A quiet `Label ▾` button that opens a Jewel popup under it with [content]. [content] gets a
 * function that closes the popup. `Esc` and a click outside close it too.
 */
@Composable
internal fun SheetPopoverButton(
    label: String,
    tag: String,
    content: @Composable ColumnScope.(close: () -> Unit) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(onClick = { open = !open }, modifier = Modifier.testTag(tag)) {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(label, style = inspectorBodyStyle())
                Icon(AllIconsKeys.General.ChevronDown, contentDescription = null)
            }
        }
        if (open) {
            PopupContainer(
                onDismissRequest = { open = false },
                horizontalAlignment = Alignment.Start,
                modifier = Modifier.widthIn(min = 200.dp).testTag("$tag-popup"),
            ) {
                // The first control takes the keyboard, so the popover works without a pointer.
                val focus = remember { FocusRequester() }
                Column(Modifier.focusRequester(focus).padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    content { open = false }
                }
                LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
            }
        }
    }
}

/**
 * The quiet strip at the bottom of a font sheet: the download progress while [work] runs, an inline
 * message when it failed, or an offline note. Nothing when the sheet is idle and online.
 */
@Composable
internal fun FontSheetStatusStrip(
    work: FontSheetWork,
    offline: Boolean,
    offlineText: String,
    tag: String,
    onRetry: (() -> Unit)?,
) {
    when (work) {
        is FontSheetWork.Working -> Column(
            modifier = Modifier.fillMaxWidth().testTag("$tag-progress"),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(fontSheetProgressText(work), style = inspectorCaptionStyle(), color = JewelTheme.globalColors.text.info)
            val progress = work.progress
            HorizontalProgressBar(
                progress = if (progress == null || progress.total <= 0) 0f else progress.done.toFloat() / progress.total,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        is FontSheetWork.Failed -> InlineErrorBanner(
            text = work.message,
            title = work.title,
            textStyle = inspectorBodyStyle(),
            modifier = Modifier.fillMaxWidth().testTag("$tag-failed"),
            linkActions = if (work.offline || onRetry == null) null else ({ action("Try again", onClick = onRetry) }),
        )
        FontSheetWork.Idle -> if (offline) {
            InlineWarningBanner(
                text = offlineText,
                textStyle = inspectorBodyStyle(),
                modifier = Modifier.fillMaxWidth().testTag("$tag-offline"),
            )
        }
    }
}
