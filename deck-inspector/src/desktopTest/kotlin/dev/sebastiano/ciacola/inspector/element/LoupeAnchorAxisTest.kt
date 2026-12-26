package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.LoupePayload
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.ScaleValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.Vec2
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Anchor X and Anchor Y of the Loupe section change one axis: each loupe keeps the other on each build. */
@OptIn(ExperimentalTestApi::class)
class LoupeAnchorAxisTest {

    private fun lens(id: String, anchor: Vec2?, builds: List<Build> = emptyList()) = NodeSpec(
        id = id,
        loupe = LoupePayload(
            target = "$id-target",
            mode = "glass",
            anchor = anchor,
            children = listOf(
                NodeSpec(
                    id = "$id-target",
                    frame = FrameSpec(x = 300.0, y = 200.0, w = 200.0, h = 200.0),
                    text = TextPayload(value = RichTextValue.Plain("zoom me")),
                ),
            ),
        ),
        builds = builds,
    )

    private fun anchorOnBuild1(x: Double, y: Double) = Build.Change(
        beat = 1,
        set = buildJsonObject {
            put("loupe", buildJsonObject { put("anchor", buildJsonObject { put("x", x); put("y", y) }) })
        },
    )

    private fun setup(vararg nodes: NodeSpec): Pair<DeckDocumentStore, DocumentElementInspectorController> {
        val slide = SlideSpec(id = "s1", beats = listOf(BeatSpec(), BeatSpec()), nodes = nodes.toList())
        val store = DeckDocumentStore(DeckDocument(id = "anchors", slides = listOf(slide)), initialLoad = DeckLoadState.Loaded)
        return store to DocumentElementInspectorController(store)
    }

    private fun DeckDocumentStore.anchor(id: String, beat: Int = 0) =
        JsonMergePatch.resolveNodeAtBeat(document.slides.single().nodes.first { it.id == id }, beat).loupe?.anchor

    private fun ComposeUiTest.type(c: DocumentElementInspectorController, tag: String, text: String) {
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(380.dp, 3000.dp)) { DocumentElementInspectorUi(controller = c, onCopyText = { true }) }
            }
        }
        waitForIdle()
        val field = onNodeWithTag("ciacola-scrub-input-$tag", useUnmergedTree = true)
        field.performScrollTo()
        field.performClick()
        field.performTextReplacement(text)
        field.performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
    }

    @Test
    fun anchorXKeepsTheAnchorYOfEachSelectedLoupe() = runComposeUiTest {
        val (store, c) = setup(lens("a", Vec2(100.0, 200.0)), lens("b", Vec2(300.0, 400.0)))
        c.selectLocation("s1", 0)
        c.selectNodes(setOf("a", "b"), primaryId = "a")
        type(c, "ciacola-loupe-anchorX", "500")
        assertEquals(Vec2(500.0, 200.0), store.anchor("a"))
        assertEquals(Vec2(500.0, 400.0), store.anchor("b"), "the other loupe keeps its own Y")
        runOnIdle { store.undo() }
        assertEquals(Vec2(300.0, 400.0), store.anchor("b"), "one undo step")
        assertEquals(Vec2(100.0, 200.0), store.anchor("a"))
    }

    @Test
    fun anchorXOnAllBuildsKeepsTheAnchorYOfEachBuild() = runComposeUiTest {
        val (store, c) = setup(lens("a", Vec2(100.0, 200.0), listOf(anchorOnBuild1(100.0, 600.0))))
        c.selectLocation("s1", 1)
        c.selectNode("a")
        c.editAllBuilds = true
        type(c, "ciacola-loupe-anchorX", "500")
        assertEquals(Vec2(500.0, 200.0), store.anchor("a", 0), "the lens still moves down on build 1")
        assertEquals(Vec2(500.0, 600.0), store.anchor("a", 1))
    }

    @Test
    fun aLoupeWithoutAnAnchorKeepsTheCentreOfItsTargetOnTheOtherAxis() {
        val (store, c) = setup(lens("a", Vec2(100.0, 200.0)), lens("b", null))
        c.selectLocation("s1", 0)
        c.selectNodes(setOf("a", "b"), primaryId = "a")
        c.setLoupeAnchorAxis(horizontal = false, 700.0)
        assertEquals(Vec2(100.0, 700.0), store.anchor("a"))
        assertEquals(Vec2(400.0, 700.0), store.anchor("b"))
    }

    @Test
    fun aLoupeWithoutAnAnchorShowsAndKeepsThePlaceWhereItsTargetDraws() {
        fun NodeSpec.withTarget(change: (NodeSpec) -> NodeSpec) = copy(loupe = loupe?.copy(children = loupe!!.children.map(change)))
        val wide = FrameSpec(x = 0.0, y = 0.0, w = 1920.0, h = 1080.0)
        // The target is centred at (400, 300) in its frame.
        val cases = listOf(
            "own offset" to lens("a", null).withTarget { it.copy(offset = Vec2(100.0, 50.0)) } to Vec2(500.0, 350.0),
            "scale of the loupe" to lens("a", null).copy(frame = wide, scale = ScaleValue.Uniform(0.5)) to Vec2(680.0, 420.0),
        )
        for ((case, drawn) in cases) {
            val (name, node) = case
            val (store, c) = setup(node)
            c.selectLocation("s1", 0)
            c.selectNode("a")
            assertEquals(drawn.x to drawn.y, c.displayedLoupeAnchor(node.loupe!!), name)
            c.setLoupeAnchorAxis(horizontal = false, 700.0)
            assertEquals(drawn.copy(y = 700.0), store.anchor("a"), name)
        }
    }

    @Test
    fun twoChangesOnOneBuildBothGetTheNewAnchorX() {
        val (store, c) = setup(lens("a", Vec2(100.0, 200.0), listOf(anchorOnBuild1(100.0, 400.0), anchorOnBuild1(100.0, 600.0))))
        c.selectLocation("s1", 1)
        c.selectNode("a")
        c.editAllBuilds = true
        c.setLoupeAnchorAxis(horizontal = true, 500.0)
        val node = store.document.slides.single().nodes.single()
        assertEquals(Vec2(500.0, 200.0), store.anchor("a", 0))
        assertEquals(listOf(400.0, 600.0).map { Vec2(500.0, it) }, node.builds.indices.map { JsonMergePatch.resolveNodeAfterBuild(node, it).loupe?.anchor })
    }
}
