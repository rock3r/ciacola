package dev.sebastiano.ciacola.document.render

import dev.bnorm.storyboard.Storyboard
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.DeliveryBy
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ParticleEmitterSpec
import dev.sebastiano.ciacola.document.ParticleFieldKinds
import dev.sebastiano.ciacola.document.ParticleFieldSpec
import dev.sebastiano.ciacola.document.ParticlesPayload
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.Stagger
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import dev.sebastiano.ciacola.document.Vec2
import dev.sebastiano.ciacola.document.render.BuildTimingDragNodeRecompositionTest.Counted
import dev.sebastiano.ciacola.inspector.StageInspectionRegistry
import dev.sebastiano.ciacola.sim.SimAppearance
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * A particles system reads the slide's nodes for its goal texts, and the segment plan for the time
 * its simulation starts. A drag on another node's bar changes neither, so it must not recompose the
 * system or build its simulation again. A drag or edit that does change them must still reach it.
 */
class ParticlesTimingDragTest {

    private val burst = ParticleEmitterSpec(id = "e", at = Vec2(200.0, 150.0), rate = 200.0, speed = 200.0, spread = 360.0, size = 16.0, colors = listOf("accent"))

    private fun sparks(payload: ParticlesPayload = ParticlesPayload(seed = 5, emitters = listOf(burst))) = NodeSpec(
        id = "sparks",
        frame = FrameSpec(700.0, 500.0, 400.0, 300.0),
        particles = payload,
        builds = listOf(Build.Enter(beat = 1, effect = "dissolve", durationMs = 300)),
    )

    /** Particles that fly to the letters of the text `goal`. */
    private val seekers = sparks(
        ParticlesPayload(
            seed = 5,
            emitters = listOf(burst),
            fields = listOf(ParticleFieldSpec(id = "f", kind = ParticleFieldKinds.GOAL, target = "goal")),
        ),
    )

    private fun text(id: String, y: Double, builds: List<Build> = emptyList()) =
        NodeSpec(id = id, frame = FrameSpec(100.0, y, 500.0, 100.0), text = TextPayload(value = RichTextValue.Plain("Text $id")), builds = builds)

    /** The text whose bar is dragged. It enters on the same step as the particles. */
    private val line = text("line", 850.0, listOf(Build.Enter(beat = 1, effect = "dissolve", durationMs = 300)))

    /** A slide with three steps. [startMs] moves the starts of builds on step 1, by node id. */
    private fun doc(vararg nodes: NodeSpec, startMs: Map<String, Int> = emptyMap()) = DeckDocument(
        id = "drag-particles",
        title = "Drag particles",
        defaultTheme = "dark",
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
        slides = listOf(
            SlideSpec(
                id = "s0",
                beats = List(3) { b -> if (b == 1 && startMs.isNotEmpty()) BeatSpec(stagger = Stagger(manual = startMs)) else BeatSpec() },
                nodes = nodes.toList(),
            ),
        ),
    )

    private fun lineMoves(vararg nodes: NodeSpec) = (1..DRAG_MOVES).map { doc(*nodes, startMs = mapOf("line" to it * 25)) }

    private fun DeckDocument.afterIntro(delayMs: Int? = null): DeckDocument = copy(
        slides = listOf(
            SlideSpec(
                id = "intro",
                nodes = listOf(text("title", 300.0)),
                transition = TransitionSpec(type = TransitionType.Dissolve, delayMs = delayMs, durationMs = 500),
            ),
        ) + slides,
    )

    private fun stack(vararg children: NodeSpec, builds: List<Build> = emptyList()) = NodeSpec(
        id = "box",
        frame = FrameSpec(0.0, 0.0, 1920.0, 1080.0),
        stack = ContainerPayload(children = children.toList()),
        builds = builds,
    )

    private fun Counted.runtime(): ParticleRuntime = harness.onUiThread {
        assertNotNull(
            harness.session.retainedOrNull<ParticleRuntimeHolder>(particleRuntimeKey("s0", "sparks"))?.runtime,
            "the stage runs the particles: $counts",
        )
    }

    private fun Map<String, Int>.nodes(): Set<String> = keys.filterTo(HashSet()) { it.startsWith("node:") }

    /** With reduced motion a system shows one fixed state on each step, so two stages can be compared. */
    private val stillConfig = DocumentRenderConfig(baseDensity = 1f, fontsDir = bundledFontsDirPath(), reducedMotion = true)

    private fun freshStill(document: DeckDocument, index: Storyboard.Index): RenderedFrame =
        DocumentStageHarness(
            initialDocument = document,
            initialConfig = stillConfig,
            initialIndex = index,
            inspectionRegistry = StageInspectionRegistry(),
        ).use { it.settle(4) }

    @Test
    fun `moving another node's build or the transition in recomposes no particles`() {
        val drags = mapOf(
            "build" to Triple(0, doc(sparks(), line), lineMoves(sparks(), line)),
            "build with a goal text" to
                Triple(0, doc(seekers, text("goal", 100.0), line), lineMoves(seekers, text("goal", 100.0), line)),
            "transition in" to
                Triple(1, doc(sparks(), line).afterIntro(), (1..DRAG_MOVES).map { doc(sparks(), line).afterIntro(delayMs = it * 25) }),
        )
        for ((name, drag) in drags) {
            val (scene, initial, moves) = drag
            for (beat in listOf(0, 2)) {
                Counted(initial, Storyboard.Index(scene, beat)).use { stage ->
                    assertTrue((stage.counts["node:sparks"] ?: 0) > 0, "the stage composes the particles: ${stage.counts}")
                    val runtime = stage.runtime()
                    val recomposed = stage.drag(moves)

                    assertEquals(emptySet<String>(), recomposed.nodes(), "$name at beat $beat recomposes no node: $recomposed")
                    assertSame(runtime, stage.runtime(), "$name at beat $beat keeps the simulation")
                }
            }
        }
    }

    /** A container passes new timing on when it composes, so it still does. What it holds does not. */
    @Test
    fun `moving another node's build recomposes no particles or text inside a container`() {
        val row = NodeSpec(
            id = "box",
            frame = FrameSpec(0.0, 0.0, 1920.0, 1080.0),
            row = ContainerPayload(children = listOf(sparks(), text("label", 100.0))),
        )
        for (box in listOf(stack(sparks(), text("label", 100.0)), row)) {
            Counted(doc(box, line), Storyboard.Index(0, 2)).use { stage ->
                val runtime = stage.runtime()
                val recomposed = stage.drag(lineMoves(box, line))

                assertEquals(emptySet<String>(), recomposed.nodes() - "node:box", "only the container may compose: $recomposed")
                assertSame(runtime, stage.runtime(), "the simulation stays")
            }
        }
    }

    @Test
    fun `mid step moving another node's build recomposes no particles`() {
        Counted(doc(sparks(), line), Storyboard.Index(0, 0)).use { stage ->
            val h = stage.harness
            val from = h.onUiThread { h.valueStateIndex(sceneIndex = 0, frameIndex = 0) }
            h.seekSegment(from, fraction = 0.5f, rebuildScene = false)
            val runtime = stage.runtime()
            val recomposed = stage.drag(lineMoves(sparks(), line))

            assertTrue("node:sparks" !in recomposed, "the particles skip the drag: $recomposed")
            assertSame(runtime, stage.runtime(), "the simulation stays")
        }
    }

    /** The slide's arrival plays the simulation at 1x. A drag during it must not hold or restart it. */
    @Test
    fun `during the transition in a drag leaves the simulation running at 1x`() {
        val shown = sparks().copy(builds = emptyList())
        Counted(doc(shown, line).afterIntro(), Storyboard.Index(0, 0)).use { stage ->
            val h = stage.harness
            val from = h.onUiThread { h.crossFromStateIndex(0) }
            h.seekSegment(from, fraction = 0.4f, rebuildScene = false)
            val runtime = stage.runtime()
            val before = h.onUiThread { runtime.clock.simMs }
            assertEquals(SimAppearance.SLIDE_START, runtime.appearance)
            assertEquals(-300.0, before, 1.0, "200 ms into the 500 ms transition")

            val recomposed = stage.drag(lineMoves(shown, line).map { it.afterIntro() })
            assertTrue("node:sparks" !in recomposed, "the particles skip the drag: $recomposed")
            assertSame(runtime, stage.runtime(), "the simulation stays")

            h.seekSegment(from, fraction = 0.8f, rebuildScene = false)
            assertEquals(200.0, h.onUiThread { runtime.clock.simMs } - before, 1.0, "200 ms of transition play 200 ms of simulation")
        }
    }

    @Test
    fun `moving the particles' own entrance moves the start of their simulation`() {
        for (beat in listOf(0, 2)) {
            Counted(doc(sparks(), line), Storyboard.Index(0, beat)).use { stage ->
                assertEquals(SimAppearance(beat = 1, delayMs = 0), stage.runtime().appearance)
                val recomposed = stage.drag(listOf(doc(sparks(), line, startMs = mapOf("sparks" to 250))))

                assertEquals(setOf("node:sparks"), recomposed.nodes(), "only the particles compose: $recomposed")
                assertEquals(SimAppearance(beat = 1, delayMs = 250), stage.runtime().appearance, "at beat $beat")
            }
        }
    }

    @Test
    fun `moving the entrance of the particles' container moves the start of their simulation`() {
        val inner = sparks().copy(builds = emptyList())
        for (by in listOf(DeliveryBy.Whole, DeliveryBy.Child)) {
            val box = stack(inner, builds = listOf(Build.Enter(beat = 1, effect = "dissolve", by = by, durationMs = 300)))
            Counted(doc(box, line), Storyboard.Index(0, 2)).use { stage ->
                val before = stage.runtime().appearance
                val moved = box.copy(builds = listOf(Build.Enter(beat = 1, effect = "dissolve", by = by, durationMs = 300, delayMs = 200)))
                stage.drag(listOf(doc(moved, line)))

                assertEquals(before.copy(delayMs = before.delayMs + 200), stage.runtime().appearance, "delivery by $by")
            }
        }
    }

    @Test
    fun `new particles, a new size and a new theme still show after a drag`() {
        val index = Storyboard.Index(0, 2)
        val moved = mapOf("line" to 100)
        val base = doc(sparks(), line, startMs = moved)
        val edits = mapOf(
            "payload" to doc(sparks(ParticlesPayload(seed = 9, emitters = listOf(burst.copy(size = 40.0)))), line, startMs = moved),
            "size" to doc(sparks().copy(frame = FrameSpec(700.0, 200.0, 800.0, 600.0)), line, startMs = moved),
            "theme" to base.copy(themes = mapOf("dark" to DeckThemeSpec(preset = "stageLight"))),
        )
        for ((name, edited) in edits) {
            Counted(doc(sparks(), line), index, stillConfig).use { stage ->
                stage.drag(listOf(base))
                val before = stage.harness.settle(2)
                val runtime = stage.runtime()
                val recomposed = stage.drag(listOf(edited))

                assertTrue("node:sparks" in recomposed, "$name reaches the particles: $recomposed")
                assertNotSame(runtime, stage.runtime(), "$name builds a new simulation")
                val after = stage.harness.settle(2)
                assertTrue(diffFrames(before, after).differingPixels > 0, "$name shows on the stage")
                assertFramesEqual(freshStill(edited, index), after, "$name: the stage draws the new document")
            }
        }
    }

    @Test
    fun `reduced motion still reaches the particles after a drag`() {
        val index = Storyboard.Index(0, 2)
        val moved = doc(sparks(), line, startMs = mapOf("line" to 100))
        Counted(doc(sparks(), line), index).use { stage ->
            stage.drag(listOf(moved))
            val before = stage.counts["node:sparks"]
            stage.harness.config = stillConfig
            val still = stage.harness.settle(4)

            assertNotEquals(before, stage.counts["node:sparks"], "the particles compose")
            assertFramesEqual(freshStill(moved, index), still, "the stage draws the fixed state")
            assertFramesEqual(still, stage.harness.settle(10), "the particles stand still")
        }
    }

    @Test
    fun `a goal text that moves or changes takes the particles with it after a drag`() {
        val index = Storyboard.Index(0, 2)
        val goal = text("goal", 100.0)
        val moved = mapOf("line" to 100)
        val edits = mapOf(
            "position" to goal.copy(frame = FrameSpec(900.0, 300.0, 500.0, 100.0)),
            "text" to goal.copy(text = TextPayload(value = RichTextValue.Plain("Other words"))),
        )
        for ((name, edit) in edits) {
            val edited = doc(seekers, edit, line, startMs = moved)
            Counted(doc(seekers, goal, line), index, stillConfig).use { stage ->
                stage.drag(listOf(doc(seekers, goal, line, startMs = moved)))
                val runtime = stage.runtime()
                val recomposed = stage.drag(listOf(edited))

                assertTrue("node:sparks" in recomposed, "the new $name reaches the particles: $recomposed")
                assertNotSame(runtime, stage.runtime(), "the new $name builds a new simulation")
                assertFramesEqual(freshStill(edited, index), stage.harness.settle(2), "the particles fly to the new $name")
            }
        }
    }

    /** The goal inside a container moves with it, though the text's own node does not change. */
    @Test
    fun `moving the container of a goal text takes the particles with it`() {
        val index = Storyboard.Index(0, 2)
        fun at(x: Double) = doc(
            seekers,
            NodeSpec(id = "box", frame = FrameSpec(x, 50.0, 800.0, 300.0), stack = ContainerPayload(children = listOf(text("goal", 20.0)))),
        )
        Counted(at(0.0), index, stillConfig).use { stage ->
            val recomposed = stage.drag(listOf(at(600.0)))

            assertTrue("node:sparks" in recomposed, "the move reaches the particles: $recomposed")
            assertFramesEqual(freshStill(at(600.0), index), stage.harness.settle(2), "the particles fly to the new place")
        }
    }

    @Test
    fun `moving the goal text's own build keeps the simulation`() {
        fun goal(delayMs: Int) = text("goal", 100.0, listOf(Build.Enter(beat = 1, effect = "dissolve", durationMs = 300, delayMs = delayMs)))
        Counted(doc(seekers, goal(0)), Storyboard.Index(0, 2)).use { stage ->
            val runtime = stage.runtime()
            val recomposed = stage.drag((1..DRAG_MOVES).map { doc(seekers, goal(it * 25)) })

            assertEquals(setOf("node:goal"), recomposed.nodes(), "only the dragged text composes: $recomposed")
            assertSame(runtime, stage.runtime(), "when the text enters does not change where its letters are")
        }
    }

    private companion object {
        const val DRAG_MOVES = 4
    }
}
