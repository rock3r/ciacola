@file:OptIn(ExperimentalJewelApi::class)

package dev.sebastiano.ciacola.welcome

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.window.MenuBarScope
import androidx.compose.ui.window.MenuScope
import dev.sebastiano.ciacola.DeckEntry
import dev.sebastiano.ciacola.core.logging.CiacolaLogging
import dev.sebastiano.ciacola.studio.StudioNotice
import dev.sebastiano.ciacola.studio.StudioWorkspaceController
import dev.sebastiano.ciacola.studio.deckOpenFailedMessage
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import dev.sebastiano.ciacola.ui.shortcut.StudioKeymap
import java.nio.file.Path
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import org.jetbrains.jewel.foundation.shortcut.JewelAction

/** What New Deck, Open Recent and Close Deck in the File menu do. */
class DeckFileCommands(
    val onNewDeck: () -> Unit = {},
    /** The menu reads it, so it follows the list. */
    val recentDecks: () -> List<RecentDeckItem> = { emptyList() },
    val onOpenRecent: (RecentDeckItem) -> Unit = {},
    val onClearRecentDecks: () -> Unit = {},
    val onCloseDeck: () -> Unit = {},
)

/**
 * The File commands of Studio. A new or recent deck is first created or read off the UI thread. Then
 * [openDeck] opens it the way that choosing a deck in the deck list does, so the open deck is saved.
 * The files that the system asks the app to open take the same way.
 */
@Composable
internal fun studioDeckFileCommands(
    host: StudioAppHost,
    workspace: StudioWorkspaceController,
    scope: CoroutineScope,
    openFile: () -> Path?,
    openDeck: (DeckEntry) -> Unit,
    closeDeck: () -> Unit,
): DeckFileCommands {
    LaunchedEffect(host) { host.recentDecks.refresh() }
    // Reading the file can take a while. The deck then opens with what Studio has open by that time.
    val latestOpenDeck by rememberUpdatedState(openDeck)
    OpenRequestedFilesInStudio(host, workspace, openDeck)
    fun open(describe: (Throwable) -> String, entry: suspend () -> DeckEntry) {
        scope.launch {
            try {
                latestOpenDeck(entry())
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                workspace.showNotice(describe(t), StudioNotice.Kind.Error)
                host.recentDecks.refresh()
            }
        }
    }
    return DeckFileCommands(
        onNewDeck = {
            pickNewDeckFile()?.let { choice ->
                open({ newDeckFailedMessage(choice, it) }) { host.createDeckFile(choice, openFile()) }
            }
        },
        recentDecks = { host.recentDecks.items },
        onOpenRecent = { item -> open({ deckOpenFailedMessage(item.deck.title, it) }) { host.entryOf(item) } },
        onClearRecentDecks = { host.recentDecks.clear() },
        onCloseDeck = closeDeck,
    )
}

/** File ▸ Open Recent. [run] runs a command the way the window's other menu items do. */
@Composable
internal fun MenuScope.OpenRecentMenu(commands: DeckFileCommands, run: (JewelAction, () -> Unit) -> Unit) {
    Menu("Open Recent") {
        val decks = commands.recentDecks()
        for (item in decks) {
            key(item.deck.path) {
                // A recent deck opens as Open… does, so it follows the same rules. A missing one stays enabled:
                // the file can be back since the last look, and if not, a message says so.
                Item(recentDeckMenuLabel(item)) {
                    run(StudioActions.OpenDeck) { commands.onOpenRecent(item) }
                }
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
    }
    Menu("Help") {
        Item(StudioActions.ShowLogFile.title, onClick = { CiacolaLogging.revealLogFile() })
    }
}

/** The title of a recent deck and its folder, short enough for a menu, and whether its file was missing. */
internal fun recentDeckMenuLabel(item: RecentDeckItem): String {
    val folder = displayFolder(item.deck.path)
    return shortenInMiddle(item.deck.title, MENU_TITLE_LENGTH) + " (" + shortenInMiddle(folder, MENU_FOLDER_LENGTH) + ")" +
        if (item.isMissing) " – $FILE_NOT_FOUND" else ""
}

private const val MENU_TITLE_LENGTH = 50
private const val MENU_FOLDER_LENGTH = 50
