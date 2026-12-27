package dev.sebastiano.ciacola.document

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** `fps` on builds: the time function, the plan, JSON and validation. */
class BuildStepsTest {

    private val eps = 0.01f

    private fun doc(vararg builds: Build, node: NodeSpec = textNode) = DeckDocument(
        format = CURRENT_DECK_FORMAT_VERSION,
        id = "steps",
        slides = listOf(SlideSpec(id = "s0", beats = listOf(BeatSpec(), BeatSpec()), nodes = listOf(node.copy(builds = builds.toList())))),
    )

    private val textNode = NodeSpec(
        id = "t",
        frame = FrameSpec(0.0, 0.0, 800.0, 200.0),
        text = TextPayload(value = RichTextValue.Plain("one two three")),
    )

    private fun enter(fps: Int?, durationMs: Int? = 500, curve: Curve? = Curve.Linear, delayMs: Int? = null) =
        Build.Enter(beat = 1, effect = "dissolve", durationMs = durationMs, curve = curve, delayMs = delayMs, fps = fps)

    private fun track(build: Build, reducedMotion: Boolean = false) =
        SegmentPlanner.planSegment(doc(build), "s0", beat = 1, reducedMotion = reducedMotion).tracks.single()

    private fun issues(build: Build, node: NodeSpec = textNode) =
        DeckDocumentCodec.validate(doc(build, node = node)).filter { it.code.startsWith("BUILD_FPS") }

    // ── Time ────────────────────────────────────────────────────────────────────────────────────

    @Test
    fun `a moment is held until the next step`() {
        assertEquals(0f, BuildSteps.hold(50f, 500, 12))
        assertEquals(100f, BuildSteps.hold(101f, 500, 10), eps)
        assertEquals(100f, BuildSteps.hold(150f, 500, 10), eps)
        assertEquals(100f, BuildSteps.hold(198f, 500, 10), eps)
        assertEquals(200f, BuildSteps.hold(200f, 500, 10), eps)
    }

    @Test
    fun `the start and the end are exact and on time`() {
        // 500 ms at 7 frames per second is 3.5 steps, so the last one is short.
        assertEquals(0f, BuildSteps.hold(0f, 500, 7))
        assertEquals(428.57f, BuildSteps.hold(490f, 500, 7), eps)
        assertEquals(500f, BuildSteps.hold(500f, 500, 7))
        // Before and after the build, the time is untouched: a build in its delay has not started.
        assertEquals(-40f, BuildSteps.hold(-40f, 500, 7))
        assertEquals(620f, BuildSteps.hold(620f, 500, 7))
    }

    @Test
    fun `every frame of a 60 fps export falls in the right step`() {
        for (fps in listOf(12, 15, 20, 30)) {
            val framesPerStep = 60 / fps
            for (frame in 1 until 600) {
                val expected = (frame / framesPerStep) * 1000f / fps
                assertEquals(expected, BuildSteps.hold(frame * 1000f / 60f, 10_000, fps), eps, "frame $frame at $fps")
                // A held loop counts in whole milliseconds, rounded down.
                assertEquals(expected, BuildSteps.hold((frame * 1000L / 60).toFloat(), 10_000, fps), eps, "whole ms, frame $frame at $fps")
            }
        }
    }

    @Test
    fun `no rate and rates that make no sense change nothing`() {
        for (fps in listOf(null, 0, -3, 61, 1000)) assertEquals(133f, BuildSteps.hold(133f, 500, fps), "$fps")
    }

    // ── Plan ────────────────────────────────────────────────────────────────────────────────────

    @Test
    fun `the steps are on the time and not on the progress`() {
        val eased = track(enter(fps = 10, curve = Curve.EaseInOut))
        val smooth = track(enter(fps = null, curve = Curve.EaseInOut))
        for (t in listOf(110f, 150f, 190f)) assertEquals(smooth.progressAt(100f), eased.progressAt(t), 1e-4f, "at $t")
        assertEquals(smooth.progressAt(200f), eased.progressAt(210f), 1e-4f)
        assertEquals(1f, eased.progressAt(500f))
    }

    @Test
    fun `the grid starts after the delay`() {
        val t = track(enter(fps = 10, delayMs = 130))
        assertEquals(130, t.startMs)
        assertEquals(0f, t.progressAt(220f), 1e-4f)
        assertEquals(0.2f, t.progressAt(240f), 1e-4f)
        assertEquals(230f, t.drawnTimeAt(300f), eps)
    }

    @Test
    fun `a spring keeps its own length and moves in steps`() {
        val spring = Curve.Spring(damping = 0.5, stiffness = 200.0)
        val smooth = track(enter(fps = null, curve = spring))
        val stepped = track(enter(fps = 10, curve = spring))
        assertEquals(smooth.durationMs, stepped.durationMs)
        assertTrue(stepped.durationMs > 200, "${stepped.durationMs}")
        assertEquals(smooth.progressAt(100f), stepped.progressAt(160f), 1e-3f)
        assertTrue(smooth.progressAt(160f) != stepped.progressAt(160f))
        assertEquals(smooth.progressAt(stepped.endMs.toFloat()), stepped.progressAt(stepped.endMs.toFloat()))
    }

    @Test
    fun `a loop stays on its grid after the iteration that the plan counts`() {
        val loop = track(Build.Emphasis(beat = 1, effect = "pulse", durationMs = 450, repeat = BuildRepeat.Loop, autoReverse = true, fps = 10))
        assertEquals(900, loop.durationMs)
        assertEquals(900f, loop.drawnTimeAt(950f), eps)
        assertEquals(12_300f, loop.drawnTimeAt(12_345f), eps)
    }

    @Test
    fun `reduced motion has no steps`() {
        assertEquals(12, track(enter(fps = 12)).fps)
        assertNull(track(enter(fps = 12), reducedMotion = true).fps)
    }

    @Test
    fun `a plan without steps is left as it is`() {
        val smooth = SegmentPlanner.planSegment(doc(enter(fps = null)), "s0", beat = 1)
        assertSame(smooth, smooth.withoutSteps())
        assertEquals(smooth, SegmentPlanner.planSegment(doc(enter(fps = 12)), "s0", beat = 1).withoutSteps())
    }

    // ── JSON and validation ─────────────────────────────────────────────────────────────────────

    @Test
    fun `fps round-trips on every kind of build that takes it`() {
        val builds = listOf(
            enter(fps = 12),
            Build.Exit(beat = 1, effect = "dissolve", fps = 8),
            Build.Emphasis(beat = 1, effect = "pulse", repeat = BuildRepeat.Count(2), fps = 24),
            Build.Change(beat = 1, set = buildJsonObject { put("opacity", 0.5) }, fps = 6),
        )
        for (build in builds) {
            val json = CanonicalJson.print(doc(build))
            assertTrue("\"fps\": ${build.fps}" in json, json)
            val decoded = assertIs<DeckDecodeResult.Success>(DeckDocumentCodec.decode(json)).document
            assertEquals(build, decoded.slides.single().nodes.single().builds.single())
        }
        assertTrue("fps" !in CanonicalJson.print(doc(enter(fps = null))))
    }

    @Test
    fun `a rate that is not a whole number and a rate on a clip command fail to load`() {
        val valid = CanonicalJson.print(doc(enter(fps = 12)))
        for (bad in listOf("12.5", "\"fast\"")) {
            assertIs<DeckDecodeResult.Failure>(DeckDocumentCodec.decode(valid.replace("\"fps\": 12", "\"fps\": $bad")), bad)
        }
        val clip = CanonicalJson.print(doc(Build.Playback(beat = 1, action = PlaybackAction.Play)))
        val withRate = clip.replace("\"action\": \"play\"", "\"action\": \"play\", \"fps\": 12")
        assertTrue(withRate != clip)
        assertIs<DeckDecodeResult.Failure>(DeckDocumentCodec.decode(withRate))
    }

    @Test
    fun `a rate out of range is a lint error`() {
        for (fps in listOf(0, -12, 61, 100_000)) {
            val issue = issues(enter(fps = fps)).single()
            assertEquals("BUILD_FPS_INVALID" to IssueSeverity.LintError, issue.code to issue.severity, "$fps")
        }
        for (fps in listOf(null, 12, 60)) assertEquals(emptyList(), issues(enter(fps = fps)), "$fps")
    }

    @Test
    fun `a rate that leaves only the start and the end warns`() {
        val issue = issues(enter(fps = 2, durationMs = 500)).single()
        assertEquals("BUILD_FPS_TOO_LOW" to IssueSeverity.LintWarning, issue.code to issue.severity)
        assertEquals(emptyList(), issues(enter(fps = 3, durationMs = 500)))
        // Two passes last twice as long.
        val pulse = Build.Emphasis(beat = 1, effect = "pulse", durationMs = 500, fps = 2)
        assertEquals(1, issues(pulse).size)
        assertEquals(emptyList(), issues(pulse.copy(autoReverse = true)))
    }

    @Test
    fun `a change of the code itself warns that it stays smooth`() {
        val code = NodeSpec(id = "t", frame = FrameSpec(0.0, 0.0, 800.0, 200.0), code = CodePayload(value = "val a = 1", language = "kotlin"))
        val newCode = Build.Change(beat = 1, set = buildJsonObject { put("code", buildJsonObject { put("value", "val a = 2") }) }, fps = 12)
        assertEquals("BUILD_FPS_NO_EFFECT", issues(newCode, code).single().code)
        val fade = Build.Change(beat = 1, set = buildJsonObject { put("opacity", 0.5) }, fps = 12)
        assertEquals(emptyList(), issues(fade, code))
    }
}
