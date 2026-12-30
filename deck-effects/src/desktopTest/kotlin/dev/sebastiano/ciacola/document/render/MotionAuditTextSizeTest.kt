package dev.sebastiano.ciacola.document.render

import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.MagicMoveNodeMotion
import dev.sebastiano.ciacola.document.MotionChannelSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import dev.sebastiano.ciacola.document.UnmatchedMotion
import dev.sebastiano.ciacola.text.v2.MagicTextV2TestSupport
import kotlin.math.abs
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonPrimitive

/**
 * Motion presets move a text by its font size. A text without a size of its own takes the size of the theme,
 * and the audit must measure it at the size that the stage draws.
 */
class MotionAuditTextSizeTest {

    @BeforeTest
    fun loadSkia() = MagicTextV2TestSupport.ensureComposeRegistered()

    private fun deck(vararg slides: SlideSpec) = DeckDocument(
        id = "audit-text-size",
        defaultTheme = "t",
        themes = mapOf("t" to DeckThemeSpec(preset = "stageDark")),
        slides = slides.toList(),
    )

    /** The size that the stage draws body text with, in stage pixels. */
    private val drawnBodySize: Double =
        resolveDeckTheme(deck(SlideSpec(id = "s"))).typography.body.fontSize.value.toDouble() * DocumentRenderConfig().baseDensity

    private fun text(size: Double?, y: Double = 300.0) =
        NodeSpec(id = "text", frame = FrameSpec(x = 400.0, y = y, w = 480.0), text = TextPayload(RichTextValue.Plain("Some text"), size = size))

    /** The jump of a text that comes in and stops one font size below its place. */
    private fun jumpInStep(size: Double?): MotionFinding {
        val enter = Build.Enter(
            beat = 1,
            effect = "rise",
            durationMs = 500,
            args = mapOf("reveal" to JsonPrimitive(false)),
            channels = mapOf("offsetY" to MotionChannelSpec(to = 1.0)),
        )
        val slide = SlideSpec(id = "s", beats = listOf(BeatSpec(), BeatSpec()), nodes = listOf(text(size).copy(builds = listOf(enter))))
        return auditDocumentMotion(deck(slide)).single()
    }

    /**
     * A text at the bottom of the second slide that shows at once, one font size below its place. The part of it
     * that is on the slide then is the size of the fault.
     */
    private fun popInMagicMove(size: Double?): MotionFinding {
        val args = mapOf("reveal" to JsonPrimitive(false), "fadeWindow" to JsonPrimitive(0), "distance" to JsonPrimitive(1))
        val arriving = text(size, y = 1000.0).copy(magicMove = MagicMoveNodeMotion(enter = UnmatchedMotion(effect = "rise", args = args)))
        val transition = TransitionSpec(type = TransitionType.MagicMove, durationMs = 2000, curve = Curve.Linear)
        return auditDocumentMotion(deck(SlideSpec(id = "a", transition = transition), SlideSpec(id = "b", nodes = listOf(arriving)))).single()
    }

    @Test
    fun `a jump of a text with the size of the theme is as large as on the stage`() {
        val finding = jumpInStep(size = null)
        assertEquals(MotionFaultKind.Jump, finding.kind)
        assertEquals(drawnBodySize, finding.size, 1.0)
    }

    @Test
    fun `a text with the size of the theme shows as much in a Magic Move as on the stage`() {
        val expected = popInMagicMove(size = drawnBodySize)
        assertEquals(MotionFaultKind.PopIn, expected.kind)
        assertTrue(abs(expected.size - popInMagicMove(size = drawnBodySize / 2).size) > 0.1, "the size of the text has to matter here")
        assertEquals(expected.size, popInMagicMove(size = null).size, 0.01)
    }

    @Test
    fun `a jump of a text with its own size follows that size`() {
        assertEquals(40.0, jumpInStep(size = 40.0).size, 1.0)
        assertEquals(80.0, jumpInStep(size = 80.0).size, 1.0)
    }
}
