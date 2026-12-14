@file:OptIn(ComposeToolingApi::class)

package dev.sebastiano.ciacola.qa

import androidx.compose.runtime.tooling.ComposeToolingApi
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.studio.StudioInspectorTab
import dev.sebastiano.spectre.testing.runSpectreTest
import java.awt.event.KeyEvent
import javax.swing.SwingUtilities
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay
import org.junit.Rule

/**
 * Real-window check of #167 on a slide of a sample deck: a click on a Layers row takes the keyboard
 * to the tree, as in IntelliJ's Project tree, so `Down` moves to the next row and does not nudge the
 * element. A click on the stage gives the keyboard back, and the arrows then nudge the element.
 *
 * Each step prints a `LAYERS_CLICK_FOCUS` line with the focus owner and the selection, and saves a
 * window-only screenshot. The checks run at the end, so a failing run still logs every step.
 */
class LayersClickFocusSpectreTest {

    @get:Rule
    val qa = QaStudioRule()

    @Test
    fun aClickedLayerTakesTheKeyboardAndAStageClickGivesItBack(): Unit = runSpectreTest(timeout = 180.seconds) {
        with(qa.launchStudio(windowSize = DpSize(1440.dp, 920.dp), deckId = DECK, worker = "layers-click-focus")) {
            restOnBeat(sceneIndex = SLIDE_INDEX, frameIndex = 0)
            onUi {
                studioWorkspace.activeTab = StudioInspectorTab.Design
                // Brings the row into view: the slide has more layers than the list shows at once.
                elementController.selectNode(CLICKED)
            }
            settle()
            waitForWindowVisualIdle()
            val failures = mutableListOf<String>()
            fun check(ok: Boolean, message: String) {
                if (!ok) failures += message
            }

            // 1. Click a Layers row.
            automator.click(automator.waitForNode(tag = "ciacola-doc-node-item-$CLICKED", timeout = 5.seconds))
            settle()
            delay(250)
            log("1 click row")
            saveScreenshot("layers-click-focus-1-after-click.png")
            check(elementController.selectedNodeId == CLICKED, "the click selects the row's layer")
            check(elementController.layersTreeHasFocus, "the click gives the keyboard to the tree")
            check(!review.stageHasFocus, "the click takes the keyboard away from the stage")
            val clickedRow = listState()

            // 2. Down: the tree's ring moves to the next row; the element does not move.
            val boundsBefore = elementController.nodeStageBounds(CLICKED)
            automator.pressKey(KeyEvent.VK_DOWN)
            settle()
            delay(250)
            log("2 press Down")
            saveScreenshot("layers-click-focus-2-after-down.png")
            val nextRow = listState()
            check(nextRow != clickedRow && nextRow.isNotEmpty(), "Down moves the ring to the next row: '$clickedRow' -> '$nextRow'")
            check(elementController.nodeStageBounds(CLICKED) == boundsBefore, "Down does not nudge the element")
            check(!store.canUndo, "Down changes no document")

            // 3. Enter selects the highlighted row, as in an IntelliJ tree.
            automator.pressKey(KeyEvent.VK_ENTER)
            settle()
            log("3 press Enter")
            val picked = elementController.selectedNodeId
            check(picked != null && picked != CLICKED, "Enter selects the next row's layer: $picked")

            // 4. A click on the selected element on the stage gives the keyboard back: the arrows nudge.
            val target = checkNotNull(picked) { "a selection to click on the stage" }
            val handles = automator.waitForNode(tag = "ciacola-doc-stage-handles-$target", timeout = 5.seconds)
            automator.click(handles)
            settle()
            automator.waitUntil(description = "a stage click gives the keyboard back to the stage", timeout = 5.seconds) {
                review.stageHasFocus && !elementController.layersTreeHasFocus
            }
            val nudged = checkNotNull(elementController.selectedNodeId) { "the stage click keeps a selection" }
            val before = checkNotNull(elementController.nodeStageBounds(nudged))
            automator.pressKey(KeyEvent.VK_RIGHT)
            settle()
            delay(250)
            log("4 click stage, press Right")
            saveScreenshot("layers-click-focus-3-stage-nudge.png")
            val after = checkNotNull(elementController.nodeStageBounds(nudged))
            check(after.left > before.left, "after a stage click, Right nudges $nudged: ${before.left} -> ${after.left}")
            check(store.canUndo, "the nudge is one document edit")

            assertTrue(failures.isEmpty(), failures.joinToString("\n"))
        }
    }

    private fun QaStudio.log(step: String) {
        println(
            "LAYERS_CLICK_FOCUS step='$step' layersTreeHasFocus=${elementController.layersTreeHasFocus} " +
                "stageHasFocus=${review.stageHasFocus} selected=${elementController.selectedNodeIds} " +
                "highlighted='${listState()}'",
        )
    }

    /** The Layers list's state description: the highlighted row and its place, as a screen reader hears it. */
    private fun QaStudio.listState(): String =
        onEdt { unmergedNode("ciacola-doc-layers-list")?.config?.getOrNull(SemanticsProperties.StateDescription) }.orEmpty()

    @OptIn(ExperimentalComposeUiApi::class)
    private fun QaStudio.unmergedNode(tag: String): SemanticsNode? = onEdt {
        fun find(node: SemanticsNode): SemanticsNode? =
            if (node.config.getOrNull(SemanticsProperties.TestTag) == tag) node else node.children.firstNotNullOfOrNull(::find)
        window.semanticsOwners.firstNotNullOfOrNull { find(it.unmergedRootSemanticsNode) }
    }

    private fun <T> onEdt(block: () -> T): T {
        if (SwingUtilities.isEventDispatchThread()) return block()
        var result: Result<T>? = null
        SwingUtilities.invokeAndWait { result = runCatching(block) }
        return checkNotNull(result).getOrThrow()
    }

    private companion object {
        const val DECK = "not-just-plain-text-2024"

        /** Slide `s096`: 44 layers in 9 groups. */
        const val SLIDE_INDEX = 95
        const val CLICKED = "blockquote-label"
    }
}
