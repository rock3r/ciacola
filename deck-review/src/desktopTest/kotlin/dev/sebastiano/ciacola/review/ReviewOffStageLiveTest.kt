package dev.sebastiano.ciacola.review

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.CompositionLocalProvider
import kotlinx.coroutines.CoroutineScope
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull

/**
 * Review follows the off-stage set live: the hover box updates when a node enters or exits under a
 * pointer that does not move, and a keyboard pin on an off-stage node selected in Layers draws no
 * box around it.
 */
@OptIn(ExperimentalTestApi::class)
class ReviewOffStageLiveTest {

    private val backdropBounds = StageRectDto(100f, 100f, 900f, 600f)

    private fun coordinator(offStage: () -> Set<String>) = ReviewStageCoordinator().apply {
        stageBoundsInRoot = Rect(0f, 0f, 1000f, 1000f)
        stageFormatSize = IntSize(1000, 1000)
        offStageNodeIdsProvider = offStage
        semanticsHitsSource = {
            listOf(ReviewTargetHit(kind = "Text", label = "Backdrop", bounds = backdropBounds, nodeId = "backdrop"))
        }
    }

    @Test
    fun hoverBoxFollowsANodeThatEntersUnderAStillPointer() = runComposeUiTest {
        var offStage by mutableStateOf(setOf("late"))
        val coordinator = coordinator { offStage }
        var hovered: ReviewTargetHit? = null
        setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f)) {
                Box(Modifier.requiredSize(1000.dp).onGloballyPositioned { coordinator.stageRootCoordinates = it }) {
                    Box(
                        Modifier.offset(200.dp, 200.dp).requiredSize(100.dp).onGloballyPositioned {
                            coordinator.registerTarget("late", "Shape", "Late", "", isContainer = false, coordinates = it, nodeId = "late")
                        },
                    )
                }
                hovered = rememberHoveredReviewHit(coordinator, isInspectActive = true)
            }
        }
        coordinator.hoverStagePoint = Offset(250f, 250f)
        waitForIdle()
        assertEquals("backdrop", hovered?.nodeId, "before the build-in, the hover box is on the backdrop")

        // The pointer does not move; the node enters under it.
        offStage = emptySet()
        waitForIdle()
        assertEquals("late", hovered?.nodeId, "once it is on stage, the hover box moves to the node")

        // And it exits again.
        offStage = setOf("late")
        waitForIdle()
        assertEquals("backdrop", hovered?.nodeId, "after its build-out, the hover box goes back to the backdrop")
    }

    @Test
    fun keyboardPinOnAnOffStageNodeSelectedInLayersDrawsNoBoxAroundIt() = runComposeUiTest {
        val coordinator = coordinator { setOf("late") }
        lateinit var scope: CoroutineScope
        setContent {
            scope = rememberCoroutineScope()
            CompositionLocalProvider(LocalDensity provides Density(1f)) {
                Box(Modifier.requiredSize(1000.dp).onGloballyPositioned { coordinator.stageRootCoordinates = it }) {
                    Box(
                        Modifier.offset(200.dp, 200.dp).requiredSize(100.dp).onGloballyPositioned {
                            coordinator.registerTarget("late", "Shape", "Late", "", isContainer = false, coordinates = it, nodeId = "late")
                        },
                    )
                }
            }
        }
        waitForIdle()
        runOnIdle { coordinator.pinCommentAtCurrentTarget(scope, preferredNodeId = "late") }
        waitForIdle()
        val pending = assertNotNull(coordinator.pendingSelection, "the pin opens the composer")
        assertNotEquals(StageRectDto(200f, 200f, 300f, 300f), pending.selectionBounds, "no box around the off-stage node")
        assertNotEquals(StageRectDto(200f, 200f, 300f, 300f), pending.target.bounds, "the target has no off-stage bounds")
    }
}
