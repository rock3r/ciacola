package dev.sebastiano.ciacola.timeline

import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.DeliveryBy
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.Phases
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.Stagger
import dev.sebastiano.ciacola.document.TextMorphSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.Timing
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** The timeline's edits of a leaving piece's delay when its saved key has a leading zero (`->#00`). */
class LeavingPieceDelayEditTest {

    private fun controller(from: String, build: Build) = DocumentTimelineController(
        store = DeckDocumentStore(
            DeckDocument(
                id = "leaving",
                title = "Leaving",
                defaultTheme = "dark",
                themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
                slides = listOf(
                    SlideSpec(
                        id = "s1",
                        beats = listOf(BeatSpec(), BeatSpec()),
                        nodes = listOf(
                            NodeSpec(
                                id = "t",
                                frame = FrameSpec(x = 0.0, y = 0.0, w = 800.0, h = 80.0),
                                text = TextPayload(RichTextValue.Plain(from)),
                                builds = listOf(build),
                            ),
                        ),
                    ),
                ),
            ),
            initialLoad = DeckLoadState.Loaded,
        ),
    )

    private fun morph(from: String, to: String, manual: Map<String, Int>, phases: Phases? = null) = controller(
        from,
        Build.Change(
            beat = 1,
            set = buildJsonObject { put("text", buildJsonObject { put("value", to) }) },
            durationMs = 500,
            morph = TextMorphSpec(pruneStopwords = false, phases = phases, stagger = Stagger(ms = 10, manual = manual)),
        ),
    )

    private fun DocumentTimelineController.ref() = snapshot.trackRefsByTrackId.values
        .filterIsInstance<DocumentTimelineTrackRef.SlideBuildTrack>()
        .single { it.nodeId == "t" && it.beatIndex == 1 }

    private fun DocumentTimelineController.savedManual(): Map<String, Int> =
        when (val build = store.document.slides[0].nodes[0].builds.single()) {
            is Build.Change -> build.morph?.stagger?.manual.orEmpty()
            is Build.Exit -> build.stagger?.manual.orEmpty()
            else -> error("Unexpected build")
        }

    @Test
    fun aPaddedKeyShowsUnderThePiecesOwnAddress() {
        val c = morph("x > y", "x y", mapOf("->#00" to 40))
        assertTrue(c.fragmentSlotsFor(c.ref()).any { it.address == "->#0" })
        assertEquals(mapOf("->#0" to 40), c.currentFragmentManualDelays(c.ref()))
    }

    @Test
    fun settingALeavingPiecesDelayReplacesThePaddedKey() {
        val c = morph("x > y", "x y", mapOf("->#00" to 40))
        assertTrue(c.setFragmentManualDelay(c.ref(), "->#0", 90))
        assertEquals(mapOf("->#0" to 90), c.savedManual())
    }

    @Test
    fun resettingALeavingPiecesDelayRemovesEveryForm() {
        for (manual in listOf(mapOf("->#00" to 40), mapOf("->#00" to 40, "->#0" to 70))) {
            val c = morph("x > y", "x y", manual)
            assertTrue(c.resetFragmentManualDelay(c.ref(), "->#0"))
            assertEquals(emptyMap(), c.savedManual())
        }
    }

    @Test
    fun withAClashEachPieceIsSetAndResetOnItsOwn() {
        val c = morph("x > y", "x -> y", mapOf("->#00" to 40, "->#0" to 350))
        assertTrue(c.setFragmentManualDelay(c.ref(), "->#0", 360))
        assertEquals(mapOf("->#00" to 40, "->#0" to 360), c.savedManual())
        assertTrue(c.setFragmentManualDelay(c.ref(), "->#00", 50))
        assertEquals(mapOf("->#00" to 50, "->#0" to 360), c.savedManual())
        assertTrue(c.resetFragmentManualDelay(c.ref(), "->#0"))
        assertEquals(mapOf("->#00" to 50), c.savedManual())
    }

    @Test
    fun resizingReadsAPaddedKeyAsAHandPlacedPiece() {
        // The ">" is placed at 700 ms by hand, so moving the exit phase earlier does not move it.
        fun phasesAfterResize(key: String): Phases? {
            val c = morph("x > y", "x y", mapOf(key to 700), Phases(exit = Timing(delayMs = 100, durationMs = 250)))
            assertEquals(950, c.ref().trackPlan.durationMs)
            assertTrue(c.resizeTrackBarDuration(c.ref(), 650, useActiveGesture = false))
            return (c.store.document.slides[0].nodes[0].builds.single() as Build.Change).morph?.phases
        }
        assertEquals(phasesAfterResize("->#0"), phasesAfterResize("->#00"))
    }

    @Test
    fun anExitBuildHasNoPaddedKeys() {
        val c = controller(
            "-a b",
            Build.Exit(beat = 1, effect = "fade", durationMs = 300, by = DeliveryBy.Word, stagger = Stagger(ms = 10, manual = mapOf("-a#00" to 40))),
        )
        assertTrue(c.setFragmentManualDelay(c.ref(), "-a#0", 90))
        assertEquals(mapOf("-a#00" to 40, "-a#0" to 90), c.savedManual())
    }
}
