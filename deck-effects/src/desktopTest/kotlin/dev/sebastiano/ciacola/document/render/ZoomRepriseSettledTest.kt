package dev.sebastiano.ciacola.document.render

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import dev.bnorm.storyboard.Storyboard
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.ConnectorPayload
import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.LoupePayload
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ParticleEmitterSpec
import dev.sebastiano.ciacola.document.ParticlesPayload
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
import dev.sebastiano.ciacola.document.ZoomPayload
import dev.sebastiano.ciacola.document.deckSpecimens
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** A reprise looks exactly like its hub resting on the hub's last beat. */
class ZoomRepriseSettledTest {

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
}
