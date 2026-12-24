package dev.sebastiano.ciacola.document

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** The default exit → move → enter sequencing of text morphs, in-step and across a Magic Move. */
class TextMorphPhaseDefaultsTest {

    private fun changeDoc(from: String, to: String, durationMs: Int? = 500, morph: TextMorphSpec? = null) = DeckDocument(
        id = "morph-defaults",
        slides = listOf(
            SlideSpec(
                id = "s0",
                beats = listOf(BeatSpec(), BeatSpec()),
                nodes = listOf(
                    NodeSpec(
                        id = "t",
                        frame = FrameSpec(x = 0.0, y = 0.0, w = 800.0, h = 80.0),
                        text = TextPayload(RichTextValue.Plain(from)),
                        builds = listOf(
                            Build.Change(
                                beat = 1,
                                set = buildJsonObject { put("text", buildJsonObject { put("value", to) }) },
                                durationMs = durationMs,
                                morph = morph,
                            ),
                        ),
                    ),
                ),
            ),
        ),
    )

    private fun phaseWindows(plan: SegmentPlan): Map<SlotPhase, Pair<Int, Int>> {
        val pieces = assertNotNull(plan.tracks.single().pieces)
        return pieces.slots.groupBy { it.phase }.mapValues { (_, slots) ->
            slots.minOf { it.startMs } to slots.maxOf { it.endMs }
        }
    }

    @Test
    fun exitThenMoveThenEnterSpanTheBuildDuration() {
        val plan = SegmentPlanner.planSegment(changeDoc("one two three", "one four three"), "s0", beat = 1)
        val windows = phaseWindows(plan)
        assertEquals(0 to 200, windows[SlotPhase.Exit], "Exit fades first, over 40 % of the build")
        assertEquals(100 to 400, windows[SlotPhase.Move], "Move starts halfway through the exit")
        assertEquals(300 to 500, windows[SlotPhase.Enter], "Enter starts two thirds into the move")
        assertEquals(500, plan.segmentMs, "The step keeps the build's length")
    }

    @Test
    fun aLeavingSignAndAnArrivingArrowHaveTheirOwnSlots() {
        val plan = SegmentPlanner.planSegment(changeDoc("x > y", "x -> y"), "s0", beat = 1)
        val slots = assertNotNull(plan.tracks.single().pieces).slots
        val addresses = slots.map { it.address }
        assertEquals(addresses.distinct(), addresses, "The renderer finds each piece's timing by its address")
        assertEquals(200, slots.single { it.phase == SlotPhase.Exit }.endMs, "The leaving sign ends with the exit")
        assertEquals(300, slots.single { it.phase == SlotPhase.Enter }.startMs, "The arrow starts with the enter")
    }

    @Test
    fun aPureAppendDoesNotWaitForAnEmptyExit() {
        val windows = phaseWindows(SegmentPlanner.planSegment(changeDoc("one two", "one two three"), "s0", beat = 1))
        assertEquals(null, windows[SlotPhase.Exit])
        assertEquals(0 to 375, windows[SlotPhase.Move])
        assertEquals(250 to 500, windows[SlotPhase.Enter])
    }

    @Test
    fun aPureRemovalMovesAfterHalfTheExit() {
        val windows = phaseWindows(SegmentPlanner.planSegment(changeDoc("one two three", "one three"), "s0", beat = 1))
        assertEquals(0 to 250, windows[SlotPhase.Exit])
        assertEquals(125 to 500, windows[SlotPhase.Move])
        assertEquals(null, windows[SlotPhase.Enter])
    }

    @Test
    fun explicitFieldsWinAndUnsetDelaysChainOnTheirDurations() {
        val morph = TextMorphSpec(
            phases = Phases(
                exit = Timing(durationMs = 300),
                enter = Timing(delayMs = 50),
            ),
        )
        val windows = phaseWindows(
            SegmentPlanner.planSegment(changeDoc("one two three", "one four three", morph = morph), "s0", beat = 1),
        )
        assertEquals(0 to 300, windows[SlotPhase.Exit], "Explicit exit duration")
        assertEquals(150 to 450, windows[SlotPhase.Move], "Move waits for half of the 300 ms exit; default 60 % length")
        assertEquals(50 to 250, windows[SlotPhase.Enter], "Explicit enter delay; default 40 % length")
    }

    @Test
    fun magicMoveTextMorphUsesTheSameSequence() {
        val doc = DeckDocument(
            id = "mm",
            slides = listOf(
                SlideSpec(
                    id = "a",
                    beats = listOf(BeatSpec()),
                    nodes = listOf(
                        NodeSpec(
                            id = "t",
                            frame = FrameSpec(x = 0.0, y = 0.0, w = 800.0, h = 80.0),
                            text = TextPayload(RichTextValue.Plain("one two three")),
                        ),
                    ),
                    transition = TransitionSpec(type = TransitionType.MagicMove, durationMs = 600),
                ),
                SlideSpec(
                    id = "b",
                    beats = listOf(BeatSpec()),
                    nodes = listOf(
                        NodeSpec(
                            id = "t",
                            frame = FrameSpec(x = 0.0, y = 200.0, w = 800.0, h = 80.0),
                            text = TextPayload(RichTextValue.Plain("one four three")),
                        ),
                    ),
                ),
            ),
        )
        val plan = SegmentPlanner.planTransition(doc, "a", "b")
        val track = plan.tracks.single { it.nodeId == "t" && it.kind == TrackKind.TransitionMove }
        val windows = assertNotNull(track.pieces).slots.groupBy { it.phase }.mapValues { (_, slots) ->
            slots.minOf { it.startMs } to slots.maxOf { it.endMs }
        }
        assertEquals(0 to 240, windows[SlotPhase.Exit])
        assertEquals(120 to 480, windows[SlotPhase.Move])
        assertEquals(360 to 600, windows[SlotPhase.Enter])
        assertEquals(600, track.durationMs)
    }

    @Test
    fun resolveIsTheSingleSourceForPlannerTimings() {
        val resolved = TextMorphPhaseDefaults.resolve(
            phases = null,
            hasExit = true,
            hasEnter = true,
            baseDurationMs = 1000,
            fallbackCurve = Curve.EaseInOut,
            durationFor = { _, ms -> ms },
        )
        assertEquals(TextMorphPhaseDefaults.PhaseTiming(0, 400, Curve.EaseInOut), resolved[SlotPhase.Exit])
        assertEquals(TextMorphPhaseDefaults.PhaseTiming(200, 600, Curve.EaseInOut), resolved[SlotPhase.Move])
        assertEquals(TextMorphPhaseDefaults.PhaseTiming(600, 400, Curve.EaseInOut), resolved[SlotPhase.Enter])
    }
}
