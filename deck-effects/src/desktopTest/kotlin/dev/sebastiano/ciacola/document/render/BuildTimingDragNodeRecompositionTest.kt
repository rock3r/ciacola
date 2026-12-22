package dev.sebastiano.ciacola.document.render

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import dev.bnorm.storyboard.Storyboard
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckClock
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DocSegment
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.Phases
import dev.sebastiano.ciacola.document.RenderSession
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SegmentPlan
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.SpecimenPayload
import dev.sebastiano.ciacola.document.Stagger
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.Timing
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import dev.sebastiano.ciacola.document.deckSpecimens
import dev.sebastiano.ciacola.inspector.StageInspectionRegistry
import dev.sebastiano.ciacola.theme.DeckThemes
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotSame
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * A drag on a Timeline bar writes a build's start on every pointer move: a beat's stagger offset,
 * or the build's own delay. The stage gets a new document each time. Only the nodes whose own spec
 * changed may recompose. The others read the new timing in layout and draw, through their
 * evaluation cache, so the stage still draws what the new timing says.
 */
class BuildTimingDragNodeRecompositionTest {

    private fun line(id: String, y: Double, beat: Int, changeDelayMs: Int? = null) = NodeSpec(
        id = id,
        frame = FrameSpec(500.0, y, 800.0, 80.0),
        text = TextPayload(value = RichTextValue.Plain("Line $id")),
        builds = listOfNotNull(
            Build.Enter(beat = beat, effect = "dissolve", durationMs = 300),
            changeDelayMs?.let { Build.Change(beat = 5, set = buildJsonObject { put("opacity", JsonPrimitive(0.5)) }, delayMs = it, durationMs = 300) },
        ),
    )

    /** A slide like the bundled talk's "Why Markdown": a title, then one line per step. */
    private fun doc(manualMs: Int? = null, changeDelayMs: Int = 100) = DeckDocument(
        id = "drag-recomp",
        title = "Drag recomposition",
        defaultTheme = "dark",
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
        slides = listOf(
            SlideSpec(
                id = "s0",
                beats = List(6) { b ->
                    if (b == 1 && manualMs != null) BeatSpec(stagger = Stagger(manual = mapOf("a" to manualMs))) else BeatSpec()
                },
                nodes = listOf(
                    NodeSpec(id = "title", frame = FrameSpec(400.0, 200.0, 800.0, 120.0), text = TextPayload(value = RichTextValue.Plain("Title"))),
                    line("a", 450.0, beat = 1, changeDelayMs = changeDelayMs),
                    line("b", 550.0, beat = 2),
                    line("c", 650.0, beat = 3),
                    line("d", 750.0, beat = 4),
                ),
            ),
        ),
    )

    /**
     * [doc] with a dissolve to a second slide. A drag on the transition's bar writes its delay, and a
     * drag on an element's transition bar writes that element's stagger offset ([manualMs] for `a`).
     */
    private fun transitionDoc(delayMs: Int? = null, manualMs: Int? = null): DeckDocument {
        val transition = TransitionSpec(
            type = TransitionType.Dissolve,
            delayMs = delayMs,
            durationMs = 500,
            stagger = manualMs?.let { Stagger(manual = mapOf("a" to it)) },
        )
        val nextLine = NodeSpec(id = "next", frame = FrameSpec(400.0, 200.0, 800.0, 120.0), text = TextPayload(value = RichTextValue.Plain("Next")))
        val next = SlideSpec(id = "s1", nodes = listOf(nextLine))
        return doc().let { d -> d.copy(slides = d.slides.map { it.copy(transition = transition) } + next) }
    }

    /** A bar that a declared track grows on beat 1, so it draws a value it reads while it composes. */
    private val specimenConfig = DocumentRenderConfig(
        baseDensity = 1f,
        fontsDir = bundledFontsDirPath(),
        specimens = deckSpecimens {
            specimen("drag.bar") {
                val grow = track("grow", beat = 1, durationMs = 300)
                content { Box(Modifier.fillMaxHeight().fillMaxWidth(grow()).background(Color(0xFF14B8A6))) }
            }
        },
    )

    /** [this] with a specimen on the first slide that enters on beat 1, [startMs] into the beat. */
    private fun DeckDocument.withSpecimen(startMs: Int? = null): DeckDocument {
        val specimen = NodeSpec(
            id = "spec",
            frame = FrameSpec(500.0, 850.0, 400.0, 100.0),
            specimen = SpecimenPayload(ref = "drag.bar"),
            builds = listOf(Build.Enter(beat = 1, effect = "dissolve", durationMs = 300)),
        )
        val first = slides[0]
        val beats = if (startMs == null) {
            first.beats
        } else {
            first.beats.mapIndexed { i, b -> if (i == 1) b.copy(stagger = Stagger(manual = mapOf("spec" to startMs))) else b }
        }
        return copy(slides = listOf(first.copy(beats = beats, nodes = first.nodes + specimen)) + slides.drop(1))
    }

    private class Counted(
        initial: DeckDocument,
        index: Storyboard.Index,
        config: DocumentRenderConfig = DocumentRenderConfig(baseDensity = 1f, fontsDir = bundledFontsDirPath()),
    ) : AutoCloseable {
        val counts = LinkedHashMap<String, Int>()
        val harness = DocumentStageHarness(
            initialDocument = initial,
            initialConfig = config,
            initialIndex = index,
            inspectionRegistry = StageInspectionRegistry(),
            nodeRecompositionObserver = { key -> counts[key] = (counts[key] ?: 0) + 1 },
        )

        /** Writes each document of [moves] as one pointer move does, and returns what recomposed. */
        fun drag(moves: List<DeckDocument>): Map<String, Int> {
            val before = harness.onUiThread { counts.toMap() }
            for (next in moves) {
                harness.onUiThread { harness.store.edit("Move animation start") { next } }
                harness.settle(2)
            }
            return harness.onUiThread { counts.filter { (k, v) -> v != before[k] }.mapValues { (k, v) -> v - (before[k] ?: 0) } }
        }

        override fun close() = harness.close()
    }

    private fun freshFrame(
        document: DeckDocument,
        index: Storyboard.Index,
        config: DocumentRenderConfig = DocumentRenderConfig(baseDensity = 1f, fontsDir = bundledFontsDirPath()),
    ): RenderedFrame =
        DocumentStageHarness(
            initialDocument = document,
            initialConfig = config,
            initialIndex = index,
            inspectionRegistry = StageInspectionRegistry(),
        ).use { it.settle(4) }

    @Test
    fun `moving a build start on a step's stagger recomposes no node`() {
        for (beat in listOf(0, 2)) {
            val index = Storyboard.Index(0, beat)
            val moves = (1..DRAG_MOVES).map { doc(manualMs = it * 25) }
            Counted(doc(), index).use { stage ->
                val recomposed = stage.drag(moves)

                val nodes = recomposed.keys.filter { it.startsWith("node:") }
                assertTrue(nodes.isEmpty(), "at beat $beat, $DRAG_MOVES moves recompose no node: $recomposed")
                assertFramesEqual(freshFrame(moves.last(), index), stage.harness.settle(2), "at beat $beat the stage draws the new timing")
            }
        }
    }

    @Test
    fun `moving a step's phase timing recomposes no node`() {
        val index = Storyboard.Index(0, 2)
        val moves = (1..DRAG_MOVES).map { ms ->
            doc().let { d -> d.copy(slides = d.slides.map { s -> s.copy(beats = s.beats.mapIndexed { i, b -> if (i == 2) b.copy(phases = Phases(enter = Timing(delayMs = ms * 25))) else b }) }) }
        }
        Counted(doc(), index).use { stage ->
            val recomposed = stage.drag(moves)

            assertTrue(recomposed.keys.none { it.startsWith("node:") }, "$DRAG_MOVES moves recompose no node: $recomposed")
        }
    }

    /**
     * A drag on the slide transition's bar writes the transition's delay, which is stored on the
     * slide the stage shows. Before this, the leaves compared the transition too, so each move gave
     * every leaf a new slide and recomposed it.
     */
    @Test
    fun `moving the slide transition's start recomposes no node`() {
        val index = Storyboard.Index(0, 2)
        val moves = (1..DRAG_MOVES).map { transitionDoc(delayMs = it * 25, manualMs = it * 10) }
        Counted(transitionDoc(), index).use { stage ->
            val recomposed = stage.drag(moves)

            assertTrue(recomposed.keys.none { it.startsWith("node:") }, "$DRAG_MOVES moves recompose no node: $recomposed")
        }
        val first = transitionDoc().slides[0]
        assertTrue(DocumentStableRenderInputs.sameOutsideNodesAndTiming(first, transitionDoc(delayMs = 80, manualMs = 20).slides[0]))
        val longer = first.copy(transition = first.transition?.copy(durationMs = 900))
        assertFalse(DocumentStableRenderInputs.sameOutsideNodesAndTiming(first, longer), "a transition's duration is not its start")
    }

    /**
     * A specimen keeps the real clock, because it may read it while it composes. Before this, it also
     * got the live slide and document, so each move of any bar on the slide recomposed it.
     */
    @Test
    fun `moving a build or transition start recomposes no specimen`() {
        val drags = mapOf(
            "stagger" to (doc().withSpecimen() to (1..DRAG_MOVES).map { doc().withSpecimen(startMs = it * 25) }),
            "transition" to (transitionDoc().withSpecimen() to (1..DRAG_MOVES).map { transitionDoc(delayMs = it * 25).withSpecimen() }),
        )
        for ((name, drag) in drags) {
            val (initial, moves) = drag
            for (beat in listOf(0, 2)) {
                val index = Storyboard.Index(0, beat)
                Counted(initial, index, specimenConfig).use { stage ->
                    assertTrue((stage.counts["node:spec"] ?: 0) > 0, "the stage composes the specimen: ${stage.counts}")
                    val recomposed = stage.drag(moves)

                    assertTrue(recomposed.keys.none { it.startsWith("node:") }, "$name at beat $beat recomposes no node: $recomposed")
                    val fresh = freshFrame(moves.last(), index, specimenConfig)
                    assertFramesEqual(fresh, stage.harness.settle(2), "$name at beat $beat: the stage draws the new document")
                }
            }
        }
    }

    @Test
    fun `mid animation the stage draws a specimen's moved start at once`() {
        Counted(doc().withSpecimen(), Storyboard.Index(0, 0), specimenConfig).use { stage ->
            val h = stage.harness
            val from = h.onUiThread { h.valueStateIndex(sceneIndex = 0, frameIndex = 0) }
            val before = h.seekSegment(from, fraction = 0.5f, rebuildScene = false)
            stage.drag(listOf(doc().withSpecimen(startMs = 250)))
            val after = h.renderCurrent()

            // Only the specimen's own frame: line `a` enters on the same beat.
            val inSpecimen = (500 until 900 step 20).any { x -> before.pixelColor(x, 900) != after.pixelColor(x, 900) }
            assertTrue(inSpecimen, "the specimen fades in later as soon as its start moves")
        }
    }

    @Test
    fun `moving a build's own delay recomposes only that node`() {
        val index = Storyboard.Index(0, 0)
        val moves = (1..DRAG_MOVES).map { doc(changeDelayMs = 100 + it * 25) }
        Counted(doc(), index).use { stage ->
            val recomposed = stage.drag(moves)

            assertEquals(setOf("node:a"), recomposed.keys.filter { it.startsWith("node:") }.toSet(), "only the dragged node: $recomposed")
        }
    }

    @Test
    fun `mid animation the stage draws the moved start without recomposing other nodes`() {
        val index = Storyboard.Index(0, 0)
        Counted(doc(), index).use { stage ->
            val h = stage.harness
            val from = h.onUiThread { h.valueStateIndex(sceneIndex = 0, frameIndex = 0) }
            val before = h.seekSegment(from, fraction = 0.5f, rebuildScene = false)
            val recomposed = stage.drag(listOf(doc(manualMs = 250)))
            val after = h.renderCurrent()

            assertTrue(recomposed.keys.none { it.startsWith("node:") && it != "node:a" }, "only the animating node may recompose: $recomposed")
            assertTrue(diffFrames(before, after).differingPixels > 0, "the later start shows on the stage at once")
        }
    }

    @Test
    fun `leaf inputs stay the same object only while beat timing changes`() {
        val inputs = DocumentStableRenderInputs()
        val theme = DeckThemes.stageDark()
        val clock = DeckClock(DocSegment.Rest("s0", 0), t = 0f, effMs = 0f)
        fun ctxOf(d: DeckDocument) = DocumentNodeRenderContext(
            document = d,
            slide = d.slides[0],
            sceneIndex = 0,
            beatIndex = 0,
            structuralClock = clock,
            clockProvider = { clock },
            segmentPlan = SegmentPlan.Empty,
            frameTransition = null,
            session = RenderSession.forStill(d),
            config = DocumentRenderConfig(baseDensity = 1f),
            theme = theme,
            slidePalette = null,
            effectiveSolidBg = null,
            colorResolver = DocumentColorResolver(null, theme),
            fontResolverHandle = null,
            reducedMotion = false,
            stageSize = Size(1920f, 1080f),
            isAnimatedMount = false,
        )

        val first = inputs.normalize(ctxOf(doc()))
        val timed = inputs.normalize(ctxOf(doc(manualMs = 120)))
        assertNotSame(first.slide, timed.slide, "evaluation gets the new timing")
        assertSame(first.leafSlide, timed.leafSlide, "leaves keep the slide while only timing changes")
        assertSame(first.leafDocument, timed.leafDocument, "leaves keep the document while only timing changes")

        val renamed = doc(manualMs = 120).let { d -> d.copy(slides = d.slides.map { it.copy(title = "Renamed") }) }
        val retitled = inputs.normalize(ctxOf(renamed))
        assertNotSame(timed.leafSlide, retitled.leafSlide, "a change outside timing reaches the leaves")

        val moreBeats = doc().let { d -> d.copy(slides = d.slides.map { it.copy(beats = it.beats + BeatSpec()) }) }
        assertFalse(DocumentStableRenderInputs.sameOutsideNodesAndTiming(doc().slides[0], moreBeats.slides[0]), "a new beat is not timing")
    }

    private companion object {
        const val DRAG_MOVES = 8
    }
}
