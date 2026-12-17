package dev.sebastiano.ciacola.studio

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import dev.sebastiano.ciacola.ui.shortcut.StudioKeymap
import kotlin.test.Test
import kotlin.test.assertEquals
import org.jetbrains.jewel.ui.component.Text

/** App Bar tooltips: state-aware wording, the keymap's shortcut in the info slot, and why a control is disabled. */
@OptIn(ExperimentalTestApi::class)
class StudioShortcutTooltipsTest {

    private fun model(timelineOpen: Boolean, themeOpen: Boolean = false, inspectorVisible: Boolean = true) = StudioAppBarModel(
        breadcrumb = "Slide 1 of 5",
        mode = StudioMode.Edit,
        canUndo = false,
        canRedo = false,
        saveState = StudioSaveState.Saved,
        themeOpen = themeOpen,
        issuesOpen = false,
        timelineOpen = timelineOpen,
        presenterOpen = false,
        errorCount = 0,
        warningCount = 0,
        inspectorVisible = inspectorVisible,
    )

    private val noActions = StudioAppBarActions({}, {}, {}, {}, {}, {}, {})

    private fun ComposeUiTest.tooltipText(tag: String): Map<String, String> {
        onNodeWithTag(tag).performMouseInput { moveTo(center) }
        mainClock.advanceTimeBy(2_000)
        waitForIdle()
        val parts = listOf("description", "shortcut", "detail").mapNotNull { part ->
            runCatching {
                part to onNodeWithTag("ciacola-tooltip-$part", useUnmergedTree = true).fetchSemanticsNode()
                    .config[SemanticsProperties.Text].joinToString { it.text }
            }.getOrNull()
        }.toMap()
        onNodeWithTag(tag).performMouseInput { moveTo(center.copy(y = -200f)) }
        mainClock.advanceTimeBy(1_000)
        waitForIdle()
        return parts
    }

    @Test
    fun `the timeline toggle shows its keymap key and says what a click will do`() = runComposeUiTest {
        var timelineOpen by mutableStateOf(false)
        setContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(1_440.dp, 60.dp)) {
                    StudioAppBar(model = model(timelineOpen), actions = noActions, deckSwitcher = { Text("Deck") })
                }
            }
        }
        waitForIdle()

        val closed = tooltipText("ciacola-app-bar-timeline")
        assertEquals("Expand Timeline Tracks", closed["description"])
        // The first binding: ⌥⌘T on macOS (no Fn needed), F9 on Linux and Windows.
        assertEquals(StudioKeymap.Default.shortcutText(StudioActions.Timeline), closed["shortcut"])

        timelineOpen = true
        waitForIdle()
        assertEquals("Collapse Timeline Tracks", tooltipText("ciacola-app-bar-timeline")["description"])

        val undo = tooltipText("ciacola-app-bar-undo")
        assertEquals("Undo", undo["description"])
        assertEquals(StudioKeymap.Default.shortcutText(StudioActions.Undo), undo["shortcut"])
        assertEquals("Nothing to undo", undo["detail"])

        assertEquals(
            StudioKeymap.Default.shortcutText(StudioActions.EditMode),
            tooltipText("ciacola-app-bar-mode-edit")["shortcut"],
        )
    }

    @Test
    fun `toggle tooltips use the same Title Case words as the menus`() = runComposeUiTest {
        var open by mutableStateOf(false)
        setContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(1_440.dp, 60.dp)) {
                    StudioAppBar(
                        model = model(timelineOpen = false, themeOpen = false, inspectorVisible = open),
                        actions = StudioAppBarActions({}, {}, {}, {}, {}, {}, {}, onToggleOverview = {}),
                        deckSwitcher = { Text("Deck") },
                    )
                }
            }
        }
        waitForIdle()
        assertEquals("Show Inspector", tooltipText("ciacola-app-bar-inspector")["description"])
        assertEquals("Show Deck Theme", tooltipText("ciacola-app-bar-theme")["description"])
        assertEquals("Show Overview", tooltipText("ciacola-app-bar-overview")["description"])
        open = true
        waitForIdle()
        assertEquals("Hide Inspector", tooltipText("ciacola-app-bar-inspector")["description"])
    }
}
