package dev.sebastiano.ciacola.review

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import kotlin.test.Test
import kotlin.test.assertEquals

/** Hovering in Inspect must not walk the semantics trees (via reflection) on every pointer move (#232). */
class ReviewHoverSemanticsCacheTest {

    @Test
    fun hoverCollectsSemanticsOncePerStageStateWhileClicksStayFresh() {
        var slide = SlideCaptureContext(sceneIndex = 0, frameIndex = 0)
        var revision = 0L
        var collections = 0
        val coordinator = ReviewStageCoordinator().apply {
            stageBoundsInRoot = Rect(0f, 0f, 1920f, 1080f)
            currentSlideContextProvider = { slide }
            documentRevisionProvider = { revision }
            semanticsHitsSource = {
                collections++
                emptyList()
            }
        }

        repeat(40) { i -> coordinator.resolveHoverHit(Offset(10f * i, 20f)) }
        assertEquals(1, collections, "hovering one slide state collects the semantics once")

        slide = slide.copy(frameIndex = 1)
        repeat(10) { i -> coordinator.resolveHoverHit(Offset(5f * i, 5f)) }
        assertEquals(2, collections, "a new build collects again")

        coordinator.stageBoundsInRoot = Rect(0f, 0f, 960f, 540f)
        coordinator.resolveHoverHit(Offset(1f, 1f))
        assertEquals(3, collections, "a resized stage collects again")

        revision++
        repeat(5) { i -> coordinator.resolveHoverHit(Offset(2f * i, 2f)) }
        assertEquals(4, collections, "a deck edit while hovering collects again")

        coordinator.resolveHit(Offset(1f, 1f), dragRect = null)
        assertEquals(5, collections, "a click resolves against fresh semantics")
    }
}
