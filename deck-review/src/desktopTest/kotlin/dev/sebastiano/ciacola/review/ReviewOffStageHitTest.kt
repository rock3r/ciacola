package dev.sebastiano.ciacola.review

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * In review, a node that is off stage at the playhead (not entered yet, or exited) gets no hover box
 * and takes no click: the hit falls through to what is on stage under it.
 */
class ReviewOffStageHitTest {

    @Test
    fun hoverAndClickSkipOffStageNodesLive() {
        var offStage = setOf("late")
        val coordinator = ReviewStageCoordinator().apply {
            stageBoundsInRoot = Rect(0f, 0f, 1920f, 1080f)
            offStageNodeIdsProvider = { offStage }
            semanticsHitsSource = {
                listOf(
                    ReviewTargetHit(kind = "Text", label = "Backdrop", bounds = StageRectDto(100f, 100f, 900f, 600f), nodeId = "backdrop"),
                    ReviewTargetHit(kind = "Text", label = "Late", bounds = StageRectDto(200f, 200f, 300f, 300f), nodeId = "late"),
                )
            }
        }

        val point = Offset(250f, 250f)
        assertEquals("backdrop", coordinator.resolveHoverHit(point).nodeId, "hover before the build-in")
        assertEquals("backdrop", coordinator.resolveHit(point, dragRect = null).nodeId, "click before the build-in")

        offStage = emptySet()
        assertEquals("late", coordinator.resolveHoverHit(point).nodeId, "hover once the build-in has started")
        assertEquals("late", coordinator.resolveHit(point, dragRect = null).nodeId)
    }
}
