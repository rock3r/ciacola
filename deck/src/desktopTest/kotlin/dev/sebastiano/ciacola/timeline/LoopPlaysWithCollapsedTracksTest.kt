package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.bnorm.storyboard.easel.Easel
import dev.bnorm.storyboard.easel.rememberAnimatic
import dev.sebastiano.ciacola.createLoadedTestDeckStore
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RenderSession
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.SpecimenPayload
import dev.sebastiano.ciacola.document.deckSpecimens
import dev.sebastiano.ciacola.document.render.DocumentRenderConfig
import dev.sebastiano.ciacola.document.render.rememberDocumentStoryboard
import dev.sebastiano.ciacola.studio.TimelineAnimaticSyncEffects
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** An open loop plays on the stage whichever part of the timeline shows, and waits during a show. */
@OptIn(ExperimentalTestApi::class)
class LoopPlaysWithCollapsedTracksTest {
    @Test
    fun `play moves an open loop while the tracks are collapsed, expanded or hidden`() = runComposeUiTest {
        mainClock.autoAdvance = false
        val specimens = deckSpecimens {
            specimen("demo.loops", label = "Loops") {
                loop(name = "pulse", label = "Pulse", periodMs = 2_000L)
                content {}
            }
        }
        val node = NodeSpec(id = "loops", frame = FrameSpec(100.0, 100.0, 400.0, 300.0), specimen = SpecimenPayload(ref = "demo.loops"))
        val store = createLoadedTestDeckStore(
            DeckDocument(id = "loop-tracks", slides = listOf(SlideSpec(id = "s1", beats = listOf(BeatSpec()), nodes = listOf(node)))),
        )
        val controller = DocumentTimelineController(store = store, specimens = specimens)
        var tracks by mutableStateOf("collapsed")
        var presenting by mutableStateOf(false)
        setContent {
            CiacolaJewelTheme(isDark = true) {
                val session = remember { RenderSession.forPresent(store) }
                val storyboard = rememberDocumentStoryboard(session = session, config = DocumentRenderConfig(specimens = specimens))
                val animatic = rememberAnimatic(storyboard = { storyboard })
                TimelineAnimaticSyncEffects(controller, animatic, appScope = rememberCoroutineScope(), paused = presenting)
                Column {
                    Box(Modifier.size(480.dp, 270.dp)) { Easel(animatic) }
                    Box(Modifier.size(900.dp, 300.dp)) {
                        when (tracks) {
                            "collapsed" -> DocumentTimelineCollapsedBar(controller)
                            "expanded" -> DocumentTimelineStudioPanel(controller)
                        }
                    }
                }
            }
        }
        val loop = controller.snapshot.trackRefsByTrackId.values.filterIsInstance<DocumentTimelineTrackRef.LoopTrackBar>().first()
        runOnIdle { controller.enterLoopSubComp(loop.loopId) }
        mainClock.advanceTimeBy(200)
        runOnIdle { controller.togglePlayback() }
        assertTrue(controller.isPlaying)

        /** How far the loop moves in 200 ms, also over the end of its cycle. */
        fun played(): Long {
            val before = assertNotNull(controller.subCompositionScrubMillis)
            mainClock.advanceTimeBy(200)
            return Math.floorMod(assertNotNull(controller.subCompositionScrubMillis) - before, loop.effectivePeriodMs)
        }

        for (shown in listOf("collapsed", "expanded", "hidden", "collapsed")) {
            runOnIdle { tracks = shown }
            mainClock.advanceTimeBy(100)
            val moved = played()
            assertTrue(moved in 150L..250L, "$shown: 200 ms on the stage move the loop by as much, got $moved")
        }

        runOnIdle { presenting = true }
        mainClock.advanceTimeBy(100)
        assertEquals(0L, played(), "the loop's timeline waits during a show")
        runOnIdle { controller.isPlaying = false }
    }
}
