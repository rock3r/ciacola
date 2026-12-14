@file:OptIn(ExperimentalJewelApi::class)

package dev.sebastiano.ciacola.studio

import dev.sebastiano.ciacola.ui.studioHoverFill
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyShortcut
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.MenuScope
import androidx.compose.ui.window.PopupProperties
import dev.bnorm.storyboard.AdvanceDirection
import dev.bnorm.storyboard.ContentDecorator
import dev.bnorm.storyboard.Storyboard
import dev.bnorm.storyboard.easel.Animatic
import dev.bnorm.storyboard.easel.EaselWindow
import dev.bnorm.storyboard.easel.LocalOverviewOpen
import dev.sebastiano.ciacola.DeckCatalog
import dev.sebastiano.ciacola.DeckEntry
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.StudioSessionStore
import dev.sebastiano.ciacola.document.render.DocumentKeyboardCaptureController
import dev.sebastiano.ciacola.presenter.PresenterController
import dev.sebastiano.ciacola.presenter.PresentScreenMemory
import dev.sebastiano.ciacola.sanitizeDeckId
import dev.sebastiano.ciacola.ui.InspectorSectionState
import dev.sebastiano.ciacola.ui.accessibleFocusRing
import dev.sebastiano.ciacola.ui.rememberAccessibleFocusRingColor
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import dev.sebastiano.ciacola.ui.shortcut.StudioKeymap
import dev.sebastiano.ciacola.studio.warmup.WarmUpNoticePosition
import java.nio.file.Path
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import org.jetbrains.jewel.foundation.shortcut.JewelKeySequence
import org.jetbrains.jewel.foundation.shortcut.JewelKeyStroke
import org.jetbrains.jewel.foundation.shortcut.ShortcutRepeatPolicy
import org.jetbrains.jewel.foundation.shortcut.claimShortcut
import org.jetbrains.jewel.foundation.shortcut.shortcut
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.Icon
import org.jetbrains.jewel.ui.component.PopupMenu
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.component.Tooltip
import org.jetbrains.jewel.ui.component.separator
import org.jetbrains.jewel.ui.icons.AllIconsKeys
import org.jetbrains.jewel.ui.typography

const val ACTIVE_DECK_SYSTEM_PROPERTY = "ciacola.deck"
const val SESSION_FILE_NAME = "session.json"

/** Returns the [StudioSessionStore] persisted under `<rootStoryboardDir>/session.json`. */
fun studioSessionStore(rootStoryboardDir: Path): StudioSessionStore =
    StudioSessionStore(rootStoryboardDir.resolve(SESSION_FILE_NAME))

/**
 * Resolves the `.storyboard` storage directory for [deckId] (used strictly for slide review
 * comments; never stores authored deck content or overrides).
 */
fun storyboardDirForDeck(rootStoryboardDir: Path, deckId: String): Path {
    if (deckId == DeckCatalog.FOUNDATION_ID) {
        return rootStoryboardDir.normalize()
    }
    val safeId = sanitizeDeckId(deckId, fallback = "external-deck")
    val decksRoot = rootStoryboardDir.resolve("decks").normalize()
    val target = decksRoot.resolve(safeId).normalize()
    require(target.startsWith(decksRoot) && target != decksRoot) {
        "Invalid storyboard directory '$target' for deckId='$deckId'"
    }
    return target
}

/**
 * Resolves the initial active deck id: `-Dciacola.deck=<id>` takes precedence over
 * [StudioSessionStore]'s `activeDeckId`, falling back to the first entry in [entries].
 */
fun resolveInitialDeckId(
    rootStoryboardDir: Path,
    systemPropertyOverride: String? = System.getProperty(ACTIVE_DECK_SYSTEM_PROPERTY),
    entries: List<DeckEntry> = DeckCatalog.entries,
): String {
    val overrideEntry = systemPropertyOverride?.trim()?.takeIf { it.isNotEmpty() }
        ?.let { DeckCatalog.byIdOrNull(it, entries) }
    if (overrideEntry != null) return overrideEntry.id
    val persisted = studioSessionStore(rootStoryboardDir).load().activeDeckId
    return DeckCatalog.byId(persisted, entries).id
}

/** Persists the active deck id to `.storyboard/session.json` via [StudioSessionStore]. */
fun persistActiveDeckId(rootStoryboardDir: Path, deckId: String) {
    runCatching {
        studioSessionStore(rootStoryboardDir).update { it.copy(activeDeckId = deckId) }
    }
}

/** Loads the persisted Studio Inspector right-sidebar width from `.storyboard/session.json`. */
fun loadPersistedInspectorWidthDp(rootStoryboardDir: Path): Float = runCatching {
    val store = studioSessionStore(rootStoryboardDir)
    if (!java.nio.file.Files.isRegularFile(store.sessionFile)) {
        return@runCatching DEFAULT_STUDIO_INSPECTOR_WIDTH_DP
    }
    store.load().workspaceLayout.inspectorWidthDp
        .takeIf { it.isFinite() }
        ?.coerceIn(MIN_STUDIO_INSPECTOR_WIDTH_DP, MAX_STUDIO_INSPECTOR_WIDTH_DP)
        ?: DEFAULT_STUDIO_INSPECTOR_WIDTH_DP
}.getOrDefault(DEFAULT_STUDIO_INSPECTOR_WIDTH_DP)

/** Persists the Studio Inspector right-sidebar width to `.storyboard/session.json`. */
fun persistInspectorWidthDp(rootStoryboardDir: Path, widthDp: Float) {
    runCatching {
        val clamped = widthDp.coerceIn(MIN_STUDIO_INSPECTOR_WIDTH_DP, MAX_STUDIO_INSPECTOR_WIDTH_DP)
        studioSessionStore(rootStoryboardDir).update { state ->
            state.copy(workspaceLayout = state.workspaceLayout.copy(inspectorWidthDp = clamped))
        }
    }
}

/** Loads where the divider above the Studio Speaker Notes sits from `.storyboard/session.json`. */
fun loadPersistedSpeakerNotesSplitFraction(rootStoryboardDir: Path): Float = runCatching {
    val store = studioSessionStore(rootStoryboardDir)
    if (!java.nio.file.Files.isRegularFile(store.sessionFile)) {
        return@runCatching DEFAULT_SPEAKER_NOTES_SPLIT_FRACTION
    }
    sanitizeSpeakerNotesSplitFraction(store.load().workspaceLayout.speakerNotesSplitFraction)
}.getOrDefault(DEFAULT_SPEAKER_NOTES_SPLIT_FRACTION)

/** Persists where the divider above the Studio Speaker Notes sits to `.storyboard/session.json`. */
fun persistSpeakerNotesSplitFraction(rootStoryboardDir: Path, fraction: Float) {
    runCatching {
        val safe = sanitizeSpeakerNotesSplitFraction(fraction)
        studioSessionStore(rootStoryboardDir).update { state ->
            state.copy(workspaceLayout = state.workspaceLayout.copy(speakerNotesSplitFraction = safe))
        }
    }
}

/**
 * Saves [workspace]'s inspector width, Speaker Notes split and collapsed sections to
 * `.storyboard/session.json` as they change.
 */
fun bindInspectorLayoutPersistence(workspace: StudioWorkspaceController, rootStoryboardDir: Path) {
    workspace.onInspectorWidthPersisted = { widthDp -> persistInspectorWidthDp(rootStoryboardDir, widthDp) }
    workspace.onSpeakerNotesSplitPersisted = { fraction -> persistSpeakerNotesSplitFraction(rootStoryboardDir, fraction) }
    bindInspectorSectionPersistence(workspace.inspectorSections, rootStoryboardDir)
}

/**
 * Restores the warm-up notice position saved in `.storyboard/session.json` into [workspace], and saves
 * it there whenever the user moves or resets the notice.
 */
fun bindWarmUpNoticePersistence(workspace: StudioWorkspaceController, rootStoryboardDir: Path) {
    // Restore once: a later bind (each recomposition binds again) must not undo a move in progress.
    if (workspace.onWarmUpNoticePositionPersisted == null) {
        workspace.warmUpNoticePosition = loadPersistedWarmUpNoticePosition(rootStoryboardDir)
    }
    workspace.onWarmUpNoticePositionPersisted = { position -> persistWarmUpNoticePosition(rootStoryboardDir, position) }
}

/** Loads the warm-up notice position from `.storyboard/session.json`, or the default bottom-right corner. */
fun loadPersistedWarmUpNoticePosition(rootStoryboardDir: Path): WarmUpNoticePosition = runCatching {
    val store = studioSessionStore(rootStoryboardDir)
    if (!java.nio.file.Files.isRegularFile(store.sessionFile)) return@runCatching WarmUpNoticePosition.Default
    val layout = store.load().workspaceLayout
    WarmUpNoticePosition(layout.warmUpNoticeX, layout.warmUpNoticeY).clamped()
}.getOrDefault(WarmUpNoticePosition.Default)

/** Saves the warm-up notice position to `.storyboard/session.json`. */
fun persistWarmUpNoticePosition(rootStoryboardDir: Path, position: WarmUpNoticePosition) {
    runCatching {
        val clamped = position.clamped()
        studioSessionStore(rootStoryboardDir).update { state ->
            state.copy(
                workspaceLayout = state.workspaceLayout.copy(warmUpNoticeX = clamped.x, warmUpNoticeY = clamped.y),
            )
        }
    }
}

/**
 * Restores the collapsed inspector sections saved in `.storyboard/session.json` into [sections], and
 * saves them there whenever a section is collapsed or expanded.
 */
fun bindInspectorSectionPersistence(sections: InspectorSectionState, rootStoryboardDir: Path) {
    val store = runCatching { studioSessionStore(rootStoryboardDir) }.getOrNull() ?: return
    runCatching {
        if (java.nio.file.Files.isRegularFile(store.sessionFile)) {
            sections.restore(store.load().workspaceLayout.collapsedInspectorSections)
        }
    }
    sections.onChange = { collapsed ->
        runCatching {
            store.update { state ->
                state.copy(workspaceLayout = state.workspaceLayout.copy(collapsedInspectorSections = collapsed.sorted()))
            }
        }
    }
}

/** Loads the persisted Presenter speaker-notes font size (in sp) from `.storyboard/session.json`. */
fun loadPersistedPresenterNotesFontSizeSp(rootStoryboardDir: Path): Float = runCatching {
    val store = studioSessionStore(rootStoryboardDir)
    if (!java.nio.file.Files.isRegularFile(store.sessionFile)) return@runCatching PresenterController.DEFAULT_NOTES_FONT_SP
    store.load().workspaceLayout.presenterNotesFontSizeSp
        .takeIf { it.isFinite() }
        ?.coerceIn(PresenterController.MIN_NOTES_FONT_SP, PresenterController.MAX_NOTES_FONT_SP)
        ?: PresenterController.DEFAULT_NOTES_FONT_SP
}.getOrDefault(PresenterController.DEFAULT_NOTES_FONT_SP)

/** Persists the Presenter speaker-notes font size (in sp) to `.storyboard/session.json`. */
fun persistPresenterNotesFontSizeSp(rootStoryboardDir: Path, fontSizeSp: Float) {
    runCatching {
        val clamped = fontSizeSp.takeIf { it.isFinite() }
            ?.coerceIn(PresenterController.MIN_NOTES_FONT_SP, PresenterController.MAX_NOTES_FONT_SP)
            ?: PresenterController.DEFAULT_NOTES_FONT_SP
        studioSessionStore(rootStoryboardDir).update { state ->
            state.copy(workspaceLayout = state.workspaceLayout.copy(presenterNotesFontSizeSp = clamped))
        }
    }
}

/**
 * Remembers the screens that show the slides and the presenter view for each set of connected
 * screens, in `.storyboard/session.json`. Reads once at creation; writes happen off the UI thread.
 */
internal class SessionPresentScreenMemory(
    private val rootStoryboardDir: Path,
    private val scope: CoroutineScope,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : PresentScreenMemory {
    private val saved = runCatching {
        val store = studioSessionStore(rootStoryboardDir)
        if (java.nio.file.Files.isRegularFile(store.sessionFile)) store.load().workspaceLayout else null
    }.getOrNull()
    private val choices = java.util.concurrent.ConcurrentHashMap(saved?.presentScreenChoices.orEmpty())
    private val presenterChoices = java.util.concurrent.ConcurrentHashMap(saved?.presenterScreenChoices.orEmpty())

    override fun slidesScreenIdFor(layoutKey: String): String? = choices[layoutKey]

    override fun rememberSlidesScreen(layoutKey: String, screenId: String) {
        if (choices.put(layoutKey, screenId) == screenId) return
        persist()
    }

    override fun presenterScreenIdFor(layoutKey: String): String? = presenterChoices[layoutKey]

    override fun rememberPresenterScreen(layoutKey: String, screenId: String) {
        if (presenterChoices.put(layoutKey, screenId) == screenId) return
        persist()
    }

    private fun persist() {
        scope.launch(ioDispatcher) {
            runCatching {
                // Writes the latest choices, read under the store lock, so a write that runs late
                // never brings back an older choice.
                studioSessionStore(rootStoryboardDir).update { state ->
                    val layout = state.workspaceLayout
                    state.copy(
                        workspaceLayout = layout.copy(
                            presentScreenChoices = layout.presentScreenChoices + choices,
                            presenterScreenChoices = layout.presenterScreenChoices + presenterChoices,
                        ),
                    )
                }
            }
        }
    }
}

/**
 * Returns a debounced off-UI-thread callback that persists Presenter notes font zoom changes
 * without blocking Compose key handling or composition on synchronous file I/O.
 */
internal fun createDebouncedNotesFontSizeSaver(
    scope: CoroutineScope,
    rootStoryboardDir: Path,
    debounceMs: Long = 150L,
    ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
): (Float) -> Unit {
    var pendingJob: Job? = null
    return { fontSizeSp ->
        pendingJob?.cancel()
        pendingJob = scope.launch(ioDispatcher) {
            delay(debounceMs)
            persistPresenterNotesFontSizeSp(rootStoryboardDir, fontSizeSp)
        }
    }
}

/**
 * Resolves the active theme name for [deckId] from `CIACOLA_THEME`, [StudioSessionStore], or
 * [document]'s `defaultTheme`.
 */
fun resolveSelectedThemeForDeck(
    rootStoryboardDir: Path,
    deckId: String,
    document: DeckDocument,
    envTheme: String? = System.getenv("CIACOLA_THEME"),
): String {
    val available = document.themes.keys
    val normalizedEnv = envTheme?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
    if (normalizedEnv != null) {
        val envMatch = available.firstOrNull { it.lowercase() == normalizedEnv }
        if (envMatch != null) return envMatch
    }
    val persisted = studioSessionStore(rootStoryboardDir).load().selectedThemeByDeck[deckId]
    if (persisted != null && (available.isEmpty() || persisted in available)) {
        return persisted
    }
    return document.defaultTheme.takeIf { available.isEmpty() || it in available }
        ?: available.firstOrNull()
        ?: "dark"
}

/** Persists the selected theme name for [deckId] in [StudioSessionStore]. */
fun persistSelectedThemeForDeck(rootStoryboardDir: Path, deckId: String, themeName: String) {
    runCatching {
        studioSessionStore(rootStoryboardDir).update { state ->
            state.copy(selectedThemeByDeck = state.selectedThemeByDeck + (deckId to themeName))
        }
    }
}

/**
 * Persists per-deck [Animatic] slide & beat position to `.storyboard/session.json` via
 * [StudioSessionStore]. Only restores on initial launch (`restoreOnEnter = true`);
 * interactive deck switches land on `(0, 0)`.
 */
@Composable
fun DeckSessionAnimaticPersistenceEffect(
    animatic: Animatic,
    document: DeckDocument,
    rootStoryboardDir: Path,
    deckId: String,
    restoreOnEnter: Boolean,
) {
    val hasSlides = document.slides.isNotEmpty()
    LaunchedEffect(animatic, rootStoryboardDir, deckId, restoreOnEnter, hasSlides) {
        if (!hasSlides) return@LaunchedEffect
        if (restoreOnEnter) {
            val session = withContext(Dispatchers.IO) { studioSessionStore(rootStoryboardDir).load() }
            val savedSlideId = session.lastSlideIdByDeck[deckId]
            val savedBeat = session.lastBeatByDeck[deckId] ?: 0
            if (savedSlideId != null) {
                val nonSkipped = document.slides.filterNot { it.skipped }
                val sceneIdx = nonSkipped.indexOfFirst { it.id == savedSlideId }
                if (sceneIdx >= 0) {
                    val maxBeat = nonSkipped[sceneIdx].beats.lastIndex.coerceAtLeast(0)
                    val target = Storyboard.Index(
                        sceneIndex = sceneIdx,
                        frameIndex = savedBeat.coerceIn(0, maxBeat),
                    )
                    if (target in animatic.storyboard.indices && target != animatic.currentIndex) {
                        animatic.jumpTo(target)
                    }
                }
            }
        }
    }
    val settledIndex = animatic.currentIndex
    LaunchedEffect(rootStoryboardDir, deckId, settledIndex, document, hasSlides) {
        if (!hasSlides) return@LaunchedEffect
        val nonSkipped = document.slides.filterNot { it.skipped }
        val slideId = nonSkipped.getOrNull(settledIndex.sceneIndex)?.id ?: return@LaunchedEffect
        val beatIdx = settledIndex.frameIndex.coerceAtLeast(0)
        withContext(Dispatchers.IO) {
            runCatching {
                studioSessionStore(rootStoryboardDir).update { state ->
                    state.copy(
                        lastSlideIdByDeck = state.lastSlideIdByDeck + (deckId to slideId),
                        lastBeatByDeck = state.lastBeatByDeck + (deckId to beatIdx),
                    )
                }
            }
        }
    }
}

/**
 * The Story window's slide navigation as keymap bindings:
 * - `Page Down` / `Page Up` ([StudioActions.NextStep] / [StudioActions.PreviousStep]), what
 *   clickers send, step one build step everywhere: with Studio panels open, and inside an entered
 *   `"interactive": "keyboard"` specimen, which they leave first.
 * - The arrows, `Space`, `Enter` and `Backspace` ([StudioActions.Advance], [StudioActions.Continue],
 *   [StudioActions.GoBack]) step while presenting, and leave Studio's panels their own keys.
 * - `Enter` on a focused keyboard specimen gives it the keyboard (a claim ahead of the keymap), and
 *   `Esc` ([StudioActions.Cancel]) inside an entered one takes it back.
 *
 * All of them yield to a focused text field (a captured specimen keeps every key but `Page Down`,
 * `Page Up` and `Esc`), and to the Overview, which navigates on its own. Apply this at or above
 * the window's fallback focus target, before its `focusable()`.
 */
fun Modifier.storyNavigationBindings(
    animaticProvider: () -> Animatic,
    isTextInputActive: () -> Boolean,
    isStudioOpen: () -> Boolean,
    keyboardController: DocumentKeyboardCaptureController? = null,
    onBeforeNavigate: () -> Unit = {},
): Modifier = composed {
    val scope = rememberCoroutineScope()
    val overviewOpen = LocalOverviewOpen.current

    fun dispatchAdvance(direction: AdvanceDirection) {
        onBeforeNavigate()
        val targetAnimatic = animaticProvider()
        // Animatic.advance supersedes the running press itself. Cancelling the previous press's
        // job here instead would drop that press if it had not started yet.
        scope.launch { targetAnimatic.advance(direction) }
    }

    val kb = keyboardController
    val captured = kb?.isCaptured == true
    val textInput = isTextInputActive()
    val clickerKeys = !overviewOpen && (captured || !textInput)
    val presentingKeys = !overviewOpen && !captured && !textInput && !isStudioOpen()
    val specimenFocused = kb != null && !overviewOpen && !captured && !textInput &&
        kb.focusedKeyboardSlideId != null && kb.focusedKeyboardNodeId != null

    fun clickerStep(direction: AdvanceDirection) {
        if (kb?.isCaptured == true) kb.exitInteractive()
        dispatchAdvance(direction)
    }

    fun enterSpecimen() {
        val slideId = kb?.focusedKeyboardSlideId ?: return
        val nodeId = kb.focusedKeyboardNodeId ?: return
        kb.enterInteractive(slideId, nodeId)
    }

    this
        .shortcut(StudioActions.NextStep, enabled = clickerKeys) { clickerStep(AdvanceDirection.Forward) }
        .shortcut(StudioActions.PreviousStep, enabled = clickerKeys) { clickerStep(AdvanceDirection.Backward) }
        .shortcut(StudioActions.Advance, enabled = presentingKeys) { dispatchAdvance(AdvanceDirection.Forward) }
        .shortcut(StudioActions.Continue, enabled = presentingKeys) { dispatchAdvance(AdvanceDirection.Forward) }
        .shortcut(StudioActions.GoBack, enabled = presentingKeys) { dispatchAdvance(AdvanceDirection.Backward) }
        .claimShortcut(EnterStroke, enabled = specimenFocused, onInvoke = ::enterSpecimen)
        // Esc inside an entered specimen takes the keyboard back: the nearest step of the Escape chain.
        .shortcut(StudioActions.Cancel, enabled = captured, repeatPolicy = ShortcutRepeatPolicy.OnceUntilRelease) {
            kb?.exitInteractive()
        }
}

private val EnterStroke = JewelKeySequence(JewelKeyStroke(Key.Enter))

/**
 * App Bar deck switcher (`<title> ▾`) allowing instant switching across [entries] (defaulting to
 * [DeckCatalog.entries]) plus an `Open .deck.json…` item that loads an external deck file.
 *
 * Focus is released as soon as the popup closes, so no focus ring lingers on the trigger and
 * keyboard input returns to the stage via [onPopupClosed].
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun DeckSwitcherDropdown(
    activeDeck: DeckEntry,
    onSelectDeck: (DeckEntry) -> Unit,
    entries: List<DeckEntry> = DeckCatalog.entries,
    modifier: Modifier = Modifier,
    entriesProvider: (() -> List<DeckEntry>)? = null,
    onOpenDeckFile: (() -> Unit)? = null,
    onPopupClosed: (() -> Unit)? = null,
) {
    var expanded by remember { mutableStateOf(false) }
    var liveEntries by remember(entries) { mutableStateOf(entries) }
    val globalColors = JewelTheme.globalColors
    val focusRingColor = rememberAccessibleFocusRingColor()
    val focusManager = LocalFocusManager.current
    val interaction = remember { MutableInteractionSource() }
    val buttonFocused by interaction.collectIsFocusedAsState()
    val hovered by interaction.collectIsHoveredAsState()
    val shortcutHint = remember(liveEntries) {
        liveEntries.indices.take(9).joinToString(" / ") { deckShortcutText(it).orEmpty() }
    }
    val listedEntries = remember(liveEntries, activeDeck) {
        if (liveEntries.any { it.id == activeDeck.id && it.externalFilePath == activeDeck.externalFilePath }) {
            liveEntries
        } else if (liveEntries.any { it.id == activeDeck.id }) {
            liveEntries.map { if (it.id == activeDeck.id) activeDeck else it }
        } else {
            liveEntries + activeDeck
        }
    }

    fun closePopup() {
        expanded = false
        focusManager.clearFocus(force = true)
        onPopupClosed?.invoke()
    }

    Box(modifier = modifier) {
        Tooltip(
            tooltip = {
                Text(if (shortcutHint.isNotEmpty()) "Switch deck ($shortcutHint)" else "Switch deck")
            },
        ) {
            Row(
                modifier = Modifier
                    .height(26.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .background(
                        when {
                            expanded -> globalColors.outlines.focused.copy(alpha = 0.16f)
                            hovered -> studioHoverFill()
                            else -> Color.Transparent
                        },
                    )
                    .accessibleFocusRing(buttonFocused && !expanded, focusRingColor, cornerRadius = 4.dp)
                    .clickable(
                        interactionSource = interaction,
                        indication = null,
                        role = Role.DropdownList,
                        onClick = {
                            if (expanded) {
                                closePopup()
                            } else {
                                if (entriesProvider != null) {
                                    liveEntries = entriesProvider()
                                }
                                expanded = true
                            }
                        },
                    )
                    .padding(horizontal = 8.dp)
                    .testTag("ciacola-deck-switcher")
                    .semantics {
                        contentDescription = "Deck switcher: ${activeDeck.title}"
                    },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = activeDeck.title,
                    style = JewelTheme.typography.regular.copy(fontWeight = FontWeight.SemiBold),
                    color = globalColors.text.normal,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.widthIn(max = 220.dp),
                )
                Icon(
                    key = AllIconsKeys.General.ChevronDown,
                    contentDescription = null,
                    modifier = Modifier.size(12.dp),
                )
            }
        }

        if (expanded) {
            PopupMenu(
                onDismissRequest = {
                    closePopup()
                    true
                },
                horizontalAlignment = Alignment.Start,
                popupProperties = PopupProperties(focusable = true),
                modifier = Modifier
                    .widthIn(min = 260.dp, max = 360.dp)
                    .testTag("ciacola-deck-switcher-popup"),
            ) {
                listedEntries.forEach { entry ->
                    val isSelected = entry.id == activeDeck.id
                    val boundIndex = liveEntries.indexOfFirst {
                        it.id == entry.id && it.externalFilePath == entry.externalFilePath
                    }.takeIf { it in 0 until 9 }
                        ?: liveEntries.indexOfFirst { it.id == entry.id }.takeIf { it in 0 until 9 }
                    selectableItem(
                        selected = isSelected,
                        keybinding = boundIndex?.let { deckShortcutText(it) }?.let { setOf(it) },
                        onClick = {
                            closePopup()
                            onSelectDeck(entry)
                        },
                    ) {
                        Text(
                            text = entry.title,
                            style = JewelTheme.typography.regular.copy(
                                fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                            ),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .semantics(mergeDescendants = true) {}
                                .testTag("ciacola-deck-option-${entry.id}"),
                        )
                    }
                }
                if (onOpenDeckFile != null) {
                    separator()
                    selectableItem(
                        selected = false,
                        onClick = {
                            closePopup()
                            onOpenDeckFile()
                        },
                    ) {
                        Text(
                            text = "Open .deck.json…",
                            style = JewelTheme.typography.regular,
                            maxLines = 1,
                            modifier = Modifier
                                .semantics(mergeDescendants = true) {}
                                .testTag("ciacola-deck-open-file"),
                        )
                    }
                }
            }
        }
    }
}

/**
 * Menu-only + decorator [EaselWindow] that installs:
 * 1. The macOS top-level `Deck` menu (`⌘⌥1..9`) globally across all Ciacola windows.
 * 2. The Story window's focus root: a fallback focus target with the window's keymap bindings
 *    (slide navigation, [shortcutBindings]), so they work whatever holds focus.
 */
class DeckMenuWindow(
    var activeDeckProvider: () -> DeckEntry,
    var onSelectDeck: (DeckEntry) -> Unit,
    var animaticProvider: () -> Animatic,
    var isTextInputActiveProvider: () -> Boolean,
    var isStudioOpenProvider: () -> Boolean,
    var keyboardController: DocumentKeyboardCaptureController? = null,
    var onBeforeNavigate: () -> Unit = {},
    /**
     * The window's other keymap bindings (Studio commands, the Escape chain, the stage authoring
     * keys, the presenter's stage keys), applied with the navigation bindings at the window's focus
     * root. The navigation bindings are nearer, so their Esc (leaving a keyboard specimen) comes first.
     */
    var shortcutBindings: Modifier = Modifier,
    var entries: List<DeckEntry> = DeckCatalog.entries,
    var entriesProvider: (() -> List<DeckEntry>)? = null,
) : EaselWindow {
    override val name: String = "Deck"
    override var visible: Boolean = false
    internal var deckIdState by mutableStateOf(activeDeckProvider().id)

    override val decorator: ContentDecorator = ContentDecorator { content ->
        val fallbackFocusRequester = remember { FocusRequester() }
        var subtreeHasFocus by remember { mutableStateOf(false) }
        var fallbackFocused by remember { mutableStateOf(false) }
        var requestingFallbackFocus by remember { mutableStateOf(false) }
        val currentDeckId = deckIdState

        LaunchedEffect(subtreeHasFocus, currentDeckId) {
            if (!subtreeHasFocus && !isTextInputActiveProvider() && keyboardController?.isCaptured != true) {
                requestingFallbackFocus = true
                withFrameNanos {}
                if (!subtreeHasFocus && !isTextInputActiveProvider() && keyboardController?.isCaptured != true) {
                    runCatching { fallbackFocusRequester.requestFocus() }
                }
                requestingFallbackFocus = false
            }
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .onFocusChanged { state ->
                    subtreeHasFocus = state.hasFocus
                    fallbackFocused = state.isFocused
                }
                .focusRequester(fallbackFocusRequester)
                .focusProperties { canFocus = requestingFallbackFocus || fallbackFocused }
                // Keymap bindings come before focusable(), so they see the fallback target's focus too.
                .then(shortcutBindings)
                .storyNavigationBindings(
                    animaticProvider = animaticProvider,
                    isTextInputActive = isTextInputActiveProvider,
                    isStudioOpen = isStudioOpenProvider,
                    keyboardController = keyboardController,
                    onBeforeNavigate = onBeforeNavigate,
                )
                .focusable(),
        ) {
            content()
        }
    }

    @OptIn(ExperimentalJewelApi::class)
    @Composable
    override fun MenuScope.Menu() {
        val current = activeDeckProvider()
        val menuEntries = entriesProvider?.invoke() ?: entries
        menuEntries.forEachIndexed { index, entry ->
            RadioButtonItem(
                text = entry.title,
                selected = current.id == entry.id,
                shortcut = StudioActions.SwitchToDeck.getOrNull(index)?.let(StudioKeymap.Default::keyShortcut),
                onClick = { onSelectDeck(entry) },
            )
        }
    }

    @Composable
    override fun Content() = Unit
}

@Composable
fun rememberDeckMenuWindow(
    activeDeckProvider: () -> DeckEntry,
    onSelectDeck: (DeckEntry) -> Unit,
    animaticProvider: () -> Animatic,
    isTextInputActiveProvider: () -> Boolean,
    isStudioOpenProvider: () -> Boolean,
    keyboardController: DocumentKeyboardCaptureController? = null,
    onBeforeNavigate: () -> Unit = {},
    shortcutBindings: Modifier = Modifier,
    entries: List<DeckEntry> = DeckCatalog.entries,
    entriesProvider: (() -> List<DeckEntry>)? = null,
): DeckMenuWindow = remember {
    DeckMenuWindow(
        activeDeckProvider = activeDeckProvider,
        onSelectDeck = onSelectDeck,
        animaticProvider = animaticProvider,
        isTextInputActiveProvider = isTextInputActiveProvider,
        isStudioOpenProvider = isStudioOpenProvider,
        keyboardController = keyboardController,
        onBeforeNavigate = onBeforeNavigate,
        shortcutBindings = shortcutBindings,
        entries = entries,
        entriesProvider = entriesProvider,
    )
}.also {
    it.activeDeckProvider = activeDeckProvider
    it.deckIdState = activeDeckProvider().id
    it.onSelectDeck = onSelectDeck
    it.animaticProvider = animaticProvider
    it.isTextInputActiveProvider = isTextInputActiveProvider
    it.isStudioOpenProvider = isStudioOpenProvider
    it.keyboardController = keyboardController
    it.onBeforeNavigate = onBeforeNavigate
    it.shortcutBindings = shortcutBindings
    it.entries = entries
    it.entriesProvider = entriesProvider
}

/** The keymap's `Switch to Deck N` binding for the deck at [index] (`⌥⌘1` / `Ctrl+Alt+1`). */
private fun deckShortcutText(index: Int): String? =
    StudioActions.SwitchToDeck.getOrNull(index)?.let { StudioKeymap.Default.shortcutText(it) }
