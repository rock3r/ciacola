package dev.sebastiano.ciacola.document.render

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.text.font.createFontFamilyResolver
import dev.sebastiano.ciacola.document.DeckClock
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DocSegment
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ParticleFieldKinds
import dev.sebastiano.ciacola.document.ParticleFieldSpec
import dev.sebastiano.ciacola.document.PhysicsBodyShapes
import dev.sebastiano.ciacola.document.PhysicsBodySpec
import dev.sebastiano.ciacola.document.RenderSession
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SegmentPlan
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TextVerticalAligns
import dev.sebastiano.ciacola.text.v2.MagicTextV2TestSupport
import dev.sebastiano.ciacola.theme.DeckThemes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Physics letters and goal targets sit where the stage draws their text: at the text area's vertical
 * alignment, and at the smaller size of a text that shrinks to fit its frame.
 */
class ParticleTextPlacementTest {

    init {
        // Register the Compose text stack here: the test must not depend on another class running first.
        MagicTextV2TestSupport.ensureComposeRegistered()
    }

    private val system = NodeSpec(id = "system", frame = FrameSpec(0.0, 0.0, 1000.0, 1000.0))

    private fun word(text: String, height: Double, verticalAlign: String? = null, autofit: Boolean? = null) = NodeSpec(
        id = "word",
        frame = FrameSpec(100.0, 0.0, 400.0, height),
        text = TextPayload(value = RichTextValue.Plain(text), size = 60.0, verticalAlign = verticalAlign, autofit = autofit),
    )

    private fun ctx(word: NodeSpec): DocumentNodeRenderContext {
        val doc = DeckDocument(id = "placement", slides = listOf(SlideSpec(id = "s", nodes = listOf(word, system))))
        val theme = DeckThemes.stageDark()
        val clock = DeckClock(DocSegment.Rest("s", 0), t = 0f, effMs = 0f)
        return DocumentNodeRenderContext(
            document = doc,
            slide = doc.slides[0],
            sceneIndex = 0,
            beatIndex = 0,
            structuralClock = clock,
            clockProvider = { clock },
            segmentPlan = SegmentPlan.Empty,
            frameTransition = null,
            session = RenderSession.forStill(doc),
            config = DocumentRenderConfig(baseDensity = 1f),
            theme = theme,
            slidePalette = null,
            effectiveSolidBg = null,
            colorResolver = DocumentColorResolver(null, theme),
            fontResolverHandle = null,
            reducedMotion = false,
            stageSize = Size(1000f, 1000f),
            isAnimatedMount = false,
        )
    }

    /** Top and bottom of each letter body of [word]. */
    private fun letters(word: NodeSpec, crop: FrameSpec? = null): List<ClosedFloatingPointRange<Float>> {
        val spec = PhysicsBodySpec(id = "b", shape = PhysicsBodyShapes.TEXT, text = "word", crop = crop)
        val pieces = assertNotNull(physicsTextPieces(spec, system, ctx(word), createFontFamilyResolver()))
        return (0 until pieces.boxes.size / 4).map { i ->
            val cy = pieces.boxes[i * 4 + 1]
            val half = pieces.boxes[i * 4 + 3] / 2f
            (cy - half)..(cy + half)
        }
    }

    private fun goalYs(word: NodeSpec): List<Float> {
        val field = ParticleFieldSpec(id = "f", kind = ParticleFieldKinds.GOAL, target = "word")
        val points = assertNotNull(particleTextTargets(field, system, ctx(word), createFontFamilyResolver()))
        return points.filterIndexed { i, _ -> i % 2 == 1 }
    }

    @Test
    fun `letters fall from where a middle or bottom aligned text draws them`() {
        val top = letters(word("Hi", 600.0)).first().start
        val middle = letters(word("Hi", 600.0, TextVerticalAligns.MIDDLE)).first().start
        val bottom = letters(word("Hi", 600.0, TextVerticalAligns.BOTTOM)).first().start
        assertTrue(bottom - top > 400f, "the bottom letters sit low in the frame ($top to $bottom)")
        assertEquals((bottom - top) / 2f, middle - top, 1f, "the middle is halfway")
    }

    @Test
    fun `a crop follows the aligned letters`() {
        val lowerHalf = FrameSpec(y = 300.0, h = 300.0)
        val pieces = letters(word("Hi", 600.0, TextVerticalAligns.BOTTOM), crop = lowerHalf)
        assertTrue(pieces.isNotEmpty(), "the letters are in the lower half")
        assertEquals(0, letters(word("Hi", 600.0), crop = lowerHalf).size, "control: top aligned letters are not")
    }

    @Test
    fun `letters of a text that shrinks to fit stay inside its frame`() {
        val text = "One two three four five six seven eight nine ten"
        val authored = letters(word(text, 120.0)).maxOf { it.endInclusive }
        assertTrue(authored > 160f, "control: the authored size overflows the frame ($authored)")
        val fitted = letters(word(text, 120.0, autofit = true)).maxOf { it.endInclusive }
        assertTrue(fitted <= 121f, "the letters end at $fitted, inside the 120-unit frame")
    }

    @Test
    fun `goal targets follow the alignment and the fitted size`() {
        val shift = goalYs(word("Hi", 600.0, TextVerticalAligns.BOTTOM)).min() - goalYs(word("Hi", 600.0)).min()
        assertTrue(shift > 400f, "the targets sit low in the frame (moved $shift)")
        val lowest = goalYs(word("One two three four five six seven eight nine ten", 120.0, autofit = true)).max()
        assertTrue(lowest <= 121f, "the targets end at $lowest, inside the 120-unit frame")
    }
}
