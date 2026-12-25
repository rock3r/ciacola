package dev.sebastiano.ciacola.document

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

/**
 * An animation in a stack, row or column that is not on the slide for the whole Build Step shows
 * nothing. The check warns about it once per animation.
 */
class HiddenContainerBuildLintTest {

    private val code = "BUILD_CONTAINER_NOT_ON_SLIDE"

    private fun enter(beat: Int) = Build.Enter(beat = beat, effect = "dissolve", durationMs = 300)
    private fun exit(beat: Int) = Build.Exit(beat = beat, effect = "dissolve", durationMs = 300)
    private fun emphasis(beat: Int, id: String? = null) = Build.Emphasis(id = id, beat = beat, effect = "jiggle", durationMs = 300)

    private fun box(vararg builds: Build, id: String = "child") = NodeSpec(
        id = id,
        frame = FrameSpec(0.0, 0.0, 100.0, 100.0),
        shape = ShapePayload(geometry = ShapeGeometry.Rect),
        builds = builds.toList(),
    )

    private fun container(child: NodeSpec, vararg builds: Build, id: String = "box", kind: NodeKind = NodeKind.Stack): NodeSpec {
        val payload = ContainerPayload(children = listOf(child))
        return NodeSpec(
            id = id,
            frame = FrameSpec(100.0, 100.0, 400.0, 300.0),
            stack = payload.takeIf { kind == NodeKind.Stack },
            row = payload.takeIf { kind == NodeKind.Row },
            column = payload.takeIf { kind == NodeKind.Column },
            builds = builds.toList(),
        )
    }

    /** The slide `s` with [beats] beats, after another slide so that its first beat plays. */
    private fun deck(vararg nodes: NodeSpec, beats: Int = 4, edit: (SlideSpec) -> SlideSpec = { it }) = DeckDocument(
        format = CURRENT_DECK_FORMAT_VERSION,
        id = "d",
        slides = listOf(
            SlideSpec(id = "first"),
            edit(SlideSpec(id = "s", beats = List(beats) { BeatSpec() }, nodes = nodes.toList())),
        ),
    )

    private fun hidden(deck: DeckDocument, specimens: DeckSpecimenRegistry = DeckSpecimenRegistry.Empty) =
        DeckDocumentCodec.validate(deck, specimens = specimens).filter { it.code == code }

    private fun addresses(deck: DeckDocument) = hidden(deck).map { it.address }

    // ── These fail without the check ────────────────────────────────────────────────────────────

    @Test
    fun anAnimationBeforeItsContainerEntersIsReported() {
        for (kind in listOf(NodeKind.Stack, NodeKind.Row, NodeKind.Column)) {
            for (build in listOf(enter(1), exit(1), emphasis(1))) {
                val issues = hidden(deck(container(box(build), enter(2), kind = kind)))
                assertEquals(listOf("s/child#builds[0]"), issues.map { it.address }, "$kind $build")
                assertEquals(IssueSeverity.LintWarning, issues.single().severity)
                assertTrue("beat 1" in issues.single().message && "'box'" in issues.single().message, issues.single().message)
            }
        }
    }

    @Test
    fun anAnimationAfterItsContainerLeftIsReported() {
        assertEquals(listOf("s/child#shake"), addresses(deck(container(box(emphasis(2, id = "shake")), exit(1)))))
    }

    @Test
    fun anAnimationOnTheFirstStepIsReported() {
        assertEquals(listOf("s/child#builds[0]"), addresses(deck(container(box(emphasis(0)), enter(1)))))
    }

    @Test
    fun aContainerFurtherOutHidesTheAnimationToo() {
        val inner = container(box(emphasis(1)), id = "inner")
        assertEquals(listOf("s/child#builds[0]"), addresses(deck(container(inner, enter(2), id = "outer"))))
        // The inner container's own animation is as invisible as the one in it.
        val entering = container(box(emphasis(1)), enter(1), id = "inner")
        assertEquals(setOf("s/inner#builds[0]", "s/child#builds[0]"), addresses(deck(container(entering, enter(2), id = "outer"))).toSet())
    }

    @Test
    fun aLoupeInAHiddenStackIsHidden() {
        val loupe = loupe(box(emphasis(1)))
        assertEquals(listOf("s/child#builds[0]"), addresses(deck(container(loupe, enter(2)))))
    }

    @Test
    fun aDeliveryOverSeveralStepsIsReportedOnceForItsFirstHiddenStep() {
        val issues = hidden(deck(container(chart(perBeat = true), exit(2)), beats = 6))
        assertEquals(listOf("s/chart#builds[0]"), issues.map { it.address })
        // It starts on beat 1 and the container fades on beat 2, so beat 3 is the first with nothing to see.
        assertTrue("beat 3" in issues.single().message, issues.single().message)
    }

    @Test
    fun eachAnimationIsReportedByItself() {
        val child = box(emphasis(1), emphasis(2), emphasis(3))
        assertEquals(listOf("s/child#builds[0]", "s/child#builds[1]"), addresses(deck(container(child, enter(3)))))
    }

    @Test
    fun aReturnSlideDoesNotRepeatTheWarningOfItsHub() {
        val hub = deck(container(box(emphasis(1)), enter(2)))
        val returning = hub.copy(slides = hub.slides + SlideSpec(id = "back", reprise = "s"))
        assertEquals(listOf("s/child#builds[0]"), addresses(returning))
    }

    // ── Guards: these also pass without the check ───────────────────────────────────────────────

    @Test
    fun anAnimationWhileTheContainerEntersOrLeavesIsFine() {
        for (own in listOf(enter(1), exit(1))) {
            for (build in listOf(enter(1), exit(1), emphasis(1))) assertEquals(emptyList(), addresses(deck(container(box(build), own))))
        }
        assertEquals(emptyList(), addresses(deck(container(box(emphasis(1)), enter(1), exit(1)))), "it is there for part of the step")
        assertEquals(emptyList(), addresses(deck(container(box(emphasis(0)), enter(0)))), "the first step")
    }

    @Test
    fun anAnimationWhileTheContainerIsThereIsFine() {
        assertEquals(emptyList(), addresses(deck(container(box(emphasis(1))))), "a container without animations")
        assertEquals(emptyList(), addresses(deck(container(box(emphasis(2)), enter(1), exit(3)))))
        assertEquals(emptyList(), addresses(deck(container(box(emphasis(3)), exit(1), enter(2)))), "it came back")
    }

    @Test
    fun aLoupeHidesNothing() {
        assertEquals(emptyList(), addresses(deck(loupe(box(emphasis(1)), Build.Enter(beat = 2, effect = "emerge", durationMs = 300)))))
    }

    @Test
    fun aDeliveryThatEndsWhileTheContainerIsThereIsFine() {
        assertEquals(emptyList(), addresses(deck(container(chart(perBeat = true), exit(3)), beats = 6)))
        assertEquals(emptyList(), addresses(deck(container(chart(perBeat = false), exit(2)), beats = 6)))
    }

    @Test
    fun aChangeIsNotReported() {
        val change = Build.Change(beat = 1, set = buildJsonObject { put("opacity", JsonPrimitive(0.5)) })
        assertEquals(emptyList(), addresses(deck(container(box(change), enter(2)))))
    }

    @Test
    fun theTracksOfASpecimenAreNotReported() {
        val specimens = deckSpecimens {
            specimen("test.roll") {
                track(name = "roll", beat = 1, durationMs = 900)
                content { }
            }
        }
        val specimen = NodeSpec(id = "sp", frame = FrameSpec(0.0, 0.0, 100.0, 100.0), specimen = SpecimenPayload(ref = "test.roll"))
        assertEquals(emptyList(), hidden(deck(container(specimen, enter(2))), specimens))
    }

    @Test
    fun aSkippedSlideIsNotReported() {
        assertEquals(emptyList(), addresses(deck(container(box(emphasis(1)), enter(2))) { it.copy(skipped = true) }))
    }

    @Test
    fun anEnterOnTheFirstStepOfTheDeckKeepsItsOneWarning() {
        val alone = deck(container(box(enter(0)), enter(1))).let { it.copy(slides = it.slides.drop(1)) }
        val issues = DeckDocumentCodec.validate(alone).filter { it.address == "s/child#builds[0]" }
        assertEquals(listOf("FIRST_SLIDE_BEAT0_ENTER"), issues.map { it.code })
    }

    private fun loupe(child: NodeSpec, vararg builds: Build) = NodeSpec(
        id = "loupe",
        frame = FrameSpec(100.0, 100.0, 400.0, 300.0),
        loupe = LoupePayload(children = listOf(child), target = child.id, zoom = 1.5, size = 200.0),
        builds = builds.toList(),
    )

    /** Three pieces: with [perBeat] they arrive on beats 1, 2 and 3. */
    private fun chart(perBeat: Boolean) = NodeSpec(
        id = "chart",
        frame = FrameSpec(0.0, 0.0, 400.0, 300.0),
        chart = ChartPayload(categories = listOf("A", "B", "C"), series = listOf(ChartSeries("x", listOf(1.0, 2.0, 3.0)))),
        builds = listOf(Build.Enter(beat = 1, effect = "dissolve", by = DeliveryBy.Set, perBeat = perBeat, durationMs = 300)),
    )
}
