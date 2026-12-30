package dev.sebastiano.ciacola.review

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.unit.IntSize
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.runBlocking

/**
 * A comment composer that was asked for on one deck never opens over the next one. `runBlocking` starts the
 * launched work only after its block ends, so the deck always changes before the composer is ready.
 */
class ReviewComposerDeckSwitchTest {

    private val coordinator = ReviewStageCoordinator().apply {
        stageFormatSize = IntSize(1920, 1080)
        semanticsHitsSource = { emptyList() }
        fallbackNodeBoundsResolver = { Rect(100f, 100f, 500f, 200f) }
    }

    private val animationRequest = ReviewAnimationRequest(
        animation = ReviewAnimationRef(kind = ReviewAnimationKind.BuildStep, slideId = "s1", beat = 2),
        sceneIndex = 0,
        frameIndex = 2,
    )

    private fun ask(askForComposer: CoroutineScope.() -> Boolean, meanwhile: () -> Unit) = runBlocking {
        assertTrue(askForComposer())
        assertNull(coordinator.pendingSelection, "the composer is not open yet")
        meanwhile()
    }

    @Test
    fun aComposerForAnElementDoesNotOpenOnTheNextDeck() {
        ask({ coordinator.openComposerForElement(this, "s1:title") }) { coordinator.leaveDeck() }
        assertNull(coordinator.pendingSelection)
    }

    @Test
    fun aComposerForSeveralElementsDoesNotOpenOnTheNextDeck() {
        ask({ coordinator.openComposerForElements(this, listOf("s1:title", "s1:footer")) }) { coordinator.leaveDeck() }
        assertNull(coordinator.pendingSelection)
    }

    @Test
    fun aComposerForAnAnimationDoesNotOpenOnTheNextDeck() {
        ask({ coordinator.openComposerForAnimation(this, animationRequest, stageShowsStart = false) }) {
            coordinator.leaveDeck()
        }
        assertNull(coordinator.pendingSelection)
    }

    @Test
    fun everyComposerOpensWhileTheDeckStaysOpen() {
        val requests = listOf<CoroutineScope.() -> Boolean>(
            { coordinator.openComposerForElement(this, "s1:title") },
            { coordinator.openComposerForElements(this, listOf("s1:title", "s1:footer")) },
            { coordinator.openComposerForAnimation(this, animationRequest, stageShowsStart = false) },
        )
        for (request in requests) {
            // Popups also close for other reasons, such as another Studio mode. That is not another deck.
            ask(request) { coordinator.dismissActivePopups() }
            assertNotNull(coordinator.pendingSelection)
            coordinator.dismissActivePopups()
        }
    }

    @Test
    fun leavingADeckClosesItsComposerAndTheNextDeckCanOpenOne() {
        ask({ coordinator.openComposerForElement(this, "s1:title") }) {}
        assertNotNull(coordinator.pendingSelection)

        coordinator.leaveDeck()
        assertNull(coordinator.pendingSelection)

        ask({ coordinator.openComposerForElement(this, "s1:footer") }) {}
        assertEquals("s1:footer", coordinator.pendingSelection?.target?.nodeId)
    }
}
