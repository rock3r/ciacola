package dev.sebastiano.ciacola.studio

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.testTag
import dev.bnorm.storyboard.easel.isEnterKey
import dev.bnorm.storyboard.easel.overview.OverviewQuickJumpField
import dev.sebastiano.ciacola.ui.NoTouchSelectionHandles
import dev.sebastiano.ciacola.ui.RefocusClearedSearch
import org.jetbrains.jewel.ui.component.SearchTextField
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.component.rememberSearchTextFieldState

/** The Overview's Quick Jump field as a stock, decorated Jewel [SearchTextField]. */
internal val StudioQuickJumpFieldSlot: @Composable (OverviewQuickJumpField) -> Unit = { StudioQuickJumpField(it) }

@Composable
private fun StudioQuickJumpField(field: OverviewQuickJumpField) {
    val searchState = rememberSearchTextFieldState(rememberTextFieldState(field.query))
    val onQueryChange by rememberUpdatedState(field.onQueryChange)
    val onSubmit by rememberUpdatedState(field.onSubmit)
    LaunchedEffect(searchState) {
        snapshotFlow { searchState.textFieldState.text.toString() }.collect { onQueryChange(it) }
    }
    RefocusClearedSearch(searchState.textFieldState.text.toString(), field.focusRequester)
    // Code focuses this field after a click: keep ⌘A from showing touch handles (CMP-8946).
    NoTouchSelectionHandles {
        SearchTextField(
            state = searchState,
            placeholder = { Text("Slide number, title or text") },
            // The decorated variant: a border and focus ring like the Overview's own field.
            undecorated = false,
            modifier = Modifier
                .fillMaxWidth()
                .focusRequester(field.focusRequester)
                .onPreviewKeyEvent { ev ->
                    if (ev.type == KeyEventType.KeyDown && ev.key.isEnterKey()) {
                        onSubmit()
                        true
                    } else {
                        false
                    }
                }
                .testTag("easel-overview-quick-jump-input"),
        )
    }
}
