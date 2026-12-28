package dev.sebastiano.ciacola.studio

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.ui.trackAuthoringTextInputFocus
import org.jetbrains.jewel.foundation.lazy.SelectableLazyColumn
import org.jetbrains.jewel.foundation.lazy.SelectionMode
import org.jetbrains.jewel.foundation.lazy.items
import org.jetbrains.jewel.foundation.lazy.rememberSelectableLazyListState
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.EditableComboBox
import org.jetbrains.jewel.ui.component.PopupManager
import org.jetbrains.jewel.ui.component.SimpleListItem
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.component.TextField
import org.jetbrains.jewel.ui.typography

private const val MODEL_SUGGESTION_MAX_ROWS = 10

/**
 * The Insights **Model** field. It is a plain Jewel [TextField] until the provider lists its
 * models; then it becomes a Jewel [EditableComboBox] that suggests [suggestions] and still
 * accepts any typed name. [onCommit] receives the text when focus leaves the field, on `Enter`,
 * and when a suggestion is picked. `Esc` puts the [saved] name back.
 *
 * The models can arrive while the user types here. The field then changes only when focus leaves it:
 * the two controls are different, and a change would take the keyboard away in the middle of a name.
 *
 * Jewel's `EditableListComboBox` keeps its text state private and resets it to the selected item
 * when the popup closes, so a free-text model name would be lost. This field therefore uses
 * `EditableComboBox` with the caller's [state] and a Jewel `SelectableLazyColumn` popup.
 */
@Composable
internal fun InsightsModelField(
    state: TextFieldState,
    saved: String,
    placeholder: String,
    suggestions: List<String>,
    onCommit: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    var focused by remember { mutableStateOf(false) }
    var withList by remember { mutableStateOf(suggestions.isNotEmpty()) }
    LaunchedEffect(focused, suggestions.isEmpty()) {
        if (!focused) withList = suggestions.isNotEmpty()
    }
    val fieldModifier = modifier
        .fillMaxWidth()
        .trackAuthoringTextInputFocus()
        .onFocusChanged { focus ->
            focused = focus.hasFocus
            if (!focus.hasFocus) onCommit(state.text.toString())
        }
        .testTag("ciacola-insights-model-field")

    if (!withList) {
        TextField(
            state = state,
            placeholder = {
                Text(
                    text = placeholder,
                    style = JewelTheme.typography.regular,
                    color = insightsSecondaryTextColor(JewelTheme.isDark),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            },
            modifier = fieldModifier.settingsFieldKeys(state, saved) { onCommit(state.text.toString()) },
        )
        return
    }

    val popupManager = remember { PopupManager() }
    val rowHeight = JewelTheme.globalMetrics.rowHeight
    EditableComboBox(
        textFieldState = state,
        // While the suggestions are open, Esc closes them.
        modifier = fieldModifier.settingsFieldRevertKey(state, saved, enabled = !popupManager.isPopupVisible.value),
        maxPopupHeight = rowHeight * minOf(suggestions.size, MODEL_SUGGESTION_MAX_ROWS) + 8.dp,
        onEnterPress = { onCommit(state.text.toString()) },
        popupManager = popupManager,
        popupContent = {
            ModelSuggestionList(
                suggestions = suggestions,
                current = state.text.toString().trim(),
                onPick = { name ->
                    state.setTextAndPlaceCursorAtEnd(name)
                    popupManager.setPopupVisible(false)
                    onCommit(name)
                },
            )
        },
    )
}

@Composable
private fun ModelSuggestionList(
    suggestions: List<String>,
    current: String,
    onPick: (String) -> Unit,
) {
    // No initial selection: the list reports selection changes as picks, so the current value is
    // only highlighted, never selected programmatically.
    val listState = rememberSelectableLazyListState()
    SelectableLazyColumn(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
            .testTag("ciacola-insights-model-suggestions"),
        selectionMode = SelectionMode.Single,
        state = listState,
        onSelectedIndexesChange = { indexes ->
            indexes.firstOrNull()?.let { index -> suggestions.getOrNull(index)?.let(onPick) }
        },
    ) {
        items(suggestions, key = { it }) { name ->
            SimpleListItem(
                text = name,
                selected = isSelected || name == current,
                active = true,
                modifier = Modifier.testTag("ciacola-insights-model-suggestion-$name"),
            )
        }
    }
}
