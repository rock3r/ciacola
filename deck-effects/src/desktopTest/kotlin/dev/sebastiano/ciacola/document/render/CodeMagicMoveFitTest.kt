package dev.sebastiano.ciacola.document.render

import dev.bnorm.storyboard.Storyboard
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.CodePayload
import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.PaddingSpec
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.SurfaceSpec
import dev.sebastiano.ciacola.document.TextStyleOverride
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/**
 * A code card that changes its size in a Magic Move holds the words that stay, although they have a timing of
 * their own. The card is as large as its code, dark green on black. The comment at the end is red, and all other
 * code is white.
 */
class CodeMagicMoveFitTest {

    private fun code(value: String, x: Int = X, y: Int = Y, width: Int? = null, fit: String? = null) = NodeSpec(
        id = "code",
        frame = FrameSpec(x = x.toDouble(), y = y.toDouble(), w = width?.toDouble()),
        code = CodePayload(
            value = value,
            language = "kotlin",
            fit = fit,
            surface = SurfaceSpec(fill = Fill.Solid("#004000"), padding = PaddingSpec(PADDING)),
        ),
    )

    private fun <T> onStage(from: NodeSpec, to: NodeSpec, motionBlur: Double? = null, fromBeats: Int = 1, block: DocumentStageHarness.() -> T): T {
        val white = listOf("foreground", "keyword", "number", "operator", "punctuation", "property", "constant")
        val deck = DeckDocument(
            id = "code-magic-move-fit",
            stage = compactStage(STAGE_W, STAGE_H),
            defaultTheme = "dark",
            motionBlur = motionBlur,
            themes = mapOf(
                "dark" to DeckThemeSpec(
                    preset = "stageDark",
                    colors = white.associate { "code.$it" to "#FFFFFF" } + ("code.comment" to "#FF0000"),
                    typography = mapOf("code" to TextStyleOverride(size = 18.0)),
                ),
            ),
            slides = listOf(
                SlideSpec(
                    id = "a",
                    beats = List(fromBeats) { BeatSpec() },
                    background = Fill.Solid("#000000"),
                    nodes = listOf(from),
                    transition = TransitionSpec(type = TransitionType.MagicMove, durationMs = 1000, curve = Curve.Linear),
                ),
                SlideSpec(id = "b", background = Fill.Solid("#000000"), nodes = listOf(to)),
            ),
        )
        return DocumentStageHarness(deck).use(block)
    }

    private fun DocumentStageHarness.move(fraction: Float): RenderedFrame = seekSegment(crossFromStateIndex(0), fraction)

    private fun DocumentStageHarness.atRest(slide: Int): RenderedFrame = jumpAndSettle(Storyboard.Index(slide, 0))

    private data class Extent(val width: Int, val height: Int)

    /** How large the visible part of the comment is. */
    private fun RenderedFrame.comment(): Extent {
        val columns = HashSet<Int>()
        val rows = HashSet<Int>()
        for (y in 0 until height) for (x in 0 until width) {
            val (r, g, _) = pixelRgba(x, y)
            if (r - g < 40) continue
            columns += x
            rows += y
        }
        if (columns.isEmpty()) return Extent(0, 0)
        return Extent(columns.max() - columns.min() + 1, rows.max() - rows.min() + 1)
    }

    /** The right edge of the card, read in its top padding. */
    private fun RenderedFrame.cardRight(): Int = (0 until width).last { x -> pixelRgba(x, Y + 6)[1] > 32 } + 1

    private fun assertCommentStaysWhole(from: NodeSpec, to: NodeSpec, label: String) {
        // The words are ahead of a card that grows after the middle, and of one that gets smaller before it.
        for ((first, second, fractions) in listOf(Triple(from, to, AFTER_MIDDLE), Triple(to, from, BEFORE_MIDDLE))) {
            onStage(first, second) {
                val whole = atRest(0).comment()
                assertTrue(whole.width > 40 && whole.height > 8, "the comment is there at rest: $whole")
                for (fraction in fractions) {
                    val seen = move(fraction).comment()
                    assertTrue(
                        abs(seen.width - whole.width) <= 2 && abs(seen.height - whole.height) <= 2,
                        "$label, at $fraction the comment shows $seen of $whole",
                    )
                }
            }
        }
    }

    @Test
    fun `the end of the longest line is not cut while the card gets wider or narrower`() {
        assertCommentStaysWhole(code(SHORT), code(WIDE), "in place")
        assertCommentStaysWhole(code(SHORT), code(WIDE, x = 220, y = 200), "on its way")
    }

    @Test
    fun `the last line is not cut while the card gets taller or shorter`() {
        assertCommentStaysWhole(code("val a = 1\n// end"), code(TALL), "in place")
        assertCommentStaysWhole(code("val a = 1\n// end"), code(TALL, x = 220, y = 100), "on its way")
    }

    @Test
    fun `a see-through card is not cut while it gets wider or narrower`() {
        assertCommentStaysWhole(code(SHORT).copy(opacity = 0.6), code(WIDE).copy(opacity = 0.6), "a card")
        fun group(value: String) = NodeSpec(
            id = "group",
            frame = FrameSpec(x = X.toDouble(), y = Y.toDouble()),
            opacity = 0.6,
            column = ContainerPayload(children = listOf(code(value).copy(frame = null))),
        )
        assertCommentStaysWhole(group(SHORT), group(WIDE), "a card in a group")
        fun card(value: String) = NodeSpec(
            id = "group",
            frame = FrameSpec(x = X.toDouble(), y = Y.toDouble()),
            column = ContainerPayload(children = listOf(code(value).copy(frame = null, opacity = 0.6))),
        )
        assertCommentStaysWhole(card(SHORT), card(WIDE), "a see-through card in a group")
    }

    @Test
    fun `a card with motion blur is not cut while it gets wider`() {
        // The blur has some room around the element anyway, so this card grows by much more.
        val from = code(SHORT)
        val to = code(VERY_WIDE, y = 380)
        val whole = onStage(from, to) { atRest(0).comment() }
        for (fraction in AFTER_MIDDLE) {
            val before = motionBlursDrawn.get()
            val seen = onStage(from, to, motionBlur = 1.0) { move(fraction).comment() }
            assertTrue(motionBlursDrawn.get() > before, "the card is blurred at $fraction")
            assertTrue(seen.width >= whole.width - 2, "at $fraction the comment shows $seen of $whole")
        }
    }

    @Test
    fun `the edge of a card that grows for its words only goes forward`() {
        onStage(code(SHORT), code(WIDE)) {
            val old = atRest(0)
            val new = atRest(1)
            assertFramesEqual(old, move(0f), "at the start")
            assertFramesEqual(new, move(1f), "at the end")
            val edges = (0..20).map { move(it / 20f).cardRight() }
            assertTrue(edges.zipWithNext().all { (a, b) -> b >= a }, "the right edge goes $edges")
            assertTrue(edges.all { it in old.cardRight()..new.cardRight() }, "between the two slides: $edges")
        }
    }

    /** This one was so before too: it guards what must not change. */
    @Test
    fun `a card with room for its words keeps the pace of the move`() {
        onStage(code(SHORT), code("val a = 1 + 22 // end")) {
            val old = atRest(0).cardRight()
            val new = atRest(1).cardRight()
            assertTrue(new - old > 30, "the card grows from $old to $new")
            for (fraction in BEFORE_MIDDLE + AFTER_MIDDLE) {
                val expected = old + (new - old) * fraction
                val actual = move(fraction).cardRight()
                assertTrue(abs(actual - expected) <= 1.5f, "at $fraction the card ends at $actual, not $expected")
            }
        }
    }

    /** This one was so before too. Text that changes its size grows with the move, not with the timing of the words. */
    @Test
    fun `a line that changes its font size is not cut`() {
        val small = code(WIDE, width = 350, fit = "shrinkToWidth")
        val large = code(WIDE, width = 540, fit = "shrinkToWidth")
        for ((from, to) in listOf(small to large, large to small)) {
            onStage(from, to) {
                val old = atRest(0).comment().width
                val new = atRest(1).comment().width
                assertTrue(abs(new - old) > 10, "the text changes its size, from $old to $new")
                for (fraction in BEFORE_MIDDLE + AFTER_MIDDLE) {
                    val expected = old + (new - old) * fraction
                    val actual = move(fraction).comment().width
                    assertTrue(abs(actual - expected) <= 4f, "at $fraction the comment is $actual wide, not $expected")
                }
            }
        }
    }

    /** The slide sizes the text for the long line of the first step, so the card must leave with that size too. */
    @Test
    fun `a card that only the old slide has leaves with the text size of the slide`() {
        val card = code(WIDE, width = 350, fit = "shrinkToWidth")
        val shorter = Build.Change(beat = 1, set = buildJsonObject { putJsonObject("code") { put("value", SHORT) } })
        val other = code("val b = 2", y = 380).copy(id = "other")
        val fullSize = onStage(code(SHORT, width = 350, fit = "shrinkToWidth"), other) { atRest(0).comment() }
        onStage(card.copy(builds = listOf(shorter)), other, fromBeats = 2) {
            val whole = jumpAndSettle(Storyboard.Index(0, 1)).comment()
            assertTrue(whole.width > 20 && whole.width < fullSize.width - 10, "the text is smaller at rest: $whole, not $fullSize")
            for (fraction in listOf(0.02f, 0.05f, 0.1f)) {
                val seen = move(fraction).comment()
                assertTrue(
                    abs(seen.width - whole.width) <= 2 && abs(seen.height - whole.height) <= 2,
                    "at $fraction the comment shows $seen of $whole",
                )
            }
        }
    }

    private companion object {
        const val STAGE_W = 800
        const val STAGE_H = 460
        const val X = 20
        const val Y = 20
        const val PADDING = 24.0
        const val SHORT = "val a = 1 // end"
        const val WIDE = "val a = 1 + 22 + 333 + 4444 + 55555 // end"
        const val VERY_WIDE = "val a = 1 + 22 + 333 + 4444 + 55555 + 666666 + 7777777 // end"
        const val TALL = "val a = 1\nval b = 2\nval c = 3\nval d = 4\nval e = 5\nval f = 6\nval g = 7\nval h = 8\n// end"
        val AFTER_MIDDLE = listOf(0.65f, 0.7f, 0.73f, 0.77f)
        val BEFORE_MIDDLE = listOf(0.23f, 0.27f, 0.3f, 0.35f)
    }
}
