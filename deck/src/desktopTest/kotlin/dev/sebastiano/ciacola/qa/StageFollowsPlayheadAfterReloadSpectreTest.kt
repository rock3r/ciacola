package dev.sebastiano.ciacola.qa

import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.DeckCatalog
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.CanonicalJson
import dev.sebastiano.ciacola.document.DeckDecodeResult
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentCodec
import dev.sebastiano.ciacola.document.DeckMigrations
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.theme.DeckThemePreset
import dev.sebastiano.ciacola.timeline.TimelineTrackFilterMode
import dev.sebastiano.spectre.testing.runSpectreTest
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import org.junit.Rule

/**
 * Real-window check that the stage shows the moment under the timeline playhead after Studio
 * reloads the deck file following an external edit that retimes the build step the playhead is
 * parked in. The test rewrites the deck file on disk, so the reload goes through the file watcher.
 *
 * The playhead is parked in the build step of the second slide, after a yellow chip has entered.
 * The edit makes the first slide's build step longer, so the parked step starts later. The playhead
 * moves with its step, and the stage keeps showing the same moment.
 */
@OptIn(ExperimentalPathApi::class)
class StageFollowsPlayheadAfterReloadSpectreTest {

    @get:Rule
    val qa = QaStudioRule()

    private fun text(id: String, value: String, y: Double, builds: List<Build> = emptyList()) = NodeSpec(
        id = id,
        frame = FrameSpec(x = 120.0, y = y, w = 1400.0, h = 120.0),
        text = TextPayload(RichTextValue.Plain(value)),
        builds = builds,
    )

    private fun fixture(base: DeckDocument, firstStepDelayMs: Int): DeckDocument = base.copy(
        slides = listOf(
            SlideSpec(
                id = "s1",
                title = "Earlier slide",
                beats = listOf(BeatSpec(), BeatSpec()),
                nodes = listOf(
                    text("title", "An earlier slide", 100.0),
                    text("step", "Its second build step", 400.0, listOf(Build.Enter(beat = 1, effect = "fade", delayMs = firstStepDelayMs, durationMs = 400))),
                ),
            ),
            SlideSpec(
                id = "s2",
                title = "Parked slide",
                beats = listOf(BeatSpec(), BeatSpec()),
                nodes = listOf(
                    text("title", "The slide under the playhead", 100.0),
                    NodeSpec(
                        id = "chip",
                        frame = FrameSpec(x = 120.0, y = 360.0, w = 520.0, h = 220.0),
                        shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid("#FFD400"), cornerRadius = 40.0),
                        builds = listOf(Build.Enter(beat = 1, effect = "fade", durationMs = 400)),
                    ),
                    text("later", "This line enters later", 700.0, listOf(Build.Enter(beat = 1, effect = "fade", delayMs = 1200, durationMs = 400))),
                ),
            ),
        ),
    )

    @Test
    fun stageMatchesParkedPlayheadAfterExternalReload(): Unit = runSpectreTest(timeout = 180.seconds) {
        val decks = createWritableDecksTempCopy("ciacola-stage-reload-sync-")
        try {
            val deckFile = decks.resolve("foundation.deck.json")
            val decoded = DeckDocumentCodec.decode(
                rawText = Files.readString(deckFile),
                specimens = DeckCatalog.byId("foundation").specimens,
                migrations = DeckMigrations.Default,
            )
            val base = checkNotNull((decoded as? DeckDecodeResult.Success)?.document) { "The foundation deck does not decode" }
            writeAtomically(deckFile, fixture(base, firstStepDelayMs = 0))

            val studio = qa.launchStudio(
                preset = DeckThemePreset.StageDark,
                windowSize = DpSize(1360.dp, 900.dp),
                deckId = "foundation",
                decksDir = decks,
                timelineDocked = true,
                timelineExpanded = true,
                mountSyncGate = true,
                worker = "stage-reload-sync",
            )
            with(studio) {
                openTimeline()
                onUi { controller.setTrackFilter(TimelineTrackFilterMode.AllSlides) }
                settle()
                // The build step of the second slide: 500 ms in, the chip has entered and the text has not.
                val span = controller.snapshot.snapshot.stateSpans.first { !it.isHold && !it.isBoundary && it.sceneIndex == 1 && it.frameIndex == 0 }
                val parkedMs = span.startMs + 500
                onUi { controller.seekToMs(parkedMs, allowCrossSlide = true, isTimelineScrub = true) }
                settle()
                waitForWindowVisualIdle()
                capture("stage-reload-sync-1-parked.png")
                val parkedStage = stageState()

                // The external edit makes the first slide's build step 3 s longer.
                writeAtomically(deckFile, fixture(store.document, firstStepDelayMs = 3000))
                automator.waitUntil(description = "deck reloaded from disk", timeout = 5.seconds) {
                    controller.snapshot.snapshot.stateSpans.first { it.stateIndex == span.stateIndex && !it.isHold }.startMs != span.startMs
                }
                settle()
                waitForWindowVisualIdle()
                capture("stage-reload-sync-2-after-reload.png")
                val afterReload = stageState()
                val newSpan = controller.snapshot.snapshot.stateSpans.first { it.stateIndex == span.stateIndex && !it.isHold }
                val playheadAfterReload = controller.playheadMs

                // What a fresh open of the same file shows at the playhead: seek away and back.
                onUi { controller.seekToMs(0, allowCrossSlide = true) }
                settle()
                onUi { controller.seekToMs(playheadAfterReload, allowCrossSlide = true) }
                settle()
                waitForWindowVisualIdle()
                capture("stage-reload-sync-3-fresh-seek.png")
                val freshSeek = stageState()

                assertEquals(newSpan.startMs + 500, playheadAfterReload, "The playhead moves with its build step")
                assertEquals(parkedStage.first, afterReload.first, "The stage stays in the parked build step")
                assertEquals(freshSeek.first, afterReload.first, "The stage is in the step a fresh seek to the playhead shows")
                assertTrue(
                    abs(freshSeek.second - afterReload.second) <= 0.01f,
                    "After the reload the stage is at ${afterReload.second}, but a fresh seek to the playhead shows ${freshSeek.second}",
                )
            }
        } finally {
            decks.deleteRecursively()
        }
    }

    private fun QaStudio.stageState(): Pair<Int, Float> = animatic.activeFromStateIndex to animatic.activeFraction

    private fun writeAtomically(target: Path, doc: DeckDocument) {
        val tmp = target.resolveSibling(".agent-${System.nanoTime()}.tmp")
        Files.writeString(tmp, CanonicalJson.print(doc))
        Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    }
}
