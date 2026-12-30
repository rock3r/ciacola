package dev.sebastiano.ciacola.studio

import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.DeckEntry
import dev.sebastiano.ciacola.core.logging.CiacolaLoggers
import dev.sebastiano.ciacola.decks.DeckSource
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DocumentIssue
import dev.sebastiano.ciacola.inspector.sync.plainDeckErrorLocation
import dev.sebastiano.ciacola.inspector.sync.plainDeckErrorMessage
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import java.nio.file.Path
import org.jetbrains.jewel.foundation.shortcut.JewelAction
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.DefaultButton
import org.jetbrains.jewel.ui.component.Icon
import org.jetbrains.jewel.ui.component.OutlinedButton
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.component.VerticallyScrollableContainer
import org.jetbrains.jewel.ui.icons.AllIconsKeys

/**
 * Why the open deck cannot show a slide. Studio then keeps its App Bar (deck switcher, Open…) and
 * shows [StudioNoUsableDeckPanel] in place of the stage, the timeline and the inspector.
 */
sealed interface StudioNoUsableDeck {
    /** The file could not be read or decoded. Only issue codes and positions are kept, never file text. */
    data class Unreadable(val errors: List<DocumentIssue>) : StudioNoUsableDeck

    /** The file uses a deck format newer than this Studio supports. */
    data class NewerFormat(val message: String) : StudioNoUsableDeck

    /** The deck loaded and has no slides. */
    data object NoSlides : StudioNoUsableDeck
}

/** The no-usable-deck state of [store], or `null` when it has a slide to show (or is still loading). */
fun studioNoUsableDeck(store: DeckDocumentStore): StudioNoUsableDeck? = when (val load = store.load) {
    is DeckLoadState.Invalid -> StudioNoUsableDeck.Unreadable(load.errors)
    is DeckLoadState.ReadOnlyNewerFormat -> StudioNoUsableDeck.NewerFormat(load.message)
    DeckLoadState.Loaded -> if (store.document.slides.isEmpty()) StudioNoUsableDeck.NoSlides else null
    DeckLoadState.Loading -> null
}

/**
 * The one rule for what Studio can do while the deck has nothing to show. Every App Bar control, menu
 * item and window key binding asks it, and [StudioWorkspaceController.runCommand] refuses what it
 * does not allow, so a command that cannot do anything useful is disabled everywhere at once. Its
 * tooltip says why ([unavailableReason]).
 *
 * - A file that did not load ([StudioNoUsableDeck.Unreadable], [StudioNoUsableDeck.NewerFormat])
 *   keeps only the commands that need no deck: opening or switching decks, Edit mode, Studio's own
 *   preferences, the panel keys and Help.
 * - An empty deck ([StudioNoUsableDeck.NoSlides]) did load, so it also keeps the commands that change
 *   the deck as a whole: Insert Slide, Paste Slide, Undo, Redo and Deck Theme.
 *
 * Every other command needs a slide. A new command needs a slide too, unless it is added here.
 */
fun StudioNoUsableDeck?.allows(action: JewelAction): Boolean = when (this) {
    null -> true
    StudioNoUsableDeck.NoSlides -> action in CommandsWithoutADeck || action in CommandsOnAnEmptyDeck
    else -> action in CommandsWithoutADeck
}

/** Whether a slide's own content (a text, a shape, an image) can be inserted: only with a slide to put it on. */
val StudioNoUsableDeck?.allowsSlideContent: Boolean
    get() = this == null

/** Why [action] cannot run on this deck, for its tooltip, or `null` when [allows] lets it run. */
fun StudioNoUsableDeck?.unavailableReason(action: JewelAction): String? =
    if (this == null || allows(action)) null else reason

/** Why a command that needs a slide is disabled, in a few plain words. */
val StudioNoUsableDeck.reason: String
    get() = when (this) {
        is StudioNoUsableDeck.Unreadable -> "The deck file could not be opened"
        is StudioNoUsableDeck.NewerFormat -> "The deck needs a newer version of Ciacola"
        StudioNoUsableDeck.NoSlides -> "The deck has no slides. Add a slide first"
    }

private val CommandsWithoutADeck: Set<JewelAction> = buildSet {
    addAll(
        listOf(
            StudioActions.NewDeck,
            StudioActions.OpenDeck,
            StudioActions.ClearRecentDecks,
            StudioActions.CloseDeck,
            StudioActions.OpenRecoveryCopy,
            StudioActions.EditMode,
            StudioActions.KeyboardShortcuts,
            StudioActions.ShowLogFile,
            StudioActions.ReducedMotion,
            StudioActions.PauseAmbientLoops,
            StudioActions.Fullscreen,
            StudioActions.Cancel,
            StudioActions.SaveEdit,
            StudioActions.InsertTabCharacter,
            StudioActions.ResizePanelLeft,
            StudioActions.ResizePanelRight,
            StudioActions.ResizePanelUp,
            StudioActions.ResizePanelDown,
            StudioActions.ResizePanelToMinimum,
            StudioActions.ResizePanelToMaximum,
        ),
    )
    addAll(StudioActions.SwitchToDeck)
}

private val CommandsOnAnEmptyDeck: Set<JewelAction> =
    setOf(StudioActions.InsertSlide, StudioActions.PasteSlide, StudioActions.Undo, StudioActions.Redo, StudioActions.DeckTheme)

/**
 * What the no-usable-deck panel needs from the Studio root: the open deck, the last deck that loaded
 * (to go back to it) and the deck-opening actions. The root fills it in with [BindNoUsableDeck].
 */
@Stable
class StudioDeckFallback {
    /** The deck that is open now. */
    var currentDeck: DeckEntry? by mutableStateOf(null)

    /** The last deck that loaded with no error in this run; `null` before any did. */
    var lastUsableDeck: DeckEntry? by mutableStateOf(null)

    /** The file of the open deck, for the error panel; `null` for a deck bundled with the app. */
    var currentFile: Path? by mutableStateOf(null)

    var onOpenDeckFile: (() -> Unit)? = null
    var onSwitchToDeck: ((DeckEntry) -> Unit)? = null

    /** The deck to offer under "Reopen", or `null` when it is the open deck or there is none. */
    val reopenTarget: DeckEntry?
        get() = lastUsableDeck?.takeUnless { it.id == currentDeck?.id && it.externalFilePath == currentDeck?.externalFilePath }
}

/**
 * Keeps [fallback] in step with the open deck. When the deck reaches [DeckLoadState.Loaded], it
 * becomes the last usable deck and [onLoaded] runs, so a caller can remember it as the active deck.
 * A deck that fails to load never runs [onLoaded], so it never replaces the remembered deck.
 */
@Composable
fun BindNoUsableDeck(
    fallback: StudioDeckFallback,
    session: ActiveDeckSession,
    onOpenDeckFile: () -> Unit,
    onSwitchToDeck: (DeckEntry) -> Unit,
    onLoaded: (DeckEntry) -> Unit,
) {
    val latestOnLoaded by rememberUpdatedState(onLoaded)
    val entry = session.entry
    val store = session.store
    SideEffect {
        fallback.currentDeck = entry
        fallback.currentFile = (session.source as? DeckSource.File)?.place
        fallback.onOpenDeckFile = onOpenDeckFile
        fallback.onSwitchToDeck = onSwitchToDeck
    }
    LaunchedEffect(store, entry) {
        var announced: DeckLoadState? = null
        snapshotFlow { store.load }.collect { load ->
            if (load == DeckLoadState.Loaded) {
                fallback.lastUsableDeck = entry
                latestOnLoaded(entry)
            } else if (load !is DeckLoadState.Loading && announced != load) {
                // One line per failed load: the codes and positions only, never deck text.
                val unusable = studioNoUsableDeck(store)
                if (unusable is StudioNoUsableDeck.Unreadable) {
                    CiacolaLoggers.Deck.warn(
                        "Deck {} could not be opened: {}",
                        entry.id,
                        unusable.errors.joinToString { issue -> issue.code + (issue.line?.let { " at line $it, column ${issue.column ?: 1}" } ?: "") },
                    )
                }
            }
            announced = load
        }
    }
}

/** Test tags of the no-usable-deck panel. */
object NoUsableDeckTestTags {
    const val PANEL = "ciacola-no-usable-deck"
    const val ERROR_PANEL = "ciacola-no-usable-deck-error"
    const val EMPTY_PANEL = "ciacola-no-usable-deck-empty"
    const val ADD_SLIDE = "ciacola-no-usable-deck-add-slide"
    const val REOPEN = "ciacola-no-usable-deck-reopen"
    const val OPEN_DECK = "ciacola-no-usable-deck-open"
    const val ERROR_LINE = "ciacola-no-usable-deck-error-line"
}

/**
 * Fills the space of the stage, the timeline and the inspector when [state] says the deck has nothing
 * to show. A broken file gets an error panel with its name, the error positions in plain words and
 * ways out. An empty deck gets an Add Slide button.
 */
@Composable
internal fun StudioNoUsableDeckPanel(
    workspace: StudioWorkspaceController,
    state: StudioNoUsableDeck,
    modifier: Modifier = Modifier,
) {
    val primaryFocus = remember { FocusRequester() }
    Box(
        modifier = modifier.fillMaxSize().focusGroup().testTag(NoUsableDeckTestTags.PANEL),
        contentAlignment = Alignment.Center,
    ) {
        when (state) {
            StudioNoUsableDeck.NoSlides -> EmptyDeckContent(workspace, primaryFocus)
            is StudioNoUsableDeck.Unreadable, is StudioNoUsableDeck.NewerFormat ->
                UnusableFileContent(workspace, state, primaryFocus)
        }
    }
    // The stage is gone, so the panel's first button takes the keyboard.
    LaunchedEffect(state::class) { runCatching { primaryFocus.requestFocus() } }
}

@Composable
private fun EmptyDeckContent(workspace: StudioWorkspaceController, primaryFocus: FocusRequester) {
    val readOnly = workspace.store.isReadOnly
    Column(
        modifier = Modifier.padding(24.dp).testTag(NoUsableDeckTestTags.EMPTY_PANEL),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("This deck has no slides", fontWeight = FontWeight.SemiBold)
        Text(
            text = if (readOnly) "This deck is read-only, so slides cannot be added here." else "Add a slide to start.",
            color = JewelTheme.globalColors.text.info,
        )
        DefaultButton(
            onClick = { workspace.insertSlide() },
            enabled = !readOnly,
            modifier = Modifier.focusRequester(primaryFocus).testTag(NoUsableDeckTestTags.ADD_SLIDE),
        ) {
            Text("Add Slide")
        }
        workspace.keymap.shortcutText(StudioActions.InsertSlide)?.takeIf { !readOnly }?.let { shortcut ->
            Text(shortcut, color = JewelTheme.globalColors.text.info)
        }
    }
}

@Composable
private fun UnusableFileContent(
    workspace: StudioWorkspaceController,
    state: StudioNoUsableDeck,
    primaryFocus: FocusRequester,
) {
    val fallback = workspace.deckFallback
    val file = fallback.currentFile
    val deckName = file?.fileName?.toString() ?: fallback.currentDeck?.title.orEmpty()
    val reopen = fallback.reopenTarget
    val sync = workspace.syncController
    VerticallyScrollableContainer(
        scrollState = rememberScrollState(),
        modifier = Modifier.widthIn(max = 720.dp).padding(28.dp).testTag(NoUsableDeckTestTags.ERROR_PANEL),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(AllIconsKeys.General.Error, contentDescription = null, modifier = Modifier.size(16.dp))
                Text(
                    text = if (state is StudioNoUsableDeck.NewerFormat) {
                        "“$deckName” needs a newer version of Ciacola"
                    } else {
                        "“$deckName” could not be opened"
                    },
                    fontWeight = FontWeight.SemiBold,
                )
            }
            file?.let {
                Text(it.toString(), fontFamily = FontFamily.Monospace, color = JewelTheme.globalColors.text.info)
            }
            when (state) {
                is StudioNoUsableDeck.Unreadable -> {
                    for (line in noUsableDeckErrorLines(state.errors)) {
                        Text(line, modifier = Modifier.testTag(NoUsableDeckTestTags.ERROR_LINE))
                    }
                    // Without file sync (a file that cannot be written), nothing watches the file.
                    if (sync != null || file != null) {
                        Text(
                            if (sync != null) FIX_FILE_WATCHED_TEXT else FIX_FILE_NOT_WATCHED_TEXT,
                            color = JewelTheme.globalColors.text.info,
                        )
                    }
                }
                is StudioNoUsableDeck.NewerFormat -> Text(state.message)
                StudioNoUsableDeck.NoSlides -> Unit
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (reopen != null) {
                    DefaultButton(
                        onClick = { fallback.onSwitchToDeck?.invoke(reopen) },
                        modifier = Modifier.focusRequester(primaryFocus).testTag(NoUsableDeckTestTags.REOPEN),
                    ) { Text("Reopen “${reopen.title}”") }
                    OutlinedButton(
                        onClick = { fallback.onOpenDeckFile?.invoke() },
                        modifier = Modifier.testTag(NoUsableDeckTestTags.OPEN_DECK),
                    ) { Text("Open Deck…") }
                } else {
                    DefaultButton(
                        onClick = { fallback.onOpenDeckFile?.invoke() },
                        modifier = Modifier.focusRequester(primaryFocus).testTag(NoUsableDeckTestTags.OPEN_DECK),
                    ) { Text("Open Deck…") }
                }
                if (sync != null && state is StudioNoUsableDeck.Unreadable) {
                    OutlinedButton(onClick = { sync.startPollNow() }) { Text("Re-read File") }
                }
                if (sync != null) {
                    OutlinedButton(onClick = { sync.startOpenRecoveryPicker() }) { Text("Open Recovery Copy…") }
                }
            }
        }
    }
}

/**
 * One plain line per load error: where it is and what is wrong, for example
 * `Line 6, column 28: The JSON syntax is broken, …`. The parser's raw message can quote the file,
 * so it never shows here.
 */
fun noUsableDeckErrorLines(errors: List<DocumentIssue>, max: Int = MAX_ERROR_LINES): List<String> {
    val lines = errors.take(max).map { "${noUsableDeckErrorLocation(it)}: ${plainDeckErrorMessage(it)}" }
    val more = errors.size - lines.size
    return if (more > 0) lines + "…and $more more." else lines
}

/** A line and column when the parser gave one; "Deck file" for file-level errors, whose address is a path. */
private fun noUsableDeckErrorLocation(issue: DocumentIssue): String = when {
    issue.line != null -> "Line ${issue.line}, column ${issue.column ?: 1}"
    issue.address.isBlank() || issue.address == "<root>" || issue.address.startsWith("/") || ":\\" in issue.address -> "Deck file"
    else -> plainDeckErrorLocation(issue, null)
}

private const val MAX_ERROR_LINES = 5

internal const val FIX_FILE_WATCHED_TEXT = "Fix the file and save it. Studio opens it again by itself."
internal const val FIX_FILE_NOT_WATCHED_TEXT = "Fix the file and save it. Then choose Open Deck… to open it again."
