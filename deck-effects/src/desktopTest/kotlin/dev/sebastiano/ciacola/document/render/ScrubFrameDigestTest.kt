package dev.sebastiano.ciacola.document.render

import dev.bnorm.storyboard.AdvanceDirection
import dev.bnorm.storyboard.Storyboard
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.ConnectorPayload
import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.inspector.StageInspectionRegistry
import java.security.MessageDigest
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

/**
 * Digests the frames a slide with many kinds of build draws while it is scrubbed and played,
 * forward and backward, with and without the Studio inspection registry. With the registry it
 * also digests what the registry holds at each resting beat.
 *
 * The digests go to standard output with the `[scrub-frames]` prefix. Run it before and after a
 * change to the renderer: equal digests mean the change draws the same pixels. It asserts only
 * that the slide drew something.
 */
class ScrubFrameDigestTest {

    @Test
    fun scrubbingAndPlayingTheBuildsReportsFrameDigests() {
        val withoutRegistry = digests(registry = null)
        val withRegistry = digests(registry = StageInspectionRegistry())
        val report = buildString {
            (withoutRegistry + withRegistry).forEach { appendLine("[scrub-frames] $it") }
            appendLine("[scrub-frames] all ${sha(withoutRegistry.joinToString() + withRegistry.joinToString())}")
        }
        print(report)
        assertTrue(withoutRegistry.size > BEATS * FRACTIONS.size, report)
    }

    private fun digests(registry: StageInspectionRegistry?): List<String> {
        val tag = if (registry == null) "present" else "studio"
        val out = ArrayList<String>()
        DocumentStageHarness(initialDocument = deck(), inspectionRegistry = registry).use { h ->
            h.jumpAndSettle(Storyboard.Index(1, 0))
            // Scrub: seek into every beat segment at a few points, forward and then backward.
            val order = (0 until BEATS).toList()
            for (beat in order + order.reversed()) {
                for (fraction in FRACTIONS) {
                    val frame = h.seekSegment(h.valueStateIndex(1, beat), fraction)
                    out += "$tag seek beat=$beat f=$fraction ${sha(frame.rgba)}"
                }
            }
            // Play: every frame of every beat, forward and then backward.
            h.jumpAndSettle(Storyboard.Index(1, 0))
            repeat(BEATS) { step ->
                out += "$tag play forward step=$step ${playDigest(h, AdvanceDirection.Forward)}"
                if (registry != null) out += "$tag registry forward step=$step ${registryDigest(registry)}"
            }
            repeat(BEATS) { step ->
                out += "$tag play backward step=$step ${playDigest(h, AdvanceDirection.Backward)}"
                if (registry != null) out += "$tag registry backward step=$step ${registryDigest(registry)}"
            }
        }
        return out
    }

    /** Digest of every frame one `advance` draws, until it rests. */
    private fun playDigest(h: DocumentStageHarness, direction: AdvanceDirection): String = h.onUiThread {
        val md = MessageDigest.getInstance("SHA-256")
        var frames = 0
        val job = h.scope.launch { h.animatic.advance(direction) }
        while (!job.isCompleted && frames < 400) {
            md.update(h.renderStep(10_000_000L).rgba)
            frames++
        }
        md.update(h.settle(2).rgba)
        "frames=$frames ${md.digest().toHex()}"
    }

    private fun registryDigest(registry: StageInspectionRegistry): String {
        val lines = registry.nodes.values.sortedBy { it.elementId }.joinToString("\n") { s ->
            "${s.elementId} scene=${s.sceneIndex} beat=${s.beatIndex} bounds=${s.stageBounds} " +
                "alpha=${s.effectiveAlpha} drawn=${s.drawnBounds}"
        }
        return "nodes=${registry.nodes.size} ${sha(lines)}"
    }

    private fun deck(): DeckDocument {
        fun shape(id: String, x: Double, y: Double, color: String, builds: List<Build> = emptyList(), opacity: Double = 1.0) = NodeSpec(
            id = id,
            frame = FrameSpec(x = x, y = y, w = 60.0, h = 40.0),
            opacity = opacity,
            shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid(color), cornerRadius = 6.0),
            builds = builds,
        )
        val effects = listOf("fade", "fadeMove", "dissolve", "appear", "moveIn")
        val grid = (0 until 16).map { i ->
            val beat = 1 + i % BEATS
            val builds = when (i % 5) {
                0 -> listOf(Build.Enter(beat = beat, effect = effects[i % effects.size], durationMs = 300))
                1 -> listOf(Build.Exit(beat = beat, effect = "dissolve", durationMs = 300))
                2 -> listOf(Build.Emphasis(beat = beat, effect = "pulse", durationMs = 300))
                3 -> listOf(
                    Build.Change(
                        beat = beat,
                        durationMs = 300,
                        set = buildJsonObject {
                            put("opacity", JsonPrimitive(0.4))
                            put("offset", buildJsonObject { put("x", JsonPrimitive(30)); put("y", JsonPrimitive(10)) })
                        },
                    ),
                )
                else -> emptyList()
            }
            shape("g$i", x = (i % 8) * 70.0, y = (i / 8) * 60.0, color = if (i % 2 == 0) "#38BDF8" else "#F97316", builds = builds)
        }
        val nested = NodeSpec(
            id = "nested",
            frame = FrameSpec(x = 20.0, y = 140.0, w = 300.0, h = 120.0),
            builds = listOf(Build.Enter(beat = 2, effect = "fadeMove", durationMs = 400)),
            stack = ContainerPayload(
                clip = true,
                children = listOf(
                    shape("n0", 10.0, 10.0, "#A3E635"),
                    shape("n1", 90.0, 10.0, "#E879F9", opacity = 0.5),
                    NodeSpec(
                        id = "n-text",
                        frame = FrameSpec(x = 10.0, y = 60.0, w = 280.0, h = 40.0),
                        text = TextPayload(RichTextValue.Plain("Nested words"), size = 24.0, color = "#F8FAFC"),
                    ),
                ),
            ),
        )
        val texts = listOf(
            NodeSpec(
                id = "t-static",
                frame = FrameSpec(x = 340.0, y = 140.0, w = 280.0, h = 40.0),
                text = TextPayload(RichTextValue.Plain("Static text"), size = 24.0, color = "#F8FAFC"),
            ),
            NodeSpec(
                id = "t-build",
                frame = FrameSpec(x = 340.0, y = 190.0, w = 280.0, h = 40.0),
                text = TextPayload(RichTextValue.Plain("Arrives on beat three"), size = 24.0, color = "#FDE68A"),
                builds = listOf(Build.Enter(beat = 3, effect = "fade", durationMs = 300)),
            ),
        )
        val connector = NodeSpec(
            id = "link",
            connector = ConnectorPayload(from = "g0", to = "g7"),
            builds = listOf(Build.Enter(beat = 3, effect = "lineDraw", durationMs = 300)),
        )
        val holder = NodeSpec(
            id = "holder",
            frame = FrameSpec(x = 0.0, y = 0.0, w = 640.0, h = 360.0),
            stack = ContainerPayload(children = grid + nested + texts + connector),
        )
        return DeckDocument(
            id = "scrub-frame-digest",
            stage = compactStage(640, 360),
            defaultTheme = "dark",
            themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark", colors = mapOf("canvas" to "#111827", "ink" to "#F8FAFC"))),
            slides = listOf(
                SlideSpec(id = "s1", title = "Empty", background = Fill.Solid("#111827")),
                SlideSpec(
                    id = "s2",
                    title = "Builds",
                    background = Fill.Solid("#111827"),
                    beats = List(BEATS + 1) { BeatSpec() },
                    nodes = listOf(holder),
                ),
            ),
        )
    }

    private fun sha(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).toHex()

    private fun sha(text: String): String = sha(text.toByteArray())

    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }.take(16)

    private companion object {
        const val BEATS = 4
        val FRACTIONS = listOf(0f, 0.3f, 0.6f, 1f)
    }
}
