package dev.sebastiano.ciacola.studio

import androidx.compose.foundation.layout.Row
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.v2.runComposeUiTest
import dev.sebastiano.ciacola.DeckCatalog
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import org.jetbrains.jewel.ui.icons.AllIconsKeys
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The App Bar's buttons, issues button and deck switcher are stock Jewel toolbar controls (#152):
 * toggles carry Jewel's toggle state, nothing draws a glyph for a state or a `·` between the issue
 * counts (#201), and Space or Enter activates a focused control.
 */
@OptIn(ExperimentalTestApi::class)
class AppBarJewelControlsTest {

    private fun ComposeUiTest.config(tag: String) = onNodeWithTag(tag).fetchSemanticsNode().config

    private fun ComposeUiTest.press(tag: String, key: Key) {
        onNodeWithTag(tag).requestFocus()
        onNodeWithTag(tag).performKeyInput { pressKey(key) }
        waitForIdle()
    }

    @Test
    fun togglesActionsTheIssuesButtonAndTheDeckSwitcher() {
        for (dark in listOf(true, false)) runComposeUiTest {
            var tracks by mutableStateOf(false)
            var undos = 0
            var issuesOpen by mutableStateOf(false)
            setKeymapContent {
                CiacolaJewelTheme(isDark = dark) {
                    Row {
                        AppBarButton(
                            icon = AllIconsKeys.General.Layout,
                            label = "Tracks",
                            tooltip = "Expand timeline tracks",
                            testTag = "tracks",
                            toggled = tracks,
                            onClick = { tracks = !tracks },
                        )
                        AppBarButton(
                            icon = AllIconsKeys.Actions.Undo,
                            label = null,
                            tooltip = "Undo",
                            testTag = "undo",
                            onClick = { undos++ },
                        )
                        IssuesBadgeButton(
                            errorCount = 2,
                            warningCount = 3,
                            insightCount = 1,
                            audited = true,
                            toggled = issuesOpen,
                            onRestoreStageFocus = {},
                            onClick = { issuesOpen = !issuesOpen },
                        )
                        DeckSwitcherDropdown(
                            activeDeck = DeckCatalog.foundation,
                            onSelectDeck = {},
                            entries = listOf(DeckCatalog.foundation),
                        )
                    }
                }
            }
            waitForIdle()

            // A toggle: Jewel's toggle state, and no custom "On" string.
            assertEquals(Role.Checkbox, config("tracks").getOrNull(SemanticsProperties.Role))
            assertEquals("Expand timeline tracks", config("tracks")[SemanticsProperties.ContentDescription].single())
            assertEquals(ToggleableState.Off, config("tracks")[SemanticsProperties.ToggleableState])
            assertNull(config("tracks").getOrNull(SemanticsProperties.StateDescription))
            press("tracks", Key.Spacebar)
            assertTrue(tracks, "dark=$dark")
            assertEquals(ToggleableState.On, config("tracks")[SemanticsProperties.ToggleableState])

            // An action: a plain Jewel button with no toggle state.
            assertEquals(Role.Button, config("undo").getOrNull(SemanticsProperties.Role))
            assertNull(config("undo").getOrNull(SemanticsProperties.ToggleableState))
            press("undo", Key.Enter)
            assertEquals(1, undos)

            // The issues button: a toggle that reads its counts, with no "·" between them.
            val issues = "ciacola-app-bar-issues"
            assertEquals(ToggleableState.Off, config(issues)[SemanticsProperties.ToggleableState])
            assertTrue(config(issues)[SemanticsProperties.ContentDescription].single().isNotBlank())
            val separators = onAllNodes(hasText("·", substring = true) and hasAnyAncestor(hasTestTag(issues)), useUnmergedTree = true)
            assertTrue(separators.fetchSemanticsNodes().isEmpty(), "no separator glyph between the counts")
            onNodeWithTag("$issues-errors", useUnmergedTree = true).assertExists()
            onNodeWithTag("$issues-warnings-icon", useUnmergedTree = true).assertExists()
            press(issues, Key.Spacebar)
            assertTrue(issuesOpen)
            assertEquals(ToggleableState.On, config(issues)[SemanticsProperties.ToggleableState])

            // The deck switcher: a Jewel toolbar button with the deck title and a chevron icon.
            val switcher = config("ciacola-deck-switcher")
            assertEquals(Role.Button, switcher.getOrNull(SemanticsProperties.Role))
            assertEquals("Deck switcher: ${DeckCatalog.foundation.title}", switcher[SemanticsProperties.ContentDescription].single())
        }
    }
}
