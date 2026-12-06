package dev.sebastiano.ciacola.qa

import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.text.TextRange
import dev.sebastiano.spectre.core.AutomatorNode
import dev.sebastiano.spectre.testing.runSpectreTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay
import org.junit.Rule

/**
 * A mouse selection in Studio's review note field shows no touch selection handles (#435).
 *
 * This harness renders popups inside the Studio window. [dev.sebastiano.ciacola.review.NativePopupTextSelectionHandlesSpectreTest]
 * covers the native popup window that the app uses, and the keyboard selection.
 */
class ReviewNoteSelectionHandlesSpectreTest {

    @get:Rule
    val qa = QaStudioRule()

    @Test
    fun mouseSelectionInTheReviewNoteShowsNoSelectionHandles(): Unit = runSpectreTest(timeout = 120.seconds) {
        val studio = qa.launchStudio(worker = "review-note-handles")
        with(studio) {
            automator.click(automator.waitForNode(tag = "ciacola-app-bar-mode-review", timeout = 10.seconds))
            automator.waitUntil(description = "inspect on", timeout = 5.seconds) { review.inspectModeEnabled }
            settle()
            automator.click(automator.waitForNode(tag = "ciacola-review-stage", timeout = 5.seconds))
            awaitComposerFocus()
            automator.typeText("The quick brown fox jumps over the lazy dog")
            automator.waitUntil(description = "note text typed", timeout = 5.seconds) {
                note().editableText?.contains("lazy dog") == true
            }
            // Handles only ever draw in a focused window.
            automator.focusWindow(note())
            delay(300)

            val field = checkNotNull(note().boundsOnScreen)
            automator.swipe(
                startX = field.x + 14,
                startY = field.y + 14,
                endX = field.x + field.width / 2,
                endY = field.y + 14,
                steps = 16,
                duration = 320.milliseconds,
            )
            delay(300)
            assertTrue(note().selection()?.collapsed == false, "the drag must select text")
            assertEquals(emptyList(), selectionHandleBounds(), "a mouse selection must not show selection handles")
        }
    }

    private fun QaStudio.note(): AutomatorNode = checkNotNull(automator.findOneByTestTag("ciacola-review-note-input"))

    private fun AutomatorNode.selection(): TextRange? =
        semantics().config.firstOrNull { it.key.name == "TextSelectionRange" }?.value as? TextRange

    /** Compose marks each selection handle with a `SelectionHandleInfo` semantics property. */
    private fun QaStudio.selectionHandleBounds() =
        automator.allNodes()
            .filter { node -> node.semantics().config.any { it.key.name == "SelectionHandleInfo" } }
            .map { it.boundsOnScreen }

    // Spectre has no public accessor for the semantics node, and the handle property carries no text.
    private fun AutomatorNode.semantics(): SemanticsNode =
        javaClass.getMethod("getSemanticsNode\$dev_sebastiano_spectre_core").invoke(this) as SemanticsNode
}
