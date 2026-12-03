package dev.sebastiano.ciacola.document.render

import androidx.compose.ui.geometry.Size
import dev.bnorm.storyboard.Storyboard
import dev.sebastiano.ciacola.document.DeckDecodeResult
import dev.sebastiano.ciacola.document.DeckDocumentCodec
import dev.sebastiano.ciacola.document.DeckSpecimenRegistry
import dev.sebastiano.ciacola.document.DocSegment
import dev.sebastiano.ciacola.document.RootSegment
import dev.sebastiano.ciacola.effects.v2.SlideTransitionV2
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull

/**
 * On the first frame(s) of a segment the root transition can report a 0 ms duration because the
 * scenes' duration carriers have not registered yet. The host must not read that as a finished
 * segment: a Magic Move would paint the incoming slide's background under the outgoing layout.
 */
class MagicMoveFirstFrameClockTest {

    private val doc = assertIs<DeckDecodeResult.Success>(
        DeckDocumentCodec.decode(
            """
            {
              "format": 1, "id": "mm-first-frame", "title": "Magic Move first frame",
              "stage": { "width": 480, "height": 270 },
              "slides": [
                {
                  "id": "a", "background": "#F5E960", "beats": [{}],
                  "nodes": [{ "id": "headline", "frame": { "x": 20, "y": 100, "w": 440, "h": 60 }, "text": { "value": "Hello" } }],
                  "transition": { "type": "magicMove", "durationMs": 550 }
                },
                {
                  "id": "b", "beats": [{}],
                  "nodes": [{ "id": "headline", "frame": { "x": 20, "y": 10, "w": 440, "h": 40 }, "text": { "value": "Hello" } }]
                }
              ]
            }
            """.trimIndent(),
        ),
    ).document

    private val cache = DocumentRenderCache(
        document = doc,
        reducedMotion = false,
        specimens = DeckSpecimenRegistry.Empty,
        themeName = null,
    )

    private val endOfA = Storyboard.Index(0, 1)
    private val startOfB = Storyboard.Index(1, -1)

    private fun crossRoot(forward: Boolean, playMs: Float, effMs: Float) = RootSegment(
        from = if (forward) endOfA else startOfB,
        to = if (forward) startOfB else endOfA,
        active = true,
        playMs = playMs,
        effMs = effMs,
    )

    @Test
    fun `a forward cross with an unknown duration starts at progress 0`() {
        val clock = cache.deckClockFor(crossRoot(forward = true, playMs = 0f, effMs = 0f))

        assertEquals(DocSegment.Cross("a", "b"), clock.segment)
        assertEquals(550f, clock.effMs)
        assertEquals(0f, clock.t)
        assertEquals(0f, clock.progress())
    }

    @Test
    fun `a backward cross with an unknown duration starts at progress 1`() {
        val clock = cache.deckClockFor(crossRoot(forward = false, playMs = 0f, effMs = 0f))

        assertEquals(DocSegment.Cross("a", "b"), clock.segment)
        assertEquals(550f, clock.t)
        assertEquals(1f, clock.progress())
    }

    @Test
    fun `a known duration is kept as the root transition reports it`() {
        val clock = cache.deckClockFor(crossRoot(forward = true, playMs = 100f, effMs = 800f))

        assertEquals(800f, clock.effMs)
        assertEquals(100f, clock.t)
    }

    @Test
    fun `the first magic move frame keeps the outgoing background opaque and the incoming one hidden`() {
        val context = crossContext()
        val stage = Size(480f, 270f)

        val composition = context.evaluateComposition(cache.deckClockFor(crossRoot(true, 0f, 0f)), stage)

        val magicMove = assertNotNull(composition.magicMove)
        assertEquals(1f, magicMove.backgroundAAlpha)
        assertEquals(0f, magicMove.backgroundBAlpha)
    }

    @Test
    fun `the composition cache does not reuse a frame evaluated before the duration was known`() {
        val context = crossContext()
        val stage = Size(480f, 270f)
        val unknown = cache.deckClockFor(crossRoot(true, 0f, 0f)).copy(effMs = 0f)
        val known = unknown.copy(effMs = 550f)

        // A 0 ms clock reads as finished; the same t once the duration is known must not.
        assertEquals(1f, assertNotNull(context.evaluateComposition(unknown, stage).magicMove).backgroundBAlpha)
        assertEquals(0f, assertNotNull(context.evaluateComposition(known, stage).magicMove).backgroundBAlpha)
    }

    private fun crossContext(): ActiveCrossSlideContext {
        val slideA = doc.slides[0]
        val slideB = doc.slides[1]
        return ActiveCrossSlideContext(
            fromSlide = slideA,
            toSlide = slideB,
            transitionSpec = assertNotNull(slideA.transition),
            transitionV2 = SlideTransitionV2.MagicMove(),
            plan = cache.transitionPlan(slideA.id, slideB.id),
            matchedPairs = cache.matchedPairs(slideA.id, slideB.id),
            isMagicMoveActive = true,
            reducedMotion = false,
        )
    }
}
