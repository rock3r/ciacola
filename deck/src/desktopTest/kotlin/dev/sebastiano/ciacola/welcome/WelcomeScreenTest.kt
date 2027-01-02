package dev.sebastiano.ciacola.welcome

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.click
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.rightClick
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.test.withKeyDown
import androidx.compose.ui.text.TextLayoutResult
import dev.sebastiano.ciacola.DeckEntry
import dev.sebastiano.ciacola.inspector.design.revealInFileManagerLabel
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import dev.sebastiano.ciacola.ui.shortcut.StudioShortcutRoot
import dev.sebastiano.ciacola.ui.shortcut.rememberStudioShortcutHost
import java.awt.event.KeyEvent
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import org.jetbrains.skiko.hostOs

/** The welcome window with the keyboard and the mouse. */
@OptIn(ExperimentalTestApi::class, ExperimentalJewelApi::class)
class WelcomeScreenTest {
    private val latest = item("/talks/latest.deck.json", "Latest", RecentDeckItem.Status.Available)
    private val gone = item("/talks/gone.deck.json", "Gone", RecentDeckItem.Status.Missing)
    private val example = DeckEntry(id = "foundation", title = "Ciacola Foundation")

    private var recent by mutableStateOf(listOf(latest, gone))
    private var loaded by mutableStateOf(true)
    private var problem by mutableStateOf<WelcomeProblem?>(null)
    private var opening by mutableStateOf<String?>(null)
    private val events = mutableListOf<String>()

    private fun item(path: String, title: String, status: RecentDeckItem.Status) =
        RecentDeckItem(RecentDeck(path, title = title, openedAtMillis = 1_000L), status)

    private val actions = WelcomeActions(
        onNewDeck = { events += "new" },
        onOpenDeck = { events += "open" },
        onOpenRecent = { events += "recent ${it.deck.title}" },
        onRemoveRecent = { removed ->
            events += "remove ${removed.deck.title}"
            recent = recent - removed
        },
        onRevealRecent = { events += "reveal ${it.deck.title}" },
        onOpenExample = { events += "example ${it.id}" },
        onDismissProblem = { problem = null },
    )

    private fun ComposeUiTest.show(isDark: Boolean = true) {
        setContent {
            CiacolaJewelTheme(isDark = isDark) {
                StudioShortcutRoot(rememberStudioShortcutHost()) {
                    WelcomeScreen(recent, loaded, listOf(example), opening, problem, actions)
                }
            }
        }
        waitForIdle()
    }

    private fun ComposeUiTest.row(item: RecentDeckItem) = onNodeWithTag(WelcomeTestTags.recent(item.deck.path))

    private fun ComposeUiTest.press(key: Key) {
        onNodeWithTag(WelcomeTestTags.LIST).performKeyInput { pressKey(key) }
        waitForIdle()
    }

    @Test
    fun twoVersionsOfADeckInOneFolderShowTheirFileNames() = runComposeUiTest {
        recent = listOf(
            item("/talks/talk.ciacola", "Talk", RecentDeckItem.Status.Available),
            item("/talks/talk.deck.json", "Talk", RecentDeckItem.Status.Available),
        )
        show()
        for (deck in recent) onNodeWithText(displayPath(deck.deck.path), useUnmergedTree = true).assertExists()
    }

    @Test
    fun enterOpensTheLatestDeckAtOnce() = runComposeUiTest {
        show()
        row(latest).assertIsSelected()
        press(Key.Enter)
        assertEquals(listOf("recent Latest"), events)
    }

    @Test
    fun theListTakesTheKeyboardWhenItIsLoadedLater() = runComposeUiTest {
        loaded = false
        show()
        onNodeWithTag(WelcomeTestTags.NO_RECENT).assertDoesNotExist()
        loaded = true
        waitForIdle()
        press(Key.Enter)
        assertEquals(listOf("recent Latest"), events)
    }

    @Test
    fun theArrowKeysGoThroughTheRecentDecksAndTheExamples() = runComposeUiTest {
        show()
        press(Key.DirectionDown)
        row(gone).assertIsSelected()
        press(Key.DirectionDown)
        onNodeWithTag(WelcomeTestTags.example("foundation")).assertIsSelected()
        press(Key.Enter)
        press(Key.DirectionUp)
        press(Key.DirectionUp)
        press(Key.Enter)
        assertEquals(listOf("example foundation", "recent Latest"), events)
    }

    @Test
    fun aClickSelectsAndADoubleClickOpens() = runComposeUiTest {
        show()
        onNodeWithTag(WelcomeTestTags.example("foundation")).performMouseInput { click() }
        waitForIdle()
        onNodeWithTag(WelcomeTestTags.example("foundation")).assertIsSelected()
        assertEquals(emptyList(), events)

        row(latest).performMouseInput { doubleClick() }
        waitForIdle()
        assertEquals(listOf("recent Latest"), events)
    }

    @Test
    fun aMissingDeckSaysSoAndCanBeRemoved() = runComposeUiTest {
        show()
        onNodeWithText(FILE_NOT_FOUND, useUnmergedTree = true).assertIsDisplayed()

        row(gone).performMouseInput { rightClick() }
        waitForIdle()
        onNodeWithText(revealInFileManagerLabel()).assertIsNotEnabled()
        onNodeWithTag(WelcomeTestTags.MENU_REMOVE, useUnmergedTree = true).performClick()
        waitForIdle()
        assertEquals(listOf("remove Gone"), events)
        row(gone).assertDoesNotExist()
    }

    @Test
    fun aMissingDeckIsDimmedUntilItIsSelected() = runComposeUiTest {
        show()
        val path = displayPath(gone.deck.path)
        val normal = colorOf("Latest")
        assertNotEquals(normal, colorOf("Gone"))
        assertNotEquals(normal, colorOf(path))

        press(Key.DirectionDown)
        row(gone).assertIsSelected()
        assertEquals(normal, colorOf("Gone"))
        assertEquals(normal, colorOf(path))
    }

    private fun ComposeUiTest.colorOf(text: String): Color {
        val layouts = mutableListOf<TextLayoutResult>()
        onNodeWithText(text, useUnmergedTree = true).performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        return layouts.single().layoutInput.style.color
    }

    /** The file can be back since the last look. The open looks again, and says when the file is still missing. */
    @Test
    fun aMissingDeckOpensInEveryWayAndSaysThatItCan() = runComposeUiTest {
        show()
        row(gone).assertIsEnabled()
        row(gone).performSemanticsAction(SemanticsActions.OnClick)
        row(gone).performMouseInput { doubleClick() }
        waitForIdle()
        press(Key.Enter)
        assertEquals(List(3) { "recent Gone" }, events)
    }

    @Test
    fun theContextMenuKeyOpensTheMenuOfTheSelectedDeck() = runComposeUiTest {
        show()
        onNodeWithTag(WelcomeTestTags.LIST).performKeyInput { withKeyDown(Key.ShiftLeft) { pressKey(Key.F10) } }
        waitForIdle()
        onNodeWithTag(WelcomeTestTags.MENU_REVEAL, useUnmergedTree = true).performClick()
        waitForIdle()
        assertEquals(listOf("reveal Latest"), events)
    }

    @Test
    fun theMenuKeyOpensTheMenuOfTheSelectedDeckOnWindowsAndLinux() = runComposeUiTest {
        if (hostOs.isMacOS) return@runComposeUiTest
        show()
        onNodeWithTag(WelcomeTestTags.LIST).performKeyInput { pressKey(Key(KeyEvent.VK_CONTEXT_MENU)) }
        waitForIdle()
        onNodeWithTag(WelcomeTestTags.MENU_REVEAL, useUnmergedTree = true).assertExists()
    }

    @Test
    fun anEmptyListSaysWhatToDoAndSelectsTheFirstExample() = runComposeUiTest {
        recent = emptyList()
        show(isDark = false)
        onNodeWithTag(WelcomeTestTags.NO_RECENT).assertIsDisplayed()
        press(Key.Enter)
        assertEquals(listOf("example foundation"), events)
    }

    @Test
    fun theButtonsAskForAFile() = runComposeUiTest {
        show()
        onNodeWithTag(WelcomeTestTags.NEW_DECK).performClick()
        onNodeWithTag(WelcomeTestTags.OPEN_DECK).performClick()
        waitForIdle()
        assertEquals(listOf("new", "open"), events)
    }

    @Test
    fun aProblemShowsAboveTheList() = runComposeUiTest {
        show()
        onNodeWithTag(WelcomeTestTags.PROBLEM).assertDoesNotExist()
        opening = "Talk"
        waitForIdle()
        onNodeWithText("Opening “Talk”…").assertIsDisplayed()

        opening = null
        problem = WelcomeProblem(1, "Could not create “Talk”: the name is empty.")
        waitForIdle()
        onNodeWithText("Could not create “Talk”: the name is empty.").assertIsDisplayed()
        row(latest).assertIsDisplayed()
    }
}
