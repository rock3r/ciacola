package dev.sebastiano.ciacola.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * When the items of a roving focus group change, the highlight stays on the same item, or is
 * clamped when that item is gone. The group used to move the highlight while composing, so the
 * composition wrote state that it had just read (#228). It now moves it once the frame is applied.
 */
@OptIn(ExperimentalTestApi::class)
class RovingFocusReconcileTest {

    @Test
    fun theHighlightFollowsItsItemAndMovesOnlyAfterTheFrameIsApplied() = runComposeUiTest {
        val state = RovingFocusState()
        var keys by mutableStateOf(listOf<Any>("a", "b", "c"))
        // What composition saw for each set of keys, right after it built the group's modifier.
        val seenWhileComposing = mutableListOf<Pair<List<Any>, Int>>()
        setContent {
            val itemKeys = keys
            val modifier = Modifier.size(10.dp).rovingFocusGroup(
                state = state,
                count = itemKeys.size,
                name = "Items",
                itemKeys = itemKeys,
                itemLabel = { itemKeys[it].toString() },
            ) { _, _ -> }
            seenWhileComposing += itemKeys to Snapshot.withoutReadObservation { state.current }
            Box(modifier)
        }
        waitForIdle()
        runOnIdle { state.current = 2 }
        waitForIdle()

        runOnIdle { keys = listOf("x", "a", "b", "c") }
        waitForIdle()
        assertEquals(3, state.current, "the highlight stays on item c")
        assertEquals(2, seenWhileComposing.first { it.first == keys }.second, "composition does not move the highlight")

        runOnIdle { keys = listOf("x", "a", "b") }
        waitForIdle()
        assertEquals(2, state.current, "the highlight is clamped when its item is gone")
        assertEquals(3, seenWhileComposing.first { it.first == keys }.second, "composition does not move the highlight")
    }

    @Test
    fun reconciledOnlyReads() {
        val state = RovingFocusState()
        state.reconcile(listOf("a", "b", "c"))
        state.current = 1
        assertEquals(2, state.reconciled(listOf("x", "a", "b", "c")))
        assertEquals(1, state.current, "reconciled does not move the highlight")
    }
}
