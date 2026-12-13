package dev.sebastiano.ciacola.qa

import dev.sebastiano.ciacola.inspector.document.DocumentThemeResolver
import dev.sebastiano.ciacola.inspector.element.DocumentElementArrangeOps
import dev.sebastiano.ciacola.studio.StudioInspectorTab
import dev.sebastiano.spectre.testing.runSpectreTest
import java.awt.event.KeyEvent
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay
import org.jetbrains.skiko.hostOs
import org.junit.Rule

/**
 * Duplicate, then Undo, puts the selection back on the original element. Copy and Delete then act
 * on that element, instead of on the removed copy.
 */
class UndoDuplicateSelectionSpectreTest {

    @get:Rule
    val qa = QaStudioRule()

    @Test
    fun copyAndDeleteActOnTheOriginalAfterDuplicateAndUndo(): Unit = runSpectreTest(timeout = 120.seconds) {
        with(qa.launchStudio(worker = "undo-duplicate")) {
            onUi {
                studioWorkspace.activeTab = StudioInspectorTab.Design
                DocumentElementArrangeOps.clearNodeClipboardForTests()
            }
            settle()
            automator.click(stageText("FOUNDATION / PROVISIONAL", exact = true))
            settle()
            assertEquals(setOf(EYEBROW), elementController.selectedNodeIds)
            automator.waitUntil(description = "the stage holds the keyboard", timeout = 5.seconds) { review.stageHasFocus }

            chord(KeyEvent.VK_D)
            automator.waitUntil(description = "Duplicate selects the copy", timeout = 5.seconds) {
                elementController.selectedNodeId.let { it != null && it != EYEBROW && exists(it) }
            }
            val copy = checkNotNull(elementController.selectedNodeId)
            saveScreenshot("undo-duplicate-1-copy-selected.png")

            chord(KeyEvent.VK_Z)
            automator.waitUntil(description = "Undo removes the copy", timeout = 5.seconds) { !exists(copy) }
            settle()
            assertEquals(setOf(EYEBROW), elementController.selectedNodeIds, "Undo selects the original again")
            saveScreenshot("undo-duplicate-2-original-selected.png")

            chord(KeyEvent.VK_C)
            automator.waitUntil(description = "Copy takes the original", timeout = 5.seconds) {
                DocumentElementArrangeOps.canPasteNodes(elementController)
            }

            automator.pressKey(KeyEvent.VK_DELETE)
            automator.waitUntil(description = "Delete removes the original", timeout = 5.seconds) { !exists(EYEBROW) }
            settle()
            assertTrue(elementController.selectedNodeIds.isEmpty(), "nothing stays selected after Delete")
            assertFalse(exists(copy), "the copy stays removed")
            saveScreenshot("undo-duplicate-3-original-deleted.png")
        }
    }

    private fun QaStudio.exists(id: String): Boolean {
        val slide = elementController.activeSlide() ?: return false
        return DocumentThemeResolver.findNode(slide.nodes, id) != null
    }

    /** Presses [keyCode] with the platform's primary modifier (`⌘` on macOS, `Ctrl` elsewhere). */
    private suspend fun QaStudio.chord(keyCode: Int) {
        val primary = if (hostOs.isMacOS) KeyEvent.VK_META else KeyEvent.VK_CONTROL
        val keys = inputFor(window)
        keys.keyPress(primary)
        try {
            delay(30)
            keys.keyPress(keyCode)
            delay(24)
            keys.keyRelease(keyCode)
        } finally {
            keys.keyRelease(primary)
        }
        settle()
    }

    private companion object {
        const val EYEBROW = "s1:eyebrow"
    }
}
