package dev.sebastiano.ciacola.studio

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import org.jetbrains.jewel.ui.component.Text

/**
 * The element reference for agents lives in the App Bar's `⋯ ▸ Developer` submenu, not in the
 * author's Design tab (#180).
 */
@OptIn(ExperimentalTestApi::class)
class StudioAppBarDeveloperMenuTest {

    private val model = StudioAppBarModel(
        breadcrumb = "Slide 1 of 3",
        mode = StudioMode.Edit,
        canUndo = false,
        canRedo = false,
        saveState = StudioSaveState.Saved,
        themeOpen = false,
        issuesOpen = false,
        timelineOpen = true,
        presenterOpen = false,
        errorCount = 0,
        warningCount = 0,
    )

    private fun ComposeUiTest.showAppBar(developerActions: StudioDeveloperActions?) {
        setContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(1_400.dp, 400.dp)) {
                    StudioAppBar(
                        model = model,
                        actions = StudioAppBarActions({}, {}, {}, {}, {}, {}, {}, developerActions = developerActions),
                        deckSwitcher = { Text("Deck") },
                    )
                }
            }
        }
        waitForIdle()
    }

    private fun ComposeUiTest.openDeveloperSubmenu() {
        onNodeWithTag("ciacola-app-bar-overflow").performClick()
        waitForIdle()
        onNodeWithTag("ciacola-overflow-developer", useUnmergedTree = true).performMouseInput { moveTo(center) }
        mainClock.advanceTimeBy(400)
        waitForIdle()
    }

    private val copyItem = hasClickAction() and hasAnyDescendant(
        hasTestTag("ciacola-overflow-developer-copy-element-reference"),
    )

    @Test
    fun copyElementReferenceCopiesTheSelectedElementsReference() = runComposeUiTest {
        val copied = mutableListOf<String>()
        showAppBar(StudioDeveloperActions(elementReference = { "s1/title" }, copyText = { copied += it }))

        openDeveloperSubmenu()
        onNode(copyItem, useUnmergedTree = true).assertIsEnabled()
        onNodeWithTag("ciacola-overflow-developer-copy-element-reference", useUnmergedTree = true).performClick()
        waitForIdle()

        assertEquals(listOf("s1/title"), copied)
        assertEquals(0, onAllNodesWithTag("ciacola-app-bar-overflow-menu").fetchSemanticsNodes().size, "the menu closes")
    }

    @Test
    fun copyElementReferenceIsDisabledWithoutASelection() = runComposeUiTest {
        val copied = mutableListOf<String>()
        showAppBar(StudioDeveloperActions(elementReference = { null }, copyText = { copied += it }))

        openDeveloperSubmenu()
        onNode(copyItem, useUnmergedTree = true).assertIsNotEnabled()
        assertEquals(emptyList<String>(), copied)
    }

    @Test
    fun withoutDeveloperActionsTheMenuHasNoDeveloperEntry() = runComposeUiTest {
        showAppBar(developerActions = null)
        onNodeWithTag("ciacola-app-bar-overflow").performClick()
        waitForIdle()
        onNodeWithTag("ciacola-app-bar-overflow-menu").fetchSemanticsNode()
        assertEquals(0, onAllNodesWithTag("ciacola-overflow-developer", useUnmergedTree = true).fetchSemanticsNodes().size)
    }
}
