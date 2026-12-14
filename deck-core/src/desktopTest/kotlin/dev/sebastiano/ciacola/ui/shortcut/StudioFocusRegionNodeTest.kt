package dev.sebastiano.ciacola.ui.shortcut

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * `studioFocusRegion`, which moved from `composed {}` to `Modifier.Node` (#234), keeps its
 * behaviour: a region holds focus while any node inside it does, nested regions hold it together,
 * and a region that leaves the tree while focused gives it back.
 */
@OptIn(ExperimentalTestApi::class)
class StudioFocusRegionNodeTest {

    @Test
    fun regionsFollowFocusAndNestedRegionsHoldItTogether() = runComposeUiTest {
        val tracker = StudioFocusRegionTracker()
        val inner = FocusRequester()
        val other = FocusRequester()
        setContent {
            CompositionLocalProvider(LocalStudioFocusRegionTracker provides tracker) {
                Column {
                    Box(Modifier.studioFocusRegion(StudioFocusRegion.Timeline)) {
                        Box(Modifier.studioFocusRegion(StudioFocusRegion.Inspector)) {
                            Box(Modifier.size(10.dp).focusRequester(inner).focusable())
                        }
                    }
                    Box(Modifier.studioFocusRegion(StudioFocusRegion.AppBar)) {
                        Box(Modifier.size(10.dp).focusRequester(other).focusable())
                    }
                }
            }
        }
        waitForIdle()
        assertTrue(tracker.focusedRegions.isEmpty())

        runOnIdle { inner.requestFocus() }
        waitForIdle()
        assertEquals(setOf(StudioFocusRegion.Timeline, StudioFocusRegion.Inspector), tracker.focusedRegions)

        runOnIdle { other.requestFocus() }
        waitForIdle()
        assertEquals(setOf(StudioFocusRegion.AppBar), tracker.focusedRegions)
    }

    @Test
    fun aRegionThatLeavesTheTreeWhileFocusedGivesItBack() = runComposeUiTest {
        val tracker = StudioFocusRegionTracker()
        val field = FocusRequester()
        var shown by mutableStateOf(true)
        setContent {
            CompositionLocalProvider(LocalStudioFocusRegionTracker provides tracker) {
                if (shown) {
                    Box(Modifier.studioFocusRegion(StudioFocusRegion.SidePanel)) {
                        Box(Modifier.size(10.dp).focusRequester(field).focusable())
                    }
                }
            }
        }
        waitForIdle()
        runOnIdle { field.requestFocus() }
        waitForIdle()
        assertEquals(setOf(StudioFocusRegion.SidePanel), tracker.focusedRegions)

        runOnIdle { shown = false }
        waitForIdle()
        assertTrue(tracker.focusedRegions.isEmpty())
    }

    @Test
    fun aRegionOutsideStudioDoesNothing() = runComposeUiTest {
        val field = FocusRequester()
        setContent {
            Box(Modifier.studioFocusRegion(StudioFocusRegion.Stage)) {
                Box(Modifier.size(10.dp).focusRequester(field).focusable())
            }
        }
        waitForIdle()
        runOnIdle { field.requestFocus() }
        waitForIdle()
    }
}
