@file:OptIn(org.jetbrains.jewel.foundation.ExperimentalJewelApi::class)

package dev.sebastiano.ciacola.presenter

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.referentialEqualityPolicy
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.awt.ComposeWindow
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.MenuScope
import dev.bnorm.storyboard.AdvanceDirection
import dev.bnorm.storyboard.ContentDecorator
import dev.bnorm.storyboard.Storyboard
import dev.bnorm.storyboard.easel.Animatic
import dev.bnorm.storyboard.easel.EaselWindow
import dev.sebastiano.ciacola.core.logging.CiacolaLoggers
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.inspector.LocalStageDragPreview
import dev.sebastiano.ciacola.inspector.LocalStageInspectionRegistry
import dev.sebastiano.ciacola.inspector.LocalStageInteractiveRegistry
import dev.sebastiano.ciacola.theme.DeckThemePreset
import dev.sebastiano.ciacola.ui.ApplyChangedArguments
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import dev.sebastiano.ciacola.ui.shortcut.LocalStudioCommandAvailability
import dev.sebastiano.ciacola.ui.shortcut.LocalStudioKeyPresses
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import dev.sebastiano.ciacola.ui.shortcut.StudioKeymap
import java.awt.Window as AwtWindow
import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import org.jetbrains.jewel.foundation.shortcut.ShortcutRepeatPolicy
import org.jetbrains.jewel.foundation.shortcut.shortcut

/**
 * Storyboard [EaselWindow] providing Ciacola's Jewel-styled `F2` Presenter View, live stage
 * blackout/whiteout curtains (`B`/`W`), quick slide jump (`Cmd+G`), display routing, and
 * pre-show readiness guardrails.
 */
class PresenterWindow(
    val controller: PresenterController,
    currentPresetProvider: () -> DeckThemePreset = { DeckThemePreset.StageDark },
    onRestoreStageFocus: () -> Boolean = { false },
    commandBindings: Modifier? = null,
) : EaselWindow {
    // Snapshot state, so the window follows a change that [rememberPresenterWindow] makes once the
    // frame is applied (#228). They compare by identity: a lambda has no other equality.
    var currentPresetProvider: () -> DeckThemePreset by mutableStateOf(currentPresetProvider, referentialEqualityPolicy())
    var onRestoreStageFocus: () -> Boolean by mutableStateOf(onRestoreStageFocus, referentialEqualityPolicy())

    /**
     * Window-global commands (Studio's mode, panel and undo keys) bound in this window too, or
     * `null` when the app has none. When set, `F2` reaches the window through them, so the menu
     * item carries no accelerator of its own.
     */
    var commandBindings: Modifier? by mutableStateOf(commandBindings, referentialEqualityPolicy())

    /**
     * Wraps this window's own content. The app uses it to run work that needs this window's frame
     * clock, such as ticking the ambient loop clock that the slide previews read.
     */
    var windowContentDecorator: ContentDecorator by mutableStateOf(ContentDecorator.None)

    override val name: String = "Presenter"
    private var visibleState: Boolean by mutableStateOf(false)

    override var visible: Boolean
        get() = visibleState
        set(value) {
            if (value != visibleState) {
                CiacolaLoggers.Present.info(if (value) "Presenter view window opened" else "Presenter view window closed")
            }
            visibleState = value
        }
    override val initialSize: DpSize get() = DpSize(1120.dp, 680.dp)
    override val minimumSize: DpSize get() = DpSize(760.dp, 500.dp)

    /**
     * The presenter's show-mode keys on the Story window's stage (curtains, animated images, the
     * quick slide jump). Apply them at the Story window's focus root, ahead of its `focusable()`.
     */
    val stageShortcutBindings: Modifier = Modifier.presenterStageShortcutBindings(controller)

    override val decorator: ContentDecorator = ContentDecorator { content ->
        PresenterStageDecorator(
            controller = controller,
            onRestoreStageFocus = this@PresenterWindow.onRestoreStageFocus,
            content = content,
        )
    }

    @OptIn(ExperimentalJewelApi::class)
    @Composable
    override fun MenuScope.Menu() {
        val scope = rememberCoroutineScope()
        LaunchedEffect(controller) {
            controller.refreshDisplays()
        }
        val displays = controller.availableDisplays
        val readiness = controller.readinessStatus()
        // The host turns these items off while it has no slide for them (LocalStudioCommandAvailability).
        val allows = LocalStudioCommandAvailability.current
        val presenterCommands = allows(StudioActions.PresenterView)
        val presentCommands = allows(StudioActions.PresentMode)

        // With Studio's commands, Presenter View is View ▸ Presenter View, with its keys.
        if (commandBindings == null) {
            CheckboxItem(
                text = "Show Presenter View",
                checked = visible,
                enabled = visible || presenterCommands, // An open window can always close.
                shortcut = StudioKeymap.Default.keyShortcut(StudioActions.PresenterView),
            ) {
                visible = it
            }
            Separator()
        }
        Item(
            text = "Previous Build Step",
            enabled = presenterCommands && controller.canStepBackward,
            onClick = { controller.step(scope, AdvanceDirection.Backward) },
        )
        Item(
            text = "Next Build Step",
            enabled = presenterCommands && controller.canStepForward,
            onClick = { controller.step(scope, AdvanceDirection.Forward) },
        )
        Item(
            text = StudioActions.JumpToSlide.title,
            shortcut = StudioKeymap.Default.keyShortcut(StudioActions.JumpToSlide),
            enabled = allows(StudioActions.JumpToSlide) && !controller.isOverviewOpen && !controller.isExternalTextInputActive,
            onClick = {
                val presenterFocused = runCatching {
                    AwtWindow.getWindows()
                        .filterIsInstance<ComposeWindow>()
                        .any { it.isFocused && it.title.endsWith(" - Presenter") }
                }.getOrDefault(false)
                controller.openJumpDialog(
                    if (presenterFocused) JumpDialogHost.Presenter else JumpDialogHost.Story
                )
            },
        )
        Separator()
        CheckboxItem(
            text = "Blackout Screen",
            checked = controller.curtain == StageCurtain.Blackout,
            enabled = presenterCommands && controller.isShowModeActive(),
        ) {
            controller.toggleCurtain(StageCurtain.Blackout)
        }
        CheckboxItem(
            text = "Whiteout Screen",
            checked = controller.curtain == StageCurtain.Whiteout,
            enabled = presenterCommands && controller.isShowModeActive(),
        ) {
            controller.toggleCurtain(StageCurtain.Whiteout)
        }
        if (displays.isNotEmpty()) {
            Separator()
            Menu("Present on Display") {
                for (screen in displays) {
                    Item(
                        text = screen.label,
                        enabled = presentCommands,
                        onClick = { controller.presentOnDisplay(screen) },
                    )
                }
            }
            Item(
                text = "Swap Audience & Presenter Displays",
                enabled = presentCommands && displays.size >= 2,
                onClick = { controller.swapAudienceAndPresenterDisplays() },
            )
        }
        Separator()
        Item(
            text = "Enter Clean Show Mode",
            enabled = presentCommands && readiness.hasClosableAuthoringTools,
            onClick = { controller.enterCleanShowMode() },
        )
    }

    @Composable
    override fun Content() {
        val isDark = currentPresetProvider() == DeckThemePreset.StageDark
        val keyPresses = LocalStudioKeyPresses.current
        windowContentDecorator.decorate {
            // The slide previews here are copies of the live stage. Stage nodes register their bounds
            // and text layouts in the stage registries by element id, so a preview would overwrite
            // the stage's records with its own sizes, and the stage would overwrite them back. Each
            // record wakes the other window, so both drew on every display refresh while idle.
            CompositionLocalProvider(
                LocalStageInspectionRegistry provides null,
                LocalStageInteractiveRegistry provides null,
                LocalStageDragPreview provides null,
            ) {
                CiacolaJewelTheme(isDark = isDark) {
                    Box(modifier = Modifier.fillMaxSize()) {
                        PresenterDashboard(
                            controller = controller,
                            // F2 closes this window; the inline notes editor yields every key but this one.
                            // Once per press, also in the Story window, whose F2 would open this window again.
                            modifier = (commandBindings ?: Modifier).shortcut(
                                StudioActions.PresenterView,
                                repeatPolicy = ShortcutRepeatPolicy.OnceUntilRelease,
                            ) {
                                keyPresses?.spendCurrentPress()
                                visible = false
                            },
                        )
                    }
                }
            }
        }
    }
}

/**
 * Remembers a [PresenterWindow] across Storyboard rebuilds (hot reload, theme switches,
 * timeline edits) without closing the window or resetting the talk timer.
 */
@Composable
fun rememberPresenterWindow(
    animatic: Animatic,
    speakerNotesProvider: (Storyboard) -> DeckSpeakerNotes? = {
        StoryboardSpeakerNotesRegistry.forStoryboard(it)
    },
    currentPresetProvider: () -> DeckThemePreset = { DeckThemePreset.StageDark },
    isStudioOpenProvider: () -> Boolean = { false },
    isStageAuthoringChromeOpenProvider: (() -> Boolean)? = null,
    isInspectOpenProvider: () -> Boolean = { false },
    openAuthoringToolsProvider: () -> List<String> = { emptyList() },
    onEnterCleanShowMode: () -> Unit = {},
    isShowRunningProvider: () -> Boolean = { true },
    onStartShow: () -> Boolean = { false },
    isExternalTextInputActiveProvider: () -> Boolean = { false },
    onRestoreStageFocus: () -> Boolean = { false },
    previewStoryboardProvider: (() -> Storyboard)? = null,
    nextPreviewStoryboardProvider: (() -> Storyboard)? = null,
    documentProvider: (() -> DeckDocument?)? = null,
    openDeckProvider: (() -> Any?)? = null,
    deckTitleProvider: (() -> String?)? = null,
    onSaveSpeakerNote: ((slideId: String, beatIndex: Int, note: String?) -> Boolean)? = null,
    notesEditingBlockedProvider: () -> Boolean = { false },
    initialNotesFontSizeSp: Float = PresenterController.DEFAULT_NOTES_FONT_SP,
    onNotesFontSizeChanged: ((Float) -> Unit)? = null,
    displayRouter: DisplayRoutingAdapter = remember { AwtDisplayRouter() },
    commandBindings: Modifier? = null,
    presentScreenMemory: PresentScreenMemory? = null,
): PresenterWindow {
    val controller = remember {
        PresenterController(
            initialAnimatic = animatic,
            speakerNotesProvider = speakerNotesProvider,
            isStudioOpenProvider = isStudioOpenProvider,
            isStageAuthoringChromeOpenProvider = isStageAuthoringChromeOpenProvider,
            isInspectOpenProvider = isInspectOpenProvider,
            openAuthoringToolsProvider = openAuthoringToolsProvider,
            onEnterCleanShowModeAction = onEnterCleanShowMode,
            isShowRunningProvider = isShowRunningProvider,
            onStartShow = onStartShow,
            isExternalTextInputActiveProvider = isExternalTextInputActiveProvider,
            onRestoreStageFocus = { onRestoreStageFocus() },
            previewStoryboardProvider = previewStoryboardProvider,
            nextPreviewStoryboardProvider = nextPreviewStoryboardProvider,
            documentProvider = documentProvider,
            openDeckProvider = openDeckProvider,
            deckTitleProvider = deckTitleProvider,
            onSaveSpeakerNote = onSaveSpeakerNote,
            notesEditingBlockedProvider = notesEditingBlockedProvider,
            initialNotesFontSizeSp = initialNotesFontSizeSp,
            onNotesFontSizeChanged = onNotesFontSizeChanged,
            displayRouter = displayRouter,
        ).apply {
            if (presentScreenMemory != null) this.presentScreenMemory = presentScreenMemory
        }
    }
    val window = remember(controller) {
        PresenterWindow(
            controller = controller,
            currentPresetProvider = currentPresetProvider,
            onRestoreStageFocus = onRestoreStageFocus,
            commandBindings = commandBindings,
        )
    }
    // The controller and the window change once the frame is applied, never while composing (#228).
    // Their fields are snapshot state, so the Presenter view and the stage overlays follow the change.
    ApplyChangedArguments {
        write(animatic) { controller.animatic = it }
        write(speakerNotesProvider) { controller.speakerNotesProvider = it }
        write(isStudioOpenProvider) { controller.isStudioOpenProvider = it }
        write(isStageAuthoringChromeOpenProvider) { controller.isStageAuthoringChromeOpenProvider = it }
        write(isInspectOpenProvider) { controller.isInspectOpenProvider = it }
        write(openAuthoringToolsProvider) { controller.openAuthoringToolsProvider = it }
        write(onEnterCleanShowMode) { controller.onEnterCleanShowModeAction = it }
        write(isShowRunningProvider) { controller.isShowRunningProvider = it }
        write(onStartShow) { controller.onStartShow = it }
        write(isExternalTextInputActiveProvider) { controller.isExternalTextInputActiveProvider = it }
        write(onRestoreStageFocus) { restore -> controller.onRestoreStageFocus = { restore() } }
        write(previewStoryboardProvider) { controller.previewStoryboardProvider = it }
        write(nextPreviewStoryboardProvider) { controller.nextPreviewStoryboardProvider = it }
        write(documentProvider) { controller.documentProvider = it }
        write(openDeckProvider) { controller.openDeckProvider = it }
        write(deckTitleProvider) { controller.deckTitleProvider = it }
        write(onSaveSpeakerNote) { controller.onSaveSpeakerNote = it }
        write(notesEditingBlockedProvider) { controller.notesEditingBlockedProvider = it }
        write(onNotesFontSizeChanged) { controller.onNotesFontSizeChanged = it }
        write(presentScreenMemory) { if (it != null) controller.presentScreenMemory = it }
    }
    ApplyChangedArguments(controller) {
        write(currentPresetProvider) { window.currentPresetProvider = it }
        write(onRestoreStageFocus) { window.onRestoreStageFocus = it }
        write(commandBindings) { window.commandBindings = it }
    }
    return window
}
