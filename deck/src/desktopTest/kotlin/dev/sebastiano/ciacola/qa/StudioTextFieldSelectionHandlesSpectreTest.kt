package dev.sebastiano.ciacola.qa

import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.text.TextRange
import dev.sebastiano.ciacola.studio.renameSlide
import dev.sebastiano.spectre.core.AutomatorNode
import dev.sebastiano.spectre.testing.runSpectreTest
import java.awt.Rectangle
import java.awt.event.KeyEvent
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay
import org.jetbrains.skiko.hostOs
import org.junit.Rule

/**
 * Studio text fields that code focuses after a click show no touch selection handles after a
 * keyboard select-all (CMP-8946, worked around by `NoTouchSelectionHandles`).
 *
 * In each case a mouse press puts the window in touch input mode, and then code focuses the field,
 * so the pointer never touches the field before the selection. [ReviewNoteSelectionHandlesSpectreTest]
 * and [dev.sebastiano.ciacola.review.NativePopupTextSelectionHandlesSpectreTest] cover the review
 * composer, and show that the same steps without the workaround draw two handles.
 */
class StudioTextFieldSelectionHandlesSpectreTest {

    @get:Rule
    val qa = QaStudioRule()

    @Test
    fun selectAllInTheInlineTextEditorShowsNoSelectionHandles(): Unit = runSpectreTest(timeout = 120.seconds) {
        val studio = qa.launchStudio(worker = "handles-inline-text")
        with(studio) {
            settle()
            // Handles only ever draw in a focused window. Focus it first: focusing it later moves the
            // keyboard away from the field.
            automator.focusWindow(automator.waitForNode(tag = "ciacola-review-stage", timeout = 10.seconds))
            automator.click(automator.waitForNode(tag = "ciacola-studio-tab-element", timeout = 10.seconds))
            settle()
            // A double-click on stage text edits it in place, and the editor focuses its field.
            val eyebrow = stageText("FOUNDATION / PROVISIONAL", exact = true).centerOnScreen
            // A freshly launched stage can miss the first double-click: try again, past the double-click window.
            var attempts = 0
            while (automator.findOneByTestTag("ciacola-doc-inline-text-editor") == null) {
                check(attempts++ < 3) { "the inline text editor never opened" }
                awtClick(eyebrow)
                delay(60)
                awtClick(eyebrow)
                delay(1_000)
            }
            val field = awaitFocused("ciacola-doc-inline-text-field")
            // The double-click selects the word under the pointer: End collapses it to a caret.
            input.tap(KeyEvent.VK_END)
            automator.waitUntil(description = "caret at the end of the field", timeout = 5.seconds) {
                checkNotNull(automator.findOneByTestTag("ciacola-doc-inline-text-field")).selection()?.collapsed == true
            }
            check(field.editableText?.isNotEmpty() == true)
            assertNoHandlesAfterSelectAll(input, "ciacola-doc-inline-text-field")
        }
    }

    @Test
    fun selectAllInTheSlideTitleShowsNoSelectionHandles(): Unit = runSpectreTest(timeout = 120.seconds) {
        val studio = qa.launchStudio(worker = "handles-slide-title")
        with(studio) {
            settle()
            val stage = automator.waitForNode(tag = "ciacola-review-stage", timeout = 10.seconds)
            automator.focusWindow(stage)
            // A click on the stage, then Rename Slide focuses the Design inspector's Title field, as
            // the slide's context menu does.
            automator.click(stage)
            settle()
            onUi { studioWorkspace.renameSlide() }
            awaitFocused("ciacola-doc-slide-title")
            assertNoHandlesAfterSelectAll(input, "ciacola-doc-slide-title", typed = " probe")
        }
    }

    @Test
    fun selectAllInTheReviewPanelConversationIdShowsNoSelectionHandles(): Unit =
        runSpectreTest(timeout = 120.seconds) {
            val studio = qa.launchStudio(worker = "handles-review-conv-id")
            with(studio) {
                val panel = openReviewPanel()
                val toggle = automator.waitForNode(tag = "ciacola-review-agent-config-toggle", timeout = 10.seconds)
                automator.focusWindow(toggle)
                // A click in the panel, then a missing Conversation ID asks the panel to focus the field.
                automator.click(toggle)
                settle()
                onUi { reviewWindow.openForAgentConfiguration() }
                val field = awaitFocused("ciacola-review-panel-conv-id-input")

                // The wrapper adds no layout node: the field still takes the Row's free width, next to Save.
                val fieldBounds = field.boundsOnScreen
                val save = checkNotNull(automator.findOneByTestTag("ciacola-review-panel-save-conv-button")).boundsOnScreen
                val gap = save.x - (fieldBounds.x + fieldBounds.width)
                assertTrue(gap in 0..12, "the field must end just before Save, gap was $gap px")
                assertTrue(fieldBounds.width > 3 * save.width, "the field must fill the Row, was ${fieldBounds.width} px")
                assertTrue(abs(fieldBounds.centerY - save.centerY) <= 2.0, "the field and Save must share a row")

                assertNoHandlesAfterSelectAll(inputFor(panel), "ciacola-review-panel-conv-id-input", typed = "probe-conversation")
            }
        }

    private suspend fun QaStudio.awaitFocused(tag: String): AutomatorNode {
        automator.waitForNode(tag = tag, timeout = 10.seconds)
        automator.waitUntil(description = "$tag focused", timeout = 10.seconds) {
            automator.findOneByTestTag(tag)?.isFocused == true
        }
        return checkNotNull(automator.findOneByTestTag(tag))
    }

    /**
     * Types [typed] when given, then selects all the text in the focused field tagged [tag] with ⌘A
     * (Ctrl+A off macOS), sent through [keys], and asserts that no selection handle shows.
     */
    private suspend fun QaStudio.assertNoHandlesAfterSelectAll(keys: SyntheticInput, tag: String, typed: String? = null) {
        fun node() = checkNotNull(automator.findOneByTestTag(tag))
        if (typed != null) {
            automator.typeText(typed)
            automator.waitUntil(description = "text typed in $tag", timeout = 5.seconds) {
                node().editableText?.contains(typed) == true
            }
        }
        val length = checkNotNull(node().editableText).length
        assertTrue(length > 0 && node().selection()?.collapsed == true, "$tag must start with a caret, not a selection")
        val primary = if (hostOs.isMacOS) KeyEvent.VK_META else KeyEvent.VK_CONTROL
        keys.keyPress(primary)
        try {
            delay(30)
            keys.keyPress(KeyEvent.VK_A)
            delay(24)
            keys.keyRelease(KeyEvent.VK_A)
        } finally {
            keys.keyRelease(primary)
        }
        automator.waitUntil(description = "all text selected in $tag", timeout = 5.seconds) {
            node().selection() == TextRange(0, length)
        }
        // Compose shows the handles some frames after the selection.
        delay(500)
        assertTrue(node().isFocused, "$tag must keep the keyboard")
        assertEquals(emptyList(), selectionHandleBounds(), "select-all in $tag must not show touch handles")
    }

    private fun AutomatorNode.selection(): TextRange? =
        semantics().config.firstOrNull { it.key.name == "TextSelectionRange" }?.value as? TextRange

    /** Compose marks each selection handle with a `SelectionHandleInfo` semantics property. */
    private fun QaStudio.selectionHandleBounds(): List<Rectangle> =
        automator.allNodes()
            .filter { node -> node.semantics().config.any { it.key.name == "SelectionHandleInfo" } }
            .map { it.boundsOnScreen }

    // Spectre has no public accessor for the semantics node, and the handle property carries no text.
    private fun AutomatorNode.semantics(): SemanticsNode =
        javaClass.getMethod("getSemanticsNode\$dev_sebastiano_spectre_core").invoke(this) as SemanticsNode
}
