package dev.sebastiano.ciacola.timeline

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

@OptIn(ExperimentalTestApi::class)
class MagicMoveArcPathTest {
    @Test
    fun `the preview line follows every arc of the path`() = runComposeUiTest {
        // Two half circles after one `a`, with flags that touch the next number.
        val trajectory = assertNotNull(MagicMoveTrajectory.of("M0 0a10 10 0 0120 0 10 10 0 0120 0"))
        assertEquals(40f, trajectory.pathEnd.x, 0.05f)
        assertEquals(0f, trajectory.pathEnd.y, 0.05f)
    }
}
