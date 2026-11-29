package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckSpecimenRegistry
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.SpecimenPayload
import dev.sebastiano.ciacola.document.deckSpecimens
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class DocumentTimelineHotReloadSpecimensTest {

    @Test
    fun updateSpecimensReplansSpecimenLoopsAndPreservesControllerState() {
        val doc = DeckDocument(
            id = "timeline-hotreload",
            slides = listOf(
                SlideSpec(
                    id = "s1",
                    title = "Slide One",
                    beats = listOf(BeatSpec(), BeatSpec()),
                    nodes = listOf(
                        NodeSpec(
                            id = "sp1",
                            frame = FrameSpec(x = 100.0, y = 100.0, w = 400.0, h = 240.0),
                            specimen = SpecimenPayload(ref = "demo.splitPulse"),
                        ),
                    ),
                ),
                SlideSpec(
                    id = "s2",
                    title = "Slide Two",
                    beats = listOf(BeatSpec()),
                ),
            ),
        )
        val store = DeckDocumentStore(initialDocument = doc, initialLoad = DeckLoadState.Loaded)
        val controller = DocumentTimelineController(
            store = store,
            specimens = DeckSpecimenRegistry.Empty,
        )

        val loopTrackId = "doc:loop:demo.splitPulse/pulse"
        assertNull(controller.snapshot.trackRefsByTrackId[loopTrackId])

        controller.seekToMs(200)
        controller.updatePresentedLocation(slideId = "s2", sceneIndex = 1, beatIndex = 0)
        controller.setTrackFilter(TimelineTrackFilterMode.CurrentSlide)
        controller.trackSearchQuery = "Pulse"
        controller.selectBeatHeader("s2", 0)
        val selectionBefore = controller.selection

        val refreshedSpecimens = deckSpecimens {
            specimen("demo.splitPulse", label = "Split Pulse") {
                loop(name = "pulse", label = "Split Pulse Loop", periodMs = 2_000L)
                content { Box(Modifier.fillMaxSize()) }
            }
        }
        controller.updateSpecimens(refreshedSpecimens)

        assertSame(refreshedSpecimens, controller.specimens)
        val loopRef = assertNotNull(
            controller.snapshot.trackRefsByTrackId[loopTrackId] as? DocumentTimelineTrackRef.LoopTrackBar,
            "Expected planned loop track after updateSpecimens; got ${controller.snapshot.trackRefsByTrackId.keys}",
        )
        assertEquals(2_000L, loopRef.defaultPeriodMs)
        assertTrue(controller.snapshot.snapshot.tracks.any { it.trackId == loopTrackId && "Split Pulse" in it.label })

        // Controller state must survive specimen refresh untouched.
        assertEquals("s2", controller.currentPresentedSlideId)
        assertEquals(1, controller.currentPresentedSceneIndex)
        assertEquals(200, controller.playheadMs)
        assertEquals(TimelineTrackFilterMode.CurrentSlide, controller.trackFilterMode)
        assertEquals("Pulse", controller.trackSearchQuery)
        assertEquals(selectionBefore, controller.selection)
    }
}
