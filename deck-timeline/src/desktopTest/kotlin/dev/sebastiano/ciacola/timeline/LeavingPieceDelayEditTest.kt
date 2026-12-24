package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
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
import org.jetbrains.jewel.intui.standalone.theme.IntUiTheme

/** The timeline's rows and edits of pieces whose key starts with `-`, such as `->#0` and `->#00`. */
@OptIn(ExperimentalTestApi::class)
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

    /** The name each piece's row shows on the timeline, by the piece's address. */
    private fun rowNames(c: DocumentTimelineController): Map<String, String> {
        val names = LinkedHashMap<String, String>()
        runComposeUiTest {
            c.updatePresentedLocation(slideId = "s1", sceneIndex = 0, beatIndex = 1)
            setContent {
                IntUiTheme {
                    Box(Modifier.size(1280.dp, 900.dp)) { DocumentTimelineStudioPanel(controller = c) }
                }
            }
            runOnIdle { c.toggleExpandTextTrack(c.ref().trackId) }
            waitForIdle()
            fun firstText(node: SemanticsNode): String? =
                node.config.getOrNull(SemanticsProperties.Text)?.joinToString("") ?: node.children.firstNotNullOfOrNull(::firstText)
            for (slot in c.fragmentSlotsFor(c.ref())) {
                val row = onNodeWithTag("ciacola-timeline-fragment-subrow-${slot.address}", useUnmergedTree = true).fetchSemanticsNode()
                names[slot.address] = firstText(row).orEmpty()
            }
        }
        return names
    }

    @Test
    fun aRowNamesThePieceThatArrivesOrLeaves() {
        val arrives = rowNames(morph("x y", "x -> y", emptyMap()))
        assertEquals("\"->\" (enter)", arrives["->#0"], "$arrives")

        val leaves = rowNames(morph("x > y", "x y", emptyMap()))
        assertEquals("\">\" (exit)", leaves["->#0"], "$leaves")

        val both = rowNames(morph("x > y", "x -> y", emptyMap()))
        assertEquals("\"->\" (enter)", both["->#0"], "$both")
        assertEquals("\">\" (exit)", both["->#00"], "$both")
    }

    @Test
    fun aRowKeepsTheHyphenOfAPieceThatStays() {
        val stays = rowNames(morph("x -> y", "x -> z", emptyMap()))
        assertEquals("\"->\" (move)", stays["->#0"], "$stays")
    }

    @Test
    fun aRowKeepsTheHyphenInAnExitBuild() {
        val exitBuild = rowNames(controller("-1 b", Build.Exit(beat = 1, effect = "fade", durationMs = 300, by = DeliveryBy.Word)))
        assertEquals("\"-1\" (exit)", exitBuild["-1#0"], "$exitBuild")
    }
}
