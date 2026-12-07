package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import org.jetbrains.jewel.foundation.theme.JewelTheme
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The Loop pane (#176): one label column, a Repeat row that never moves under the pointer, one undo per drag. */
@OptIn(ExperimentalTestApi::class)
class LoopPaneLayoutTest {

    private fun loopController(): Pair<DocumentTimelineController, String> {
        val controller = TimelineFixtures.controller()
        val loopId = controller.snapshot.trackRefsByTrackId.values.filterIsInstance<DocumentTimelineTrackRef.LoopTrackBar>().first().loopId
        controller.selectLoop(loopId)
        return controller to loopId
    }

    private fun ComposeUiTest.showPane(controller: DocumentTimelineController, dark: Boolean = true, width: Int = 360) {
        setContent {
            CiacolaJewelTheme(isDark = dark) {
                // As the Animate tab hosts it: a padded column on the panel background.
                Column(
                    Modifier.size(width.dp, 260.dp).background(JewelTheme.globalColors.panelBackground).padding(start = 12.dp, end = 14.dp, top = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) { DocumentTimelineRightInspector(controller = controller) }
            }
        }
        waitForIdle()
    }

    private fun SemanticsNodeInteraction.bounds(): Rect = fetchSemanticsNode().boundsInRoot

    @Test
    fun `period and pause sliders start and end at the same x`() = runComposeUiTest {
        val (controller, loopId) = loopController()
        showPane(controller)
        val period = onNodeWithTag("ciacola-loop-period-slider-$loopId").bounds()
        val pause = onNodeWithTag("ciacola-loop-pause-slider-$loopId").bounds()
        assertTrue(abs(period.left - pause.left) < 0.5f, "sliders start at ${period.left} and ${pause.left}")
        assertTrue(abs(period.right - pause.right) < 0.5f, "sliders end at ${period.right} and ${pause.right}")
        // The Repeat control starts in the same column.
        val repeat = onNodeWithTag("ciacola-loop-repeat-$loopId").bounds()
        assertTrue(abs(period.left - repeat.left) < 0.5f, "Repeat starts at ${repeat.left}, sliders at ${period.left}")
    }

    @Test
    fun `choosing Count moves nothing and enables the count field`() = runComposeUiTest {
        val (controller, loopId) = loopController()
        // The default inspector width. At 360dp "Forever" lacks about 1px, so the options become a dropdown.
        showPane(controller, width = 388)
        val tags = listOf("ciacola-loop-repeat-once-$loopId", "ciacola-loop-repeat-count-$loopId", "ciacola-loop-repeat-forever-$loopId", "ciacola-scrub-field-loop-repeat-count")
        // Segment labels sit inside buttons that merge their semantics.
        fun node(tag: String) = onNodeWithTag(tag, useUnmergedTree = true)
        val before = tags.map { node(it).bounds() }
        onNodeWithTag("ciacola-scrub-input-loop-repeat-count").assertIsNotEnabled()

        node("ciacola-loop-repeat-count-$loopId").performClick()
        waitForIdle()
        assertEquals(2, (controller.snapshot.trackRefsByTrackId["doc:loop:$loopId"] as DocumentTimelineTrackRef.LoopTrackBar).effectiveIterations)
        assertEquals(before, tags.map { node(it).bounds() }, "nothing moves when Count is chosen")
        onNodeWithTag("ciacola-scrub-input-loop-repeat-count").assertIsEnabled()

        node("ciacola-loop-repeat-forever-$loopId").performClick()
        waitForIdle()
        assertEquals(null, (controller.snapshot.trackRefsByTrackId["doc:loop:$loopId"] as DocumentTimelineTrackRef.LoopTrackBar).effectiveIterations)
        assertEquals(before, tags.map { node(it).bounds() }, "nothing moves when Forever is chosen")
        onNodeWithTag("ciacola-scrub-input-loop-repeat-count").assertIsNotEnabled()
    }

    @Test
    fun `a slider drag is one undo step`() = runComposeUiTest {
        val (controller, loopId) = loopController()
        showPane(controller)
        val undoBefore = controller.store.undoHistoryLabels().size
        val periodBefore = controller.store.document.loopPeriodsMs[loopId]
        onNodeWithTag("ciacola-loop-period-slider-$loopId").performTouchInput { swipeRight(startX = centerX, endX = right - 4f, durationMillis = 400) }
        waitForIdle()
        assertTrue(controller.store.document.loopPeriodsMs[loopId] != periodBefore, "the drag changed the period")
        assertEquals(undoBefore + 1, controller.store.undoHistoryLabels().size, "one undo step: ${controller.store.undoHistoryLabels()}")
        controller.store.undo()
        assertEquals(periodBefore, controller.store.document.loopPeriodsMs[loopId], "one undo restores the period")
    }

    @Test
    fun `the caption names the slide and the repeat in words`() = runComposeUiTest {
        val (controller, loopId) = loopController()
        controller.setLoopIterations(loopId, null)
        showPane(controller)
        val caption = onNodeWithTag("ciacola-animate-loop-header-subtitle").fetchSemanticsNode().config
            .let { cfg -> cfg[androidx.compose.ui.semantics.SemanticsProperties.Text].joinToString { it.text } }
        assertTrue("∞" !in caption && "Repeats forever" in caption, "caption: $caption")
    }

    /** Saves light and dark shots of the pane (default and Count) when `CIACOLA_SHOTS_DIR` is set. */
    @Test
    fun `save loop pane screenshots`() {
        val dir = System.getenv("CIACOLA_SHOTS_DIR")?.let(::File) ?: return
        dir.mkdirs()
        val suffix = System.getenv("CIACOLA_SHOTS_SUFFIX") ?: "after"
        for (dark in listOf(false, true)) for (count in listOf(false, true)) for (width in listOf(360, 320)) runComposeUiTest {
            val (controller, loopId) = loopController()
            if (count) controller.setLoopIterations(loopId, 3)
            showPane(controller, dark, width)
            val image = onRoot().captureToImage().toAwtImage()
            val name = "loop-pane-${if (dark) "dark" else "light"}${if (count) "-count" else ""}${if (width != 360) "-${width}dp" else ""}-$suffix.png"
            ImageIO.write(image, "png", File(dir, name))
        }
    }
}
