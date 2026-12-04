package dev.bnorm.storyboard.easel

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

@OptIn(ExperimentalTestApi::class)
class PresentedFrameSnapshotTest {

    /**
     * The freeze snapshot must keep showing the frame it was taken from: the same pixels as that
     * live frame, even after the child layers it was recorded from draw new content or leave the
     * composition (their native render nodes are then freed).
     */
    @Test
    fun snapshotShowsTheCapturedFrameAfterChildLayersChangeOrLeave() = runComposeUiTest {
        var topColor by mutableStateOf(Color.Red)
        var showChildren by mutableStateOf(true)
        var takeSnapshot by mutableStateOf(false)
        var showSnapshot by mutableStateOf(false)
        var snapshot: PresentedFrameSnapshot? = null
        setContent {
            val layer = rememberGraphicsLayer()
            Box(
                Modifier
                    .size(60.dp, 40.dp)
                    .testTag("stage")
                    .drawWithContent {
                        // Like Easel: record every pass, so child layers re-record their new content.
                        layer.record { this@drawWithContent.drawContent() }
                        if (takeSnapshot && snapshot == null) snapshot = snapshotPresentedFrame(layer)
                        val frozen = snapshot
                        if (showSnapshot && frozen != null) with(frozen) { drawSnapshot() } else drawLayer(layer)
                    },
            ) {
                if (showChildren) {
                    Column {
                        // Each child draws in a layer of its own, so it is a separate render node.
                        Box(Modifier.size(60.dp, 20.dp).graphicsLayer().background(topColor))
                        Box(Modifier.size(60.dp, 20.dp).graphicsLayer(alpha = 0.5f).background(Color.Blue))
                    }
                }
            }
        }
        waitForIdle()
        val live = onNodeWithTag("stage").captureToImage().toPixelMap()

        runOnIdle { takeSnapshot = true }
        waitForIdle()
        assertNotNull(snapshot, "A snapshot is taken")

        runOnIdle {
            showSnapshot = true
            topColor = Color.Green
        }
        waitForIdle()
        val frozenAfterChange = onNodeWithTag("stage").captureToImage().toPixelMap()

        runOnIdle { showChildren = false }
        waitForIdle()
        val frozenAfterLeave = onNodeWithTag("stage").captureToImage().toPixelMap()

        for (y in 0 until live.height) {
            for (x in 0 until live.width) {
                assertEquals(live[x, y], frozenAfterChange[x, y], "Pixel ($x, $y) after the child changed")
                assertEquals(live[x, y], frozenAfterLeave[x, y], "Pixel ($x, $y) after the children left")
            }
        }
        runOnIdle { snapshot?.release() }
    }
}
