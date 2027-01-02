package dev.bnorm.storyboard.easel

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.bnorm.storyboard.Storyboard
import dev.bnorm.storyboard.easel.overview.EaselOverview
import dev.bnorm.storyboard.easel.overview.LocalOverviewSlideBadgeProvider
import dev.bnorm.storyboard.easel.overview.stripBadgeText
import dev.bnorm.storyboard.text.Text
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The Overview strip asks the host for a slide's badge once per column, not in each build frame item:
 * every build frame of a slide shows the same badge, and an item recomposes on every frame of its
 * border color animation (#235).
 */
@OptIn(ExperimentalTestApi::class)
class EaselOverviewStripBadgeCallsTest {

    private val deck: Storyboard = Storyboard.build(title = "Badges") {
        scene(frames = listOf("1a", "1b", "1c", "1d")) { Text("Slide 1") }
        scene(frames = listOf("2a")) { Text("Slide 2") }
    }

    @Test
    fun theStripAsksForEachBadgeOncePerColumn() = runComposeUiTest {
        val calls = ConcurrentHashMap<Int, AtomicInteger>()
        val provider: (Int) -> String? = { index ->
            calls.getOrPut(index) { AtomicInteger() }.incrementAndGet()
            if (index == 0) "Reprise" else null
        }
        lateinit var story: Animatic
        setContent {
            val animatic = rememberAnimatic(storyboard = { deck })
            story = animatic
            CompositionLocalProvider(LocalOverviewSlideBadgeProvider provides provider) {
                Box(Modifier.size(1400.dp, 700.dp)) {
                    EaselOverview(animatic) { Easel(animatic) }
                }
            }
        }
        waitForIdle()
        onRoot().performKeyInput { pressKey(Key.Escape) }
        mainClock.advanceTimeBy(600)
        waitForIdle()
        onNodeWithTag("easel-overview-strip-item-0-3", useUnmergedTree = true).assertExists()
        assertTrue(calls.getValue(0).get() > 0, "the strip shows the badge of the host")
        calls.clear()

        // Step through the builds of slide 1: each step moves the current build of that column.
        repeat(3) {
            onRoot().performKeyInput { pressKey(Key.DirectionDown) }
            mainClock.advanceTimeBy(600)
            waitForIdle()
        }

        assertEquals(Storyboard.Index(0, 3), story.currentIndex)
        val slide1Calls = calls[0]?.get() ?: 0
        println("Strip badge provider calls for slide 1 over 3 build steps: $slide1Calls")
        // Asked per build item, the strip made 68 lookups here: every item asked again on each frame of
        // its border color animation. Asked per column, it makes at most one per build step.
        assertTrue(slide1Calls <= 3, "expected at most one badge lookup per build step, got $slide1Calls")
    }

    @Test
    fun stripBadgeTextKeepsItsFormat() {
        assertEquals("#03 · Build Step 1 of 2 · Reprise", stripBadgeText(2, 0, 2, "Reprise"))
        assertEquals("#03 · Build Step 2 of 2", stripBadgeText(2, 1, 2, null))
        assertEquals("#01", stripBadgeText(0, 0, 1, null))
        assertEquals("#01 · Reprise", stripBadgeText(0, 0, 1, "Reprise"))
    }
}
