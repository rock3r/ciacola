package dev.sebastiano.ciacola.document.render

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import dev.bnorm.storyboard.AdvanceDirection
import dev.bnorm.storyboard.Storyboard
import dev.bnorm.storyboard.easel.BackwardNavigation
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.ConnectorPayload
import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.LoupePayload
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ParticleEmitterSpec
import dev.sebastiano.ciacola.document.ParticleFieldKinds
import dev.sebastiano.ciacola.document.ParticleFieldSpec
import dev.sebastiano.ciacola.document.ParticleGravity
import dev.sebastiano.ciacola.document.ParticlePhysics
import dev.sebastiano.ciacola.document.ParticlesPayload
import dev.sebastiano.ciacola.document.PhysicsBodyShapes
import dev.sebastiano.ciacola.document.PhysicsBodySpec
import dev.sebastiano.ciacola.document.RenderPurpose
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SimAction
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.SpecimenPayload
import dev.sebastiano.ciacola.document.StrokeSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import dev.sebastiano.ciacola.document.Vec2
import dev.sebastiano.ciacola.document.ZoomNavigation
import dev.sebastiano.ciacola.document.ZoomPayload
import dev.sebastiano.ciacola.document.deckSpecimens
import dev.sebastiano.ciacola.text.v2.MagicTextV2TestSupport
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** A reprise looks exactly like its hub resting on the hub's last beat. */
class ZoomRepriseSettledTest {

    init {
        // Particles that follow a text need the Compose text stack.
        MagicTextV2TestSupport.ensureComposeRegistered()
    }

    private val trackSeen = CopyOnWriteArrayList<Pair<String, Float>>()

    private val specimens = deckSpecimens {
        specimen("probe") {
            val grow = track("grow", beat = 1, durationMs = 300, curve = Curve.Linear)
            content {
                val t = grow()
                trackSeen += slideId to t
                Box(Modifier.fillMaxSize().background(lerp(Color(0xFF1D4ED8), Color(0xFF10B981), t)))
            }
        }
    }

    private fun box(id: String, x: Double, y: Double, color: String, builds: List<Build> = emptyList()) = NodeSpec(
        id = id,
        frame = FrameSpec(x, y, 60.0, 40.0),
        shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid(color)),
        builds = builds,
    )

    // A hub with three beats and as many kinds of beat-dependent state as fit on one slide.
    private val hub = SlideSpec(
        id = "hub",
        background = Fill.Solid("#0B0D12"),
        beats = listOf(BeatSpec(), BeatSpec(), BeatSpec()),
        nodes = listOf(
            NodeSpec(
                id = "title",
                frame = FrameSpec(20.0, 10.0, 400.0, 40.0),
                text = TextPayload(RichTextValue.Plain("Agenda"), size = 24.0, color = "#FFFFFF"),
                builds = listOf(
                    Build.Change(beat = 1, set = buildJsonObject { put("text", buildJsonObject { put("value", "Agenda, visited") }) }),
                    Build.Change(beat = 2, set = buildJsonObject { put("text", buildJsonObject { put("color", "#FACC15") }) }),
                ),
            ),
            box("gone", 20.0, 60.0, "#EF4444", listOf(Build.Exit(beat = 1, effect = "dissolve"))),
            box("late", 100.0, 60.0, "#22C55E", listOf(Build.Enter(beat = 2, effect = "dissolve"))),
            box("pulsed", 180.0, 60.0, "#A855F7", listOf(Build.Emphasis(beat = 1, effect = "pulse"))),
            box("moved", 260.0, 60.0, "#F97316", listOf(Build.Change(beat = 2, set = buildJsonObject { put("frame", buildJsonObject { put("x", 340) }) }))),
            box("a", 20.0, 280.0, "#64748B"),
            box("b", 300.0, 300.0, "#64748B"),
            NodeSpec(id = "link", connector = ConnectorPayload(from = "a", to = "b", stroke = StrokeSpec(color = "#E2E8F0", width = 4.0))),
            NodeSpec(id = "spec", frame = FrameSpec(20.0, 120.0, 120.0, 80.0), specimen = SpecimenPayload(ref = "probe")),
            NodeSpec(
                id = "sparks",
                frame = FrameSpec(160.0, 120.0, 200.0, 120.0),
                particles = ParticlesPayload(seed = 7, emitters = listOf(ParticleEmitterSpec(id = "e", at = Vec2(100.0, 60.0), rate = 60.0))),
                builds = listOf(Build.Sim(beat = 2, action = SimAction.Stop, target = "e")),
            ),
            NodeSpec(id = "toT", frame = FrameSpec(400.0, 120.0, 192.0, 108.0), zoom = ZoomPayload(target = "t")),
        ),
        transition = TransitionSpec(type = TransitionType.Zoom, via = "toT"),
    )

    private val doc = DeckDocument(
        id = "zoom-reprise-settled",
        stage = compactStage(640, 360),
        slides = listOf(
            hub,
            SlideSpec(id = "t", background = Fill.Solid("#1E3A8A"), transition = TransitionSpec(type = TransitionType.Zoom, direction = "out", via = "toT")),
            SlideSpec(id = "hub-2", reprise = "hub"),
        ),
    )

    private fun harness() = DocumentStageHarness(
        doc,
        initialConfig = DocumentRenderConfig(baseDensity = 1f, specimens = specimens, fontsDir = bundledFontsDirPath()),
        purpose = RenderPurpose.Still,
    )

    @Test
    fun `the reprise renders pixel for pixel like the hub at its last beat`() {
        harness().use { h ->
            val hubFrame = h.jumpAndSettle(Storyboard.Index(0, 2), settleFrames = 6)
            val repriseFrame = h.jumpAndSettle(Storyboard.Index(2, 0), settleFrames = 6)
            var differing = 0
            for (i in 0 until hubFrame.width * hubFrame.height) {
                val o = i * 4
                val d = (0 until 3).maxOf { abs((hubFrame.rgba[o + it].toInt() and 0xFF) - (repriseFrame.rgba[o + it].toInt() and 0xFF)) }
                if (d > 8) differing++
            }
            assertEquals(0, differing, "pixels differing between the hub at its last beat and its reprise")
        }
        // The specimen track that ran on beat 1 reads as finished on both.
        assertTrue(trackSeen.filter { it.first == "hub-2" }.all { it.second == 1f } && trackSeen.any { it.first == "hub-2" }, "$trackSeen")
    }

    @Test
    fun `a reprise arriving through a zoom out is already settled`() {
        harness().use { h ->
            trackSeen.clear()
            h.seekSegment(h.crossFromStateIndex(1), 0.5f, rebuildScene = true)
            val arriving = trackSeen.filter { it.first == "hub-2" }
            assertTrue(arriving.isNotEmpty() && arriving.all { it.second == 1f }, "specimen tracks on the arriving reprise: $arriving")
        }
    }

    @Test
    fun `a specimen that travels to or from a reprise keeps its tracks settled there`() =
        assertTracksSettledWhileTravelling(probeAt(20.0, 120.0))

    @Test
    fun `a specimen in a container that travels to or from a reprise keeps its tracks settled there`() =
        assertTracksSettledWhileTravelling(
            NodeSpec(id = "card", frame = FrameSpec(20.0, 120.0, 200.0, 120.0), stack = ContainerPayload(children = listOf(probeAt(10.0, 10.0)))),
        )

    private fun probeAt(x: Double, y: Double) =
        NodeSpec(id = "spec", frame = FrameSpec(x, y, 120.0, 80.0), specimen = SpecimenPayload(ref = "probe"))

    private fun assertTracksSettledWhileTravelling(node: NodeSpec) {
        val move = TransitionSpec(type = TransitionType.MagicMove, durationMs = 400)
        val deck = doc.copy(
            slides = listOf(
                SlideSpec(id = "hub", beats = listOf(BeatSpec(), BeatSpec()), nodes = listOf(node), transition = move),
                SlideSpec(id = "hub-2", reprise = "hub", transition = move),
                SlideSpec(id = "next", beats = listOf(BeatSpec(), BeatSpec()), nodes = listOf(node)),
            ),
        )
        DocumentStageHarness(
            deck,
            initialConfig = DocumentRenderConfig(baseDensity = 1f, specimens = specimens, fontsDir = bundledFontsDirPath()),
            purpose = RenderPurpose.Still,
        ).use { h ->
            trackSeen.clear()
            h.seekSegment(h.crossFromStateIndex(0), 0.5f, rebuildScene = true)
            val arriving = trackSeen.filter { it.first == "hub-2" }
            assertTrue(arriving.isNotEmpty() && arriving.all { it.second == 1f }, "tracks on the way to the reprise: $arriving")

            // The next slide starts the track over, so halfway there it is on its way from 1 to 0.
            trackSeen.clear()
            h.seekSegment(h.crossFromStateIndex(1), 0.5f, rebuildScene = true)
            assertTrue(trackSeen.any { it.second > 0.02f && it.second < 0.98f }, "tracks on the way from the reprise: $trackSeen")
        }
    }

    @Test
    fun `a specimen without a match keeps its tracks settled while its reprise comes and goes`() =
        assertUnmatchedTracksSettled(probeAt(20.0, 120.0), neighbour = box("other", 20.0, 120.0, "#64748B"))

    @Test
    fun `a specimen without a match in a matched container keeps its tracks settled while its reprise comes and goes`() {
        fun card(child: NodeSpec) =
            NodeSpec(id = "card", frame = FrameSpec(20.0, 120.0, 200.0, 120.0), stack = ContainerPayload(children = listOf(child)))
        assertUnmatchedTracksSettled(card(probeAt(10.0, 10.0)), neighbour = card(box("other", 10.0, 10.0, "#64748B")))
    }

    /** Magic Moves from and to slides with only [neighbour], halfway: the tracks on the reprise of [node]'s slide. */
    private fun assertUnmatchedTracksSettled(node: NodeSpec, neighbour: NodeSpec) {
        val move = TransitionSpec(type = TransitionType.MagicMove, durationMs = 400)
        val deck = doc.copy(
            slides = listOf(
                SlideSpec(id = "hub", beats = listOf(BeatSpec(), BeatSpec()), nodes = listOf(node), transition = move),
                SlideSpec(id = "before", nodes = listOf(neighbour), transition = move),
                SlideSpec(id = "hub-2", reprise = "hub", transition = move),
                SlideSpec(id = "after", nodes = listOf(neighbour)),
            ),
        )
        DocumentStageHarness(
            deck,
            initialConfig = DocumentRenderConfig(baseDensity = 1f, specimens = specimens, fontsDir = bundledFontsDirPath()),
            purpose = RenderPurpose.Still,
        ).use { h ->
            fun tracksCrossingFrom(scene: Int): Set<Float> {
                trackSeen.clear()
                h.seekSegment(h.crossFromStateIndex(scene), 0.5f, rebuildScene = true)
                return trackSeen.filter { it.first == "hub-2" }.map { it.second }.toSet()
            }
            assertEquals(
                mapOf("arriving" to setOf(1f), "leaving" to setOf(1f)),
                mapOf("arriving" to tracksCrossingFrom(1), "leaving" to tracksCrossingFrom(2)),
            )
        }
    }

    @Test
    fun `a reprise keeps what is under a loupe whose lens has left`() {
        val loupe = NodeSpec(
            id = "loupe",
            opacity = 0.8,
            loupe = LoupePayload(target = "under", children = listOf(box("under", 100.0, 100.0, "#22C55E"))),
            builds = listOf(Build.Exit(beat = 1, effect = "dissolve")),
        )
        val deck = doc.copy(
            slides = listOf(
                SlideSpec(id = "hub", background = Fill.Solid("#0B0D12"), beats = listOf(BeatSpec(), BeatSpec()), nodes = listOf(loupe)),
                SlideSpec(id = "hub-2", reprise = "hub"),
            ),
        )
        DocumentStageHarness(deck, purpose = RenderPurpose.Still).use { h ->
            val hubFrame = h.jumpAndSettle(Storyboard.Index(0, 1), settleFrames = 6)
            val repriseFrame = h.jumpAndSettle(Storyboard.Index(1, 0), settleFrames = 6)
            assertTrue(hubFrame.pixelRgba(130, 120)[1] > 120, "the hub draws the box under the loupe")
            assertFramesEqual(hubFrame, repriseFrame, "the reprise looks like the hub at its last beat", tolerance = 8)
        }
    }

    // Particle systems start with their entrance on the hub, and follow the hub's texts and boxes.

    private val red = "#FF0000"
    private val white = "#FFFFFF"

    /** A fountain that keeps emitting: a later moment has more particles, further away. */
    private val fountain = ParticlesPayload(
        seed = 5,
        lifespanMs = 4_000,
        emitters = listOf(
            ParticleEmitterSpec(id = "e", at = Vec2(320.0, 300.0), rate = 40.0, speed = 60.0, spread = 40.0, size = 8.0, colors = listOf(red)),
        ),
    )

    private fun dust(payload: ParticlesPayload, vararg builds: Build) =
        NodeSpec(id = "dust", frame = FrameSpec(0.0, 0.0, 640.0, 360.0), particles = payload, builds = builds.toList())

    private fun enter(beat: Int, delayMs: Int? = null) = Build.Enter(beat = beat, effect = "dissolve", durationMs = 200, delayMs = delayMs)

    private fun exit(beat: Int) = Build.Exit(beat = beat, effect = "dissolve", durationMs = 200)

    private fun word(x: Double = 40.0) = NodeSpec(
        id = "word",
        frame = FrameSpec(x, 40.0, 300.0, 100.0),
        text = TextPayload(RichTextValue.Plain("HI"), size = 60.0, color = white),
        builds = listOf(exit(1)),
    )

    /** The letters of [word] as bodies that wait in place. */
    private val letters = ParticlesPayload(physics = ParticlePhysics(bodies = listOf(PhysicsBodySpec(id = "letters", shape = PhysicsBodyShapes.TEXT, text = "word", held = true))))

    /** A hub with three steps, a section slide, the return to the hub and a last slide. */
    private fun particlesDeck(vararg nodes: NodeSpec, overrides: Map<String, JsonObject> = emptyMap()) = DeckDocument(
        id = "zoom-reprise-particles",
        stage = compactStage(640, 360),
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
        defaultTheme = "dark",
        slides = listOf(
            SlideSpec(id = "hub", background = Fill.Solid("#000000"), beats = List(3) { BeatSpec() }, nodes = nodes.toList()),
            SlideSpec(id = "section", background = Fill.Solid("#000000")),
            SlideSpec(id = "hub-2", reprise = "hub", overrides = overrides),
            SlideSpec(id = "after", background = Fill.Solid("#000000")),
        ),
    )

    private val hubsLastStep = Storyboard.Index(0, 2)
    private val returnSlide = Storyboard.Index(2, 0)

    private fun stills(deck: DeckDocument, vararg at: Storyboard.Index): List<RenderedFrame> =
        DocumentStageHarness(deck, purpose = RenderPurpose.Still).use { h -> at.map { h.jumpAndSettle(it, settleFrames = 6) } }

    /** How many pixels are clearly drawn on the black slide. */
    private fun RenderedFrame.drawn(): Int = countNonMatchingPixels(0, 0, 0, tolerance = 100)

    /** Checks that the return slide of [deck] looks like the hub's last step, and gives that picture. */
    private fun assertReturnsAsTheHubRests(deck: DeckDocument, what: String): RenderedFrame {
        val (hubFrame, returnFrame) = stills(deck, hubsLastStep, returnSlide)
        assertTrue(hubFrame.drawn() > 50, "$what: the hub draws its system (${hubFrame.drawn()} pixels)")
        assertFramesEqual(hubFrame, returnFrame, "$what: the return slide looks like the hub's last step", tolerance = 8)
        return hubFrame
    }

    @Test
    fun `particles that enter on a step of the hub show the same moment on the return slide`() {
        for (beat in 0..2) assertReturnsAsTheHubRests(particlesDeck(dust(fountain, enter(beat))), "enters on step $beat")
        assertReturnsAsTheHubRests(particlesDeck(dust(fountain)), "shown with the slide")
        assertReturnsAsTheHubRests(particlesDeck(dust(fountain, enter(2, delayMs = 5_000))), "enters late on the last step")
        val inStack = NodeSpec(
            id = "stack",
            frame = FrameSpec(0.0, 0.0, 640.0, 360.0),
            stack = ContainerPayload(children = listOf(dust(fountain))),
            builds = listOf(enter(2)),
        )
        assertReturnsAsTheHubRests(particlesDeck(inStack), "enters with its stack")
    }

    @Test
    fun `a body that falls after its entrance is as far on the return slide`() {
        val crate = PhysicsBodySpec(id = "crate", at = Vec2(100.0, 60.0), w = 30.0, h = 30.0, fill = red)
        val falling = ParticlesPayload(gravity = ParticleGravity(strength = 60.0), physics = ParticlePhysics(bodies = listOf(crate)))
        assertReturnsAsTheHubRests(particlesDeck(dust(falling, enter(2))), "a falling body")
    }

    @Test
    fun `particles still fill a word that has left the hub`() {
        val seekers = fountain.copy(fields = listOf(ParticleFieldSpec(id = "goal", kind = ParticleFieldKinds.GOAL, target = "word")))
        val filled = assertReturnsAsTheHubRests(particlesDeck(word(), dust(seekers)), "a goal word")
        val free = stills(particlesDeck(word(), dust(fountain)), hubsLastStep).single()
        assertTrue(diffFrames(filled, free).differingPixels > 50, "control: the word moves the particles")
    }

    @Test
    fun `the letters of a word that has left the hub stay on the return slide`() {
        assertReturnsAsTheHubRests(particlesDeck(word(), dust(letters, enter(2))), "letters")
    }

    @Test
    fun `a body that follows a box stays where the hub has it when the box moves or leaves`() {
        val payload = ParticlesPayload(
            gravity = ParticleGravity(strength = 200.0),
            physics = ParticlePhysics(
                bodies = listOf(
                    PhysicsBodySpec(id = "crate", at = Vec2(130.0, 60.0), w = 30.0, h = 30.0, fill = red, bounce = 0.0),
                    PhysicsBodySpec(id = "shelf", shape = PhysicsBodyShapes.NODE, node = "pad", dynamic = false),
                ),
            ),
        )
        val moves = Build.Change(beat = 1, set = buildJsonObject { put("frame", buildJsonObject { put("x", 400) }) })
        for ((what, build) in listOf("the box moves" to moves, "the box leaves" to exit(1))) {
            val pad = box("pad", 100.0, 200.0, "#64748B", listOf(build))
            val frame = assertReturnsAsTheHubRests(particlesDeck(pad, dust(payload)), what)
            assertTrue(frame.pixelRgba(130, 185)[0] > 200, "$what: control: the body rests on the box's first place")
        }
    }

    @Test
    fun `a system that a step resizes keeps its simulation area`() {
        // Without a place of its own the emitter sits in the middle of the area.
        val centred = fountain.copy(emitters = fountain.emitters.map { it.copy(at = null, spread = 360.0) })
        val resize = Build.Change(beat = 1, set = buildJsonObject { put("frame", buildJsonObject { put("w", 500) }) })
        assertReturnsAsTheHubRests(particlesDeck(dust(centred, resize)), "a resized system")
    }

    @Test
    fun `an override of the return slide wins over the hub in the simulation`() {
        val overrides = mapOf("word" to buildJsonObject { put("frame", buildJsonObject { put("x", 300) }) })
        val (hubFrame, returnFrame) = stills(particlesDeck(word(), dust(letters, enter(2)), overrides = overrides), hubsLastStep, returnSlide)
        val expected = stills(particlesDeck(word(x = 300.0), dust(letters, enter(2))), hubsLastStep).single()
        assertTrue(expected.drawn() > 50 && diffFrames(hubFrame, expected).differingPixels > 50, "control: the letters move with the word")
        assertFramesEqual(expected, returnFrame, "the letters follow the word to the place of the override", tolerance = 8)
    }

    /** How long the return slide's system has run since it appeared. */
    private fun DocumentStageHarness.returnedForMs(): Double = onUiThread {
        val runtime = assertNotNull(session.retainedOrNull<ParticleRuntimeHolder>(particleRuntimeKey("hub-2", "dust"))?.runtime)
        runtime.appearance.localMs(runtime.clock, runtime.clock.simMs)
    }

    private fun DocumentStageHarness.reachTheReturn(way: String) {
        when (way) {
            "a jump" -> jumpAndSettle(returnSlide)
            "a step from the section" -> {
                jumpAndSettle(Storyboard.Index(1, 0))
                advanceToRest(AdvanceDirection.Forward)
            }
            else -> {
                jumpAndSettle(Storyboard.Index(3, 0))
                advanceToRest(AdvanceDirection.Backward)
            }
        }
    }

    @Test
    fun `in a show the particles go on from the hub's last step however the return slide is reached`() {
        // The hub's last step begins 4 s into the slide.
        val starts = listOf(
            dust(fountain) to 4_000.0,
            dust(fountain, enter(1)) to 2_000.0,
            dust(fountain, enter(2)) to 0.0,
            dust(fountain, enter(2, delayMs = 3_000)) to 0.0,
        )
        for ((node, startMs) in starts) {
            for (way in listOf("a jump", "a step from the section", "a step back")) {
                DocumentStageHarness(particlesDeck(node), backwardNavigation = BackwardNavigation.Instant).use { h ->
                    h.reachTheReturn(way)
                    h.settle(2)
                    val arrived = h.returnedForMs()
                    assertTrue(arrived >= startMs - 1 && arrived < startMs + 1_500, "$way: ${node.builds}: $arrived ms, not near $startMs")
                    h.settle(60, stepNanos = 16_000_000L)
                    assertEquals(960.0, h.returnedForMs() - arrived, 50.0, "$way: ${node.builds}: runs on at 1x")
                }
            }
        }
    }

    @Test
    fun `an edit of the entrance on the hub reaches the return slide`() {
        val still = DocumentRenderConfig(baseDensity = 1f, fontsDir = bundledFontsDirPath(), reducedMotion = true)
        val edited = particlesDeck(dust(fountain, enter(2)))
        val expected = DocumentStageHarness(edited, initialConfig = still).use { it.jumpAndSettle(returnSlide) }
        DocumentStageHarness(particlesDeck(dust(fountain, enter(1))), initialConfig = still).use { h ->
            val before = h.jumpAndSettle(returnSlide)
            assertTrue(diffFrames(before, expected).differingPixels > 50, "control: the step of the entrance shows")
            assertTrue(h.onUiThread { h.store.edit("Move entrance") { it.copy(slides = edited.slides) } }, "${h.store.lastRejectedEditErrors}")
            assertFramesEqual(expected, h.settle(4), "the return slide after the edit", tolerance = 8)
        }
    }

    @Test
    fun `an edit of the hub's builds changes only the nodes of the return slide`() {
        fun returned(delayMs: Int) = ZoomNavigation.resolveReprises(particlesDeck(dust(fountain, enter(2, delayMs)))).slides[2]
        assertTrue(DocumentStableRenderInputs.sameOutsideNodes(returned(0), returned(100)))
        assertTrue(DocumentStableRenderInputs.sameOutsideNodesAndTiming(returned(0), returned(100)))
    }
}
