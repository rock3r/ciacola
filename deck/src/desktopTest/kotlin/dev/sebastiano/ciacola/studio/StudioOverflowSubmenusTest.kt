package dev.sebastiano.ciacola.studio

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.runDesktopComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import org.jetbrains.jewel.ui.component.Text

/** A submenu of `⋯` stays open when the App Bar updates, and then runs the newest actions. */
@OptIn(ExperimentalTestApi::class)
class StudioOverflowSubmenusTest {
    private val ran = mutableListOf<String>()

    private var model by mutableStateOf(
        StudioAppBarModel(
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
        ),
    )
    private var actions by mutableStateOf(actions("old"))

    private fun actions(name: String) = StudioAppBarActions(
        {}, {}, {}, {}, {}, {}, {},
        onInsertElement = { ran += "$name $it" },
        onInsertSlide = { ran += "$name slide" },
        onSelectInsightsLevel = { ran += "$name $it" },
        developerActions = StudioDeveloperActions(elementReference = { "s1/$name" }, copyText = { ran += it }),
    )

    private fun ComposeUiTest.count(tag: String) = onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().size

    private fun staysOpen(widthDp: Int, submenu: String, entry: String, expected: String) =
        runDesktopComposeUiTest(width = 1_600, height = 800) {
            setContent {
                CiacolaJewelTheme(isDark = true) {
                    Box(Modifier.size(widthDp.dp, 400.dp)) {
                        StudioAppBar(model = model, actions = actions, deckSwitcher = { Text("Deck") })
                    }
                }
            }
            waitForIdle()
            onNodeWithTag("ciacola-app-bar-overflow").performClick()
            waitForIdle()
            onNodeWithTag(submenu, useUnmergedTree = true).performMouseInput { moveTo(center) }
            mainClock.advanceTimeBy(400)
            waitForIdle()
            assertEquals(1, count(entry), "the submenu opens")

            model = model.copy(warningCount = 1)
            actions = actions("new")
            waitForIdle()
            mainClock.advanceTimeBy(400)
            waitForIdle()
            assertEquals(1, count(entry), "the submenu stays open")

            onNodeWithTag(entry, useUnmergedTree = true).performClick()
            waitForIdle()
            assertEquals(listOf(expected), ran)
            assertEquals(0, count("ciacola-app-bar-overflow-menu"), "the menu closes")
        }

    @Test
    fun developerStaysOpen() =
        staysOpen(1_400, "ciacola-overflow-developer", "ciacola-overflow-developer-copy-element-reference", "s1/new")

    @Test
    fun insertStaysOpen() = staysOpen(NARROW, "ciacola-overflow-insert", "ciacola-overflow-insert-slide", "new slide")

    @Test
    fun insightsLevelStaysOpen() =
        staysOpen(VERY_NARROW, "ciacola-overflow-insights-level", "ciacola-overflow-insights-level-all", "new All")

    private companion object {
        /** Narrow enough that Insert is in `⋯`. */
        const val NARROW = 480

        /** Narrow enough that Issues is in `⋯` too. */
        const val VERY_NARROW = 340
    }
}
