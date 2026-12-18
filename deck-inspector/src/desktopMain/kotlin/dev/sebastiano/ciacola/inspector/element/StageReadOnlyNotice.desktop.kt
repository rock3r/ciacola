package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import org.jetbrains.jewel.ui.component.InlineInformationBanner
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.icons.AllIconsKeys

/** What the stage says when an edit is refused because the deck is read-only. */
internal const val READ_ONLY_TEXT_NOTICE = "This deck is read-only, so its text can't be edited."

internal const val READ_ONLY_NOTICE_DISMISS = "Dismiss"

/**
 * A short notice on a text element that the user tried to edit (a double-click or Enter) while the
 * deck is read-only (#162). It is a stock Jewel information banner where the text toolbar would
 * be, so the refusal is explained in place. It stays until the selection changes, the deck becomes
 * writable or the user dismisses it; it never times out.
 */
@Composable
internal fun StageReadOnlyNotice(
    state: StageTextToolbarState,
    stageSize: IntSize,
    nodeBoundsPx: (String) -> Rect?,
) {
    val controller = state.controller
    val nodeId = state.readOnlyNoticeFor ?: return
    val shown = controller.chromeIsReadOnly() && controller.inlineEditingNodeId == null && controller.selectedNodeIds == setOf(nodeId)
    LaunchedEffect(shown) { if (!shown) state.readOnlyNoticeFor = null }
    if (!shown) return
    val block = nodeBoundsPx(nodeId) ?: return

    val density = LocalDensity.current
    var size by remember { mutableStateOf(IntSize.Zero) }
    // The same place as the text toolbar: above the text, below it when there is no room, clear of the handles.
    val offset = textToolbarOffset(block, null, size, stageSize, with(density) { 14.dp.roundToPx() }, with(density) { 4.dp.roundToPx() })
    InlineInformationBanner(
        modifier = Modifier
            .offset { offset }
            .widthIn(max = 360.dp)
            .onSizeChanged { size = it }
            .testTag("ciacola-stage-read-only-notice"),
        iconActions = {
            iconAction(AllIconsKeys.General.Close, READ_ONLY_NOTICE_DISMISS, READ_ONLY_NOTICE_DISMISS) { state.readOnlyNoticeFor = null }
        },
    ) {
        Text(READ_ONLY_TEXT_NOTICE)
    }
}
