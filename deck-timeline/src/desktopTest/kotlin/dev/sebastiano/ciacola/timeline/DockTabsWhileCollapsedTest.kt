package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.ui.StudioCompositionProbe
import dev.sebastiano.ciacola.ui.decorateInTheme
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.jetbrains.jewel.ui.component.Text

/**
 * The docked bottom panel's tabs (#152). The tab row stays in the header band when the panel
 * collapses. The tab bodies do not: while the panel is collapsed, or while another tab shows, a
 * hidden body is not composed, so it neither recomposes nor runs its effects. Each body keeps its
 * saveable state (here, its scroll position) while it is hidden, and shows it again when it comes back.
 */
@OptIn(ExperimentalTestApi::class)
class DockTabsWhileCollapsedTest {

    @AfterTest
    fun clearProbe() {
        StudioCompositionProbe.listener = null
    }

    /** A stand-in for the Issues body: it reads [ticks], runs an effect on each tick, and scrolls. */
    private class FakeTab {
        var ticks by mutableIntStateOf(0)
        var compositions = 0
        var effectRuns = 0
        var listState: LazyListState? = null

        val content: @Composable () -> Unit = {
            compositions++
            val shownTicks = ticks
            val state = rememberLazyListState()
            listState = state
            LaunchedEffect(Unit) { snapshotFlow { ticks }.collect { effectRuns++ } }
            LazyColumn(state = state, modifier = Modifier.fillMaxSize().testTag("fake-issues-body")) {
                items(200) { index -> Text("Issue $index ($shownTicks)", Modifier.height(24.dp)) }
            }
        }
    }

    @Test
    fun hiddenTabBodiesDoNoWorkAndKeepTheirScrollPosition() = runComposeUiTest {
        val window = DocumentTimelineWindow(
            controller = TimelineFixtures.controller(),
            initialDocked = true,
            initialExpanded = false,
        )
        window.bottomDockHeaderLeading = { Box(Modifier.size(120.dp, 20.dp).testTag("fake-dock-tabs")) }
        val issues = FakeTab()
        val probed = mutableListOf<String>()
        StudioCompositionProbe.listener = { scope -> synchronized(probed) { probed += scope } }
        setContent {
            Box(Modifier.size(1_280.dp, 800.dp)) {
                window.decorator.decorateInTheme(isDark = true) { Box(Modifier.size(320.dp, 180.dp)) }
            }
        }
        waitForIdle()
        // Collapsed, the header band holds the tab row.
        onNodeWithTag("ciacola-timeline-collapsed-bar").assertExists()
        onNodeWithTag("fake-dock-tabs").assertExists()

        // Open the Issues tab and scroll its list.
        window.alternateBottomContent = issues.content
        waitForIdle()
        onNodeWithTag("fake-dock-tabs").assertExists()
        runOnIdle { checkNotNull(issues.listState).requestScrollToItem(60) }
        waitForIdle()
        assertEquals(60, checkNotNull(issues.listState).firstVisibleItemIndex)

        // Collapse the panel, as the Issues tab's Collapse control does.
        window.alternateBottomContent = null
        window.timelineExpanded = false
        waitForIdle()
        onNodeWithTag("fake-issues-body").assertDoesNotExist()
        onNodeWithTag("fake-dock-tabs").assertExists()

        // While collapsed, a change the hidden bodies read reaches neither of them.
        val compositions = issues.compositions
        val effectRuns = issues.effectRuns
        synchronized(probed) { probed.clear() }
        repeat(5) {
            issues.ticks++
            waitForIdle()
        }
        assertEquals(compositions, issues.compositions, "the hidden Issues body never recomposes")
        assertEquals(effectRuns, issues.effectRuns, "the hidden Issues body runs no effect")
        assertTrue(
            synchronized(probed) { StudioCompositionProbe.TimelinePanelRoot !in probed },
            "the hidden timeline tracks never compose: $probed",
        )

        // Open the Issues tab again: the list is back where it was.
        window.alternateBottomContent = issues.content
        waitForIdle()
        assertEquals(60, checkNotNull(issues.listState).firstVisibleItemIndex, "the Issues list keeps its scroll position")

        // Switch to the Timeline tab and back: the Issues body is hidden meanwhile, and keeps its place.
        window.alternateBottomContent = null
        window.timelineExpanded = true
        waitForIdle()
        onNodeWithTag("fake-issues-body").assertDoesNotExist()
        val compositionsWhileTimeline = issues.compositions
        issues.ticks++
        waitForIdle()
        assertEquals(compositionsWhileTimeline, issues.compositions, "the Issues body does not recompose behind the Timeline tab")
        window.alternateBottomContent = issues.content
        waitForIdle()
        assertEquals(60, checkNotNull(issues.listState).firstVisibleItemIndex, "the Issues list keeps its scroll position across tabs")
    }
}
