package dev.sebastiano.ciacola.studio

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import org.jetbrains.jewel.ui.component.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import dev.sebastiano.ciacola.ui.StudioCompositionProbe
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The App Bar recomposes whenever its model changes, such as on each move of a drag that edits the
 * deck. The mode switch then gets the same mode and recomposes no segment. Before this, it built
 * new segments each time and all three recomposed.
 */
@OptIn(ExperimentalTestApi::class)
class StudioModeSwitchRecompositionTest {

    private val counts = ConcurrentHashMap<String, AtomicInteger>()

    @AfterTest
    fun removeListener() {
        StudioCompositionProbe.listener = null
    }

    private fun segmentCounts(): Map<String, Int> = counts
        .filterKeys { it.startsWith("${StudioCompositionProbe.AppBarModeSegment}:") }
        .mapValues { it.value.get() }

    @Test
    fun `a host recomposition with the same mode recomposes no segment`() = runComposeUiTest {
        var mode by mutableStateOf(StudioMode.Edit)
        var tick by mutableIntStateOf(0)
        setContent {
            CiacolaJewelTheme(isDark = true) {
                Row(Modifier.size(400.dp, 40.dp)) {
                    // Read here, so the host recomposes on each tick and passes a new callback, as the App Bar does.
                    val seen = tick
                    Text("$seen")
                    StudioModeSegmentedControl(mode = mode, onSelectMode = { if (seen >= 0) mode = it })
                }
            }
        }
        waitForIdle()
        StudioCompositionProbe.listener = { counts.computeIfAbsent(it) { AtomicInteger() }.incrementAndGet() }
        repeat(STEPS) {
            runOnIdle { tick++ }
            waitForIdle()
        }
        assertEquals(emptyMap(), segmentCounts().filterValues { it > 0 }, "the same mode recomposes no segment")

        // A new mode still shows, and a click still reaches the latest callback.
        onNodeWithTag("ciacola-app-bar-mode-review").performClick()
        waitForIdle()
        assertEquals(StudioMode.Review, mode)
        onNodeWithTag("ciacola-app-bar-mode-review").assertIsSelected()
    }

    private companion object {
        const val STEPS = 10
    }
}
