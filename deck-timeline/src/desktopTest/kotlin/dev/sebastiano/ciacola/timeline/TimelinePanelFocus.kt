package dev.sebastiano.ciacola.timeline

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsNodeInteractionsProvider
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performMouseInput

/**
 * Gives the timeline panel the keyboard, as a press in it does. The panel is not a Tab stop and has
 * no focus action of its own, so a test cannot focus it through its semantics. The press lands on
 * the panel's top-left corner, outside its controls.
 */
@OptIn(ExperimentalTestApi::class)
internal fun SemanticsNodeInteractionsProvider.focusTimelinePanel() {
    onNodeWithTag("ciacola-doc-timeline-panel", useUnmergedTree = true).performMouseInput {
        moveTo(Offset(1f, 1f))
        press()
        release()
    }
}
