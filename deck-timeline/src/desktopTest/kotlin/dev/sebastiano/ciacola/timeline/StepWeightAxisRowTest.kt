package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.core.fonts.FontAxisCatalog
import dev.sebastiano.ciacola.core.fonts.VariationAxisRange
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.RichTextFormatEdits
import dev.sebastiano.ciacola.document.TextFormat
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/**
 * Bold on a Build Step writes a weight and no `wght` axis. The Weight row of that step's change shows
 * the weight that the stage draws, and its Reset and its slider leave no second value behind.
 */
@OptIn(ExperimentalTestApi::class)
class StepWeightAxisRowTest {

    /** The fixture deck with a change on step 1 of the text, and Bold applied to the whole text there. */
    private fun boldOnStepOne(): DeckDocument {
        val deck = TimelineFixtures.deck()
        val change = Build.Change(beat = 1, set = buildJsonObject { put("opacity", 0.5) }, durationMs = 400)
        val withChange = deck.copy(
            slides = deck.slides.map { slide ->
                slide.copy(nodes = slide.nodes.map { if (it.id == NODE) it.copy(builds = listOf(change)) else it })
            },
        )
        val text = withChange.slides.first().nodes.first { it.id == NODE }.text!!.value.plainText
        return RichTextFormatEdits.formatTextNode(withChange, SLIDE, NODE, beat = 1, start = 0, end = text.length, TextFormat.Bold(true))
    }

    private fun DocumentTimelineController.set(): JsonObject =
        (store.document.slides.first().nodes.first { it.id == NODE }.builds.single() as Build.Change).set

    private fun DocumentTimelineController.text(): JsonObject? = set()["text"] as? JsonObject

    private fun ComposeUiTest.showBoldStep(): DocumentTimelineController {
        val controller = TimelineFixtures.controller(boldOnStepOne())
        assertEquals(JsonPrimitive(700), controller.text()?.get("weight"), "precondition: Bold writes a weight")
        assertFalse("axes" in controller.text().orEmpty(), "precondition: and no axis")
        controller.fontAxisCatalog = FontAxisCatalog { _, _ -> listOf(VariationAxisRange("wght", 100f, 400f, 900f)) }
        controller.updatePresentedLocation(SLIDE, sceneIndex = 0, beatIndex = 1)
        val track = controller.snapshot.trackRefsByTrackId.values
            .filterIsInstance<DocumentTimelineTrackRef.SlideBuildTrack>()
            .single { it.slideId == SLIDE && it.nodeId == NODE }
        controller.selectTrack(track.trackId)
        setKeymapContent {
            LaunchedEffect(controller) { controller.keepSnapshotInSync() }
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(420.dp, 1200.dp)) { DocumentTimelineMotionInspector(controller = controller) }
            }
        }
        waitForIdle()
        return controller
    }

    private fun ComposeUiTest.row(part: String) = onNodeWithTag("ciacola-track-axis-wght-$part", useUnmergedTree = true)

    @Test
    fun `the row shows the weight of the step as a value of its own`() = runComposeUiTest {
        showBoldStep()

        row("value").performScrollTo().assertTextEquals("700")
        row("modified-dot").assertIsDisplayed()
        row("reset").assertIsDisplayed()
    }

    @Test
    fun `Reset takes the weight away in one undo step`() = runComposeUiTest {
        val controller = showBoldStep()
        val bold = controller.set()
        val undoSteps = controller.store.undoHistoryLabels().size

        row("reset").performScrollTo().performClick()
        waitForIdle()

        assertEquals(setOf("opacity"), controller.set().keys, "only the other change is left")
        row("value").assertTextEquals("400")
        row("reset").assertDoesNotExist()
        assertEquals(undoSteps + 1, controller.store.undoHistoryLabels().size)

        runOnIdle { controller.store.undo() }
        waitForIdle()
        assertEquals(bold, controller.set(), "one undo brings the weight back")
        row("value").assertTextEquals("700")
    }

    @Test
    fun `the slider replaces the weight in one undo step`() = runComposeUiTest {
        val controller = showBoldStep()
        val bold = controller.set()
        val undoSteps = controller.store.undoHistoryLabels().size

        row("slider").performScrollTo()
            .performTouchInput { swipeRight(startX = centerX, endX = right - 4f, durationMillis = 400) }
        waitForIdle()

        val text = assertNotNull(controller.text())
        val dragged = assertNotNull(text["axes"] as? JsonObject).getValue("wght").jsonPrimitive.double
        assertTrue(dragged != 700.0, "the drag changed the weight")
        assertFalse("weight" in text, "no second weight stays: $text")
        row("value").assertTextEquals(dragged.roundToInt().toString())
        assertEquals(undoSteps + 1, controller.store.undoHistoryLabels().size)

        runOnIdle { controller.store.undo() }
        waitForIdle()
        assertEquals(bold, controller.set(), "one undo brings the weight back")
    }

    private companion object {
        const val SLIDE = "s001"
        const val NODE = "s1:prose"
    }
}
