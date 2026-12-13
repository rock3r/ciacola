package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import dev.sebastiano.ciacola.ui.shortcut.StudioKeymap
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** The timeline's `+` (#210, #145): a Jewel icon button that stays put next to the Add Transition seam. */
@OptIn(ExperimentalTestApi::class)
class TimelineAddBeatButtonTest {

    private val addBeat = "ciacola-doc-timeline-insert-beat"

    // Slide 1 → 2 has no transition (an empty seam that pops a `+` squircle on hover).
    private val seam = "ciacola-header-transition-s001-s002"

    private fun ComposeUiTest.showPanel(controller: DocumentTimelineController) {
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(1_100.dp, 220.dp)) { DocumentTimelineStudioPanel(controller = controller, showInlineInspector = false) }
            }
        }
        waitForIdle()
    }

    private fun ComposeUiTest.bounds(tag: String): Rect = onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot

    private fun ComposeUiTest.hover(tag: String) {
        onNodeWithTag(tag, useUnmergedTree = true).performMouseInput { moveTo(center) }
        mainClock.advanceTimeBy(1_500)
        waitForIdle()
    }

    @Test
    fun `the plus is an icon button in the header band's Tab stop whose menu adds a Build Step`() = runComposeUiTest {
        val controller = TimelineFixtures.controller()
        showPanel(controller)
        val button = onNodeWithTag(addBeat, useUnmergedTree = true)
        // The icon's description merges into the button.
        val config = onNodeWithTag(addBeat).fetchSemanticsNode().config
        assertEquals(Role.Button, config[SemanticsProperties.Role])
        assertEquals("Add Build Step or Animation to Intro", config[SemanticsProperties.ContentDescription].single())
        // The same size as the Add Transition squircle.
        assertEquals(18f, bounds(addBeat).width / density.density, 0.5f)

        // Not a Tab stop of its own (#510): the arrows reach it inside the header band.
        val band = onNodeWithTag("ciacola-timeline-header-band", useUnmergedTree = true)
        band.performSemanticsAction(SemanticsActions.RequestFocus)
        band.assertIsFocused()
        band.performKeyInput { pressKey(Key.DirectionRight); pressKey(Key.DirectionRight) }
        waitForIdle()
        assertEquals(
            "Add Build Step or Animation to Intro, 3 of 9",
            band.fetchSemanticsNode().config[SemanticsProperties.StateDescription],
        )

        hover(addBeat)
        onNodeWithText("Add Build Step or Animation to Intro", useUnmergedTree = true).fetchSemanticsNode()
        // The tooltip names both keys, read from the keymap.
        val keys = StudioKeymap.Default.allShortcutsText(StudioActions.AddBuildStep, StudioActions.AddAnimation)
        assertEquals(
            keys,
            onNodeWithTag("ciacola-tooltip-shortcut", useUnmergedTree = true).fetchSemanticsNode()
                .config[SemanticsProperties.Text].joinToString { it.text },
        )

        val beats = controller.store.document.slides.first().beats.size
        button.performClick()
        waitForIdle()
        assertEquals(beats, controller.store.document.slides.first().beats.size, "the plus only opens its menu")
        onNodeWithTag("ciacola-timeline-add-build-step", useUnmergedTree = true).performClick()
        waitForIdle()
        assertEquals(beats + 1, controller.store.document.slides.first().beats.size, "Add Build Step adds one")
    }

    @Test
    fun `the plus menu adds an animation to the selected element, and needs one`() = runComposeUiTest {
        val controller = TimelineFixtures.controller()
        val requested = mutableListOf<String>()
        controller.onAddAnimationRequest = { requested += it }
        showPanel(controller)

        onNodeWithTag(addBeat, useUnmergedTree = true).performClick()
        waitForIdle()
        onNodeWithTag("ciacola-timeline-add-animation", useUnmergedTree = true).assertTextEquals("Add Animation to Selection")
        onNodeWithTag("ciacola-timeline-add-animation", useUnmergedTree = true).performClick()
        waitForIdle()
        assertEquals(emptyList(), requested, "nothing selected, nothing to animate")

        // The menu is still open (a disabled item does nothing) and follows the new selection.
        runOnIdle { controller.stageSelectionIds = listOf("s1:prose") }
        waitForIdle()
        onNodeWithTag("ciacola-timeline-add-animation", useUnmergedTree = true).performClick()
        waitForIdle()
        assertEquals(listOf("s1:prose"), requested)
    }

    @Test
    fun `moving between Add Beat and the Add Transition seam does not move Add Beat`() = runComposeUiTest {
        showPanel(TimelineFixtures.controller())
        hover(addBeat)
        val start = bounds(addBeat)
        val seen = mutableListOf(start)
        repeat(3) {
            hover(seam)
            seen += bounds(addBeat)
            hover(addBeat)
            seen += bounds(addBeat)
        }
        assertTrue(seen.all { it == start }, "Add Beat stays at $start while the seam pops and settles: $seen")
    }

    @Test
    fun `a long active slide title stops short of the settled Add Beat button`() {
        // At rest beside an empty outgoing seam, the button sits where the popped seam would push it.
        val density = 1f
        val spanRight = 461f
        val buttonLeft = assertNotNull(
            addBeatButtonLeft(startX = 100f, endX = spanRight - 10f, widthPx = 1_000f, btnPx = 18f, minSlackPx = 8f),
        )
        val reserve = slideLabelReservedRightPx(spanRight, 1_000f, buttonLeft, addBeatPx = 18f, density = density)
        val (labelLeft, labelMax) = assertNotNull(slideLabelBoundsPx(100f, spanRight, 0f, 0f, 1_000f, 0f, reserve, density))
        // A long title fills all of labelMax before its ellipsis.
        val labelRight = labelLeft + labelMax
        assertTrue(labelRight <= buttonLeft - 4f * density + 1f, "label ends at $labelRight, button starts at $buttonLeft")
        // Without the button, the label still keeps its usual 4dp from the span's edge.
        assertEquals(4f, slideLabelReservedRightPx(spanRight, 1_000f, null, addBeatPx = 18f, density = density))
    }

    /** Saves the header band at rest, hovering Add Beat and hovering the seam, light and dark, when `CIACOLA_SHOTS_DIR` is set. */
    @Test
    fun `save add beat screenshots`() {
        val dir = System.getenv("CIACOLA_SHOTS_DIR")?.let { java.io.File(it) } ?: return
        dir.mkdirs()
        val suffix = System.getenv("CIACOLA_SHOTS_SUFFIX") ?: "after"
        for (dark in listOf(false, true)) for (state in listOf("rest", "hover-add", "hover-seam")) runComposeUiTest {
            val controller = TimelineFixtures.controller()
            setContent {
                CiacolaJewelTheme(isDark = dark) {
                    Box(Modifier.size(1_100.dp, 220.dp)) { DocumentTimelineStudioPanel(controller = controller, showInlineInspector = false) }
                }
            }
            waitForIdle()
            when (state) {
                "hover-add" -> hover(addBeat)
                "hover-seam" -> hover(seam)
            }
            // A hover tooltip is its own root: draw every root over the panel so the tooltip shows.
            val roots = onAllNodes(isRoot()).fetchSemanticsNodes().indices.map { onAllNodes(isRoot())[it].captureToImage().toAwtImage() }
            val full = java.awt.image.BufferedImage(roots.maxOf { it.width }, roots.maxOf { it.height }, java.awt.image.BufferedImage.TYPE_INT_ARGB)
            full.createGraphics().apply {
                roots.forEach { drawImage(it, 0, 0, null) }
                dispose()
            }
            // The header band around Slide 1's end: Add Beat and the seam, magnified for review.
            val b = bounds(addBeat)
            val x = (b.left - 300f).toInt().coerceAtLeast(0)
            val crop = full.getSubimage(x, 0, minOf(420, full.width - x), 120)
            val big = java.awt.image.BufferedImage(crop.width * 2, crop.height * 2, java.awt.image.BufferedImage.TYPE_INT_ARGB)
            big.createGraphics().apply {
                setRenderingHint(java.awt.RenderingHints.KEY_INTERPOLATION, java.awt.RenderingHints.VALUE_INTERPOLATION_NEAREST_NEIGHBOR)
                drawImage(crop, 0, 0, big.width, big.height, null)
                dispose()
            }
            javax.imageio.ImageIO.write(big, "png", java.io.File(dir, "add-beat-$state-${if (dark) "dark" else "light"}-$suffix.png"))
        }
    }
}
