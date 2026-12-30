package dev.sebastiano.ciacola.studio

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.inspector.insights.InsightsLevel
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.jetbrains.jewel.ui.component.Text

/** The App Bar measures its actions: whatever does not fit moves into `⋯`, which never clips (#163). */
@OptIn(ExperimentalTestApi::class)
class StudioAppBarOverflowTest {

    private val model = StudioAppBarModel(
        breadcrumb = "Slide 3 of 45 · “Live SkSL Shaders” · Build Step 1 of 2",
        mode = StudioMode.Edit,
        canUndo = true,
        canRedo = true,
        saveState = StudioSaveState.Saved,
        themeOpen = false,
        issuesOpen = false,
        timelineOpen = true,
        presenterOpen = false,
        errorCount = 12,
        warningCount = 34,
        inspectorVisible = false,
        insightsLevel = InsightsLevel.Structure,
        insightCount = 5,
    )

    private fun ComposeUiTest.showAppBar(widthDp: Int, onQuickJump: () -> Unit = {}) {
        setContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.width(widthDp.dp).height(60.dp)) {
                    StudioAppBar(
                        model = model,
                        actions = StudioAppBarActions({}, {}, {}, {}, {}, {}, {}, onToggleOverview = {}, onOpenQuickJump = onQuickJump),
                        deckSwitcher = { Text("Ciacola Foundation ▾") },
                    )
                }
            }
        }
        waitForIdle()
    }

    private fun ComposeUiTest.bounds(tag: String): Rect? =
        onAllNodesWithTag(tag).fetchSemanticsNodes().singleOrNull()?.boundsInRoot

    private fun ComposeUiTest.assertInside(tag: String, bar: Rect) {
        val b = checkNotNull(bounds(tag)) { "$tag is not shown" }
        assertTrue(b.left >= bar.left - 0.5f && b.right <= bar.right + 0.5f, "$tag must be fully inside the bar: $b vs $bar")
    }

    /** Presenter and the inspector toggle are either fully on the bar or listed in `⋯`. */
    private fun ComposeUiTest.assertReachable(widthDp: Int) {
        val bar = checkNotNull(bounds("ciacola-studio-app-bar"))
        assertInside("ciacola-app-bar-overflow", bar)
        val mode = checkNotNull(bounds("ciacola-app-bar-mode"))
        val gapPx = with(density) { ModeSwitchGap.toPx() }

        // Nothing on the right sits under the mode switch or past the bar's end.
        for (tag in listOf("ciacola-app-bar-presenter", "ciacola-app-bar-inspector", "ciacola-app-bar-timeline", "ciacola-app-bar-undo")) {
            val b = bounds(tag) ?: continue
            assertTrue(b.left >= mode.right - 0.5f && b.right <= bar.right + 0.5f, "$tag at $widthDp dp: $b, mode $mode")
        }

        // The breadcrumb ends at least 12dp before the mode switch.
        bounds("ciacola-app-bar-breadcrumb")?.let { crumb ->
            assertTrue(mode.left - crumb.right >= gapPx - 0.5f, "breadcrumb gap at $widthDp dp: ${mode.left - crumb.right}px")
        }

        val presenterShown = bounds("ciacola-app-bar-presenter") != null
        val inspectorShown = bounds("ciacola-app-bar-inspector") != null
        onNodeWithTag("ciacola-app-bar-overflow").performClick()
        waitForIdle()
        if (!presenterShown) {
            assertEquals(1, onAllNodesWithTag("ciacola-overflow-presenter", useUnmergedTree = true).fetchSemanticsNodes().size, "Presenter in ⋯ at $widthDp dp")
        }
        if (!inspectorShown) {
            assertEquals(1, onAllNodesWithTag("ciacola-overflow-toggle-inspector", useUnmergedTree = true).fetchSemanticsNodes().size, "inspector in ⋯ at $widthDp dp")
        }
        // Actions on the bar are not repeated in ⋯.
        if (presenterShown) {
            assertEquals(0, onAllNodesWithTag("ciacola-overflow-presenter", useUnmergedTree = true).fetchSemanticsNodes().size)
        }
    }

    @Test fun `1400dp shows every action`() = runDesktopComposeUiTest(width = 1_600, height = 400) {
        showAppBar(1_400)
        assertReachable(1_400)
        val presenter = checkNotNull(bounds("ciacola-app-bar-presenter"))
        assertTrue(presenter.width > with(density) { 40.dp.toPx() }, "Presenter keeps its label at 1400dp: $presenter")
        for (tag in listOf("ciacola-app-bar-save-state", "ciacola-app-bar-undo", "ciacola-app-bar-theme", "ciacola-app-bar-presenter", "ciacola-app-bar-inspector")) {
            assertTrue(bounds(tag) != null, "$tag on the bar at 1400dp")
        }
    }

    @Test fun `1000dp keeps everything reachable`() = runDesktopComposeUiTest(width = 1_600, height = 400) {
        showAppBar(1_000)
        // Labels go before any action moves into ⋯: Presenter is icon-only before the save state leaves.
        val presenter = checkNotNull(bounds("ciacola-app-bar-presenter"))
        if (bounds("ciacola-app-bar-save-state") == null) {
            assertTrue(presenter.width < with(density) { 40.dp.toPx() }, "Presenter is icon-only at 1000dp: $presenter")
        }
        assertReachable(1_000)
    }

    @Test fun `880dp collapses into the overflow instead of clipping`() = runDesktopComposeUiTest(width = 1_600, height = 400) {
        showAppBar(880)
        assertTrue(bounds("ciacola-app-bar-presenter") != null, "Presenter stays on the bar at 880dp")
        assertTrue(bounds("ciacola-app-bar-inspector") != null, "the inspector toggle stays on the bar at 880dp")
        assertReachable(880)
    }

    @Test fun `840dp keeps everything reachable`() = runDesktopComposeUiTest(width = 1_600, height = 400) {
        showAppBar(840)
        assertReachable(840)
    }

    @Test fun `820dp keeps everything reachable`() = runDesktopComposeUiTest(width = 1_600, height = 400) {
        showAppBar(820)
        // "Saved" stays on the bar as a quiet icon, so a save warning never has to find room. It never
        // becomes a disabled ⋯ row (#205).
        val saved = checkNotNull(bounds("ciacola-app-bar-save-state")) { "the save state stays on the bar at 820dp" }
        assertTrue(saved.width <= with(density) { 32.dp.toPx() }, "Saved is icon-only at 820dp: $saved")
        assertReachable(820)
        assertEquals(0, onAllNodesWithTag("ciacola-overflow-savestate", useUnmergedTree = true).fetchSemanticsNodes().size)
    }

    @Test fun `the breadcrumb drops its build segment first and opens Quick Jump`() = runDesktopComposeUiTest(width = 1_600, height = 400) {
        assertEquals("Slide 3 of 45 · “Live SkSL Shaders”", breadcrumbWithoutBuild(model.breadcrumb))
        var jumps = 0
        showAppBar(880) { jumps++ }
        onNodeWithTag("ciacola-app-bar-breadcrumb").performClick()
        waitForIdle()
        assertEquals(1, jumps)
    }
}
