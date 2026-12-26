package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.rightClick
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import dev.bnorm.storyboard.easel.Easel
import dev.bnorm.storyboard.easel.SceneMode
import dev.bnorm.storyboard.easel.rememberAnimatic
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.CodePayload
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.PaddingSpec
import dev.sebastiano.ciacola.document.RenderSession
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlidePaletteSpec
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.StageSize
import dev.sebastiano.ciacola.document.StrokeSpec
import dev.sebastiano.ciacola.document.SurfaceSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.ZoomNavigation
import dev.sebastiano.ciacola.document.render.rememberDocumentStoryboard
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import javax.swing.SwingUtilities
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject

/** An edit of one surface value of code that draws the default card keeps the rest of that card. */
@OptIn(ExperimentalTestApi::class, ExperimentalComposeUiApi::class)
class CodeCardEditTest {

    private val card = SurfaceSpec(
        fill = Fill.Solid("codeBackground"),
        stroke = StrokeSpec(color = "border", width = 2.0),
        cornerRadius = 40.0,
        padding = PaddingSpec(72.0),
    )

    private val radius = "ciacola-doc-surface-radius"
    private val padding = "ciacola-doc-surface-padding"

    private fun frame(y: Double) = FrameSpec(x = 100.0, y = y, w = 400.0, h = 200.0)

    private fun code(surface: SurfaceSpec? = null, vararg builds: Build) =
        NodeSpec(id = "code", frame = frame(100.0), code = CodePayload(value = "val x = 1", surface = surface), builds = builds.toList())

    private val text = NodeSpec(id = "text", frame = frame(400.0), text = TextPayload(value = RichTextValue.Plain("words")))

    private fun change(surface: String) =
        Build.Change(beat = 1, set = Json.parseToJsonElement("""{"code":{"surface":$surface}}""").jsonObject)

    private class Shown(val store: DeckDocumentStore, val controller: DocumentElementInspectorController) {
        val before: DeckDocument = store.document

        fun node(id: String = "code") = store.document.slides.first().nodes.first { it.id == id }

        fun surface(beat: Int, id: String = "code") = surfaceOf(JsonMergePatch.resolveNodeAtBeat(node(id), beat))
    }

    /** Shows build [beat] of a slide of three builds, with every one of [nodes] selected. */
    private fun ComposeUiTest.show(
        vararg nodes: NodeSpec,
        beat: Int = 0,
        allBuilds: Boolean = false,
        deck: DeckDocument = DeckDocument(id = "code-card", slides = listOf(SlideSpec(id = "s1"))),
    ): Shown {
        val slide = deck.slides.first().copy(beats = List(3) { BeatSpec() }, nodes = nodes.toList())
        val store = DeckDocumentStore(deck.copy(slides = listOf(slide) + deck.slides.drop(1)), initialLoad = DeckLoadState.Loaded)
        val c = DocumentElementInspectorController(store)
        c.selectLocation("s1", beat)
        c.selectNodes(nodes.map { it.id }.toSet(), primaryId = nodes.first().id)
        c.editAllBuilds = allBuilds
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(380.dp, 3000.dp)) { DocumentElementInspectorUi(controller = c, onCopyText = { true }) }
            }
        }
        waitForIdle()
        return Shown(store, c)
    }

    private fun ComposeUiTest.input(tag: String) = onNodeWithTag("ciacola-scrub-input-$tag", useUnmergedTree = true)

    private fun ComposeUiTest.type(tag: String, value: String) {
        input(tag).performClick()
        input(tag).performTextReplacement(value)
        input(tag).performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
    }

    private fun ComposeUiTest.stepUp(tag: String) {
        input(tag).performClick()
        waitForIdle()
        input(tag).performKeyInput { pressKey(Key.DirectionUp) }
        waitForIdle()
    }

    private fun ComposeUiTest.reset(tag: String) {
        input(tag).performMouseInput { rightClick() }
        waitForIdle()
    }

    private fun ComposeUiTest.pickFill(choice: String) {
        onNodeWithTag("ciacola-doc-surface-fill-token-dropdown", useUnmergedTree = true).performClick()
        waitForIdle()
        onNodeWithTag("ciacola-doc-surface-fill-$choice", useUnmergedTree = true).performClick()
        waitForIdle()
    }

    private fun ComposeUiTest.assertRows(fill: String, radiusValue: Double, paddingValue: Double) {
        fun number(tag: String) = input(tag).fetchSemanticsNode().config[SemanticsProperties.EditableText].text.toDouble()
        onNodeWithTag("ciacola-doc-surface-fill-value-name", useUnmergedTree = true).assertTextEquals(fill)
        assertEquals(radiusValue, number(radius))
        assertEquals(paddingValue, number(padding))
    }

    private fun ComposeUiTest.assertNoDot(tag: String) {
        onNodeWithTag("$tag-modified-dot", useUnmergedTree = true).assertDoesNotExist()
    }

    private fun ComposeUiTest.assertOneUndoStep(shown: Shown) {
        assertEquals(1, shown.store.undoHistoryLabels().size, "one undo step: ${shown.store.undoHistoryLabels()}")
        runOnIdle { shown.store.undo() }
        assertEquals(shown.before, shown.store.document)
    }

    @Test
    fun `the rows show the default card without a modified dot`() {
        for (beat in 0..1) runComposeUiTest {
            show(code(), beat = beat)
            assertRows("Code Background", 40.0, 72.0)
            for (tag in listOf(radius, padding, "ciacola-doc-surface-fill")) assertNoDot(tag)
        }
    }

    @Test
    fun `a typed radius keeps the rest of the card`() = runComposeUiTest {
        val shown = show(code())
        type(radius, "24")
        assertEquals(card.copy(cornerRadius = 24.0), shown.surface(0))
        assertOneUndoStep(shown)
    }

    @Test
    fun `a typed padding keeps the rest of the card`() = runComposeUiTest {
        val shown = show(code())
        type(padding, "10")
        assertEquals(card.copy(padding = PaddingSpec(10.0)), shown.surface(0))
        assertOneUndoStep(shown)
    }

    @Test
    fun `a picked fill keeps the rest of the card`() = runComposeUiTest {
        val shown = show(code())
        pickFill("token-accent")
        assertEquals(card.copy(fill = Fill.Solid("accent")), shown.surface(0))
        assertOneUndoStep(shown)
    }

    @Test
    fun `Clear on the fill keeps the border, the corners and the padding`() {
        for (beat in 0..1) runComposeUiTest {
            val shown = show(code(), beat = beat)
            pickFill("clear")
            assertEquals(card.copy(fill = null), shown.surface(beat))
            assertRows("None", 40.0, 72.0)
            assertOneUndoStep(shown)
        }
    }

    @Test
    fun `the value that the card has already stores nothing`() {
        for (allBuilds in listOf(false, true)) runComposeUiTest {
            val shown = show(code(), beat = 1, allBuilds = allBuilds)
            type(radius, "40")
            assertEquals(shown.before, shown.store.document)
            assertFalse(shown.store.canUndo)
        }
    }

    @Test
    fun `an arrow step counts from the default card`() = runComposeUiTest {
        val shown = show(code())
        stepUp(padding)
        assertEquals(card.copy(padding = PaddingSpec(73.0)), shown.surface(0))
        assertOneUndoStep(shown)
    }

    /** Presses the label of [tag] and drags it by [steps] times 10 to the right, without a release. */
    private fun ComposeUiTest.drag(tag: String, steps: Int) {
        onNodeWithTag("ciacola-scrub-label-$tag", useUnmergedTree = true).performMouseInput {
            moveTo(center)
            press()
            advanceEventTime(50)
            repeat(steps) {
                moveBy(Offset(10f, 0f))
                advanceEventTime(30)
            }
        }
        waitForIdle()
    }

    private fun ComposeUiTest.release(tag: String) {
        onNodeWithTag("ciacola-scrub-label-$tag", useUnmergedTree = true).performMouseInput { release() }
        waitForIdle()
    }

    @Test
    fun `a drag stores the card once and is one undo step`() {
        for (allBuilds in listOf(false, true)) runComposeUiTest {
            val shown = show(code(), beat = 1, allBuilds = allBuilds)
            drag(radius, steps = 4)
            release(radius)
            val dragged = shown.surface(1)?.cornerRadius ?: 0.0
            assertTrue(dragged > 40.0, "the drag starts at the radius of the default card, now $dragged")
            assertEquals(card.copy(cornerRadius = dragged), shown.surface(1))
            assertEquals(if (allBuilds) card.copy(cornerRadius = dragged) else null, shown.surface(0))
            assertOneUndoStep(shown)
        }
    }

    @Test
    fun `Esc in a drag brings the code without a surface back`() = runComposeUiTest {
        val shown = show(code())
        drag(radius, steps = 4)
        assertNotEquals(shown.before, shown.store.document, "the drag edits before Esc")
        runOnIdle { assertTrue(shown.controller.cancelGesture()) }
        waitForIdle()
        assertEquals(shown.before, shown.store.document)
        release(radius)
        assertEquals(shown.before, shown.store.document)
        assertFalse(shown.store.canUndo)
    }

    @Test
    fun `This build stores the card on that build only`() = runComposeUiTest {
        val shown = show(code(), beat = 1)
        type(radius, "24")
        assertEquals(null, shown.surface(0))
        assertEquals(card.copy(cornerRadius = 24.0), shown.surface(1))
        assertEquals(card.copy(cornerRadius = 24.0), shown.surface(2), "the next build takes it over")
        assertNoDot(padding)
        assertNoDot("ciacola-doc-surface-fill")
        assertOneUndoStep(shown)
    }

    @Test
    fun `This build does not give a card to a later build that hides it`() = runComposeUiTest {
        val shown = show(code(null, change("""{"padding":0}""")))
        type(radius, "24")
        assertEquals(card.copy(cornerRadius = 24.0), shown.surface(0))
        assertEquals(SurfaceSpec(padding = PaddingSpec(0.0)), shown.surface(1))
        assertEquals(SurfaceSpec(padding = PaddingSpec(0.0)), shown.surface(2))
        assertOneUndoStep(shown)
    }

    @Test
    fun `This build does not change the own surface of a later build`() = runComposeUiTest {
        val shown = show(code(null, change("""{"fill":"accent"}""")))
        pickFill("clear")
        assertEquals(card.copy(fill = null), shown.surface(0))
        assertEquals(SurfaceSpec(fill = Fill.Solid("accent")), shown.surface(1))
        runOnIdle { shown.controller.resetSurfaceValue("Reset surface fill", "fill") }
        assertEquals(SurfaceSpec(fill = Fill.Solid("accent")), shown.surface(1), "also after a Reset")
    }

    @Test
    fun `This build does not store a card on a later build that has none`() = runComposeUiTest {
        val shown = show(code(SurfaceSpec(cornerRadius = 12.0), change("null")))
        type(radius, "24")
        assertEquals(SurfaceSpec(cornerRadius = 24.0), shown.surface(0))
        assertEquals(null, shown.surface(1))
    }

    @Test
    fun `All builds stores the card in the element`() = runComposeUiTest {
        val shown = show(code(), beat = 1, allBuilds = true)
        type(radius, "24")
        assertEquals(code(card.copy(cornerRadius = 24.0)), shown.node())
        assertOneUndoStep(shown)
    }

    @Test
    fun `an arrow step on All builds does not give a card to a build that hides it`() = runComposeUiTest {
        val shown = show(code(null, change("""{"padding":0}""")), beat = 1, allBuilds = true)
        stepUp(radius)
        assertEquals(card.copy(cornerRadius = 41.0), shown.surface(0))
        assertEquals(SurfaceSpec(cornerRadius = 1.0, padding = PaddingSpec(0.0)), shown.surface(1))
        assertOneUndoStep(shown)
    }

    @Test
    fun `code that hides its card gets no card`() = runComposeUiTest {
        val shown = show(code(SurfaceSpec(padding = PaddingSpec(0.0))))
        assertRows("None", 0.0, 0.0)
        type(radius, "12")
        assertEquals(SurfaceSpec(cornerRadius = 12.0, padding = PaddingSpec(0.0)), shown.surface(0))
        reset(radius)
        assertEquals(SurfaceSpec(padding = PaddingSpec(0.0)), shown.surface(0))
    }

    @Test
    fun `in a mixed selection only the code gets the card`() = runComposeUiTest {
        val shown = show(code(), text)
        type(radius, "24")
        assertEquals(card.copy(cornerRadius = 24.0), shown.surface(0))
        assertEquals(SurfaceSpec(cornerRadius = 24.0), shown.surface(0, "text"))
        assertOneUndoStep(shown)
    }

    @Test
    fun `Reset gives the value of the default card back`() = runComposeUiTest {
        val shown = show(code(card.copy(cornerRadius = 24.0, padding = PaddingSpec(10.0))))
        reset(radius)
        assertEquals(card.copy(padding = PaddingSpec(10.0)), shown.surface(0))
        assertNoDot(radius)
        assertOneUndoStep(shown)
    }

    @Test
    fun `Reset of the last changed value removes the surface`() {
        val changed = card.copy(cornerRadius = 24.0)
        runComposeUiTest {
            val shown = show(code(changed))
            reset(radius)
            assertEquals(code(), shown.node())
            assertOneUndoStep(shown)
        }
        runComposeUiTest {
            val shown = show(code(changed), beat = 1, allBuilds = true)
            reset(radius)
            assertEquals(code(), shown.node())
            assertOneUndoStep(shown)
        }
        runComposeUiTest {
            val shown = show(code(), beat = 1)
            type(radius, "24")
            reset(radius)
            assertEquals(code(), shown.node())
        }
    }

    @Test
    fun `Reset on a later build goes to the default card and not to the first build`() = runComposeUiTest {
        val first = card.copy(cornerRadius = 8.0)
        val shown = show(code(first, change("""{"cornerRadius":24}""")), beat = 1)
        reset(radius)
        assertEquals(first, shown.surface(0))
        assertEquals(card, shown.surface(1))
        assertNoDot(radius)
        assertOneUndoStep(shown)
    }

    @Test
    fun `Reset on the first build keeps the card that a later build needs`() = runComposeUiTest {
        val shown = show(code(card.copy(cornerRadius = 8.0), change("""{"fill":"accent"}""")))
        reset(radius)
        assertEquals(card, shown.surface(0))
        assertEquals(card.copy(fill = Fill.Solid("accent")), shown.surface(1))
        assertOneUndoStep(shown)
    }

    @Test
    fun `Reset keeps the card that the first of two changes on one step needs`() {
        // The two changes play one after the other: the card gets a radius, and then the default card is back.
        val node = code(card.copy(cornerRadius = 8.0), change("""{"cornerRadius":24}"""), change("null"))
        runComposeUiTest {
            val shown = show(node)
            reset(radius)
            assertEquals(card, shown.surface(0))
            assertEquals(card.copy(cornerRadius = 24.0), surfaceOf(JsonMergePatch.resolveNodeAfterBuild(shown.node(), 0)))
            assertNull(shown.surface(1))
            assertOneUndoStep(shown)
        }
        // On all builds the first change loses its radius too, so every build draws the default card.
        runComposeUiTest {
            val shown = show(node, beat = 1, allBuilds = true)
            runOnIdle { shown.controller.resetSurfaceValue("Reset surface radius", "cornerRadius") }
            assertEquals(code(), shown.node())
            assertOneUndoStep(shown)
        }
    }

    @Test
    fun `Reset on a step with two changes takes the value from both`() = runComposeUiTest {
        val node = code(card, change("""{"cornerRadius":24,"fill":"accent"}"""), change("""{"cornerRadius":32}"""))
        val shown = show(node, beat = 1)
        reset(radius)
        val accent = card.copy(fill = Fill.Solid("accent"))
        assertEquals(accent, surfaceOf(JsonMergePatch.resolveNodeAfterBuild(shown.node(), 0)))
        assertEquals(accent, shown.surface(1))
        assertOneUndoStep(shown)
    }

    // ── Return slides that change the surface of the code of their hub ───────────────────────────

    private fun returnDeck(surface: String) = DeckDocument(
        id = "code-card-return",
        slides = listOf(
            SlideSpec(id = "s1"),
            SlideSpec(id = "return", reprise = "s1", overrides = mapOf("code" to change(surface).set)),
        ),
    )

    private fun Shown.returnSurface(): SurfaceSpec? {
        val slides = store.document.slides
        return surfaceOf(ZoomNavigation.resolveReprise(slides[1], slides.associateBy { it.id }).nodes.first { it.id == "code" })
    }

    @Test
    fun `a radius edit does not give a card to a return slide that hides it`() = runComposeUiTest {
        val shown = show(code(), deck = returnDeck("""{"padding":0}"""))
        type(radius, "24")
        assertEquals(card.copy(cornerRadius = 24.0), shown.surface(0))
        assertEquals(SurfaceSpec(cornerRadius = 24.0, padding = PaddingSpec(0.0)), shown.returnSurface())
        assertOneUndoStep(shown)
    }

    @Test
    fun `a radius step on All builds does not give a card to a return slide that hides it`() = runComposeUiTest {
        val shown = show(code(), beat = 1, allBuilds = true, deck = returnDeck("""{"padding":0}"""))
        stepUp(radius)
        assertEquals(card.stroke, shown.surface(0)?.stroke)
        assertNotEquals(card.cornerRadius, shown.surface(0)?.cornerRadius)
        assertEquals(SurfaceSpec(cornerRadius = shown.surface(0)?.cornerRadius, padding = PaddingSpec(0.0)), shown.returnSurface())
        assertOneUndoStep(shown)
    }

    @Test
    fun `Reset keeps the card that a return slide needs`() = runComposeUiTest {
        val shown = show(code(card.copy(cornerRadius = 8.0)), deck = returnDeck("""{"fill":"accent"}"""))
        reset(radius)
        assertEquals(card, shown.surface(0))
        assertEquals(card.copy(fill = Fill.Solid("accent")), shown.returnSurface())
        assertNoDot(radius)
        assertOneUndoStep(shown)
    }

    // ── Slides with a palette of their own ───────────────────────────────────────────────────────

    /** A deck whose slide has [palette] and whose theme sets [colors]. */
    private fun paletteDeck(palette: SlidePaletteSpec, colors: Map<String, String> = emptyMap()) = DeckDocument(
        id = "code-card-palette",
        stage = StageSize(width = 640, height = 400),
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark", colors = colors)),
        defaultTheme = "dark",
        palettes = mapOf("own" to palette),
        slides = listOf(SlideSpec(id = "s1", background = Fill.Solid("#FF00FF"), palette = "own")),
    )

    private val ownBorder = paletteDeck(SlidePaletteSpec(border = "#FF0000"))

    /** The theme's code background is the colour `surface`, which the palette changes. */
    private val ownCodeBackground = paletteDeck(SlidePaletteSpec(surface = "#00FF00"), mapOf("codeBackground" to "surface"))

    private fun cardOf(fill: String = "codeBackground", border: String = "border") =
        card.copy(fill = Fill.Solid(fill), stroke = StrokeSpec(color = border, width = 2.0))

    /** The pixels that the stage draws across the left border of the code, up to its text. */
    private fun drawnLeftEdge(deck: DeckDocument): List<Color> {
        var pixels = emptyList<Color>()
        val session = RenderSession.forStill(deck)
        SwingUtilities.invokeAndWait {
            val scene = ImageComposeScene(deck.stage.width, deck.stage.height, Density(2f), Dispatchers.Unconfined) {
                val storyboard = rememberDocumentStoryboard(session)
                Easel(rememberAnimatic { storyboard }, mode = SceneMode.Preview)
            }
            try {
                repeat(4) { scene.render(it * 16_000_000L).close() }
                val image = scene.render(64_000_000L)
                val map = image.toComposeImageBitmap().toPixelMap()
                pixels = (96..115).map { map[it, 160] }
                image.close()
            } finally {
                scene.close()
            }
        }
        return pixels
    }

    @Test
    fun `a radius edit on a palette slide keeps the drawn border and background`() {
        for (deck in listOf(ownBorder, ownCodeBackground)) {
            lateinit var before: DeckDocument
            lateinit var after: DeckDocument
            runComposeUiTest {
                val shown = show(code(), deck = deck)
                type(radius, "24")
                before = shown.before
                after = shown.store.document
            }
            assertNotEquals(before, after)
            val drawn = drawnLeftEdge(before)
            assertTrue(drawn.distinct().size >= 3, "the slide, the border and the background: $drawn")
            assertEquals(drawn, drawnLeftEdge(after))
        }
    }

    @Test
    fun `a colour that the palette changes is stored as the drawn colour`() {
        val seeThrough = paletteDeck(SlidePaletteSpec(border = "#FF0000"), mapOf("border" to "#802B3345"))
        val throughAlias = paletteDeck(SlidePaletteSpec(accent = "#FF0000"), mapOf("border" to "accent", "accent" to "#112233"))
        val expected = listOf(
            ownBorder to cardOf(border = "#2B3345"),
            ownCodeBackground to cardOf(fill = "#171B24"),
            seeThrough to cardOf(border = "#802B3345"),
            throughAlias to cardOf(border = "#112233"),
        )
        for ((deck, stored) in expected) runComposeUiTest {
            val shown = show(code(), deck = deck)
            type(radius, "24")
            assertEquals(stored.copy(cornerRadius = 24.0), shown.surface(0))
            assertOneUndoStep(shown)
        }
    }

    @Test
    fun `a step on a palette slide keeps the colours in a mixed selection`() {
        for (allBuilds in listOf(false, true)) runComposeUiTest {
            val shown = show(code(), text, beat = 1, allBuilds = allBuilds, deck = ownBorder)
            stepUp(radius)
            val stored = cardOf(border = "#2B3345").copy(cornerRadius = 41.0)
            assertEquals(stored, shown.surface(1))
            assertEquals(if (allBuilds) stored else null, shown.surface(0))
            assertEquals(SurfaceSpec(cornerRadius = 1.0), shown.surface(1, "text"))
            assertOneUndoStep(shown)
        }
    }

    @Test
    fun `a palette that changes neither colour stores the names`() {
        val unknown = ownBorder.copy(slides = ownBorder.slides.map { it.copy(palette = "missing") })
        val decks = listOf(
            paletteDeck(SlidePaletteSpec(accent = "#FF0000", surface = "#00FF00")),
            paletteDeck(SlidePaletteSpec(border = "#2B3345")),
            unknown,
        )
        for (deck in decks) runComposeUiTest {
            val shown = show(code(), deck = deck)
            type(radius, "24")
            assertEquals(card.copy(cornerRadius = 24.0), shown.surface(0))
        }
    }

    @Test
    fun `the palette of a return slide counts too`() = runComposeUiTest {
        val deck = ownBorder.copy(
            slides = listOf(SlideSpec(id = "s1"), SlideSpec(id = "return", reprise = "s1", palette = "own")),
        )
        val shown = show(code(), deck = deck)
        type(radius, "24")
        assertEquals(cardOf(border = "#2B3345").copy(cornerRadius = 24.0), shown.surface(0))
    }

    @Test
    fun `Reset of the last value on a palette slide removes the surface`() {
        for (deck in listOf(ownBorder, ownCodeBackground)) for (beat in 0..1) runComposeUiTest {
            val shown = show(code(), beat = beat, deck = deck)
            type(radius, "24")
            reset(radius)
            assertEquals(code(), shown.node())
        }
    }

    @Test
    fun `a colour that nobody edited has no modified dot on a palette slide`() = runComposeUiTest {
        show(code(), beat = 1, deck = ownCodeBackground)
        assertRows("#171B24", 40.0, 72.0)
        assertNoDot("ciacola-doc-surface-fill")
        type(radius, "24")
        assertRows("#171B24", 24.0, 72.0)
        assertNoDot("ciacola-doc-surface-fill")
        assertNoDot(padding)
    }
}
