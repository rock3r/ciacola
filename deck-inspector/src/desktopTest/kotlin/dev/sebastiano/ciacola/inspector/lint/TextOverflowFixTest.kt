package dev.sebastiano.ciacola.inspector.lint

import androidx.compose.ui.geometry.Offset
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ParticlePhysics
import dev.sebastiano.ciacola.document.ParticlesPayload
import dev.sebastiano.ciacola.document.PhysicsBodyShapes
import dev.sebastiano.ciacola.document.PhysicsBodySpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.ScaleValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextLayouts
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TextVerticalAligns
import dev.sebastiano.ciacola.inspector.element.textFrameOverflow
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * The quick fixes for `TEXT_EXCEEDS_FRAME`: `Fit frame to text` makes the frame a text box, and
 * `Reduce font size to fit` sets the largest font size that fits, never below the stage minimum.
 * Each is one undo step named after the element, and each clears the issue and the stage marker.
 */
class TextOverflowFixTest {

    private val longCopy = "A long paragraph that wraps across many lines in a narrow frame, far more than one line can hold."
    private val heading = "A heading that runs well past the end of its second line, onto a third and a fourth"

    private fun textNode(
        id: String,
        name: String,
        frame: FrameSpec,
        value: String,
        size: Double,
        rotation: Double = 0.0,
        verticalAlign: String? = null,
    ) = NodeSpec(
        id = id,
        name = name,
        frame = frame,
        rotation = rotation,
        text = TextPayload(value = RichTextValue.Plain(value), size = size, color = "#F5F5F5", verticalAlign = verticalAlign),
    )

    private fun deck(vararg nodes: NodeSpec) = DeckDocument(
        id = "text-overflow-fix",
        defaultTheme = "dark",
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark", colors = mapOf("background" to "#111111", "foreground" to "#F5F5F5"))),
        slides = listOf(SlideSpec(id = "s1", background = Fill.Solid("#111111"), beats = listOf(BeatSpec()), nodes = nodes.toList())),
    )

    // Three lines of 72-unit text in a frame two lines tall: a smaller size fits.
    private val shrinkable = textNode("headline", "Opening headline", FrameSpec(x = 100.0, y = 100.0, w = 700.0, h = 170.0), heading, size = 72.0)

    // Many lines in a 30-unit frame: no size at or above the stage minimum fits.
    private val cramped = textNode("note", "Footnote", FrameSpec(x = 100.0, y = 600.0, w = 420.0, h = 30.0), longCopy, size = 40.0)

    private fun overflowIssues(document: DeckDocument): List<DocumentLintIssue> = runBlocking {
        DocumentDeckLintEngine().use { engine ->
            engine.lintSingleSlide(document, 0, includeStructuralInsights = false).issues.filter { it.code == DocumentTextOverflowLint.CODE }
        }
    }

    private fun DeckDocumentStore.node(id: String) = document.slides.single().nodes.single { it.id == id }

    private val tools get() = DocumentTextOverflowLint.sharedTextFitTools(deck(), "dark", null)

    /** The stage marker shows exactly when this is above 0 (see `textFrameOverflow`). */
    private fun overflowOf(node: NodeSpec): Double = textFrameOverflow(node.text!!, node.frame, tools.measurer)

    @Test
    fun `an overflowing frame offers both fixes when a smaller size fits`() {
        val issue = overflowIssues(deck(shrinkable)).single()
        val options = lintFixOptions(issue)
        assertEquals(listOf("Fit frame to text", "Reduce font size to fit"), options.map { it.label })
        assertEquals("Choose how to fix it", lintFixDescription(issue))
    }

    @Test
    fun `shrink is not offered when the text cannot fit at the stage minimum`() {
        val issue = overflowIssues(deck(cramped)).single()
        assertEquals(listOf(TextOverflowFixes.FIT_FRAME), lintFixOptions(issue).map { it.id })
        assertEquals("Make it a text box, so the frame grows with its text", lintFixDescription(issue), "one fix reads as a plain Fix")
        assertNull(lintFixPatch(issue, deck(cramped), TextOverflowFixes.SHRINK_TEXT), "and it cannot be applied either")
    }

    /** The slide of [deck] with [headline] and a physics body made from it, over two Build Steps. */
    private fun deckWithBodyFrom(headline: NodeSpec): DeckDocument {
        val balls = NodeSpec(
            id = "balls",
            frame = FrameSpec(x = 0.0, y = 0.0, w = 1920.0, h = 1080.0),
            particles = ParticlesPayload(
                physics = ParticlePhysics(bodies = listOf(PhysicsBodySpec(id = "body", shape = PhysicsBodyShapes.NODE, node = headline.id))),
            ),
        )
        val document = deck(headline, balls)
        return document.copy(slides = listOf(document.slides.single().copy(beats = listOf(BeatSpec(), BeatSpec()))))
    }

    /** The fixes offered for the overflow in [document]; each of them must work. */
    private fun workingFixes(document: DeckDocument): List<String> {
        val issue = overflowIssues(document).first()
        return lintFixOptions(issue).map { it.id }.onEach { fix ->
            val store = DeckDocumentStore(document, initialLoad = DeckLoadState.Loaded)
            assertTrue(DocumentDeckLintController(store).fixIssue(issue, fix), "$fix is offered and does nothing")
        }
    }

    @Test
    fun `fit frame is not offered for a text that a physics body is made from`() {
        assertEquals(listOf(TextOverflowFixes.SHRINK_TEXT), workingFixes(deckWithBodyFrom(shrinkable)))
        // The fix for an element that enters later goes to its own frame too.
        val entersLater = shrinkable.copy(builds = listOf(Build.Enter(beat = 1, effect = "dissolve")))
        assertEquals(listOf(TextOverflowFixes.SHRINK_TEXT), workingFixes(deckWithBodyFrom(entersLater)))
    }

    @Test
    fun `fit frame is offered for a text with a physics body when only a later step overflows`() {
        val frame = buildJsonObject { put("frame", buildJsonObject { put("h", 170.0) }) }
        val shorterLater = shrinkable.copy(
            frame = shrinkable.frame!!.copy(h = 600.0),
            builds = listOf(Build.Change(beat = 1, set = frame)),
        )
        assertEquals(listOf(TextOverflowFixes.FIT_FRAME, TextOverflowFixes.SHRINK_TEXT), workingFixes(deckWithBodyFrom(shorterLater)))
    }

    @Test
    fun `fit frame to text makes a text box, as one named undo step, and clears the issue`() {
        val store = DeckDocumentStore(deck(shrinkable), initialLoad = DeckLoadState.Loaded)
        val lint = DocumentDeckLintController(store)
        val issue = overflowIssues(store.document).single()
        assertTrue(overflowOf(store.node("headline")) > 0.0, "the marker shows before the fix")

        assertTrue(lint.fixIssue(issue, TextOverflowFixes.FIT_FRAME))

        val fixed = store.node("headline")
        assertEquals(TextLayouts.BOX, fixed.text?.layout)
        assertNull(fixed.frame?.h, "a text box has no fixed height")
        assertEquals(FrameSpec(x = 100.0, y = 100.0, w = 700.0, h = null), fixed.frame, "a level top-aligned frame keeps its place")
        assertEquals(72.0, fixed.text?.size, "the font size is untouched")
        assertEquals(listOf("Fit “Opening headline” frame to text"), store.undoHistoryLabels())
        assertEquals(0.0, overflowOf(fixed), "the stage marker is gone")
        assertTrue(lint.allIssues.none { it.id == issue.id })
        assertTrue(overflowIssues(store.document).isEmpty(), "a new check finds nothing")

        store.undo()
        assertEquals(shrinkable, store.node("headline"), "one undo restores the frame")
    }

    @Test
    fun `reduce font size to fit sets the largest size that fits, as one named undo step, and clears the issue`() {
        val store = DeckDocumentStore(deck(shrinkable), initialLoad = DeckLoadState.Loaded)
        val lint = DocumentDeckLintController(store)
        val issue = overflowIssues(store.document).single()

        assertTrue(lint.fixIssue(issue, TextOverflowFixes.SHRINK_TEXT))

        val fixed = store.node("headline")
        val size = assertNotNull(fixed.text?.size)
        assertTrue(size < 72.0 && size >= TextOverflowFixes.MIN_FONT_SIZE_UNITS, "shrunk to $size")
        assertEquals(size, kotlin.math.floor(size), "a whole size")
        assertEquals(shrinkable.frame, fixed.frame, "the frame is untouched")
        assertFalse(fixed.text!!.isTextBox, "it stays a text area")
        assertEquals(0.0, overflowOf(fixed), "the stage marker is gone")
        val oneUp = fixed.text!!.copy(size = size + 1.0, lineHeight = fixed.text!!.lineHeight)
        assertTrue(tools.measurer.heightAt(oneUp, 700.0) > 170.0, "one size up would not fit: $size is the largest")
        assertEquals(listOf("Reduce “Opening headline” font size to fit"), store.undoHistoryLabels())
        assertTrue(lint.allIssues.none { it.id == issue.id })
        assertTrue(overflowIssues(store.document).isEmpty(), "a new check finds nothing")

        store.undo()
        assertEquals(shrinkable, store.node("headline"), "one undo restores the size")
    }

    @Test
    fun `fixes scale the runs of rich text with the font size`() {
        val runs = RichTextValue.Runs(
            listOf(
                dev.sebastiano.ciacola.document.TextRun(text = "A heading that runs well past the end "),
                dev.sebastiano.ciacola.document.TextRun(text = "of its second line, onto a third and a fourth", size = 72.0),
            ),
        )
        val rich = shrinkable.copy(text = shrinkable.text!!.copy(value = runs))
        val store = DeckDocumentStore(deck(rich), initialLoad = DeckLoadState.Loaded)
        val issue = overflowIssues(store.document).single()
        assertTrue(DocumentDeckLintController(store).fixIssue(issue, TextOverflowFixes.SHRINK_TEXT))
        val fixed = store.node("headline").text!!
        val runSize = (fixed.value as RichTextValue.Runs).runs[1].size!!
        assertEquals(fixed.size!!, runSize, 0.01, "the run shrinks with its text")
        assertEquals(0.0, overflowOf(store.node("headline")))
    }

    @Test
    fun `a fix that no longer helps is refused`() {
        val store = DeckDocumentStore(deck(shrinkable), initialLoad = DeckLoadState.Loaded)
        val lint = DocumentDeckLintController(store)
        val issue = overflowIssues(store.document).single()
        assertTrue(lint.fixIssue(issue, TextOverflowFixes.FIT_FRAME))
        assertFalse(lint.fixIssue(issue, TextOverflowFixes.SHRINK_TEXT), "the text already fits")
        assertFalse(lint.fixIssue(issue, "unknown"))
        assertEquals(1, store.undoHistoryLabels().size)
    }

    @Test
    fun `a turned frame keeps its text where it is drawn when it becomes a text box`() {
        for (align in listOf(null, TextVerticalAligns.MIDDLE, TextVerticalAligns.BOTTOM)) {
            val turned = shrinkable.copy(rotation = 30.0, text = shrinkable.text!!.copy(verticalAlign = align))
            val store = DeckDocumentStore(deck(turned), initialLoad = DeckLoadState.Loaded)
            val issue = overflowIssues(store.document).single()
            val textHeight = tools.measurer.heightAt(turned.text!!.copy(layout = TextLayouts.BOX, verticalAlign = null), 700.0)
            assertTrue(textHeight > 170.0, "the text does not fit, so the stage draws it from the top of the frame")
            // Where the text's top-left corner is drawn before the fix, and the box's after it.
            val before = drawnAt(turned, 170.0, Offset.Zero)

            assertTrue(DocumentDeckLintController(store).fixIssue(issue, TextOverflowFixes.FIT_FRAME), "align $align")

            val fixed = store.node("headline")
            assertEquals(30.0, fixed.rotation, "the turn is kept")
            val after = drawnAt(fixed, textHeight, Offset.Zero)
            assertEquals(before.x, after.x, 0.6f, "align $align: x of the text's corner (before $before, after $after)")
            assertEquals(before.y, after.y, 0.6f, "align $align: y of the text's corner (before $before, after $after)")
            assertEquals(0.0, overflowOf(fixed))
        }
    }

    @Test
    fun `a turned frame shrinks its text in place`() {
        val turned = shrinkable.copy(rotation = 90.0)
        val store = DeckDocumentStore(deck(turned), initialLoad = DeckLoadState.Loaded)
        val issue = overflowIssues(store.document).single()
        assertTrue(DocumentDeckLintController(store).fixIssue(issue, TextOverflowFixes.SHRINK_TEXT))
        val fixed = store.node("headline")
        assertEquals(turned.frame, fixed.frame)
        assertEquals(90.0, fixed.rotation)
        assertEquals(0.0, overflowOf(fixed))
    }

    @Test
    fun `a turned or stretched frame with one coordinate keeps its text where it is drawn`() {
        val frames = mapOf(
            "only x" to FrameSpec(x = 300.0, y = null, w = 700.0, h = 170.0),
            "only y" to FrameSpec(x = null, y = 300.0, w = 700.0, h = 170.0),
        )
        val transforms = mapOf<String, (NodeSpec) -> NodeSpec>(
            "turned 90" to { it.copy(rotation = 90.0) },
            "stretched 1.5" to { it.copy(scale = ScaleValue.NonUniform(1.0, 1.5)) },
        )
        for ((frameName, frame) in frames) for ((transformName, transform) in transforms) {
            for (align in listOf(null, TextVerticalAligns.MIDDLE, TextVerticalAligns.BOTTOM)) {
                val what = "$frameName, $transformName, align ${align ?: "top"}"
                val area = transform(shrinkable.copy(frame = frame, text = shrinkable.text!!.copy(verticalAlign = align)))
                val store = DeckDocumentStore(deck(area), initialLoad = DeckLoadState.Loaded)
                val issue = overflowIssues(store.document).single()
                val textHeight = tools.measurer.heightAt(area.text!!.copy(layout = TextLayouts.BOX, verticalAlign = null), 700.0)
                assertTrue(textHeight > 170.0, "the text does not fit, so the stage draws it from the top of the frame")
                val before = drawnAt(area, 170.0, Offset.Zero)

                assertTrue(DocumentDeckLintController(store).fixIssue(issue, TextOverflowFixes.FIT_FRAME), what)

                val fixed = store.node("headline")
                val after = drawnAt(fixed, textHeight, Offset.Zero)
                assertEquals(before.x, after.x, 0.6f, "$what: x of the text's corner (before $before, after $after)")
                assertEquals(before.y, after.y, 0.6f, "$what: y of the text's corner (before $before, after $after)")
                if (transformName == "stretched 1.5" && frame.x == null) {
                    assertNull(fixed.frame?.x, "$what: a coordinate the fix does not move stays out")
                }
                assertEquals(0.0, overflowOf(fixed), what)
            }
        }
    }

    @Test
    fun `a frame placed by its parent's alignment gets no position`() {
        val turned = shrinkable.copy(frame = FrameSpec(w = 700.0, h = 170.0), rotation = 90.0)
        val store = DeckDocumentStore(deck(turned), initialLoad = DeckLoadState.Loaded)
        val patch = assertNotNull(lintFixPatch(overflowIssues(store.document).single(), store.document, TextOverflowFixes.FIT_FRAME))
        val frame = patch["frame"] as? kotlinx.serialization.json.JsonObject
        assertFalse(frame?.containsKey("x") == true || frame?.containsKey("y") == true, "patch: $patch")
    }

    /**
     * Where [local] (from the frame's top-left, in its own axes) is drawn, for a frame [height] tall
     * turned and scaled about its centre. A missing coordinate is 0, as the renderer places it.
     */
    private fun drawnAt(node: NodeSpec, height: Double, local: Offset): Offset {
        val f = node.frame!!
        val x = f.x ?: 0.0
        val y = f.y ?: 0.0
        val pivot = Offset((x + f.w!! / 2).toFloat(), (y + height / 2).toFloat())
        val p = Offset(x.toFloat(), y.toFloat()) + local - pivot
        val sx = (node.scale?.scaleX ?: 1.0).toFloat()
        val sy = (node.scale?.scaleY ?: 1.0).toFloat()
        val q = Offset(p.x * sx, p.y * sy)
        val r = node.rotation * PI / 180.0
        return pivot + Offset((q.x * cos(r) - q.y * sin(r)).toFloat(), (q.x * sin(r) + q.y * cos(r)).toFloat())
    }
}
