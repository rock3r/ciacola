package dev.sebastiano.ciacola.studio

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.inspector.design.DocumentThemeInspectorUi
import dev.sebastiano.ciacola.inspector.insights.StudioInsightsController
import dev.sebastiano.ciacola.ui.LocalStudioDialogsDrawInline
import dev.sebastiano.ciacola.ui.StudioDialog
import dev.sebastiano.ciacola.ui.StudioDialogUndoRedo
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import java.nio.file.Path
import kotlinx.coroutines.CoroutineScope
import org.jetbrains.jewel.foundation.shortcut.JewelAction

/** Title of the Deck Theme dialog's window. */
const val DECK_THEME_DIALOG_TITLE: String = "Deck Theme"

/** Title of the Insights settings dialog's window. */
const val INSIGHTS_SETTINGS_DIALOG_TITLE: String = "Insights Settings"

/** Test tags of the Deck Theme and Insights settings dialogs. */
object StudioSettingsDialogTags {
    const val DECK_THEME: String = "ciacola-theme-dialog"
    const val DECK_THEME_CLOSE: String = "ciacola-theme-dialog-close"
    const val INSIGHTS: String = "ciacola-insights-settings-dialog"
    const val INSIGHTS_CLOSE: String = "ciacola-insights-settings-dialog-close"
}

/** Size of the Deck Theme dialog's window, title bar included. */
internal val DeckThemeDialogSize = DpSize(440.dp, 700.dp)

/** Size of the Insights settings dialog's window, title bar included. */
internal val InsightsSettingsDialogSize = DpSize(460.dp, 640.dp)

/**
 * The deck-level Deck Theme dialog (`F7`): the `Colors / Type / Motion defaults / Palettes` editor in
 * a modal dialog window of its own (#193). It never replaces the selection-scoped `Design | Animate`
 * inspector tabs. The deck theme colours only the deck previews in it; its chrome follows Jewel.
 *
 * Every edit goes to the deck's undo stack as one step, as in the rest of Studio, and the Undo and
 * Redo keys work in the dialog. `Esc`, `F7`, the Close button and the window's close button close it.
 */
@Composable
fun StudioDeckThemeDialog(
    workspace: StudioWorkspaceController,
    onPickDeckFileToCopyThemes: (() -> Path?)?,
    onPickCodeSchemeFile: (() -> Path?)? = null,
) {
    StudioSettingsDialog(
        title = DECK_THEME_DIALOG_TITLE,
        subtitle = "Applies to every slide",
        size = DeckThemeDialogSize,
        testTag = StudioSettingsDialogTags.DECK_THEME,
        closeTestTag = StudioSettingsDialogTags.DECK_THEME_CLOSE,
        onClose = workspace::closeDeckThemeDialog,
        toggleAction = StudioActions.DeckTheme,
        undoRedo = UndoRedo(
            onUndo = { workspace.undo() },
            onRedo = { workspace.redo() },
        ),
    ) {
        DocumentThemeInspectorUi(
            controller = workspace.themeController,
            onPickDeckFileToCopyThemes = onPickDeckFileToCopyThemes,
            onPickCodeSchemeFile = onPickCodeSchemeFile,
            modifier = Modifier.fillMaxSize(),
        )
    }
}

/**
 * The old name of [StudioDeckThemeDialog], from when Deck Theme was a sheet over the stage. It is
 * kept for callers that still use it, and draws the same dialog.
 */
@Composable
fun StudioThemeSheet(
    workspace: StudioWorkspaceController,
    onPickDeckFileToCopyThemes: (() -> Path?)?,
    onPickCodeSchemeFile: (() -> Path?)? = null,
) {
    StudioDeckThemeDialog(workspace, onPickDeckFileToCopyThemes, onPickCodeSchemeFile)
}

/**
 * The Insights settings dialog (`Configure…`): the single-column Jewel Insights settings page in a
 * modal dialog window of its own. `Esc`, the Close button and the window's close button close it.
 */
@Composable
fun StudioInsightsSettingsDialog(
    controller: StudioInsightsController,
    scope: CoroutineScope,
    onClose: () -> Unit,
    currentSlideIndexProvider: (() -> Int)? = null,
) {
    StudioSettingsDialog(
        title = INSIGHTS_SETTINGS_DIALOG_TITLE,
        subtitle = "Decision model & checks",
        size = InsightsSettingsDialogSize,
        testTag = StudioSettingsDialogTags.INSIGHTS,
        closeTestTag = StudioSettingsDialogTags.INSIGHTS_CLOSE,
        onClose = onClose,
    ) {
        InsightsSettingsPage(
            controller = controller,
            scope = scope,
            modifier = Modifier.fillMaxSize(),
            currentSlideIndexProvider = currentSlideIndexProvider,
        )
    }
}

/** The Undo and Redo keys of a settings dialog: see [StudioDialogUndoRedo]. */
internal typealias UndoRedo = StudioDialogUndoRedo

/** `true` draws the Studio settings dialogs inline: [LocalStudioDialogsDrawInline], which UI tests set. */
val LocalStudioSettingsDialogsDrawInline: ProvidableCompositionLocal<Boolean> = LocalStudioDialogsDrawInline

/** A Studio settings dialog. It is a [StudioDialog], which says how its keys and its focus work. */
@Composable
internal fun StudioSettingsDialog(
    title: String,
    subtitle: String?,
    size: DpSize,
    testTag: String,
    closeTestTag: String,
    onClose: () -> Unit,
    toggleAction: JewelAction? = null,
    undoRedo: UndoRedo? = null,
    footer: (@Composable RowScope.() -> Unit)? = null,
    onEscape: () -> Unit = onClose,
    content: @Composable ColumnScope.() -> Unit,
) {
    StudioDialog(title, subtitle, size, testTag, closeTestTag, onClose, toggleAction, undoRedo, footer, onEscape, content)
}
