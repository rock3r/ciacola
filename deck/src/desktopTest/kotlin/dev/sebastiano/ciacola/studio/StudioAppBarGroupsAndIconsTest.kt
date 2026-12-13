package dev.sebastiano.ciacola.studio

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.inspector.insights.InsightsLevel
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.jetbrains.jewel.ui.component.Text

/**
 * App Bar groups and colours (#515, #516): Undo and Redo leave the bar together, the breadcrumb never
 * ends in a lone quote mark, and a zero issue count never shows an alert colour.
 */
@OptIn(ExperimentalTestApi::class)
class StudioAppBarGroupsAndIconsTest {

    private val model = StudioAppBarModel(
        breadcrumb = "Slide 1 of 5 · “A scene begins with one detail” · Build 1 of 3",
        mode = StudioMode.Edit,
        canUndo = true,
        canRedo = true,
        saveState = StudioSaveState.Saved,
        themeOpen = false,
        issuesOpen = false,
        timelineOpen = true,
        presenterOpen = false,
        errorCount = 0,
        warningCount = 0,
        inspectorVisible = true,
        insightsLevel = InsightsLevel.Structure,
        insightCount = 0,
    )

    private fun ComposeUiTest.showAppBar(model: StudioAppBarModel, widthDp: () -> Int) {
        setContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.width(widthDp().dp).height(60.dp)) {
                    StudioAppBar(
                        model = model,
                        actions = StudioAppBarActions({}, {}, {}, {}, {}, {}, {}, onToggleOverview = {}, onOpenQuickJump = {}),
                        deckSwitcher = { Text("Ciacola Foundation ▾") },
                    )
                }
            }
        }
        waitForIdle()
    }

    private fun ComposeUiTest.shown(tag: String): Boolean = onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()

    @Test fun `Undo and Redo are on the bar together or in the overflow together at every width`() =
        runDesktopComposeUiTest(width = 1_600, height = 400) {
            var width by mutableIntStateOf(1_400)
            showAppBar(model) { width }
            var sawBothHidden = false
            var sawBothShown = false
            for (w in 1_400 downTo 700 step 10) {
                width = w
                waitForIdle()
                val undo = shown("ciacola-app-bar-undo")
                val redo = shown("ciacola-app-bar-redo")
                assertEquals(undo, redo, "at $w dp Undo is ${if (undo) "on" else "off"} the bar but Redo is ${if (redo) "on" else "off"}")
                if (undo) sawBothShown = true else sawBothHidden = true
            }
            assertTrue(sawBothShown && sawBothHidden, "the sweep covers widths with and without Undo and Redo")
        }

    @Test fun `the breadcrumb cuts the title inside its quotes or drops it whole`() {
        // Wide enough: the whole text, then the text without its build segment.
        assertEquals(BreadcrumbForm.Full, breadcrumbForm(500, fullWidth = 400, shortWidth = 300, quotesWidth = 120, minimalTitleWidth = 14))
        assertEquals(BreadcrumbForm.Short, breadcrumbForm(350, fullWidth = 400, shortWidth = 300, quotesWidth = 120, minimalTitleWidth = 14))
        // Room for the quotes and one letter: the title is cut inside the quotes.
        assertEquals(BreadcrumbForm.CutTitle, breadcrumbForm(134, fullWidth = 400, shortWidth = 300, quotesWidth = 120, minimalTitleWidth = 14))
        // Not even one letter fits: no quote mark at all, only the slide position.
        assertEquals(BreadcrumbForm.SlideOnly, breadcrumbForm(133, fullWidth = 400, shortWidth = 300, quotesWidth = 120, minimalTitleWidth = 14))
        // A breadcrumb with no title has nothing to cut inside quotes.
        assertEquals(BreadcrumbForm.SlideOnly, breadcrumbForm(100, fullWidth = 200, shortWidth = 150, quotesWidth = null, minimalTitleWidth = 0))

        assertEquals(
            Triple("Slide 1 of 5 · “", "A scene begins", "”"),
            breadcrumbTitleParts("Slide 1 of 5 · “A scene begins”"),
        )
        assertNull(breadcrumbTitleParts("Slide 1 of 5"))
    }

    @Test fun `zero issue counts show neutral icons and non-zero counts keep their alert colour`() {
        assertFalse(issueIconIsColoured(0))
        assertTrue(issueIconIsColoured(1))
    }

    private fun ComposeUiTest.iconState(tag: String): String? =
        onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().config.getOrNull(SemanticsProperties.StateDescription)

    @Test fun `a clean deck shows no alert colour in the issues button`() = runDesktopComposeUiTest(width = 1_600, height = 400) {
        showAppBar(model) { 1_400 }
        assertEquals("Neutral", iconState("ciacola-app-bar-issues-errors-icon"))
        assertEquals("Neutral", iconState("ciacola-app-bar-issues-warnings-icon"))
        assertEquals("Neutral", iconState("ciacola-app-bar-issues-insights-icon"))
    }

    @Test fun `errors and warnings keep their alert colour`() = runDesktopComposeUiTest(width = 1_600, height = 400) {
        showAppBar(model.copy(errorCount = 2, warningCount = 0)) { 1_400 }
        assertEquals("Alert", iconState("ciacola-app-bar-issues-errors-icon"))
        assertEquals("Neutral", iconState("ciacola-app-bar-issues-warnings-icon"))
    }
}
