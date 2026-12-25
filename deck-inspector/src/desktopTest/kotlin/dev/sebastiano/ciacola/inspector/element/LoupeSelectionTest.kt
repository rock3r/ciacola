package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertTextEquals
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
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.LoupePayload
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.Vec2
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals

/** The Loupe section with several loupes selected: each row shows and edits the loupes it applies to. */
@OptIn(ExperimentalTestApi::class)
class LoupeSelectionTest {

    private fun lens(id: String, mode: String?, change: LoupePayload.() -> LoupePayload = { this }) = NodeSpec(
        id = id,
        loupe = LoupePayload(
            target = "$id-target",
            mode = mode,
            children = listOf(NodeSpec(id = "$id-target", text = TextPayload(value = RichTextValue.Plain("zoom me")))),
        ).change(),
    )

    /** Shows [nodes] with all of them selected, the first one first, on build step [beat]. */
    private fun ComposeUiTest.show(vararg nodes: NodeSpec, beat: Int = 0): DeckDocumentStore {
        val slide = SlideSpec(id = "s1", beats = listOf(BeatSpec(), BeatSpec()), nodes = nodes.toList())
        val store = DeckDocumentStore(DeckDocument(id = "loupes", slides = listOf(slide)), initialLoad = DeckLoadState.Loaded)
        val c = DocumentElementInspectorController(store)
        c.selectLocation("s1", beat)
        c.selectNodes(nodes.map { it.id }.toSet(), primaryId = nodes.first().id)
        c.editAllBuilds = false
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                // Within the test window, so every row can be scrolled into reach.
                Box(Modifier.size(380.dp, 700.dp)) { DocumentElementInspectorUi(controller = c) }
            }
        }
        waitForIdle()
        return store
    }

    private fun DeckDocumentStore.node(id: String) = document.slides.single().nodes.first { it.id == id }

    private fun DeckDocumentStore.loupe(id: String, beat: Int = 0) = JsonMergePatch.resolveNodeAtBeat(node(id), beat).loupe!!

    private fun ComposeUiTest.assertMixedNumber(field: String) {
        onNodeWithTag("ciacola-scrub-placeholder-ciacola-loupe-$field", useUnmergedTree = true).assertTextEquals("Mixed")
    }

    private fun ComposeUiTest.type(field: String, value: String) {
        val input = onNodeWithTag("ciacola-scrub-input-ciacola-loupe-$field", useUnmergedTree = true)
        input.performScrollTo()
        input.performClick()
        input.performTextReplacement(value)
        input.performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
    }

    private fun ComposeUiTest.pickLoupe(field: String, item: String) {
        onNodeWithTag("ciacola-loupe-$field", useUnmergedTree = true).performScrollTo()
        pick("ciacola-loupe-$field", item)
    }

    private fun ComposeUiTest.assertRow(tag: String, shown: Boolean) {
        val row = onNodeWithTag(tag, useUnmergedTree = true)
        if (shown) row.assertExists() else row.assertDoesNotExist()
    }

    private val flat = lens("flat", "glass") {
        copy(
            shape = "roundedRect", cornerRadius = 10.0, aspectRatio = 1.0, lift = 0.2, maxZoom = 4.0, zoom = 1.5, baseSize = 200.0, size = 220.0,
            thickness = 0.4, ior = 1.2, dispersion = 1.0, anchor = Vec2(100.0, 200.0), bitmapSampling = "nearest",
        )
    }

    private val lifted = lens("lifted", "glass") {
        copy(
            shape = "roundedRect", cornerRadius = 30.0, aspectRatio = 2.0, lift = 0.8, maxZoom = 6.0, zoom = 3.0, baseSize = 300.0, size = 420.0,
            thickness = 0.9, ior = 1.8, dispersion = 4.0, anchor = Vec2(500.0, 600.0),
        )
    }

    @Test
    fun differentGlassLoupesShowEveryNumberAsMixed() = runComposeUiTest {
        show(flat, lifted)
        val fields = listOf(
            "cornerRadius", "aspectRatio", "lift", "maxZoom", "zoom", "baseSize", "size", "thickness", "ior", "dispersion", "anchorX", "anchorY",
        )
        for (field in fields) assertMixedNumber(field)
        // One curve cannot show two lifts.
        assertRow("ciacola-loupe-lift-preview", shown = false)
    }

    @Test
    fun differentBitmapsShowMixedAndAPickReachesBoth() = runComposeUiTest {
        val store = show(flat, lifted)
        assertPickerShows("ciacola-loupe-bitmapSampling", "Mixed")
        pickLoupe("bitmapSampling", "Nearest")
        assertEquals(listOf("nearest", "nearest"), listOf("flat", "lifted").map { store.loupe(it).bitmapSampling })
        runOnIdle { store.undo() }
        assertEquals(listOf("nearest", null), listOf("flat", "lifted").map { store.loupe(it).bitmapSampling }, "one undo step")
    }

    @Test
    fun differentModesShowMixedAndAPickReachesBoth() = runComposeUiTest {
        val store = show(lens("callout", null), lens("glass", "glass"))
        assertPickerShows("ciacola-loupe-mode", "Mixed")
        pickLoupe("mode", "Glass")
        assertEquals(listOf("glass", "glass"), listOf("callout", "glass").map { store.loupe(it).mode })
        assertRow("ciacola-loupe-diameter", shown = false)
    }

    @Test
    fun differentDiametersShowMixed() = runComposeUiTest {
        show(lens("a", "callout") { copy(diameter = 100.0) }, lens("b", "callout") { copy(diameter = 200.0) })
        assertMixedNumber("diameter")
    }

    @Test
    fun aLensWithoutItsOwnSizeShowsTheOneItDraws() {
        runComposeUiTest {
            show(lens("callout", "callout"))
            onNodeWithTag("ciacola-scrub-input-ciacola-loupe-diameter", useUnmergedTree = true).assertTextEquals("520")
        }
        runComposeUiTest {
            show(lens("glass", "glass") { copy(shape = "roundedRect") })
            onNodeWithTag("ciacola-scrub-input-ciacola-loupe-cornerRadius", useUnmergedTree = true).assertTextEquals("56")
        }
    }

    @Test
    fun theLiftChangesOnlyTheGlass() {
        val callout = lens("callout", "callout")
        val glass = lens("glass", "glass") { copy(lift = 0.2) }
        for (order in listOf(listOf(callout, glass), listOf(glass, callout))) runComposeUiTest {
            val store = show(*order.toTypedArray())
            // The callout has no lift to compare, so the row shows the one of the glass.
            onNodeWithTag("ciacola-scrub-input-ciacola-loupe-lift", useUnmergedTree = true).assertTextEquals("0.2")
            type("lift", "0.6")
            assertEquals(0.6, store.loupe("glass").lift)
            assertEquals(callout, store.node("callout"))
        }
    }

    @Test
    fun aGlassWithoutALiftShowsNoLiftAndStartsFromItsOwnZoom() = runComposeUiTest {
        val store = show(lens("glass", "glass"))
        onNodeWithTag("ciacola-scrub-placeholder-ciacola-loupe-lift", useUnmergedTree = true).assertTextEquals("Not set")
        assertEquals(2.0, store.loupe("glass").resolvedZoom)

        val input = onNodeWithTag("ciacola-scrub-input-ciacola-loupe-lift", useUnmergedTree = true)
        input.performScrollTo()
        input.performClick()
        input.performKeyInput { pressKey(Key.DirectionUp) }
        waitForIdle()
        assertEquals(2.0, store.loupe("glass").resolvedZoom, 0.05, "one step up from the zoom of the lens")
    }

    @Test
    fun aGlassWithALiftAndOneWithoutShowAMixedLift() = runComposeUiTest {
        show(lens("set", "glass") { copy(lift = 0.0) }, lens("unset", "glass") { copy(zoom = 1.0) })
        assertMixedNumber("lift")
    }

    @Test
    fun theDiameterChangesOnlyTheCallout() {
        val callout = lens("callout", "callout") { copy(diameter = 100.0) }
        val glass = lens("glass", "glass")
        for (order in listOf(listOf(callout, glass), listOf(glass, callout))) runComposeUiTest {
            val store = show(*order.toTypedArray())
            onNodeWithTag("ciacola-scrub-input-ciacola-loupe-diameter", useUnmergedTree = true).assertTextEquals("100")
            type("diameter", "240")
            assertEquals(240.0, store.loupe("callout").diameter)
            assertEquals(glass, store.node("glass"))
        }
    }

    @Test
    fun theShapeAndTheAnchorChangeOnlyTheGlass() = runComposeUiTest {
        val callout = lens("callout", "callout")
        val store = show(lens("glass", "glass"), callout)
        pickLoupe("shape", "Rounded Rect")
        type("anchorX", "500")
        assertEquals("roundedRect", store.loupe("glass").shape)
        assertEquals(500.0, store.loupe("glass").anchor?.x)
        assertEquals(callout, store.node("callout"))
    }

    @Test
    fun theCornersChangeOnlyTheRoundedRectangles() = runComposeUiTest {
        val circle = lens("circle", "glass")
        val store = show(circle, lens("rect", "glass") { copy(shape = "roundedRect", cornerRadius = 10.0) })
        assertPickerShows("ciacola-loupe-shape", "Mixed")
        type("cornerRadius", "40")
        assertEquals(40.0, store.loupe("rect").cornerRadius)
        assertEquals(circle, store.node("circle"))
    }

    @Test
    fun aResetLeavesTheLoupesTheRowDoesNotApplyTo() = runComposeUiTest {
        // A callout keeps the glass settings it had, unused, until it is a glass again.
        val callout = lens("callout", "callout") { copy(lift = 0.5) }
        val store = show(lens("glass", "glass") { copy(lift = 0.2) }, callout)
        press(onNodeWithTag("ciacola-loupe-lift-modified-dot", useUnmergedTree = true))
        assertEquals(null, store.loupe("glass").lift)
        assertEquals(callout, store.node("callout"))
    }

    @Test
    fun theModeOnTheShownBuildDecidesTheRows() = runComposeUiTest {
        val change = Build.Change(beat = 1, set = JsonMergePatch.nestedPatch(listOf("loupe", "mode"), JsonPrimitive("glass")))
        val callout = lens("callout", "callout")
        val store = show(callout, lens("becomesGlass", "callout").copy(builds = listOf(change)), beat = 1)
        type("lift", "0.6")
        assertEquals(0.6, store.loupe("becomesGlass", beat = 1).lift)
        assertEquals(null, store.loupe("becomesGlass", beat = 0).lift)
        assertEquals(callout, store.node("callout"))
    }

    @Test
    fun centreOnTargetShowsWhenAnyGlassHasAnAnchor() = runComposeUiTest {
        val free = lens("free", "glass")
        val store = show(free, lens("anchored", "glass") { copy(anchor = Vec2(100.0, 200.0)) })
        press(onNodeWithTag("ciacola-loupe-anchor-target", useUnmergedTree = true))
        assertEquals(null, store.loupe("anchored").anchor)
        assertEquals(free, store.node("free"))
        assertRow("ciacola-loupe-anchor-target", shown = false)
    }

    @Test
    fun followLiftShowsWhenAnyGlassIsPinned() = runComposeUiTest {
        val following = lens("following", "glass") { copy(lift = 0.5) }
        // Without a lift the zoom is this loupe's own: there is nothing to follow, so it stays.
        val fixed = lens("fixed", "glass") { copy(zoom = 3.0) }
        val store = show(following, fixed, lens("pinned", "glass") { copy(lift = 0.5, zoom = 3.0) })
        press(onNodeWithTag("ciacola-loupe-zoom-follow-lift", useUnmergedTree = true))
        assertEquals(null, store.loupe("pinned").zoom)
        assertEquals(following, store.node("following"))
        assertEquals(fixed, store.node("fixed"))
        assertRow("ciacola-loupe-zoom-follow-lift", shown = false)
    }
}
