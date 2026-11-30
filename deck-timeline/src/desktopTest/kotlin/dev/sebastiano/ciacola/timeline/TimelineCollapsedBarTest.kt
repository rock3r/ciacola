package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertTrue

/** The collapsed timeline bar shows no track rows, so it drops the controls that only act on them (#185). */
@OptIn(ExperimentalTestApi::class)
class TimelineCollapsedBarTest {

    private val trackControlTags = listOf(
        "ciacola-doc-timeline-search",
        "ciacola-doc-timeline-search-toggle",
        "ciacola-timeline-filter-current",
        "ciacola-timeline-filter-all",
    )

    private fun ComposeUiTest.count(tag: String) = onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().size

    private fun ComposeUiTest.showCollapsed(width: Dp, isDark: Boolean = true) {
        setContent {
            CiacolaJewelTheme(isDark = isDark) {
                Box(Modifier.size(width, 64.dp)) {
                    DocumentTimelineCollapsedBar(controller = TimelineFixtures.controller(), onToggleExpanded = {})
                }
            }
        }
        waitForIdle()
    }

    @Test
    fun `the collapsed bar has no track filter or scope control at any width`() {
        for (width in listOf(1_100.dp, 720.dp, 400.dp)) runComposeUiTest {
            showCollapsed(width)
            for (tag in trackControlTags) assertTrue(count(tag) == 0, "$tag shows in the collapsed bar at $width")
            // Narrow bars fold scope into the Zoom menu; the collapsed bar leaves it out there too.
            if (count("ciacola-doc-timeline-zoom-menu") > 0) {
                onNodeWithTag("ciacola-doc-timeline-zoom-menu", useUnmergedTree = true).performClick()
                waitForIdle()
                for (tag in trackControlTags) assertTrue(count(tag) == 0, "$tag shows in the collapsed Zoom menu at $width")
            }
            onNodeWithTag("ciacola-timeline-expand-toggle", useUnmergedTree = true).fetchSemanticsNode()
        }
    }

    @Test
    fun `the expanded timeline keeps its track filter and scope control`() = runComposeUiTest {
        setContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(1_100.dp, 320.dp)) {
                    DocumentTimelineStudioPanel(controller = TimelineFixtures.controller(), showInlineInspector = false)
                }
            }
        }
        waitForIdle()
        assertTrue(count("ciacola-doc-timeline-search") == 1, "filter field")
        assertTrue(count("ciacola-timeline-filter-current") == 1 && count("ciacola-timeline-filter-all") == 1, "Slide | All")
    }

    @Test
    fun `the collapsed header band keeps its ticks clear of the window bottom`() = runComposeUiTest {
        showCollapsed(1_100.dp)
        val bar = onNodeWithTag("ciacola-timeline-collapsed-bar", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val band = onNodeWithTag("ciacola-timeline-header-band", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val gapDp = (bar.bottom - band.bottom) / density.density
        assertTrue(gapDp >= 8f - 0.5f, "the band ends ${gapDp}dp above the bar's bottom edge")
    }

    /** Saves the collapsed bar in light and dark when `CIACOLA_SHOTS_DIR` is set. */
    @Test
    fun `save collapsed bar screenshots`() {
        val dir = System.getenv("CIACOLA_SHOTS_DIR")?.let { java.io.File(it) } ?: return
        dir.mkdirs()
        val suffix = System.getenv("CIACOLA_SHOTS_SUFFIX") ?: "after"
        for (dark in listOf(false, true)) runComposeUiTest {
            showCollapsed(1_000.dp, isDark = dark)
            val image = onRoot().captureToImage().toAwtImage()
            javax.imageio.ImageIO.write(image, "png", java.io.File(dir, "collapsed-bar-${if (dark) "dark" else "light"}-$suffix.png"))
        }
    }
}
