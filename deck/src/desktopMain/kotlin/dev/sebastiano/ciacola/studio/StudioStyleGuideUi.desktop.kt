package dev.sebastiano.ciacola.studio

import dev.sebastiano.ciacola.ui.InspectorMenuComboBox
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.inspector.insights.StudioStyleGuides
import dev.sebastiano.ciacola.inspector.insights.StyleGuideKind
import dev.sebastiano.ciacola.inspector.insights.StyleGuideNotice
import java.awt.FileDialog
import java.awt.Frame
import java.awt.Toolkit
import java.awt.datatransfer.StringSelection
import java.nio.file.Path
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.component.separator
import org.jetbrains.jewel.ui.typography

/** One entry of Hector's style guide picker. */
@Immutable
data class StyleGuideOption(val id: String, val name: String, val isPreset: Boolean)

/** What Hector's style guide picker shows. */
@Immutable
data class StyleGuidePickerModel(
    val options: List<StyleGuideOption>,
    val selectedId: String,
    val notice: StyleGuideNotice? = null,
) {
    val selectedName: String
        get() = options.firstOrNull { it.id == selectedId }?.name ?: selectedId

    companion object {
        fun from(styleGuides: StudioStyleGuides): StyleGuidePickerModel = StyleGuidePickerModel(
            options = styleGuides.guides.map { StyleGuideOption(it.id, it.name, it.kind == StyleGuideKind.Preset) },
            selectedId = styleGuides.selectedId,
            notice = styleGuides.notice,
        )
    }
}

/** Callbacks of Hector's style guide picker. */
class StyleGuidePickerActions(
    val onSelect: (String) -> Unit,
    /** Closes the popup and shows the native file picker. */
    val onImport: () -> Unit,
    /** Copies the distill prompt for the speaker's coding agent. */
    val onCreate: () -> Unit,
    /** The picker appeared: re-read the library so command-line imports show up. */
    val onShown: () -> Unit = {},
)

/**
 * Hector popup picker for the style guide the visual critique checks slides against: every preset
 * and imported guide, then **Import style guide…** and **Create style guide…**, with a quiet
 * notice line for the last import or handoff.
 */
@Composable
internal fun HectorStyleGuidePicker(
    model: StyleGuidePickerModel,
    actions: StyleGuidePickerActions,
    modifier: Modifier = Modifier,
) {
    val isDark = JewelTheme.isDark
    LaunchedEffect(Unit) { actions.onShown() }
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 10.dp)
            .testTag("ciacola-hector-style-guide"),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            text = "Style guide",
            style = JewelTheme.typography.small,
            color = insightsSecondaryTextColor(isDark),
        )
        InspectorMenuComboBox(
            labelContent = {
            Text(
                text = model.selectedName,
                style = JewelTheme.typography.regular,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.testTag("ciacola-hector-style-guide-selected"),
            )
            },
            modifier = Modifier
                .fillMaxWidth()
                .height(28.dp)
                .testTag("ciacola-hector-style-guide-dropdown"),
            content = {
                for (option in model.options) {
                    selectableItem(
                        selected = option.id == model.selectedId,
                        onClick = { actions.onSelect(option.id) },
                    ) {
                        Text(
                            text = option.name,
                            style = JewelTheme.typography.regular,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.testTag("ciacola-hector-style-guide-option-${option.id}"),
                        )
                    }
                }
                separator()
                selectableItem(selected = false, onClick = actions.onImport) {
                    Text(
                        text = "Import style guide…",
                        style = JewelTheme.typography.regular,
                        modifier = Modifier.testTag("ciacola-hector-style-guide-import"),
                    )
                }
                selectableItem(selected = false, onClick = actions.onCreate) {
                    Text(
                        text = "Create style guide…",
                        style = JewelTheme.typography.regular,
                        modifier = Modifier.testTag("ciacola-hector-style-guide-create"),
                    )
                }
            },
        )
        model.notice?.let { notice ->
            Text(
                text = notice.message,
                style = JewelTheme.typography.small,
                color = if (notice.isError) insightsErrorTextColor(isDark) else insightsSecondaryTextColor(isDark),
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.testTag("ciacola-hector-style-guide-notice"),
            )
        }
    }
}

/** Shows the native file picker filtered to Markdown files. */
internal fun pickStyleGuideFile(): Path? {
    val dialog = FileDialog(null as Frame?, "Import style guide (Markdown)", FileDialog.LOAD)
    dialog.setFilenameFilter { _, name ->
        val lower = name.lowercase()
        lower.endsWith(".md") || lower.endsWith(".markdown")
    }
    dialog.isVisible = true
    val dir = dialog.directory
    val file = dialog.file
    return if (dir != null && file != null) Path.of(dir, file) else null
}

/** Puts [text] on the system clipboard; `false` when there is no clipboard (headless). */
internal fun copyToSystemClipboard(text: String): Boolean = runCatching {
    Toolkit.getDefaultToolkit().systemClipboard.setContents(StringSelection(text), null)
}.isSuccess

/** Builds the picker callbacks for [styleGuides]. */
internal fun styleGuidePickerActions(
    styleGuides: StudioStyleGuides,
    pickFile: () -> Path? = ::pickStyleGuideFile,
    copyText: (String) -> Boolean = ::copyToSystemClipboard,
): StyleGuidePickerActions = StyleGuidePickerActions(
    onSelect = styleGuides::select,
    onShown = styleGuides::refresh,
    onImport = { pickFile()?.let(styleGuides::import) },
    onCreate = { styleGuides.noteCreateHandoff(copied = copyText(StudioStyleGuides.CREATE_PROMPT)) },
)
