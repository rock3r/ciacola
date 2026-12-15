package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Stock icons in place of hand-drawn ones and text glyphs in the timeline (#201):
 * - A popped Add Transition squircle in the header band draws Jewel's Add icon, the same as the
 *   Add Build Step button, at 12 dp. The seam keeps its accessible name and tooltip.
 * - An Axis or Tint row marks a set value with the inspector's modified dot, not a "•" in the label.
 *   The dot names its reset action and resets on click.
 */
@OptIn(ExperimentalTestApi::class)
class TimelineStockIconsTest {

    private val seam = "ciacola-header-transition-s001-s002"

    private fun ComposeUiTest.showPanel(controller: DocumentTimelineController, isDark: Boolean) {
        setKeymapContent {
            CiacolaJewelTheme(isDark = isDark) {
                Box(Modifier.size(1_300.dp, 600.dp)) { DocumentTimelineStudioPanel(controller = controller, showInlineInspector = false) }
            }
        }
        waitForIdle()
    }

    private fun ComposeUiTest.boundsOf(tag: String): Rect =
        onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot

    @Test
    fun `a selected empty seam draws the stock Add icon at 12 dp and keeps its name`() = runComposeUiTest {
        val controller = TimelineFixtures.controller()
        showPanel(controller, isDark = false)
        val name = "Add transition (Slide 1 → 2)"
        val seamNode = onNodeWithTag(seam, useUnmergedTree = true).fetchSemanticsNode()
        assertEquals(listOf(name), seamNode.config.getOrNull(SemanticsProperties.ContentDescription))

        // A click selects the empty seam, which pops its squircle open: a white `+` on the accent fill.
        onNodeWithTag(seam, useUnmergedTree = true).performClick()
        waitForIdle()
        mainClock.advanceTimeBy(2_000)
        waitForIdle()
        assertEquals(DocumentTimelineSelection.TransitionHeader("s001", "s002"), controller.selection)

        val band = boundsOf("ciacola-timeline-header-band")
        val seamBounds = boundsOf(seam)
        val image = onNodeWithTag("ciacola-timeline-header-band", useUnmergedTree = true).captureToImage().toPixelMap()
        val d = density.density
        val cx = (seamBounds.center.x - band.left).roundToInt()
        val cy = (seamBounds.center.y - band.top).roundToInt()
        // The squircle is 18 dp wide; look inside its outline only.
        val half = (7.5f * d).roundToInt()
        fun whiteRun(y: Int): Int = (cx - half..cx + half).count { x ->
            val c = image[x, y]
            // A 12 dp icon draws its bars 0.75 dp thick, so a bar can cover a pixel only in part.
            c.red > 0.8f && c.green > 0.8f && c.blue > 0.8f
        }
        val widest = (cy - (3 * d).roundToInt()..cy + (3 * d).roundToInt()).maxOf { whiteRun(it) }
        // Jewel's Add icon at 12 dp draws a bar about 9.75 dp long; the old hand-drawn plus was 7 dp (8.5 with its round caps).
        assertTrue(widest in (9 * d).roundToInt()..(11 * d).roundToInt(), "the popped squircle draws the stock Add icon at 12 dp (widest white run $widest px)")
    }

    @Test
    fun `the empty seam tooltip still names the action`() = runComposeUiTest {
        val controller = TimelineFixtures.controller()
        showPanel(controller, isDark = true)
        onNodeWithTag(seam, useUnmergedTree = true).performMouseInput { moveTo(center) }
        mainClock.advanceTimeBy(2_000)
        waitForIdle()
        onNodeWithText("Add transition (Slide 1 → 2)", useUnmergedTree = true).fetchSemanticsNode()
    }

    @Test
    fun `a set value shows the modified dot, which resets it`() = runComposeUiTest {
        var resets = 0
        var modified by mutableStateOf(true)
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                ModifiedLabel(label = "Weight", modified = modified, enabled = true, tag = "ciacola-track-axis-wght", onReset = { resets++ })
            }
        }
        waitForIdle()
        val dot = onNodeWithTag("ciacola-track-axis-wght-modified-dot", useUnmergedTree = true)
        assertEquals(listOf("Reset Weight"), dot.fetchSemanticsNode().config.getOrNull(SemanticsProperties.ContentDescription))
        onNodeWithText("Weight", useUnmergedTree = true).fetchSemanticsNode()
        assertEquals(0, onAllNodes(hasText("•", substring = true), useUnmergedTree = true).fetchSemanticsNodes().size)

        dot.performMouseInput { moveTo(center) }
        mainClock.advanceTimeBy(2_000)
        waitForIdle()
        onNodeWithText("Weight differs from its default. Click to reset.", useUnmergedTree = true).fetchSemanticsNode()

        dot.performClick()
        waitForIdle()
        assertEquals(1, resets)

        modified = false
        waitForIdle()
        assertEquals(0, onAllNodes(hasTestTag("ciacola-track-axis-wght-modified-dot"), useUnmergedTree = true).fetchSemanticsNodes().size)
        onNodeWithText("Weight", useUnmergedTree = true).fetchSemanticsNode()
    }

    @Test
    fun `a read-only row shows the dot but does not reset`() = runComposeUiTest {
        var resets = 0
        setKeymapContent {
            CiacolaJewelTheme(isDark = false) {
                ModifiedLabel(label = "Color", modified = true, enabled = false, tag = "ciacola-track-tint-color", onReset = { resets++ })
            }
        }
        waitForIdle()
        onNodeWithTag("ciacola-track-tint-color-modified-dot", useUnmergedTree = true).performClick()
        waitForIdle()
        assertEquals(0, resets)
    }
}
