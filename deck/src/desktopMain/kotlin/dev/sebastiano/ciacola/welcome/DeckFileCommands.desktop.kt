@file:OptIn(ExperimentalJewelApi::class)

package dev.sebastiano.ciacola.welcome

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.window.MenuBarScope
import androidx.compose.ui.window.MenuScope
import dev.sebastiano.ciacola.DeckEntry
import dev.sebastiano.ciacola.core.logging.CiacolaLogging
import dev.sebastiano.ciacola.studio.LatestDeckChoice
import dev.sebastiano.ciacola.studio.StudioNotice
import dev.sebastiano.ciacola.studio.StudioWorkspaceController
import dev.sebastiano.ciacola.studio.deckOpenFailedMessage
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import dev.sebastiano.ciacola.ui.shortcut.StudioKeymap
import java.nio.file.Path
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import org.jetbrains.jewel.foundation.shortcut.JewelAction

/** What New Deck, Open…, Open Recent and Close Deck in the File menu do. */
class DeckFileCommands(
    val onNewDeck: () -> Unit = {},
    /** Opens the file that the user chose with Open…. */
    val onOpenFile: (Path) -> Unit = {},
    /** The menu reads it, so it follows the list. */
    val recentDecks: () -> List<RecentDeckItem> = { emptyList() },
    val onOpenRecent: (RecentDeckItem) -> Unit = {},
    val onClearRecentDecks: () -> Unit = {},
    val onCloseDeck: () -> Unit = {},
    /** Closes the app. `null` hides the command, see [exitCommand]. */
    val onExit: (() -> Unit)? = null,
)

/** [exit] for File ▸ Exit, or `null` on macOS, which has Quit in the menu of the app. */
internal fun exitCommand(osName: String = System.getProperty("os.name").orEmpty(), exit: () -> Unit): (() -> Unit)? =
    exit.takeUnless { osName.startsWith("Mac") }

/**
 * The File commands of Studio. A new, recent or chosen deck is first created or read off the UI thread. Then
 * [openDeck] opens it the way that choosing a deck in the deck list does, so the open deck is saved.
 * The files that the system asks the app to open take the same way. Each one is a choice of [choices], so
 * only the newest one opens when a slow disk still reads an earlier one. While Close Deck finishes, [host] opens
 * the deck after that, because Studio and [scope] can be gone before the file is read.
 */
@Composable
internal fun studioDeckFileCommands(
    host: StudioAppHost,
    workspace: StudioWorkspaceController,
    scope: CoroutineScope,
    choices: LatestDeckChoice,
    openFile: () -> Path?,
    openDeck: (DeckEntry) -> Unit,
    closeDeck: () -> Unit,
    exitApp: (() -> Unit)? = null,
): DeckFileCommands {
    LaunchedEffect(host) { host.recentDecks.refresh() }
    // Reading the file can take a while. The deck then opens with what Studio has open by that time.
    val latestOpenDeck by rememberUpdatedState(openDeck)
    OpenRequestedFilesInStudio(host, workspace, choices) { latestOpenDeck(it) }
    fun open(describe: (Throwable) -> String, entry: suspend () -> DeckEntry) {
        choices.start {
            scope.launch {
                try {
                    latestOpenDeck(entry())
                } catch (c: CancellationException) {
                    throw c
                } catch (t: Throwable) {
                    // The read can fail just when the user chooses another deck.
                    ensureActive()
                    workspace.showNotice(describe(t), StudioNotice.Kind.Error)
                    host.recentDecks.refresh()
                }
            }
        }
    }
    return DeckFileCommands(
        onNewDeck = {
            pickNewDeckFile(newDeckFolder(openFile()))?.let { choice ->
                if (choices.chooseAfterClose { host.createDeck(choice) }) return@let
                open({ newDeckFailedMessage(choice, it) }) { host.createDeckFile(choice, openFile()) }
            }
        },
        onOpenFile = { file ->
            // A request, because another deck can be open by the time that the file dialog closes.
            if (!choices.chooseAfterClose { host.openRequests.submit(listOf(file)) }) {
                open({ deckOpenFailedMessage((file.fileName ?: file).toString(), it) }) { host.entryOf(file) }
            }
        },
        recentDecks = { host.recentDecks.items },
        onOpenRecent = { item ->
            if (!choices.chooseAfterClose { host.openRecent(item) }) {
                open({ deckOpenFailedMessage(item.deck.title, it) }) { host.entryOf(item) }
            }
        },
        onClearRecentDecks = { host.recentDecks.clear() },
        onCloseDeck = closeDeck,
        onExit = exitApp,
    )
}

/** File ▸ Open Recent. [run] runs a command the way the window's other menu items do. */
@Composable
internal fun MenuScope.OpenRecentMenu(commands: DeckFileCommands, run: (JewelAction, () -> Unit) -> Unit) {
    Menu("Open Recent") {
        val decks = commands.recentDecks()
        // No key(): Compose then moves the items when the list changes its order, and moving an item inside a Swing
        // menu throws "No such child". Without it, each item takes the text and the action of its new deck.
        for (item in decks) {
            // A recent deck opens as Open… does, so it follows the same rules. A missing one stays enabled:
            // the file can be back since the last look, and if not, a message says so.
            Item(recentDeckMenuLabel(item)) {
                run(StudioActions.OpenDeck) { commands.onOpenRecent(item) }
            }
        }
        if (decks.isNotEmpty()) Separator()
        Item(StudioActions.ClearRecentDecks.title, enabled = decks.isNotEmpty()) {
            run(StudioActions.ClearRecentDecks, commands.onClearRecentDecks)
        }
    }
}

/** The menu bar of the welcome window: the File commands that need no deck, and Help. */
@Composable
internal fun MenuBarScope.WelcomeMenus(commands: DeckFileCommands, onOpenDeck: () -> Unit, keymap: StudioKeymap = StudioKeymap.Default) {
    Menu("File") {
        Item(StudioActions.NewDeck.title, shortcut = keymap.keyShortcut(StudioActions.NewDeck), onClick = commands.onNewDeck)
        Item(StudioActions.OpenDeck.title, shortcut = keymap.keyShortcut(StudioActions.OpenDeck), onClick = onOpenDeck)
        OpenRecentMenu(commands) { _, run -> run() }
        commands.onExit?.let { exit ->
            Separator()
            Item(StudioActions.Exit.title, onClick = exit)
        }
    }
    Menu("Help") {
        Item(StudioActions.ShowLogFile.title, onClick = { CiacolaLogging.revealLogFile() })
    }
}

/** The title of a recent deck and its path, short enough for a menu, and whether its file was missing. */
internal fun recentDeckMenuLabel(item: RecentDeckItem): String {
    val path = shortenInMiddle(displayPath(item.deck.path), MENU_PATH_LENGTH)
    return shortenInMiddle(item.deck.title, MENU_TITLE_LENGTH) + " ($path)" + if (item.isMissing) " – $FILE_NOT_FOUND" else ""
}

private const val MENU_TITLE_LENGTH = 50
private const val MENU_PATH_LENGTH = 60
