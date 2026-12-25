package dev.sebastiano.ciacola.inspector.element

import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.LoupeGlass
import dev.sebastiano.ciacola.document.LoupePayload
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.Vec2
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonPrimitive

/** The loupe inspector writes glass fields per beat and hands zoom/size back to lift without a jump. */
class LoupeInspectorTest {

    private fun controller(
        loupe: LoupePayload,
        targetFrame: FrameSpec? = null,
    ): Pair<DeckDocumentStore, DocumentElementInspectorController> {
        val doc = DeckDocument(
            id = "glass",
            slides = listOf(
                SlideSpec(
                    id = "s1",
                    beats = listOf(BeatSpec(), BeatSpec()),
                    nodes = listOf(
                        NodeSpec(
                            id = "lens",
                            loupe = loupe.copy(
                                children = listOf(NodeSpec(id = "target", frame = targetFrame, text = TextPayload(value = RichTextValue.Plain("zoom me")))),
                            ),
                        ),
                    ),
                ),
            ),
        )
        val store = DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded)
        val c = DocumentElementInspectorController(store)
        c.selectLocation("s1", 0)
        c.selectNode("lens")
        return store to c
    }

    private fun lens(store: DeckDocumentStore) = store.document.slides.first().nodes.first()

    @Test
    fun `glass fields edit the base on beat 0 and a change build on later beats`() {
        val (store, c) = controller(LoupePayload(target = "target", mode = "glass", maxZoom = 4.0))
        assertTrue(c.setLoupeField("lift", JsonPrimitive(0.25)))
        assertEquals(0.25, lens(store).loupe?.lift)

        c.selectLocation("s1", 1)
        c.selectNode("lens")
        c.editAllBuilds = false // This build, chosen explicitly.
        assertTrue(c.setLoupeField("lift", JsonPrimitive(1.0)))
        assertEquals(0.25, lens(store).loupe?.lift, "beat 1 must not rewrite the base")
        val change = lens(store).builds.filterIsInstance<Build.Change>().single { it.beat == 1 }
        assertTrue("loupe" in change.set)
        val atBeat1 = JsonMergePatch.resolveNodeAtBeat(lens(store), 1).loupe!!
        assertEquals(1.0, atBeat1.lift)
        assertEquals(4.0, atBeat1.resolvedZoom, 1e-9)
    }

    @Test
    fun `pinning zoom overrides lift and follow lift hands it back`() {
        val (store, c) = controller(LoupePayload(target = "target", mode = "glass", maxZoom = 4.0, lift = 1.0))
        assertFalse(lens(store).loupe!!.overridesLift("zoom"))
        c.setLoupeField("zoom", JsonPrimitive(2.0))
        assertTrue(lens(store).loupe!!.overridesLift("zoom"))
        assertEquals(2.0, lens(store).loupe!!.resolvedZoom, 1e-9)
        c.setLoupeField("zoom", null)
        assertNull(lens(store).loupe!!.zoom)
        assertEquals(4.0, lens(store).loupe!!.resolvedZoom, 1e-9)
    }

    @Test
    fun `anchor edits and reset to the target centre`() {
        val (store, c) = controller(LoupePayload(target = "target", mode = "glass"))
        c.moveLoupeAnchor(from = Vec2(960.0, 540.0), to = Vec2(400.0, 300.0))
        assertEquals(400.0, lens(store).loupe?.anchor?.x)
        assertEquals(300.0, lens(store).loupe?.anchor?.y)
        c.setLoupeField("anchor", null)
        assertNull(lens(store).loupe?.anchor)
    }

    @Test
    fun `an unset anchor shows the target centre and editing one axis keeps the other`() {
        val (store, c) = controller(
            LoupePayload(target = "target", mode = "glass"),
            targetFrame = FrameSpec(x = 300.0, y = 200.0, w = 200.0, h = 200.0),
        )
        val (x, y) = c.displayedLoupeAnchor(lens(store).loupe!!)
        assertEquals(400.0, x, 1e-6)
        assertEquals(300.0, y, 1e-6)
        // What the Anchor X field writes: the new X with the displayed Y.
        c.setLoupeAnchorAxis(horizontal = true, 520.0)
        assertEquals(520.0, lens(store).loupe?.anchor?.x)
        assertEquals(300.0, lens(store).loupe?.anchor?.y)
        assertEquals(520.0 to 300.0, c.displayedLoupeAnchor(lens(store).loupe!!))
    }

    @Test
    fun `the lift of a zoom gives that zoom back`() {
        for (max in listOf(2.0, 4.0, 8.0)) for (zoom in listOf(1.0, 1.5, 2.0)) {
            assertEquals(zoom, LoupeGlass.zoomForLift(LoupeGlass.liftForZoom(zoom, max), max), 1e-9, "$zoom of $max")
        }
        assertEquals(1.0, LoupeGlass.liftForZoom(10.0, 8.0), "above the ceiling")
        assertEquals(0.0, LoupeGlass.liftForZoom(0.5, 8.0), "below the slide's own size")
        assertEquals(0.0, LoupeGlass.liftForZoom(2.0, 1.0), "no room to zoom")
    }

    @Test
    fun `lift curves run from rest to the ceiling`() {
        val curves = loupeLiftCurves(maxZoom = 4.0, baseSize = 300.0, samples = 10)
        assertEquals(0f, curves.zoom.first().y)
        assertEquals(1f, curves.zoom.last().y, 1e-5f)
        assertEquals(1f, curves.size.last().y, 1e-5f)
        assertTrue(curves.zoom.zipWithNext().all { (a, b) -> b.y >= a.y })
        // Thin-lens zoom accelerates towards the top; size grows linearly.
        assertTrue(curves.zoom[5].y < 0.5f, "zoom at half lift ${curves.zoom[5].y}")
        assertEquals(0.5f, curves.size[5].y, 1e-5f)
        assertEquals(LoupeGlass.zoomForLift(0.5, 4.0), 1.0 / (1.0 - 0.5 * 0.75), 1e-9)
    }
}
