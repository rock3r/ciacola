package dev.sebastiano.ciacola.welcome

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCompositionContext
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.window.MenuBarScope
import androidx.compose.ui.window.setContent
import javax.swing.JMenu
import javax.swing.JMenuBar
import javax.swing.JMenuItem
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** The menu bar of the welcome window, and File ▸ Open Recent, which Studio has too. */
@OptIn(ExperimentalTestApi::class)
class OpenRecentMenuTest {
    private var recent by mutableStateOf(emptyList<RecentDeckItem>())
    private val events = mutableListOf<String>()

    private val commands = DeckFileCommands(
        onNewDeck = { events += "new" },
        recentDecks = { recent },
        onOpenRecent = { events += "recent ${it.deck.title}" },
        onClearRecentDecks = { events += "clear" },
    )

    private fun ComposeUiTest.menuBar(content: @Composable MenuBarScope.() -> Unit): JMenuBar {
        val bar = JMenuBar()
        setContent {
            val parent = rememberCompositionContext()
            DisposableEffect(Unit) {
                val composition = bar.setContent(parent, content)
                onDispose { composition.dispose() }
            }
        }
        waitForIdle()
        return bar
    }

    private fun JMenu.items(): List<JMenuItem> = (0 until itemCount).mapNotNull { getItem(it) }

    @Test
    fun theMenuFollowsTheList() = runComposeUiTest {
        val bar = menuBar { WelcomeMenus(commands, onOpenDeck = { events += "open" }) }
        assertEquals(listOf("File", "Help"), (0 until bar.menuCount).map { bar.getMenu(it).text })
        val file = bar.getMenu(0)
        assertEquals(listOf("New Deck…", "Open…", "Open Recent"), file.items().map { it.text })
        assertNotNull(file.items()[0].accelerator)
        assertNotNull(file.items()[1].accelerator)
        val openRecent = file.items()[2] as JMenu
        assertEquals(listOf("Clear Recent Decks"), openRecent.items().map { it.text })
        assertFalse(openRecent.items().single().isEnabled)

        recent = listOf(
            RecentDeckItem(RecentDeck("/talks/a.deck.json", title = "A"), RecentDeckItem.Status.Available),
            RecentDeckItem(RecentDeck("/talks/b.deck.json", title = "B"), RecentDeckItem.Status.Missing),
        )
        waitForIdle()
        val items = openRecent.items()
        assertEquals(listOf("A (${displayPath("/talks/a.deck.json")})", "B (${displayPath("/talks/b.deck.json")}) – File not found", "Clear Recent Decks"), items.map { it.text })
        assertEquals(listOf(true, true, true), items.map { it.isEnabled }, "the missing file can be back")

        file.items()[0].doClick()
        file.items()[1].doClick()
        items[0].doClick()
        items[1].doClick()
        items.last().doClick()
        waitForIdle()
        assertEquals(listOf("new", "open", "recent A", "recent B", "clear"), events)
        assertTrue(bar.menuCount == 2)
    }

    /** Opening a deck puts it at the top of the list. */
    @Test
    fun theMenuFollowsANewOrder() = runComposeUiTest {
        val bar = menuBar { WelcomeMenus(commands, onOpenDeck = {}) }
        val openRecent = bar.getMenu(0).items().last() as JMenu
        val decks = listOf("A", "B", "C").map {
            RecentDeckItem(RecentDeck("/talks/$it.deck.json", title = it), RecentDeckItem.Status.Available)
        }
        for (order in listOf(listOf(0, 1, 2), listOf(1, 0, 2), listOf(2, 1, 0), listOf(0, 2), listOf(2, 1, 0))) {
            recent = order.map { decks[it] }
            waitForIdle()
            assertEquals(recent.map(::recentDeckMenuLabel) + "Clear Recent Decks", openRecent.items().map { it.text })
            events.clear()
            openRecent.items().dropLast(1).forEach { it.doClick() }
            waitForIdle()
            assertEquals(recent.map { "recent ${it.deck.title}" }, events)
        }
    }

    @Test
    fun onlyWindowsAndLinuxHaveExitInTheFileMenu() = runComposeUiTest {
        fun commandsOn(osName: String) = DeckFileCommands(onExit = exitCommand(osName) { events += "exit on $osName" })
        var commands by mutableStateOf(commandsOn("Windows 11"))
        val file = menuBar { WelcomeMenus(commands, onOpenDeck = {}) }.getMenu(0)
        for (osName in listOf("Windows 11", "Linux")) {
            commands = commandsOn(osName)
            waitForIdle()
            file.items().last().run {
                assertEquals("Exit", text)
                doClick()
            }
        }
        assertEquals(listOf("exit on Windows 11", "exit on Linux"), events)

        commands = commandsOn("Mac OS X")
        waitForIdle()
        assertEquals("Open Recent", file.items().last().text)
    }
}
