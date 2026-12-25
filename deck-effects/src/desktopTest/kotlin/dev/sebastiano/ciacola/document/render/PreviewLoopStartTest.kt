package dev.sebastiano.ciacola.document.render

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Density
import dev.bnorm.storyboard.Storyboard
import dev.bnorm.storyboard.easel.ScenePreview
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.LoopConfigSpec
import dev.sebastiano.ciacola.document.LoopStartAnchor
import dev.sebastiano.ciacola.document.LoopStartSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RenderSession
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.SpecimenPayload
import dev.sebastiano.ciacola.document.deckSpecimens
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.Dispatchers

/** A still preview of a slide (Presenter's Current and Next) starts loops by the slide and step it shows. */
class PreviewLoopStartTest {

    private val specimens = deckSpecimens {
        specimen("test.spinner") {
            loop("spin", periodMs = PERIOD_MS)
            content { Box(Modifier.fillMaxSize()) }
        }
    }

    /** The first slide has [firstSlideSteps] steps. The second has two, and its loop starts at the last one. */
    private fun deck(firstSlideSteps: Int) = DeckDocument(
        id = "preview-loop-start",
        stage = compactStage(200, 120),
        loopConfigs = mapOf(LOOP_ID to LoopConfigSpec(start = LoopStartSpec(after = LoopStartAnchor.Beat, beat = 1))),
        slides = listOf(
            SlideSpec(id = "first", beats = List(firstSlideSteps) { BeatSpec() }),
            SlideSpec(
                id = "second",
                beats = listOf(BeatSpec(), BeatSpec()),
                nodes = listOf(NodeSpec(id = "spinner", specimen = SpecimenPayload(ref = "test.spinner"))),
            ),
        ),
    )

    /** Shows [steps] of the second slide in turn, and returns how far the loop gets in 400 ms on each. */
    private fun loopProgressOn(firstSlideSteps: Int, steps: List<Int>): List<Long> {
        val document = deck(firstSlideSteps)
        var nowMs = 1_000L
        val session = RenderSession.forPresent(documentProvider = { document }, freeClockMillis = { nowMs })
        var step by mutableStateOf(steps.first())
        val scene = ImageComposeScene(
            width = 200,
            height = 120,
            density = Density(1f),
            coroutineContext = Dispatchers.Unconfined,
        ) {
            val storyboard = rememberDocumentStoryboard(session, DocumentRenderConfig(baseDensity = 1f, specimens = specimens))
            ScenePreview(storyboard = storyboard, index = Storyboard.Index(1, step))
        }
        try {
            var frame = 0L
            fun render() = repeat(4) { scene.render(++frame * 16_000_000L).close() }
            return steps.map { shown ->
                step = shown
                render()
                assertEquals(true, session.isLoopMounted(LOOP_ID), "The specimen is not on screen")
                val before = session.loopMillis(LOOP_ID, PERIOD_MS)
                nowMs += 400L
                session.loopMillis(LOOP_ID, PERIOD_MS) - before
            }
        } finally {
            scene.close()
        }
    }

    // Offscreen scenes run on the AWT event thread, where Compose runs its layout-rect callbacks.
    @Test
    fun `a loop plays on the step it starts at`(): Unit = onComposeUiThread {
        assertEquals(listOf(400L), loopProgressOn(firstSlideSteps = 2, steps = listOf(1)))
    }

    @Test
    fun `a loop waits for its step when the first slide has fewer steps`(): Unit = onComposeUiThread {
        assertEquals(listOf(0L), loopProgressOn(firstSlideSteps = 1, steps = listOf(0)))
    }

    @Test
    fun `a loop follows the preview forward and back`(): Unit = onComposeUiThread {
        assertEquals(listOf(0L, 400L, 0L), loopProgressOn(firstSlideSteps = 2, steps = listOf(0, 1, 0)))
    }

    private companion object {
        const val PERIOD_MS = 10_000L
        const val LOOP_ID = "test.spinner/spin"
    }
}
