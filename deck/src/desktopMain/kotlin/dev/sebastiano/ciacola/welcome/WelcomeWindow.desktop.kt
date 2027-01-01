@file:OptIn(ExperimentalJewelApi::class)

package dev.sebastiano.ciacola.welcome

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.MenuBar
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.rememberWindowState
import dev.sebastiano.ciacola.studio.clearDesktopQuitHandler
import dev.sebastiano.ciacola.studio.installDesktopQuitHandler
import dev.sebastiano.ciacola.studio.pickDeckJsonFile
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import dev.sebastiano.ciacola.ui.CiacolaJewelWindow
import dev.sebastiano.ciacola.ui.shortcut.StudioShortcutRoot
import dev.sebastiano.ciacola.ui.shortcut.rememberStudioShortcutHost
import java.awt.Dimension
import org.jetbrains.jewel.foundation.ExperimentalJewelApi

/** The window that shows while no deck is open. Closing it quits the app. It follows the system's light or dark theme. */
@Composable
internal fun WelcomeWindow(host: StudioAppHost, onExitApplication: () -> Unit) {
    val latestOnExit by rememberUpdatedState(onExitApplication)
    // Quit works here as in Studio, and there is nothing to save.
    DisposableEffect(Unit) {
        val installed = installDesktopQuitHandler { latestOnExit() }
        onDispose { if (installed) clearDesktopQuitHandler() }
    }
    LaunchedEffect(host) { host.recentDecks.refresh() }
    OpenRequestedFilesFromWelcome(host)
    val actions = remember(host) {
        WelcomeActions(
            onNewDeck = { pickNewDeckFile(newDeckFolder(openDeck = null))?.let(host::createDeck) },
            onOpenDeck = { pickDeckJsonFile()?.let { host.openFile(it) } },
            onOpenRecent = host::openRecent,
            onRemoveRecent = { host.recentDecks.remove(it) },
            onRevealRecent = host::reveal,
            onOpenExample = host::openExample,
            onDismissProblem = host::dismissProblem,
        )
    }
    val menuCommands = remember(host, actions) {
        DeckFileCommands(
            onNewDeck = actions.onNewDeck,
            recentDecks = { host.recentDecks.items },
            onOpenRecent = actions.onOpenRecent,
            onClearRecentDecks = { host.recentDecks.clear() },
            onExit = exitCommand { latestOnExit() },
        )
    }
    val examples = remember { exampleDecks() }
    val shortcutHost = rememberStudioShortcutHost()
    CiacolaJewelWindow(
        onCloseRequest = onExitApplication,
        state = rememberWindowState(position = WindowPosition(Alignment.Center), width = 760.dp, height = 520.dp),
        title = "Welcome to Ciacola",
    ) {
        LaunchedEffect(window) { window.minimumSize = Dimension(560, 360) }
        MenuBar { WelcomeMenus(menuCommands, onOpenDeck = actions.onOpenDeck) }
        CiacolaJewelTheme(isDark = isSystemInDarkTheme()) {
            StudioShortcutRoot(shortcutHost) {
                WelcomeScreen(
                    recentDecks = host.recentDecks.items,
                    isLoaded = host.recentDecks.isLoaded,
                    examples = examples,
                    openingDeck = host.openingDeck,
                    problem = host.problem,
                    actions = actions,
                )
            }
        }
    }
}
