@file:OptIn(ExperimentalJewelApi::class)

package dev.sebastiano.ciacola.studio

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.referentialEqualityPolicy
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyShortcut
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.MenuScope
import androidx.compose.ui.window.PopupProperties
import dev.bnorm.storyboard.AdvanceDirection
import dev.bnorm.storyboard.ContentDecorator
import dev.bnorm.storyboard.easel.Animatic
import dev.bnorm.storyboard.easel.EaselWindow
import dev.bnorm.storyboard.easel.LocalOverviewOpen
import dev.sebastiano.ciacola.DeckCatalog
import dev.sebastiano.ciacola.DeckEntry
import dev.sebastiano.ciacola.cachedEntries
import dev.sebastiano.ciacola.core.paths.CiacolaAppPaths
import dev.sebastiano.ciacola.core.paths.storyboardStateDir
import dev.sebastiano.ciacola.decks.DECKS_DIR_SYSTEM_PROPERTY
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.StudioSessionStore
import dev.sebastiano.ciacola.document.render.DocumentKeyboardCaptureController
import dev.sebastiano.ciacola.inspector.design.DocumentThemeInspectorController
import dev.sebastiano.ciacola.isSameDeckTarget
import dev.sebastiano.ciacola.listChosenDeck
import dev.sebastiano.ciacola.presenter.PresenterController
import dev.sebastiano.ciacola.presenter.PresentScreenMemory
import dev.sebastiano.ciacola.sanitizeDeckId
import dev.sebastiano.ciacola.ui.FallbackFocusTarget
import dev.sebastiano.ciacola.ui.InspectorSectionState
import dev.sebastiano.ciacola.ui.clipDisabledFilter
import dev.sebastiano.ciacola.ui.fallbackFocusTarget
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import dev.sebastiano.ciacola.ui.shortcut.StudioKeymap
import dev.sebastiano.ciacola.ui.shortcut.ShortcutTooltipContent
import dev.sebastiano.ciacola.studio.warmup.WarmUpNoticePosition
import java.nio.file.Path
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import org.jetbrains.jewel.foundation.shortcut.JewelKeySequence
import org.jetbrains.jewel.foundation.shortcut.JewelKeyStroke
import org.jetbrains.jewel.foundation.shortcut.ShortcutRepeatPolicy
import org.jetbrains.jewel.foundation.shortcut.claimShortcut
import org.jetbrains.jewel.foundation.shortcut.shortcut
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.ActionButton
import org.jetbrains.jewel.ui.component.Icon
import org.jetbrains.jewel.ui.component.PopupMenu
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.component.Tooltip
import org.jetbrains.jewel.ui.component.separator
import org.jetbrains.jewel.ui.icons.AllIconsKeys
import org.jetbrains.jewel.ui.typography

const val ACTIVE_DECK_SYSTEM_PROPERTY = "ciacola.deck"
const val SESSION_FILE_NAME = "session.json"

/**
 * Returns the [StudioSessionStore] for [rootStoryboardDir], the folder with the review folders. For the
 * one of Studio it is the session of the app ([appSessionStore]). A folder that a command names has a
 * session of its own in the app config folder ([storyboardStateDir]), and the store migrates
 * `<rootStoryboardDir>/session.json` from earlier releases on first read.
 */
fun studioSessionStore(
    rootStoryboardDir: Path,
    appPaths: CiacolaAppPaths = CiacolaAppPaths.current(),
): StudioSessionStore = if (isAppReviewsDir(rootStoryboardDir, appPaths)) appSessionStore(appPaths) else StudioSessionStore(
    sessionFile = appPaths.storyboardStateDir(rootStoryboardDir).resolve(SESSION_FILE_NAME),
    legacySessionFile = rootStoryboardDir.resolve(SESSION_FILE_NAME),
)

/**
 * Resolves the review folder of [deckId] in [rootStoryboardDir] (used strictly for slide review
 * comments; never stores authored deck content or overrides).
 *
 * Several files can have the same id. For the comments of a deck, use [reviewDirForDeckFile].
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
 * Resolves the initial active deck: `-Dciacola.deck=<id>` takes precedence over the deck that
 * [StudioSessionStore] remembers, falling back to the first entry in [entries].
 *
 * A remembered file outside the catalog is the answer also when it is gone or damaged. Studio then
 * says that it could not open the file. It never opens a catalog deck with the same id in its place.
 * The file is added to [opened], the decks that the deck list shows after [entries].
 */
fun resolveInitialDeck(
    rootStoryboardDir: Path,
    systemPropertyOverride: String? = System.getProperty(ACTIVE_DECK_SYSTEM_PROPERTY),
    entries: List<DeckEntry> = DeckCatalog.entries,
    opened: MutableList<DeckEntry> = mutableListOf(),
    decksDirProperty: String? = System.getProperty(DECKS_DIR_SYSTEM_PROPERTY),
): DeckEntry {
    val overrideEntry = systemPropertyOverride?.trim()?.takeIf { it.isNotEmpty() }
        ?.let { DeckCatalog.byIdOrNull(it, entries) }
    if (overrideEntry != null) return overrideEntry
    val session = studioSessionStore(rootStoryboardDir).load()
    val file = session.activeDeckFile?.takeIf { it.isNotBlank() }?.let { runCatching { Path.of(it) }.getOrNull() }
    val external = file?.let { externalDeckEntryFor(it, entries, rememberedId = session.activeDeckId) }
        ?: return DeckCatalog.byId(session.activeDeckId, entries)
    // No deck is open yet. With the file itself as the open one, a file that is in the catalog by now
    // opens as the catalog deck, and any other file as itself.
    return listChosenDeck(external, open = external, entries, opened, decksDirProperty)
}

/**
 * Persists [deck] as the active deck to `session.json` via [StudioSessionStore]: its id, and its file
 * when the deck is not in [catalog].
 */
fun persistActiveDeck(
    rootStoryboardDir: Path,
    deck: DeckEntry,
    catalog: List<DeckEntry> = DeckCatalog.cachedEntries(),
) {
    val file = deck.externalFilePath.takeUnless { catalog.any { isSameDeckTarget(it, deck) } }
    runCatching {
        studioSessionStore(rootStoryboardDir).update { it.copy(activeDeckId = deck.id, activeDeckFile = file) }
    }
}

/** Loads the persisted Studio Inspector right-sidebar width from `session.json`. */
fun loadPersistedInspectorWidthDp(rootStoryboardDir: Path): Float = runCatching {
    val store = studioSessionStore(rootStoryboardDir)
    if (!store.hasSavedSession()) {
        return@runCatching DEFAULT_STUDIO_INSPECTOR_WIDTH_DP
    }
    store.load().workspaceLayout.inspectorWidthDp
        .takeIf { it.isFinite() }
        ?.coerceIn(MIN_STUDIO_INSPECTOR_WIDTH_DP, MAX_STUDIO_INSPECTOR_WIDTH_DP)
        ?: DEFAULT_STUDIO_INSPECTOR_WIDTH_DP
}.getOrDefault(DEFAULT_STUDIO_INSPECTOR_WIDTH_DP)

/** Persists the Studio Inspector right-sidebar width to `session.json`. */
fun persistInspectorWidthDp(rootStoryboardDir: Path, widthDp: Float) {
    runCatching {
        val clamped = widthDp.coerceIn(MIN_STUDIO_INSPECTOR_WIDTH_DP, MAX_STUDIO_INSPECTOR_WIDTH_DP)
        studioSessionStore(rootStoryboardDir).update { state ->
            state.copy(workspaceLayout = state.workspaceLayout.copy(inspectorWidthDp = clamped))
        }
    }
}

/** Loads where the divider above the Studio Speaker Notes sits from `session.json`. */
fun loadPersistedSpeakerNotesSplitFraction(rootStoryboardDir: Path): Float = runCatching {
    val store = studioSessionStore(rootStoryboardDir)
    if (!store.hasSavedSession()) {
        return@runCatching DEFAULT_SPEAKER_NOTES_SPLIT_FRACTION
    }
    sanitizeSpeakerNotesSplitFraction(store.load().workspaceLayout.speakerNotesSplitFraction)
}.getOrDefault(DEFAULT_SPEAKER_NOTES_SPLIT_FRACTION)

/** Persists where the divider above the Studio Speaker Notes sits to `session.json`. */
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
 * `session.json` as they change.
 */
fun bindInspectorLayoutPersistence(workspace: StudioWorkspaceController, rootStoryboardDir: Path) {
    workspace.onInspectorWidthPersisted = { widthDp -> persistInspectorWidthDp(rootStoryboardDir, widthDp) }
    workspace.onSpeakerNotesSplitPersisted = { fraction -> persistSpeakerNotesSplitFraction(rootStoryboardDir, fraction) }
    bindInspectorSectionPersistence(workspace.inspectorSections, rootStoryboardDir)
}

/**
 * Restores the warm-up notice position saved in `session.json` into [workspace], and saves
 * it there whenever the user moves or resets the notice.
 */
fun bindWarmUpNoticePersistence(workspace: StudioWorkspaceController, rootStoryboardDir: Path) {
    // Restore once: a later bind (each recomposition binds again) must not undo a move in progress.
    if (workspace.onWarmUpNoticePositionPersisted == null) {
        workspace.warmUpNoticePosition = loadPersistedWarmUpNoticePosition(rootStoryboardDir)
    }
    workspace.onWarmUpNoticePositionPersisted = { position -> persistWarmUpNoticePosition(rootStoryboardDir, position) }
}

/** Loads the warm-up notice position from `session.json`, or the default bottom-right corner. */
fun loadPersistedWarmUpNoticePosition(rootStoryboardDir: Path): WarmUpNoticePosition = runCatching {
    val store = studioSessionStore(rootStoryboardDir)
    if (!store.hasSavedSession()) return@runCatching WarmUpNoticePosition.Default
    val layout = store.load().workspaceLayout
    WarmUpNoticePosition(layout.warmUpNoticeX, layout.warmUpNoticeY).clamped()
}.getOrDefault(WarmUpNoticePosition.Default)

/** Saves the warm-up notice position to `session.json`. */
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
 * Restores the collapsed inspector sections saved in `session.json` into [sections], and
 * saves them there whenever a section is collapsed or expanded.
 */
fun bindInspectorSectionPersistence(sections: InspectorSectionState, rootStoryboardDir: Path) {
    val store = runCatching { studioSessionStore(rootStoryboardDir) }.getOrNull() ?: return
    runCatching {
        if (store.hasSavedSession()) {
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

/** Loads the persisted Presenter speaker-notes font size (in sp) from `session.json`. */
fun loadPersistedPresenterNotesFontSizeSp(rootStoryboardDir: Path): Float = runCatching {
    val store = studioSessionStore(rootStoryboardDir)
    if (!store.hasSavedSession()) return@runCatching PresenterController.DEFAULT_NOTES_FONT_SP
    store.load().workspaceLayout.presenterNotesFontSizeSp
        .takeIf { it.isFinite() }
        ?.coerceIn(PresenterController.MIN_NOTES_FONT_SP, PresenterController.MAX_NOTES_FONT_SP)
        ?: PresenterController.DEFAULT_NOTES_FONT_SP
}.getOrDefault(PresenterController.DEFAULT_NOTES_FONT_SP)

/** Persists the Presenter speaker-notes font size (in sp) to `session.json`. */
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
 * screens, in `session.json`. Reads once at creation; writes happen off the UI thread.
 */
internal class SessionPresentScreenMemory(
    private val rootStoryboardDir: Path,
    private val scope: CoroutineScope,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : PresentScreenMemory {
    private val saved = runCatching {
        val store = studioSessionStore(rootStoryboardDir)
        if (store.hasSavedSession()) store.load().workspaceLayout else null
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
 * [document]'s `defaultTheme`. Studio gives the deck's [sessionKeyFor] as [deckId].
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

/**
 * The Deck Theme controller of the open deck. It stores the theme that the author picks, and only that:
 * a deck without a pick follows its own `defaultTheme`. The pick is stored for [deckId], which is the
 * deck's [sessionKeyFor] in Studio. [onPicked] gets it too.
 */
internal fun createDeckThemeController(
    store: DeckDocumentStore,
    rootStoryboardDir: Path,
    deckId: String,
    initialThemeName: String,
    onPicked: (String) -> Unit = {},
): DocumentThemeInspectorController = DocumentThemeInspectorController(
    store = store,
    initialThemeName = initialThemeName,
    onThemePicked = {
        onPicked(it)
        persistSelectedThemeForDeck(rootStoryboardDir, deckId, it)
    },
)

/** Persists the selected theme name for [deckId] in [StudioSessionStore]. */
fun persistSelectedThemeForDeck(rootStoryboardDir: Path, deckId: String, themeName: String) {
    runCatching {
        studioSessionStore(rootStoryboardDir).update { state ->
            state.copy(selectedThemeByDeck = state.selectedThemeByDeck + (deckId to themeName))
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
 * the window's fallback focus target, before its `fallbackFocusTarget()`.
 */
@Composable
fun Modifier.storyNavigationBindings(
    animaticProvider: () -> Animatic,
    isTextInputActive: () -> Boolean,
    isStudioOpen: () -> Boolean,
    keyboardController: DocumentKeyboardCaptureController? = null,
    onBeforeNavigate: () -> Unit = {},
): Modifier {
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

    return this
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
 * Which of [entries] is the [open] deck, or -1. Two files can hold the same deck id, for example a deck
 * and its copy, so the entry of the open file wins over one that only has the same id.
 */
internal fun openDeckIndex(entries: List<DeckEntry>, open: DeckEntry): Int =
    entries.indexOfFirst { isSameDeckTarget(it, open) }.takeIf { it >= 0 }
        ?: entries.indexOfFirst { it.id == open.id }

/**
 * [entries] with the [open] deck in it. The open deck takes the place of an entry with its id only when
 * one of the two has no file path: that entry is the same deck, from the catalog. An entry with another
 * path is another file, for example the open deck's file after a rename, so it stays and the user can
 * choose it. The open deck then goes at the end.
 */
internal fun withOpenDeck(entries: List<DeckEntry>, open: DeckEntry): List<DeckEntry> {
    if (entries.any { isSameDeckTarget(it, open) }) return entries
    val sameDeck = entries.indexOfFirst {
        it.id == open.id && (it.externalFilePath == null || open.externalFilePath == null)
    }
    return if (sameDeck < 0) entries + open else entries.toMutableList().also { it[sameDeck] = open }
}

/**
 * App Bar deck switcher (the title and a chevron) allowing instant switching across [entries] (defaulting to
 * [DeckCatalog.entries]) plus an `Open…` item that loads an external deck file.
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
    val focusManager = LocalFocusManager.current
    val shortcutHint = remember(liveEntries) { deckSwitchShortcutHint(liveEntries.size) }
    val listedEntries = remember(liveEntries, activeDeck) { withOpenDeck(liveEntries, activeDeck) }

    fun closePopup() {
        expanded = false
        focusManager.clearFocus(force = true)
        onPopupClosed?.invoke()
    }

    fun openPopup() {
        if (entriesProvider != null) {
            liveEntries = entriesProvider()
        }
        expanded = true
    }

    // In the App Bar, the deck switcher is an item of the bar's left group (#240): Enter or Space there opens it.
    val roving = LocalAppBarRoving.current
    AppBarOpenRequests(AppBarItem.DeckSwitcher) { if (!expanded) openPopup() }
    Box(modifier = modifier.appBarItem(AppBarItem.DeckSwitcher)) {
        // A stock Jewel toolbar button with the title and a chevron, like the IDE's project widget (#152).
        Tooltip(tooltip = { ShortcutTooltipContent("Switch deck", shortcutHint) }) {
            ActionButton(
                onClick = {
                    roving?.highlight(AppBarItem.DeckSwitcher)
                    if (expanded) closePopup() else openPopup()
                },
                focusable = appBarItemFocusable(AppBarItem.DeckSwitcher),
                modifier = Modifier
                    .height(26.dp)
                    .testTag("ciacola-deck-switcher")
                    .semantics {
                        contentDescription = "Deck switcher: ${activeDeck.title}"
                    }
                    .clipDisabledFilter(),
                contentPadding = PaddingValues(horizontal = 6.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = activeDeck.title,
                        style = JewelTheme.typography.regular.copy(fontWeight = FontWeight.SemiBold),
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
                val openIndex = openDeckIndex(listedEntries, activeDeck)
                listedEntries.forEachIndexed { index, entry ->
                    val isSelected = index == openIndex
                    // An open deck added at the end is not in the list that the shortcuts count.
                    val boundIndex = index.takeIf { it < liveEntries.size && it < 9 }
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
                            text = "Open…",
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
) : EaselWindow {
    // Snapshot state, so the decorator and the menu recompose when [rememberDeckMenuWindow] changes
    // them after a frame is applied (#228). Lambdas compare by identity: they have no other equality.
    var activeDeckProvider: () -> DeckEntry by mutableStateOf(activeDeckProvider, referentialEqualityPolicy())
    var onSelectDeck: (DeckEntry) -> Unit by mutableStateOf(onSelectDeck, referentialEqualityPolicy())
    var animaticProvider: () -> Animatic by mutableStateOf(animaticProvider, referentialEqualityPolicy())
    var isTextInputActiveProvider: () -> Boolean by mutableStateOf(isTextInputActiveProvider, referentialEqualityPolicy())
    var isStudioOpenProvider: () -> Boolean by mutableStateOf(isStudioOpenProvider, referentialEqualityPolicy())
    var keyboardController: DocumentKeyboardCaptureController? by mutableStateOf(keyboardController, referentialEqualityPolicy())
    var onBeforeNavigate: () -> Unit by mutableStateOf(onBeforeNavigate, referentialEqualityPolicy())

    /**
     * The window's other keymap bindings (Studio commands, the Escape chain, the stage authoring
     * keys, the presenter's stage keys), applied with the navigation bindings at the window's focus
     * root. The navigation bindings are nearer, so their Esc (leaving a keyboard specimen) comes first.
     */
    var shortcutBindings: Modifier by mutableStateOf(shortcutBindings)
    var entries: List<DeckEntry> by mutableStateOf(entries)
    var entriesProvider: (() -> List<DeckEntry>)? by mutableStateOf(entriesProvider, referentialEqualityPolicy())

    override val name: String = "Deck"
    override var visible: Boolean = false
    internal var deckIdState by mutableStateOf(activeDeckProvider().id)

    override val decorator: ContentDecorator = ContentDecorator { content ->
        // Not a Tab stop: it takes the keyboard only when nothing in the window holds it.
        val fallbackFocus = remember { FallbackFocusTarget() }
        var subtreeHasFocus by remember { mutableStateOf(false) }
        val currentDeckId = deckIdState

        LaunchedEffect(subtreeHasFocus, currentDeckId) {
            if (!subtreeHasFocus && !isTextInputActiveProvider() && keyboardController?.isCaptured != true) {
                withFrameNanos {}
                if (!subtreeHasFocus && !isTextInputActiveProvider() && keyboardController?.isCaptured != true) {
                    fallbackFocus.requestFocus()
                }
            }
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .onFocusChanged { state -> subtreeHasFocus = state.hasFocus }
                // Keymap bindings come before the focus target, so they see the fallback target's focus too.
                .then(shortcutBindings)
                .storyNavigationBindings(
                    animaticProvider = animaticProvider,
                    isTextInputActive = isTextInputActiveProvider,
                    isStudioOpen = isStudioOpenProvider,
                    keyboardController = keyboardController,
                    onBeforeNavigate = onBeforeNavigate,
                )
                .fallbackFocusTarget(fallbackFocus),
        ) {
            content()
        }
    }

    @OptIn(ExperimentalJewelApi::class)
    @Composable
    override fun MenuScope.Menu() {
        val current = activeDeckProvider()
        val menuEntries = entriesProvider?.invoke() ?: entries
        val openIndex = openDeckIndex(menuEntries, current)
        // Like Studio's bindings of the same keys: they yield to typing and to a specimen that holds the keyboard.
        val withShortcut = !isTextInputActiveProvider() && keyboardController?.isCaptured != true
        menuEntries.forEachIndexed { index, entry ->
            RadioButtonItem(
                text = entry.title,
                selected = index == openIndex,
                shortcut = StudioActions.SwitchToDeck.getOrNull(index)?.takeIf { withShortcut }?.let(StudioKeymap.Default::keyShortcut),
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
): DeckMenuWindow {
    val window = remember {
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
    }
    // The window changes once the frame is applied, never while composing (#228).
    SideEffect {
        window.activeDeckProvider = activeDeckProvider
        window.deckIdState = activeDeckProvider().id
        window.onSelectDeck = onSelectDeck
        window.animaticProvider = animaticProvider
        window.isTextInputActiveProvider = isTextInputActiveProvider
        window.isStudioOpenProvider = isStudioOpenProvider
        window.keyboardController = keyboardController
        window.onBeforeNavigate = onBeforeNavigate
        window.shortcutBindings = shortcutBindings
        window.entries = entries
        window.entriesProvider = entriesProvider
    }
    return window
}

/** The keymap's `Switch to Deck N` binding for the deck at [index] (`⌥⌘1` / `Ctrl+Alt+1`). */
private fun deckShortcutText(index: Int, keymap: StudioKeymap = StudioKeymap.Default): String? =
    StudioActions.SwitchToDeck.getOrNull(index)?.let { keymap.shortcutText(it) }

/**
 * The shortcut hint of the deck switcher's tooltip, from the keymap: the chord of the first deck, or
 * the range from the first deck's chord to the last bound one ("⌥⌘1 … ⌥⌘4", written as in the
 * Keyboard Shortcuts list). `null` with no deck.
 */
internal fun deckSwitchShortcutHint(deckCount: Int, keymap: StudioKeymap = StudioKeymap.Default): String? {
    val bound = (0 until deckCount.coerceAtMost(StudioActions.SwitchToDeck.size)).mapNotNull { deckShortcutText(it, keymap) }
    return when (bound.size) {
        0 -> null
        1 -> bound.first()
        else -> "${bound.first()} … ${bound.last()}"
    }
}
