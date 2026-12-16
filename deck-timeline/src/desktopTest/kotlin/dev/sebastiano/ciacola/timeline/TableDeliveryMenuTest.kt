package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDecodeResult
import dev.sebastiano.ciacola.document.DeckDocumentCodec
import dev.sebastiano.ciacola.document.DeliveryBy
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

/**
 * The Animate pane's Deliver by menu for the table on the charts sample deck (#166): it lists the
 * table units, and picking one writes `by` into the build.
 */
@OptIn(ExperimentalTestApi::class)
class TableDeliveryMenuTest {

    private fun fixture() = listOf(File("docs/decks/charts.deck.json"), File("../docs/decks/charts.deck.json")).first { it.isFile }

    @Test
    fun `the deliver by menu lists row, column and cell for a table and writes the pick`() = runComposeUiTest {
        val document = assertIs<DeckDecodeResult.Success>(DeckDocumentCodec.decode(fixture().readText())).document
        val controller = TimelineFixtures.controller(document)
        controller.updatePresentedLocation("table", sceneIndex = document.slides.indexOfFirst { it.id == "table" }, beatIndex = 1)
        val track = controller.snapshot.trackRefsByTrackId.values
            .filterIsInstance<DocumentTimelineTrackRef.SlideBuildTrack>()
            .single { it.slideId == "table" && it.nodeId == "times" }
        controller.selectTrack(track.trackId)
        // Narrow enough that Deliver by is a dropdown menu rather than segments.
        setContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(300.dp, 1200.dp)) { DocumentTimelineMotionInspector(controller = controller) }
            }
        }
        waitForIdle()
        fun build() = controller.store.document.slides.first { it.id == "table" }.nodes.first { it.id == "times" }.builds.single()

        onNodeWithTag("ciacola-track-by-menu", useUnmergedTree = true).performClick()
        waitForIdle()
        for (unit in listOf("whole", "row", "column", "cell")) {
            onNodeWithTag("ciacola-track-by-$unit", useUnmergedTree = true).assertIsDisplayed()
        }
        // Chart and text units do not split a table.
        for (unit in listOf("series", "set", "paragraph", "word", "child")) {
            onNodeWithTag("ciacola-track-by-$unit", useUnmergedTree = true).assertDoesNotExist()
        }
        onNodeWithTag("ciacola-track-by-column", useUnmergedTree = true).performClick()
        waitForIdle()
        assertEquals(DeliveryBy.Column, assertIs<Build.Enter>(build()).by)
    }
}
