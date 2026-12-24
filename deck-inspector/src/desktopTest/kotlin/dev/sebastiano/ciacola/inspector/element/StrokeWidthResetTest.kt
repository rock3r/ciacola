package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.rightClick
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.ConnectorPayload
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.StrokeSpec
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Reset (a right-click) on a stroke's width resets the width alone: the stroke keeps its colour, cap and dash. */
@OptIn(ExperimentalTestApi::class)
class StrokeWidthResetTest {

    private val red = StrokeSpec(color = "#FF0000", width = 6.0, dash = listOf(8.0, 4.0), cap = "butt")
    private val blue = StrokeSpec(color = "#0000FF", width = 9.0)

    private fun shape(id: String, y: Double, stroke: StrokeSpec?, builds: List<Build> = emptyList()) = NodeSpec(
        id = id,
        frame = FrameSpec(x = 100.0, y = y, w = 200.0, h = 100.0),
        shape = ShapePayload(geometry = ShapeGeometry.Rect, stroke = stroke),
        builds = builds,
    )

    private fun setup(vararg nodes: NodeSpec): Pair<DeckDocumentStore, DocumentElementInspectorController> {
        val slide = SlideSpec(id = "s1", beats = listOf(BeatSpec(), BeatSpec()), nodes = nodes.toList())
        val store = DeckDocumentStore(DeckDocument(id = "strokes", slides = listOf(slide)), initialLoad = DeckLoadState.Loaded)
        return store to DocumentElementInspectorController(store)
    }

    private fun DeckDocumentStore.at(id: String, beat: Int = 0) =
        JsonMergePatch.resolveNodeAtBeat(document.slides.single().nodes.first { it.id == id }, beat)

    private fun ComposeUiTest.rightClickField(c: DocumentElementInspectorController, tag: String) {
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(380.dp, 2000.dp)) { DocumentElementInspectorUi(controller = c, onCopyText = { true }) }
            }
        }
        waitForIdle()
        onNodeWithTag("ciacola-scrub-input-$tag", useUnmergedTree = true).performScrollTo().performMouseInput { rightClick() }
        waitForIdle()
    }

    @Test
    fun resettingTheWidthKeepsTheStrokeOfEachShape() = runComposeUiTest {
        val (store, c) = setup(shape("a", 100.0, red), shape("b", 300.0, blue), shape("plain", 500.0, null))
        c.selectLocation("s1", 0)
        c.selectNodes(setOf("a", "b", "plain"), primaryId = "a")
        rightClickField(c, "ciacola-doc-shape-stroke-width")
        assertEquals(red.copy(width = 1.0), store.at("a").shape?.stroke, "only the width is reset")
        assertEquals(blue.copy(width = 1.0), store.at("b").shape?.stroke)
        assertEquals(null, store.at("plain").shape?.stroke, "a shape without a stroke gets none")
        runOnIdle { store.undo() }
        assertEquals(red, store.at("a").shape?.stroke, "one undo step")
        assertEquals(blue, store.at("b").shape?.stroke)
    }

    @Test
    fun resettingTheWidthOnAllBuildsKeepsTheColourOfEachBuild() = runComposeUiTest {
        val toBlue = Build.Change(
            beat = 1,
            set = buildJsonObject {
                put("shape", buildJsonObject { put("stroke", buildJsonObject { put("color", "#0000FF"); put("width", 9.0) }) })
            },
        )
        val (store, c) = setup(shape("a", 100.0, red, listOf(toBlue)))
        c.selectLocation("s1", 1)
        c.selectNode("a")
        c.editAllBuilds = true
        rightClickField(c, "ciacola-doc-shape-stroke-width")
        assertEquals(red.copy(width = 1.0), store.at("a", 0).shape?.stroke)
        assertEquals(red.copy(color = "#0000FF", width = 1.0), store.at("a", 1).shape?.stroke)
    }

    @Test
    fun resettingAConnectorWidthSkipsTheConnectorsWithoutAStroke() = runComposeUiTest {
        val (store, c) = setup(
            shape("a", 100.0, null),
            shape("b", 500.0, null),
            NodeSpec(id = "styled", connector = ConnectorPayload(from = "a", to = "b", stroke = red)),
            NodeSpec(id = "default", connector = ConnectorPayload(from = "b", to = "a")),
        )
        c.selectLocation("s1", 0)
        c.selectNodes(setOf("styled", "default"), primaryId = "styled")
        rightClickField(c, "ciacola-doc-connector-width")
        assertEquals(red.copy(width = 1.0), store.at("styled").connector?.stroke)
        assertEquals(null, store.at("default").connector?.stroke, "it keeps the default line")
    }

    @Test
    fun resettingTheWidthReachesBothOfTwoChangesOnOneBuild() {
        fun change(color: String) = Build.Change(
            beat = 1,
            set = buildJsonObject {
                put("shape", buildJsonObject { put("stroke", buildJsonObject { put("color", color); put("width", 9.0) }) })
            },
        )
        // Without a stroke at the start, the width can't be removed from all builds at once.
        val (store, c) = setup(shape("a", 100.0, null, listOf(change("#0000FF"), change("#00FF00"))))
        c.selectLocation("s1", 1)
        c.selectNode("a")
        c.editAllBuilds = true
        c.resetStrokeWidths("Reset", "shape") { it.shape?.stroke }
        val node = store.document.slides.single().nodes.single()
        val strokes = node.builds.indices.map { JsonMergePatch.resolveNodeAfterBuild(node, it).shape?.stroke }
        assertEquals(listOf(StrokeSpec("#0000FF", 1.0), StrokeSpec("#00FF00", 1.0)), strokes)
        assertEquals(null, store.at("a").shape?.stroke)
    }

    /** The stroke is not in the shape itself: a change on the first step sets it. */
    private fun strokeFromAChangeOnTheFirstStep(
        geometry: ShapeGeometry = ShapeGeometry.Rect,
    ): Pair<DeckDocumentStore, DocumentElementInspectorController> {
        val first = Build.Change(
            beat = 0,
            set = buildJsonObject {
                put("shape", buildJsonObject { put("stroke", buildJsonObject { put("color", "#0000FF"); put("width", 9.0) }) })
            },
        )
        val node = shape("a", 100.0, null, listOf(first)).copy(shape = ShapePayload(geometry = geometry))
        return setup(node).also { (_, c) ->
            c.selectLocation("s1", 0)
            c.selectNode("a")
        }
    }

    @Test
    fun resettingTheWidthWorksWhenAChangeOnTheFirstStepSetsTheStroke() {
        for (allBuilds in listOf(false, true)) {
            val (store, c) = strokeFromAChangeOnTheFirstStep()
            c.editAllBuilds = allBuilds
            c.resetStrokeWidths("Reset", "shape") { it.shape?.stroke }
            assertEquals(listOf(StrokeSpec("#0000FF"), StrokeSpec("#0000FF")), listOf(0, 1).map { store.at("a", it).shape?.stroke }, "all builds $allBuilds")
        }
    }

    @Test
    fun theCapCanBeSetWhenAChangeOnTheFirstStepSetsTheStroke() {
        val (store, c) = strokeFromAChangeOnTheFirstStep(ShapeGeometry.Line) // Only a line or a path has a Cap row.
        c.setShapeStrokeCap("butt")
        assertEquals(StrokeSpec("#0000FF", 9.0, cap = "butt"), store.at("a").shape?.stroke)
    }
}
