package dev.sebastiano.ciacola.review

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The selected-pin popup holds the keyboard when it opens, so Esc closes it at once, but it is not a
 * Tab stop: it covers the whole popup and draws no focus ring.
 */
@OptIn(ExperimentalTestApi::class)
class SelectedPinPopupFocusTest {

    @Test
    fun theOpenPinPopupHoldsTheKeyboardButIsNotATabStop() = runComposeUiTest {
        val closeRequests = mutableListOf<Boolean>()
        setContent {
            CiacolaJewelTheme(isDark = true) {
                var open by remember { mutableStateOf(true) }
                Box(Modifier.size(600.dp, 400.dp)) {
                    if (open) {
                        AnchoredSelectedPinPopup(
                            comment = focusTestComment,
                            outerBoundsInRoot = null,
                            stageBoundsInRoot = null,
                            stageFormatSize = IntSize(1920, 1080),
                            onClose = { fromEscapeKey ->
                                closeRequests += fromEscapeKey
                                open = false
                            },
                            onDelete = {},
                            onRetry = {},
                        )
                    }
                }
            }
        }
        waitForIdle()
        val popup = onNodeWithTag(POPUP)
        val config = popup.fetchSemanticsNode().config
        assertFalse(SemanticsProperties.Focused in config, "the popup must not be focusable by traversal")
        assertFalse(SemanticsActions.RequestFocus in config, "the popup must have no focus action")

        // Tab goes to a control inside the popup, which shows focus.
        popup.performKeyInput { pressKey(Key.Tab) }
        waitForIdle()
        val focused = SemanticsMatcher.expectValue(SemanticsProperties.Focused, true)
        val stops = onAllNodes(focused and hasAnyAncestor(hasTestTag(POPUP)), useUnmergedTree = true).fetchSemanticsNodes()
        assertEquals(1, stops.size, "Tab stops on one control inside the popup")

        // Esc still closes the popup from there.
        popup.performKeyInput { pressKey(Key.Escape) }
        waitForIdle()
        assertTrue(closeRequests.isNotEmpty(), "Esc asks the popup to close")
        assertEquals(true, closeRequests.first(), "the close comes from Esc")
    }

    private companion object {
        const val POPUP = "ciacola-review-pin-popup"
    }
}

private val focusTestComment = SlideReviewComment(
    id = "rc-focus",
    sceneIndex = 0,
    frameIndex = 0,
    sceneCount = 1,
    frameCount = 1,
    sceneHeader = "FOCUS TEST",
    stageX = 400f,
    stageY = 300f,
    target = ReviewTargetHit(kind = "Text", label = "Title", textSnippet = "Title"),
    note = "Tab past me",
    status = ReviewCommentStatus.Queued,
    createdAt = "2026-11-30T08:00:00Z",
)
