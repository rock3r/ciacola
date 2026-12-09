package dev.sebastiano.ciacola.qa

import dev.sebastiano.ciacola.document.TransitionType
import dev.sebastiano.ciacola.review.ReviewAnimationKind
import dev.sebastiano.spectre.testing.runSpectreTest
import java.awt.event.InputEvent
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay
import org.junit.Rule

/**
 * Right-clicking a slide transition pill in the timeline's header band offers "Ask Agent…", and the
 * composer it opens sits next to the pill and is about that whole slide transition. The pill's
 * tooltip never covers the menu.
 */
class TimelineTransitionAskAgentSpectreTest {

    @get:Rule
    val qa = QaStudioRule()

    @Test
    fun rightClickingATransitionPillAsksTheAgentAboutThatTransition(): Unit = runSpectreTest(timeout = 180.seconds) {
        val studio = qa.launchStudio(worker = "timeline-transition-ask-agent", deckId = "foundation")
        with(studio) {
            openTimeline()
            // The first transition the header band draws as a pill: the sample deck's Magic Move.
            val info = controller.snapshot.transitionHeaders.first {
                it.transitionSpec.type != TransitionType.None && it.segmentMs > 0
            }
            val pillTag = "ciacola-header-transition-${info.fromSlideId}-${info.toSlideId}"
            val pill = automator.waitForNode(tag = pillTag, timeout = 5.seconds)
            // Hovering shows the tooltip first, which proves the check below can see one.
            automator.moveTo(pill)
            automator.waitUntil(description = "the pill's tooltip shows on hover", timeout = 5.seconds) {
                pillTooltip() != null
            }
            awtClick(pill.center(), buttonMask = InputEvent.BUTTON3_DOWN_MASK)
            settle()
            val askItem = automator.findOneByTestTag("ciacola-context-ask-agent-animation")
                ?: automator.allNodes().lastOrNull { it.text == "Ask Agent…" || "Ask Agent…" in it.texts }
                ?: error("no Ask Agent item on $pillTag; texts: " + automator.allNodes().mapNotNull { it.text }.take(80))
            // Longer than Jewel's tooltip delay, with the pointer resting on the pill.
            repeat(6) {
                assertNull(pillTooltip(), "the pill's tooltip covers its open context menu")
                delay(250.milliseconds)
            }
            settle()
            assertNull(pillTooltip(), "the pill's tooltip covers its open context menu")
            saveScreenshot("timeline-transition-ask-agent-1-menu.png")

            automator.click(askItem)
            automator.waitUntil(description = "the composer opens about the transition", timeout = 5.seconds) {
                review.pendingSelection?.animation != null
            }
            val composer = automator.waitForNode(tag = "ciacola-review-composer-popup", timeout = 5.seconds)
            settle()
            saveScreenshot("timeline-transition-ask-agent-2-composer.png")

            val animation = assertNotNull(review.pendingSelection?.animation)
            assertEquals(ReviewAnimationKind.Transition, animation.kind)
            assertEquals(info.fromSlideId, animation.slideId)
            assertEquals(info.toSlideId, animation.toSlideId)
            assertNull(animation.nodeId, "the pill is the whole transition, not one element of it")
            assertTrue(animation.summary.startsWith("magicMove"), animation.summary)

            // Next to the pill: just above or below it, overlapping it horizontally.
            val composerBounds = checkNotNull(composer.boundsOnScreen)
            val pillBounds = checkNotNull(pill.boundsOnScreen)
            val gapAbove = pillBounds.y - (composerBounds.y + composerBounds.height)
            val gapBelow = composerBounds.y - (pillBounds.y + pillBounds.height)
            assertTrue(
                gapAbove in 0..40 || gapBelow in 0..40,
                "composer $composerBounds is not next to pill $pillBounds; anchor=${review.pendingSelection?.anchorBoundsInRoot}",
            )
            assertTrue(
                pill.center().x in (composerBounds.x - 400)..(composerBounds.x + composerBounds.width + 400),
                "composer $composerBounds is far from the pill at ${pill.center()}",
            )
        }
    }

    /** The pill's tooltip text while its tooltip popup shows. The pill's own description does not count. */
    private fun QaStudio.pillTooltip(): String? = automator.allNodes()
        .flatMap { listOfNotNull(it.text) + it.texts }
        .firstOrNull { it.startsWith("Edit transition · ") }
}
