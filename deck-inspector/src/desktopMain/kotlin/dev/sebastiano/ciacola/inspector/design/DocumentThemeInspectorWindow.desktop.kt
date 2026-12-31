package dev.sebastiano.ciacola.inspector.design

import dev.sebastiano.ciacola.ui.LocalPendingTextEdits
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.referentialEqualityPolicy
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.MenuScope
import dev.bnorm.storyboard.easel.EaselWindow
import dev.sebastiano.ciacola.theme.ReducedMotionMode
import dev.sebastiano.ciacola.ui.ApplyChangedArguments
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import java.nio.file.Path
import dev.sebastiano.ciacola.ui.shortcut.LocalStudioCommandAvailability
import dev.sebastiano.ciacola.ui.shortcut.StudioActions

/**
 * Standalone [EaselWindow] hosting [DocumentThemeInspectorUi] (`F7`) and the `Theme` menu bar
 * (document theme selector and the motion setting).
 */
class DocumentThemeInspectorWindow(
    controller: DocumentThemeInspectorController,
    isDarkProvider: () -> Boolean = { true },
    currentMotionModeProvider: () -> ReducedMotionMode = { ReducedMotionMode.System },
    systemReducedMotionProvider: () -> Boolean = { false },
    onSelectMotionMode: (ReducedMotionMode) -> Unit = {},
    onPickDeckFileToCopyThemes: (() -> Path?)? = null,
    onPickCodeSchemeFile: (() -> Path?)? = null,
) : EaselWindow {
    // Snapshot state, so the menu and the content follow a change that
    // [rememberDocumentThemeInspectorWindow] makes once the frame is applied (#228). They compare by
    // identity: a lambda has no other equality.
    var controller: DocumentThemeInspectorController by mutableStateOf(controller, referentialEqualityPolicy())
    var isDarkProvider: () -> Boolean by mutableStateOf(isDarkProvider, referentialEqualityPolicy())
    var currentMotionModeProvider: () -> ReducedMotionMode by
        mutableStateOf(currentMotionModeProvider, referentialEqualityPolicy())
    var systemReducedMotionProvider: () -> Boolean by mutableStateOf(systemReducedMotionProvider, referentialEqualityPolicy())
    var onSelectMotionMode: (ReducedMotionMode) -> Unit by mutableStateOf(onSelectMotionMode, referentialEqualityPolicy())
    var onPickDeckFileToCopyThemes: (() -> Path?)? by mutableStateOf(onPickDeckFileToCopyThemes, referentialEqualityPolicy())
    var onPickCodeSchemeFile: (() -> Path?)? by mutableStateOf(onPickCodeSchemeFile, referentialEqualityPolicy())

    override val name: String = "Theme"
    override val initialSize: DpSize = DpSize(440.dp, 680.dp)
    override val minimumSize: DpSize = DpSize(360.dp, 460.dp)
    override var visible: Boolean by mutableStateOf(false)

    @Composable
    override fun MenuScope.Menu() {
        val themes = controller.availableThemeNames()
        val typing = LocalPendingTextEdits.current
        // The host turns theme changes off while it has no deck to change (LocalStudioCommandAvailability).
        // Motion is a Studio preference and stays on.
        val themeAllowed = LocalStudioCommandAvailability.current(StudioActions.DeckTheme)
        for (themeName in themes) {
            RadioButtonItem(
                text = themeName,
                selected = controller.activeThemeName == themeName,
                enabled = themeAllowed,
                onClick = { typing?.flushAll(); controller.selectTheme(themeName) }, // A typed colour belongs to the theme before.
            )
        }
        Separator()
        Menu("Motion") {
            val motionMode = currentMotionModeProvider()
            // The setting behind View ▸ Reduced Motion, which flips between the two "Always" choices.
            // Pause Ambient Loops is View ▸ Pause Ambient Loops; each command has one menu item.
            val sysLabel = if (systemReducedMotionProvider()) "Follow System (Reduced)" else "Follow System (Full)"
            RadioButtonItem(
                text = sysLabel,
                selected = motionMode == ReducedMotionMode.System,
                onClick = { onSelectMotionMode(ReducedMotionMode.System) },
            )
            RadioButtonItem(
                text = "Always Full Motion",
                selected = motionMode == ReducedMotionMode.Full,
                onClick = { onSelectMotionMode(ReducedMotionMode.Full) },
            )
            RadioButtonItem(
                text = "Always Reduced Motion",
                selected = motionMode == ReducedMotionMode.Reduced,
                onClick = { onSelectMotionMode(ReducedMotionMode.Reduced) },
            )
        }
        // The Theme & Palette inspector is View ▸ Deck Theme, with its keys.
    }

    @Composable
    override fun Content() {
        CiacolaJewelTheme(isDark = isDarkProvider()) {
            DocumentThemeInspectorUi(
                controller = controller,
                onPickDeckFileToCopyThemes = onPickDeckFileToCopyThemes,
                onPickCodeSchemeFile = onPickCodeSchemeFile,
            )
        }
    }
}

@Composable
fun rememberDocumentThemeInspectorWindow(
    controller: DocumentThemeInspectorController,
    isDarkProvider: () -> Boolean = { true },
    currentMotionModeProvider: () -> ReducedMotionMode = { ReducedMotionMode.System },
    systemReducedMotionProvider: () -> Boolean = { false },
    onSelectMotionMode: (ReducedMotionMode) -> Unit = {},
    onPickDeckFileToCopyThemes: (() -> Path?)? = null,
    onPickCodeSchemeFile: (() -> Path?)? = null,
): DocumentThemeInspectorWindow {
    val window = remember {
        DocumentThemeInspectorWindow(
            controller = controller,
            isDarkProvider = isDarkProvider,
            currentMotionModeProvider = currentMotionModeProvider,
            systemReducedMotionProvider = systemReducedMotionProvider,
            onSelectMotionMode = onSelectMotionMode,
            onPickDeckFileToCopyThemes = onPickDeckFileToCopyThemes,
            onPickCodeSchemeFile = onPickCodeSchemeFile,
        )
    }
    // The fields change once the frame is applied, never while composing (#228).
    ApplyChangedArguments {
        write(controller) { window.controller = it }
        write(isDarkProvider) { window.isDarkProvider = it }
        write(currentMotionModeProvider) { window.currentMotionModeProvider = it }
        write(systemReducedMotionProvider) { window.systemReducedMotionProvider = it }
        write(onSelectMotionMode) { window.onSelectMotionMode = it }
        write(onPickDeckFileToCopyThemes) { window.onPickDeckFileToCopyThemes = it }
        write(onPickCodeSchemeFile) { window.onPickCodeSchemeFile = it }
    }
    return window
}
