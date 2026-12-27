package dev.sebastiano.ciacola.document.render

import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.BuildRepeat
import dev.sebastiano.ciacola.document.CURRENT_DECK_FORMAT_VERSION
import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.DeckDecodeResult
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentCodec
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.DeliveryBy
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.MagicMoveElementSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SegmentPlan
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TrackPlan
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import dev.sebastiano.ciacola.text.v2.MagicTextV2TestSupport
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** The motion audit: one real fault of each kind, no findings for motion that is as it should be. */
class DocumentMotionAuditTest {

    /** Motion paths are measured with Skia. Until its library is loaded, every path is empty. */
    @BeforeTest
    fun loadSkia() = MagicTextV2TestSupport.ensureComposeRegistered()

    // ── Faults ──────────────────────────────────────────────────────────────────────────────────

    @Test
    fun aPathThatEndsAwayFromTheFrameJumpsOnTheLastFrame() {
        val finding = auditBuilds(
            Build.Change(beat = 1, set = moveTo(x = 700), path = "M 0 0 L 200 0", durationMs = 500, curve = Curve.EaseInOut),
        ).single()
        assertEquals(MotionFaultKind.Jump, finding.kind)
        assertEquals(MotionFaultPlace.LastFrame, finding.place)
        assertEquals("box", finding.elementId)
        assertEquals(1, finding.step)
        assertEquals(500f, finding.timeMs, 1f)
        assertEquals(100.0, finding.size, 1.0)
    }

    @Test
    fun aPathThatEndsBeforeTheStepDoesJumpsDuringIt() {
        val findings = audit(
            box(Build.Change(beat = 1, set = moveTo(x = 700), path = "M 0 0 L 200 0", durationMs = 500, curve = Curve.EaseInOut)),
            box(Build.Change(beat = 1, set = moveTo(x = 500), durationMs = 1000), id = "other"),
        )
        val finding = findings.single()
        assertEquals("box", finding.elementId)
        assertEquals(MotionFaultPlace.During, finding.place)
        assertEquals(500f, finding.timeMs, 1f)
    }

    @Test
    fun aZoomThatEndsAtAnotherSizeJumps() {
        val finding = auditBuilds(
            Build.Enter(beat = 1, effect = "zoom", args = mapOf("toScale" to JsonPrimitive(1.4)), durationMs = 500),
        ).single()
        assertEquals(MotionFaultKind.Jump, finding.kind)
        assertEquals(MotionFaultPlace.LastFrame, finding.place)
    }

    @Test
    fun anEnterThatStartsHalfVisiblePopsIn() {
        val finding = auditBuilds(
            Build.Enter(
                beat = 1,
                effect = "zoom",
                args = mapOf("fade" to JsonPrimitive(false), "fromScale" to JsonPrimitive(0.5)),
                durationMs = 500,
            ),
        ).single()
        assertEquals(MotionFaultKind.PopIn, finding.kind)
        assertEquals(MotionFaultPlace.FirstFrame, finding.place)
        assertEquals(0.5, finding.size, 0.02)
    }

    @Test
    fun anExitThatEndsHalfVisiblePopsOut() {
        val finding = auditBuilds(
            Build.Exit(
                beat = 1,
                effect = "zoom",
                args = mapOf("fade" to JsonPrimitive(false), "toScale" to JsonPrimitive(0.5)),
                durationMs = 500,
            ),
        ).single()
        assertEquals(MotionFaultKind.PopOut, finding.kind)
        assertEquals(MotionFaultPlace.LastFrame, finding.place)
        assertEquals(0.5, finding.size, 0.02)
    }

    @Test
    fun aMoveThatTurnsBackTwiceInThreeFramesIsADoubleReversal() {
        val finding = auditBuilds(
            Build.Change(beat = 1, set = moveTo(x = 500), path = "M 0 0 L 100 0 L 0 0 L 100 0", durationMs = 50, curve = Curve.Linear),
        ).single()
        assertEquals(MotionFaultKind.DoubleReversal, finding.kind)
        assertEquals(100.0, finding.size, 5.0)
    }

    @Test
    fun aMagicMoveThatTurnsBackTwiceIsReportedOnTheSlideItGoesTo() {
        val path = MagicMoveElementSpec(path = "M 0 0 L 600 0 L 0 0 L 600 0")
        val transition = TransitionSpec(type = TransitionType.MagicMove, durationMs = 50, curve = Curve.Linear, elements = mapOf("box" to path))
        val from = SlideSpec(id = "s0", nodes = listOf(box()), transition = transition)
        val finding = auditDocumentMotion(deck(listOf(from, SlideSpec(id = "s1", nodes = listOf(box()))))).single()
        assertEquals(MotionFaultKind.DoubleReversal, finding.kind)
        assertEquals(listOf("s0", "s1", "s1", "box"), listOf(finding.slideId, finding.toSlideId, finding.elementSlideId, finding.elementId))
        assertEquals(null, finding.step)
        assertEquals(800.0, finding.size, 10.0)
    }

    @Test
    fun aNumberThatIsTooLargeToDrawIsReportedOnce() {
        val finding = auditBuilds(
            Build.Change(beat = 1, set = buildJsonObject { put("frame", buildJsonObject { put("x", 1e300) }) }, durationMs = 500),
        ).single()
        assertEquals(MotionFaultKind.NotANumber, finding.kind)
    }

    @Test
    fun aContainerThatPopsIsReportedWithoutItsContent() {
        val findings = audit(
            NodeSpec(
                id = "group",
                frame = FrameSpec(400.0, 300.0, 600.0, 400.0),
                stack = ContainerPayload(children = listOf(box(id = "inside"))),
                builds = listOf(
                    Build.Enter(
                        beat = 1,
                        effect = "zoom",
                        args = mapOf("fade" to JsonPrimitive(false), "fromScale" to JsonPrimitive(0.5)),
                        durationMs = 500,
                    ),
                ),
            ),
        )
        assertEquals(listOf("group"), findings.map { it.elementId })
    }

    // ── Motion that is as it should be ──────────────────────────────────────────────────────────

    @Test
    fun entersAreQuiet() {
        for (effect in LAYER_EFFECTS) {
            for (beat in 0..1) assertQuiet("enter $effect on $beat", auditBuilds(Build.Enter(beat = beat, effect = effect)))
        }
    }

    @Test
    fun exitsAreQuiet() {
        for (effect in LAYER_EFFECTS) assertQuiet("exit $effect", auditBuilds(Build.Exit(beat = 1, effect = effect)))
    }

    @Test
    fun elementsThatALayoutPlacesComeAndGoQuietly() {
        val directions = listOf("leftToRight", "bottomToTop", "topLeftToBottomRight")
        val moves = directions.map { "moveIn" to mapOf("direction" to JsonPrimitive(it)) }
        for ((effect, args) in LAYER_EFFECTS.map { it to emptyMap<String, JsonPrimitive>() } + moves) {
            val builds = listOf(
                Build.Enter(beat = 1, effect = effect, args = args, durationMs = 600),
                Build.Exit(beat = 1, effect = effect, args = args, durationMs = 600),
            )
            for (build in builds) {
                val inRow = NodeSpec(
                    id = "row",
                    frame = FrameSpec(400.0, 300.0, 600.0, 200.0),
                    row = ContainerPayload(children = listOf(box(build, id = "a").copy(frame = FrameSpec(w = 200.0, h = 100.0)), box(id = "b"))),
                )
                assertQuiet("$build in a row", audit(inRow))
                assertQuiet("$build without a place", audit(box(build).copy(frame = FrameSpec(w = 200.0, h = 100.0))))
            }
        }
    }

    @Test
    fun anEnterWithADelayIsQuiet() {
        for (effect in LAYER_EFFECTS) {
            assertQuiet("late $effect", auditBuilds(Build.Enter(beat = 1, effect = effect, delayMs = 230, durationMs = 370)))
        }
    }

    @Test
    fun aFastMoveAndASpringThatOvershootsAreQuiet() {
        val curves = listOf(
            Curve.Linear,
            Curve.EaseInOut,
            Curve.Bezier(0.0, 1.0, 0.0, 1.0),
            Curve.Bezier(1.0, 0.0, 1.0, 0.0),
            Curve.Spring(damping = 0.3, stiffness = 600.0),
        )
        for (curve in curves) {
            val change = Build.Change(beat = 1, set = moveTo(x = 1600), durationMs = 200, curve = curve)
            assertQuiet("change with $curve", auditBuilds(change))
        }
    }

    @Test
    fun aPathThatEndsOnTheFrameIsQuiet() {
        assertQuiet(
            "path",
            auditBuilds(Build.Change(beat = 1, set = moveTo(x = 700), path = "M 0 0 C 0 200 300 200 300 0", durationMs = 600)),
        )
    }

    @Test
    fun aWholeTurnIsQuiet() {
        assertQuiet("turn", auditBuilds(Build.Change(beat = 1, set = buildJsonObject { put("rotation", 360) }, durationMs = 600)))
    }

    @Test
    fun childrenThatComeInOneByOneAreQuiet() {
        val group = NodeSpec(
            id = "group",
            frame = FrameSpec(400.0, 300.0, 600.0, 400.0),
            stack = ContainerPayload(children = listOf(box(id = "a"), box(id = "b"))),
            builds = listOf(Build.Enter(beat = 1, effect = "fadeMove", by = DeliveryBy.Child, durationMs = 400)),
        )
        assertQuiet("by child", audit(group))
    }

    @Test
    fun anEmphasisIsQuietOnceAndInALoop() {
        for (effect in listOf("jiggle", "pulse", "spin", "shake", "bounce", "swing")) {
            for (repeat in listOf(null, BuildRepeat.Count(3), BuildRepeat.Loop)) {
                assertQuiet("$effect $repeat", auditBuilds(Build.Emphasis(beat = 1, effect = effect, durationMs = 800, repeat = repeat)))
            }
        }
    }

    @Test
    fun cutsThatAreMeantAreQuiet() {
        assertQuiet("appear in", auditBuilds(Build.Enter(beat = 1, effect = "appear")))
        assertQuiet("appear out", auditBuilds(Build.Exit(beat = 1, effect = "appear")))
        assertQuiet("late appear", auditBuilds(Build.Enter(beat = 1, effect = "appear", delayMs = 300)))
        assertQuiet("instant move", auditBuilds(Build.Change(beat = 1, set = moveTo(x = 900), delayMs = 300, durationMs = 0)))
        assertQuiet(
            "square wave",
            auditBuilds(Build.Emphasis(beat = 1, effect = "shake", args = mapOf("shape" to JsonPrimitive("square")), durationMs = 800)),
        )
        val typed = NodeSpec(
            id = "typed",
            frame = FrameSpec(100.0, 100.0, 800.0, 100.0),
            text = TextPayload(RichTextValue.Plain("Typed letter by letter"), size = 40.0),
            builds = listOf(Build.Enter(beat = 1, effect = "keyboard")),
        )
        assertQuiet("keyboard", audit(typed))
    }

    @Test
    fun aCutAfterAVeryLongDelayIsQuiet() {
        for (delayMs in listOf(300_000, 600_000)) {
            assertQuiet("after $delayMs ms", auditBuilds(Build.Change(beat = 1, set = moveTo(x = 900), delayMs = delayMs, durationMs = 0)))
        }
    }

    @Test
    fun stepsAndTransitionsOfAFewMillisecondsAreQuiet() {
        for (ms in 1..3) {
            assertQuiet("a move of $ms ms", auditBuilds(Build.Change(beat = 1, set = moveTo(x = 900), durationMs = ms)))
            for (type in listOf(TransitionType.MagicMove, TransitionType.Dissolve)) {
                val from = SlideSpec(id = "s0", nodes = listOf(box()), transition = TransitionSpec(type = type, durationMs = ms))
                val to = SlideSpec(id = "s1", nodes = listOf(box().copy(frame = FrameSpec(1200.0, 700.0, 80.0, 40.0))))
                assertQuiet("$type of $ms ms", auditDocumentMotion(deck(listOf(from, to))))
            }
        }
    }

    @Test
    fun aSizeThatArrivesOnAStepIsQuiet() {
        val node = NodeSpec(
            id = "box",
            frame = FrameSpec(x = 100.0, y = 100.0),
            shape = ShapePayload(geometry = ShapeGeometry.Rect),
            builds = listOf(
                Build.Change(
                    beat = 1,
                    set = buildJsonObject { put("frame", buildJsonObject { put("w", 900); put("h", 500) }) },
                    durationMs = 500,
                ),
            ),
        )
        assertQuiet("size on a step", audit(node))
    }

    @Test
    fun transitionsAreQuiet() {
        for (type in TransitionType.entries) {
            val from = SlideSpec(id = "s0", nodes = listOf(box(), box(id = "leaves")), transition = TransitionSpec(type = type, durationMs = 600))
            val to = SlideSpec(
                id = "s1",
                nodes = listOf(box().copy(frame = FrameSpec(1200.0, 700.0, 300.0, 90.0), rotation = 30.0), box(id = "arrives")),
            )
            assertQuiet("transition $type", auditDocumentMotion(deck(listOf(from, to))))
        }
    }

    @Test
    fun magicMoveWithCutsEffectsAndPathsIsQuiet() {
        val transitions = listOf(
            TransitionSpec(type = TransitionType.MagicMove, durationMs = 600, fadeUnmatched = false),
            TransitionSpec(type = TransitionType.MagicMove, durationMs = 600, unmatchedExit = "zoom", unmatchedEnter = "moveIn"),
            TransitionSpec(type = TransitionType.MagicMove, durationMs = 600, curve = Curve.Spring(damping = 0.5, stiffness = 200.0)),
        )
        for (transition in transitions) {
            val from = SlideSpec(id = "s0", nodes = listOf(box(), box(id = "leaves")), transition = transition)
            val to = SlideSpec(id = "s1", nodes = listOf(box().copy(frame = FrameSpec(1200.0, 700.0, 80.0, 40.0)), box(id = "arrives")))
            assertQuiet("$transition", auditDocumentMotion(deck(listOf(from, to))))
        }
    }

    @Test
    fun aSkippedSlideIsLeftOut() {
        val fault = Build.Change(beat = 1, set = moveTo(x = 700), path = "M 0 0 L 200 0", durationMs = 500)
        val slide = SlideSpec(id = "s0", skipped = true, beats = listOf(BeatSpec(), BeatSpec()), nodes = listOf(box(fault)))
        assertQuiet("skipped", auditDocumentMotion(deck(listOf(slide))))
    }

    // ── Just before the end of a build ──────────────────────────────────────────────────────────

    @Test
    fun everyBuildIsLookedAtJustBeforeItsEnd() {
        fun track(endMs: Int) = TrackPlan(nodeId = "box", buildId = null, startMs = 0, endMs = endMs, curve = Curve.EaseInOut)
        val times = sampleTimes(SegmentPlan(listOf(track(310), track(500)), segmentMs = 500)).map { it.timeMs }
        assertEquals(times.sorted(), times)
        for (end in listOf(310f, 500f)) {
            assertTrue(end - BREAK_MS in times, "just before $end: $times")
            assertTrue(times.any { it >= end && it <= end + 1f }, "at $end: $times")
        }
    }

    @Test
    fun anElementThatIsAwayJustBeforeTheEndHasOneFault() {
        // It moves 1 px per frame, is 300 px away in the last half millisecond, and is back at the end.
        fun poseAt(t: Float) = squareAt(t / AUDIT_FRAME_MS + if (t > 499.5f && t < 500f) 300.0 else 0.0)
        val fault = checkSeries(series(listOf(450f, 466.7f, 483.3f, 500f - BREAK_MS, 500f), ::poseAt)).single()
        assertEquals(MotionFaultKind.Jump, fault.kind)
        assertEquals(MotionFaultPlace.LastFrame, fault.place)
        assertEquals(300.0, fault.size, 1.0)
    }

    @Test
    fun aSmallErrorAtTheEndDoesNotHideAJump() {
        // It is 2 px off just before the end, which is too little to report, and it jumps two frames earlier.
        fun poseAt(t: Float) = squareAt(if (t < 470f) 0.0 else if (t < 500f) 40.0 else 42.0)
        val fault = checkSeries(series(listOf(450f, 466.7f, 483.3f, 500f - BREAK_MS, 500f), ::poseAt)).single()
        assertEquals(40.0, fault.size, 0.1)
        assertEquals(470f, fault.timeMs, 0.1f)
    }

    private fun squareAt(x: Double) = MotionPose(doubleArrayOf(x, 0.0, x + 10, 0.0, x + 10, 10.0, x, 10.0), 1.0, 1.0)

    private fun series(times: List<Float>, poseAt: (Float) -> MotionPose) = PoseSeries(
        samples = times.map { PoseSample(it, poseAt(it), SamplePlace.During) },
        segmentMs = 500f,
        isSampledThroughout = true,
        measuresVisibility = true,
        cuts = emptyList(),
        shakes = emptyList(),
        poseAt = poseAt,
    )

    // ── The decks in this repository ────────────────────────────────────────────────────────────

    /** Prints what the audit finds and how long it takes, so a new finding says where to look. */
    @Test
    fun theBuiltInAndExampleDecksHaveNoFindings() {
        val fonts = assertNotNull(bundledFontsDirPath(), "The decks are not reachable from this test")
        val desktopMain = File(fonts).absoluteFile.normalize().parentFile
        val root = generateSequence(desktopMain) { it.parentFile }.firstOrNull { File(it, "docs/decks").isDirectory }
        val folders = listOfNotNull(File(desktopMain, "decks"), root?.let { File(it, "docs/decks") })
        val decks = folders.flatMap { it.listFiles().orEmpty().toList() }.filter { it.name.endsWith(".deck.json") }.sortedBy { it.name }
        assertTrue(decks.isNotEmpty(), "No decks in $folders")
        val faults = ArrayList<String>()
        for (file in decks) {
            val decoded = DeckDocumentCodec.decode(file.readText())
            if (decoded !is DeckDecodeResult.Success) {
                faults += "${file.name} does not decode"
                continue
            }
            val start = System.nanoTime()
            val findings = auditDocumentMotion(decoded.document)
            println("== ${file.name}: ${findings.size} findings in ${(System.nanoTime() - start) / 1_000_000} ms")
            findings.mapTo(faults) { "${file.name}: ${it.describe()}" }
        }
        assertTrue(faults.isEmpty(), faults.joinToString("\n"))
    }

    private fun MotionFinding.describe(): String {
        val where = if (step != null) "$slideId step $step" else "$slideId -> $toSlideId"
        val unit = if (kind == MotionFaultKind.Jump || kind == MotionFaultKind.DoubleReversal) "px" else "of 1"
        return "$where  ${elementId ?: "slide $elementSlideId"}  $kind $place at ${timeMs.toInt()} ms, ${"%.2f".format(java.util.Locale.ROOT, size)} $unit"
    }

    private fun assertQuiet(what: String, findings: List<MotionFinding>) =
        assertTrue(findings.isEmpty(), "$what: ${findings.joinToString { it.describe() }}")

    private fun auditBuilds(vararg builds: Build): List<MotionFinding> = audit(box(*builds))

    private fun audit(vararg nodes: NodeSpec): List<MotionFinding> =
        auditDocumentMotion(deck(listOf(SlideSpec(id = "s0", beats = listOf(BeatSpec(), BeatSpec()), nodes = nodes.toList()))))

    private fun box(vararg builds: Build, id: String = "box") = NodeSpec(
        id = id,
        frame = FrameSpec(400.0, 300.0, 200.0, 100.0),
        shape = ShapePayload(geometry = ShapeGeometry.Rect),
        builds = builds.toList(),
    )

    private fun moveTo(x: Int): JsonObject = buildJsonObject { put("frame", buildJsonObject { put("x", x) }) }

    private fun deck(slides: List<SlideSpec>) = DeckDocument(
        format = CURRENT_DECK_FORMAT_VERSION,
        id = "motion-audit",
        defaultTheme = "t",
        themes = mapOf("t" to DeckThemeSpec(preset = "stageDark")),
        slides = slides,
    )

    private companion object {
        val LAYER_EFFECTS = listOf(
            "dissolve", "fadeMove", "moveIn", "wipe", "iris", "zoom", "zoomBig", "pop", "blur", "fromDarkness", "rise", "flip", "lineDraw",
        )
    }
}
