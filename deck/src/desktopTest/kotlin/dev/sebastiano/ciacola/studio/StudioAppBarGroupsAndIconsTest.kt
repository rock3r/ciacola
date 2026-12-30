package dev.sebastiano.ciacola.studio

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.getBoundsInRoot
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
        breadcrumb = "Slide 1 of 5 · “A scene begins with one detail” · Build Step 1 of 3",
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
            for (w in 1_400 downTo 500 step 10) {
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

    @Test fun `a clean deck shows one neutral check mark and no zero counts`() = runDesktopComposeUiTest(width = 1_600, height = 400) {
        showAppBar(model) { 1_400 }
        assertEquals("Neutral", iconState("ciacola-app-bar-issues-clean"))
        for (kind in listOf("errors", "warnings", "insights")) {
            onNodeWithTag("ciacola-app-bar-issues-$kind", useUnmergedTree = true).assertDoesNotExist()
            onNodeWithTag("ciacola-app-bar-issues-$kind-icon", useUnmergedTree = true).assertDoesNotExist()
        }
    }

    @Test fun `errors keep their alert colour and a zero warning count does not show`() = runDesktopComposeUiTest(width = 1_600, height = 400) {
        showAppBar(model.copy(errorCount = 2, warningCount = 0)) { 1_400 }
        assertEquals("Alert", iconState("ciacola-app-bar-issues-errors-icon"))
        onNodeWithTag("ciacola-app-bar-issues-warnings-icon", useUnmergedTree = true).assertDoesNotExist()
        onNodeWithTag("ciacola-app-bar-issues-clean", useUnmergedTree = true).assertDoesNotExist()
    }

    @Test fun `the issues button shows only counts above zero, most severe first`() {
        assertEquals(emptyList(), shownIssueCounts(0, 0, 0, hasCopyError = false))
        assertEquals(listOf(IssueKind.Warnings), shownIssueCounts(0, 2, 0, hasCopyError = false).map { it.kind })
        assertEquals(
            listOf(IssueKind.Errors, IssueKind.Warnings, IssueKind.Insights),
            shownIssueCounts(1, 2, 3, hasCopyError = false).map { it.kind },
        )
        // Insights off: no insight count, whatever the number.
        assertEquals(listOf(IssueKind.Errors), shownIssueCounts(1, 0, null, hasCopyError = false).map { it.kind })
        // A failed copy check keeps its insight count on show, even at zero.
        assertEquals(listOf(IssueKind.Insights), shownIssueCounts(0, 0, 0, hasCopyError = true).map { it.kind })
    }

    @Test fun `a deck check never pushes another action into the overflow`() = runDesktopComposeUiTest(width = 1_600, height = 400) {
        var width by mutableIntStateOf(1_400)
        var audited by mutableStateOf(false)
        setContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.width(width.dp).height(60.dp)) {
                    StudioAppBar(
                        // Every count large: the widest the counts get.
                        model = model.copy(issuesAudited = audited, errorCount = 120, warningCount = 340, insightCount = 560),
                        actions = StudioAppBarActions({}, {}, {}, {}, {}, {}, {}, onToggleOverview = {}, onOpenQuickJump = {}),
                        deckSwitcher = { Text("Ciacola Foundation ▾") },
                    )
                }
            }
        }
        val actions = listOf("undo", "theme", "timeline", "presenter", "inspector")
        for (w in 1_400 downTo 700 step 20) {
            width = w
            audited = false
            waitForIdle()
            val before = actions.filter { shown("ciacola-app-bar-$it") }
            audited = true
            waitForIdle()
            val after = actions.filter { shown("ciacola-app-bar-$it") }
            assertEquals(before, after, "at $w dp the check moved actions into the overflow")
        }
    }

    @Test fun `a cut title's visible width ends at its text`() {
        // The line's text ends at 86.2 px and the ellipsis after it is 9 px wide.
        assertEquals(96, cutTitleVisibleWidth(measuredWidth = 100, lineRight = 86.2f, ellipsisWidth = 9))
        // Never wider than the measured text, and an unknown line end keeps the measured width.
        assertEquals(100, cutTitleVisibleWidth(measuredWidth = 100, lineRight = 95f, ellipsisWidth = 9))
        assertEquals(100, cutTitleVisibleWidth(measuredWidth = 100, lineRight = Float.NaN, ellipsisWidth = 9))
    }

    @Test fun `the closing quote follows a cut title with no gap`() = runDesktopComposeUiTest(width = 600, height = 200) {
        var room by mutableIntStateOf(200)
        setContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.width(room.dp).height(40.dp)) {
                    AppBarBreadcrumb(text = "Slide 2 of 5 · “Shared Move with a very long title” · Build Step 1 of 2", onOpenQuickJump = null)
                }
            }
        }
        // Before the fix the cut breadcrumb always filled its room, as wide as the ellipsized title's
        // box. Now it ends at the text, so at most widths it is narrower than the room.
        var narrower = 0
        var cut = 0
        for (width in 150..230 step 4) {
            room = width
            waitForIdle()
            val bounds = onNodeWithTag("ciacola-app-bar-breadcrumb").getBoundsInRoot()
            val used = bounds.right - bounds.left
            assertTrue(used <= width.dp + 0.5.dp, "at $width dp the breadcrumb is $used wide")
            cut++
            if (used < width.dp - 0.5.dp) narrower++
        }
        assertTrue(narrower * 2 >= cut, "the cut breadcrumb ends at its text at most widths: $narrower of $cut")
    }
}
