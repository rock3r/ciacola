package dev.sebastiano.ciacola.document.render

import androidx.compose.animation.core.AnimationVector
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.AnimationVector2D
import androidx.compose.animation.core.AnimationVector3D
import androidx.compose.animation.core.AnimationVector4D
import androidx.compose.animation.core.TargetBasedAnimation
import androidx.compose.animation.core.Transition
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import dev.bnorm.storyboard.AdvanceDirection
import dev.bnorm.storyboard.easel.Animatic
import dev.bnorm.storyboard.easel.SegmentValueChangeMemo
import dev.bnorm.storyboard.easel.effectiveSegmentDurationNanos
import dev.sebastiano.ciacola.document.DeckClock
import dev.sebastiano.ciacola.document.DeckDecodeResult
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentCodec
import dev.sebastiano.ciacola.document.DeckSpecimenRegistry
import dev.sebastiano.ciacola.document.DocSegment
import dev.sebastiano.ciacola.document.RootSegment
import dev.sebastiano.ciacola.document.rootSegment
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.launch

/**
 * [DeckClockReader] caches the live clock that every animated node reads in every frame. These
 * tests mount a real document deck, play it forward and backward, seek it and edit it, and check on
 * every frame (and inside the draw pass) that the cached clock equals the clock that the code before
 * the cache computed: a fresh [RootSegment] from a full walk of the transition tree, mapped by
 * [deckClockFor].
 */
class DeckClockReaderTest {

    private fun decode(json: String): DeckDocument =
        assertIs<DeckDecodeResult.Success>(DeckDocumentCodec.decode(json)).document

    private val doc = decode(deckJson(secondSlideId = "b"))

    private fun cacheFor(document: DeckDocument) = DocumentRenderCache(
        document = document,
        reducedMotion = false,
        specimens = DeckSpecimenRegistry.Empty,
        themeName = null,
    )

    /** Compares the cached reader with the uncached reference at one point in time. */
    private class ClockChecker(private val transition: Transition<*>, cache: DocumentRenderCache) {
        var cache: DocumentRenderCache = cache
        val reader = DeckClockReader(transition, cache)
        private val memo = SegmentValueChangeMemo()
        var checks = 0
        var activeChecks = 0
        val segmentKinds = mutableSetOf<String>()

        fun check(where: String): DeckClock? {
            val expected = referenceRootSegment(transition)?.let(cache::deckClockFor)
            reader.cache = cache
            val actual = reader.read()
            assertEquals(expected, actual, "Cached clock differs from the uncached clock ($where)")
            // Every node in a frame reads the clock: each read must return the same value.
            repeat(3) { assertSame(actual, reader.read(), "Repeated read in one frame changed ($where)") }
            val referenceNanos = transition.referenceEffectiveNanos()
            assertEquals(referenceNanos, transition.effectiveSegmentDurationNanos(), "Walk differs ($where)")
            assertEquals(referenceNanos, transition.effectiveSegmentDurationNanos(memo), "Memo walk differs ($where)")
            assertEquals(referenceRootSegment(transition), transition.rootSegment(memo), "Root segment differs ($where)")
            checks++
            if (actual != null && !actual.isResting) {
                activeChecks++
                segmentKinds += actual.segment::class.simpleName.orEmpty()
            }
            return actual
        }
    }

    private fun DocumentStageHarness.playUntilDone(checker: ClockChecker, start: suspend Animatic.() -> Unit) =
        onUiThread {
            val job = scope.launch { animatic.start() }
            var steps = 0
            while (!job.isCompleted && steps++ < 600) {
                renderStep(8_000_000L)
                checker.check("after frame $steps")
            }
            assertTrue(job.isCompleted, "Navigation did not finish")
        }

    private fun withHarness(block: DocumentStageHarness.(ClockChecker) -> Unit) {
        var checker: ClockChecker? = null
        DocumentStageHarness(
            initialDocument = doc,
            // Also check inside the draw pass of each frame, where most nodes read the clock.
            extraOverlayContent = { _, _ ->
                Box(Modifier.fillMaxSize().drawBehind { checker?.check("draw pass") })
            },
        ).use { harness ->
            val created = harness.onUiThread { ClockChecker(harness.animatic.transition, cacheFor(doc)) }
            checker = created
            harness.block(created)
        }
    }

    @Test
    fun `cached clock equals the uncached clock while playing forward and backward`() = withHarness { checker ->
        repeat(4) { playUntilDone(checker) { advance(AdvanceDirection.Forward) } }
        repeat(4) { playUntilDone(checker) { advance(AdvanceDirection.Backward) } }

        assertTrue(checker.activeChecks > 100, "Too few active frames checked: ${checker.activeChecks}")
        assertTrue(
            checker.segmentKinds.containsAll(listOf("Beat", "Cross", "Entrance")),
            "Expected beats, slide changes and entrances, saw ${checker.segmentKinds}",
        )
    }

    @Test
    fun `cached clock equals the uncached clock when a transition reverses mid-flight`() = withHarness { checker ->
        playUntilDone(checker) { advance(AdvanceDirection.Forward) }
        onUiThread {
            val forward = scope.launch { animatic.advance(AdvanceDirection.Forward) }
            repeat(12) {
                renderStep(8_000_000L)
                checker.check("forward frame $it")
            }
            assertTrue(!forward.isCompleted, "The slide change finished before the reversal")
        }
        playUntilDone(checker) { advance(AdvanceDirection.Backward) }
        assertTrue(checker.segmentKinds.contains("Cross"), "Expected a slide change, saw ${checker.segmentKinds}")
    }

    @Test
    fun `cached clock equals the uncached clock across seeks, including a repeated seek`() = withHarness { checker ->
        val lastState = animatic.stateDescriptors.last().stateIndex
        for (state in 0 until lastState) {
            for (fraction in listOf(0f, 0.25f, 0.5f, 0.5f, 0.999f, 1f)) {
                seekSegment(state, fraction)
                onUiThread { checker.check("seek $state at $fraction") }
            }
        }
        // Seek backward through the deck too.
        for (state in (0 until lastState).reversed()) {
            seekSegment(state, 0.75f)
            onUiThread { checker.check("backward seek $state") }
        }
        assertTrue(
            checker.segmentKinds.containsAll(listOf("Beat", "Cross", "Entrance")),
            "Expected beats, slide changes and entrances, saw ${checker.segmentKinds}",
        )
    }

    @Test
    fun `a deck edit replaces the cached clock even when the transition does not move`() = withHarness { checker ->
        seekSegment(crossFromStateIndex(0), 0.5f)
        val before = onUiThread { checker.check("before the edit") }
        assertEquals(DocSegment.Cross("a", "b"), before?.segment)

        // The edit renames the second slide. The transition stays where it is, so only the new
        // render cache (the host builds one per document) can change the clock.
        checker.cache = cacheFor(decode(deckJson(secondSlideId = "b-renamed")))
        val after = onUiThread { checker.check("after the edit") }
        assertEquals(DocSegment.Cross("a", "b-renamed"), after?.segment)
        assertNotEquals(before, after)

        // And back again: the old document gives the old clock.
        checker.cache = cacheFor(doc)
        assertEquals(before, onUiThread { checker.check("after undo") })
    }

    @Test
    fun `a deck edit is seen on the first read after it, mid-segment and at rest`() = withHarness { checker ->
        val edited = cacheFor(decode(deckJson(secondSlideId = "b-renamed")))
        playUntilDone(checker) { advance(AdvanceDirection.Forward) }
        playUntilDone(checker) { advance(AdvanceDirection.Forward) }
        // At rest on the second slide.
        val resting = onUiThread { checker.check("at rest") }
        assertEquals("b", (resting?.segment as? DocSegment.Rest)?.slideId)
        checker.cache = edited
        val restingEdited = onUiThread { checker.check("at rest, edited") }
        assertEquals("b-renamed", (restingEdited?.segment as? DocSegment.Rest)?.slideId)
    }

    private companion object {
        fun deckJson(secondSlideId: String) = """
            {
              "format": 1, "id": "clock-reader", "title": "Clock reader",
              "stage": { "width": 480, "height": 270 },
              "slides": [
                {
                  "id": "a", "background": "#F5E960", "beats": [{}, {}],
                  "nodes": [
                    {
                      "id": "headline", "frame": { "x": 20, "y": 100, "w": 440, "h": 60 },
                      "text": { "value": "Hello" },
                      "builds": [{ "kind": "change", "beat": 1, "durationMs": 400, "set": { "opacity": 0.5 } }]
                    },
                    {
                      "id": "box", "frame": { "x": 20, "y": 200, "w": 100, "h": 40 },
                      "shape": { "geometry": "rect", "fill": "#3B82F6" },
                      "builds": [{ "kind": "enter", "beat": 1, "effect": "fade", "durationMs": 250 }]
                    }
                  ],
                  "transition": { "type": "magicMove", "durationMs": 550 }
                },
                {
                  "id": "$secondSlideId", "beats": [{}, {}],
                  "nodes": [
                    { "id": "headline", "frame": { "x": 20, "y": 10, "w": 440, "h": 40 }, "text": { "value": "Hello" } },
                    {
                      "id": "late", "frame": { "x": 20, "y": 120, "w": 200, "h": 40 },
                      "text": { "value": "Later" },
                      "builds": [{ "kind": "enter", "beat": 0, "effect": "fade", "durationMs": 300 }]
                    }
                  ],
                  "transition": { "type": "push", "durationMs": 300 }
                },
                {
                  "id": "c", "beats": [{}],
                  "nodes": [{ "id": "end", "frame": { "x": 20, "y": 20, "w": 200, "h": 40 }, "text": { "value": "End" } }]
                }
              ]
            }
        """.trimIndent()

        /** The root segment as the code before the cache computed it. */
        @Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")
        fun referenceRootSegment(transition: Transition<*>): RootSegment? {
            var root: Transition<*> = transition
            while (root.parentTransition != null) root = root.parentTransition!!
            val current = root.currentState as? Animatic.State<*> ?: return null
            val target = root.targetState as? Animatic.State<*> ?: return null
            if (current.index == target.index) {
                return RootSegment(from = current.index, to = target.index, active = false, playMs = 0f, effMs = 0f)
            }
            val effectiveNanos = root.referenceEffectiveNanos().takeIf { it > 0L } ?: root.totalDurationNanos
            return RootSegment(
                from = current.index,
                to = target.index,
                active = true,
                playMs = root.playTimeNanos / 1_000_000f,
                effMs = effectiveNanos / 1_000_000f,
            )
        }

        /** The transition-tree walk as it was before: every animation, every vector compared. */
        fun Transition<*>.referenceEffectiveNanos(): Long {
            if (currentState == targetState) return 0L
            var longest = 0L
            for (state in animations) {
                if (state.animation.referenceChanges()) longest = maxOf(longest, state.animation.durationNanos)
            }
            for (child in transitions) longest = maxOf(longest, child.referenceEffectiveNanos())
            return longest
        }

        private fun <T, V : AnimationVector> TargetBasedAnimation<T, V>.referenceChanges(): Boolean {
            val from = typeConverter.convertToVector(initialValue).components()
            val to = typeConverter.convertToVector(targetValue).components()
            return from.indices.any { abs(from[it] - to[it]) > 1e-3f }
        }

        private fun AnimationVector.components(): FloatArray = when (this) {
            is AnimationVector1D -> floatArrayOf(value)
            is AnimationVector2D -> floatArrayOf(v1, v2)
            is AnimationVector3D -> floatArrayOf(v1, v2, v3)
            is AnimationVector4D -> floatArrayOf(v1, v2, v3, v4)
        }
    }
}
