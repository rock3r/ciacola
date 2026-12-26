package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.rightClick
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.test.withKeyDown
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.inspector.LocalStageInspectionRegistry
import dev.sebastiano.ciacola.inspector.StageInspectionRegistry
import dev.sebastiano.ciacola.inspector.StageNodeSnapshot
import dev.sebastiano.ciacola.ui.CiacolaContextMenuEntry
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * A selection stays when the Build Step changes, so it can hold elements that the stage does not show.
 * Delete, Cut and Duplicate leave those alone, unless the author picks the element by name in Layers.
 */
@OptIn(ExperimentalTestApi::class)
class HiddenSelectionCommandsTest {

    /** `a`, `b` and `c` are always there; `late` enters on Build Step 1. The stage shows step 0. */
    private fun controller(select: Set<String>) = DocumentElementInspectorController(
        DeckDocumentStore(arrangeTestDocument(), initialLoad = DeckLoadState.Loaded),
    ).apply {
        selectLocation("s1", 1)
        selectNodes(select)
        selectLocation("s1", 0)
    }

    private val DocumentElementInspectorController.ids: List<String> get() = store.document.slides.single().nodes.map { it.id }

    private fun ComposeUiTest.showStage(
        controller: DocumentElementInspectorController,
        registry: StageInspectionRegistry = StageInspectionRegistry(),
    ) {
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                CompositionLocalProvider(LocalStageInspectionRegistry provides registry) {
                    Box(Modifier.size(960.dp, 540.dp)) {
                        DocumentStageDirectEditOverlay(controller = controller, stageScale = 0.5f) {
                            Box(Modifier.fillMaxSize().testTag(STAGE).focusable())
                        }
                    }
                }
            }
        }
        waitForIdle()
    }

    private fun ComposeUiTest.press(key: Key, primary: Boolean) {
        onNodeWithTag(STAGE).requestFocus()
        onNodeWithTag(STAGE).performKeyInput {
            if (primary) withKeyDown(PrimaryModifierKey) { pressKey(key) } else pressKey(key)
        }
        waitForIdle()
    }

    private fun keyLeavesHiddenAlone(key: Key, primary: Boolean, shownResult: List<String>) = runComposeUiTest {
        val c = controller(select = setOf("late"))
        showStage(c)
        press(key, primary)
        assertEquals(listOf("a", "b", "c", "late"), c.ids, "nothing that is selected shows")
        assertEquals(setOf("late"), c.selectedNodeIds, "it stays selected")

        runOnIdle { c.selectNodes(setOf("late", "a"), primaryId = "late") }
        waitForIdle()
        press(key, primary)
        assertEquals(shownResult, c.ids, "only the element that shows")
    }

    @Test
    fun `the Delete key removes only what the stage shows`() =
        keyLeavesHiddenAlone(Key.Delete, primary = false, shownResult = listOf("b", "c", "late"))

    @Test
    fun `the Cut key removes only what the stage shows`() =
        keyLeavesHiddenAlone(Key.X, primary = true, shownResult = listOf("b", "c", "late"))

    @Test
    fun `the Duplicate key copies only what the stage shows`() =
        keyLeavesHiddenAlone(Key.D, primary = true, shownResult = listOf("a", "a-copy", "b", "c", "late"))

    @Test
    fun `a hidden element stays selected after Delete, and the key works on the step that shows it`() = runComposeUiTest {
        val c = controller(select = setOf("late", "a"))
        showStage(c)
        press(Key.Delete, primary = false)
        assertEquals(setOf("late"), c.selectedNodeIds)

        runOnIdle { c.selectLocation("s1", 1) }
        waitForIdle()
        press(Key.Delete, primary = false)
        assertEquals(listOf("b", "c"), c.ids)
    }

    /** Outside macOS the shortcut hint of Delete is the word "Delete" too, after the label. */
    private fun ComposeUiTest.clickMenuItem(label: String) {
        onAllNodesWithText(label, useUnmergedTree = true).onFirst().performClick()
    }

    private fun stageMenuLeavesHiddenAlone(item: String, result: List<String>) = runComposeUiTest {
        val c = controller(select = setOf("late", "a"))
        showStage(c)
        onNodeWithTag(STAGE).performMouseInput { rightClick(Offset(60f, 55f)) }
        waitForIdle()
        clickMenuItem(item)
        waitForIdle()
        assertEquals(result, c.ids)
    }

    @Test
    fun `Delete in the stage's menu removes only what the stage shows`() =
        stageMenuLeavesHiddenAlone("Delete", listOf("b", "c", "late"))

    @Test
    fun `Cut in the stage's menu removes only what the stage shows`() =
        stageMenuLeavesHiddenAlone("Cut", listOf("b", "c", "late"))

    @Test
    fun `Duplicate in the stage's menu copies only what the stage shows`() =
        stageMenuLeavesHiddenAlone("Duplicate", listOf("a", "a-copy", "b", "c", "late"))

    @Test
    fun `the stage's menu acts on an element that still shows while it leaves`() = runComposeUiTest {
        val c = controller(select = setOf("late"))
        val registry = StageInspectionRegistry()
        val bounds = Rect(50f, 800f, 150f, 850f)
        val late = StageNodeSnapshot(elementId = "late", kind = "Shape", label = "late", sceneIndex = 0, beatIndex = 0, stageBounds = bounds)
        registry.record(late, onStageProvider = { true })
        showStage(c, registry)
        onNodeWithTag(STAGE).performMouseInput { rightClick(Offset(50f, 410f)) }
        waitForIdle()
        clickMenuItem("Delete")
        waitForIdle()
        assertEquals(listOf("a", "b", "c"), c.ids)
    }

    @Test
    fun `the menu of a layer acts on an element that the stage does not show`() {
        fun after(item: String): List<String> {
            val c = controller(select = setOf("late"))
            DocumentElementArrangeOps.buildNodeContextMenuItems(c, setOf("late")).single { it.label == item }.onClick()
            return c.ids
        }
        assertEquals(listOf("a", "b", "c"), after("Delete"))
        assertEquals(listOf("a", "b", "c"), after("Cut"))
        assertEquals(listOf("a", "b", "c", "late", "late-copy"), after("Duplicate"))
    }

    @Test
    fun `the menu of a layer gives no shortcut for a command whose key leaves its hidden element alone`() {
        val c = controller(select = setOf("late"))
        fun withShortcut() = DocumentElementArrangeOps.buildNodeContextMenuEntries(c, setOf("late"))
            .filterIsInstance<CiacolaContextMenuEntry.Action>().filter { it.shortcutHint != null }.map { it.label }.toSet()
        val edits = setOf("Cut", "Duplicate", "Delete")
        assertEquals(emptySet(), withShortcut() intersect edits, "the stage does not show the element")
        assertTrue("Copy" in withShortcut(), "Copy also works on a hidden element")
        c.selectLocation("s1", 1)
        assertEquals(edits, withShortcut() intersect edits, "the stage shows the element")
    }

    private companion object {
        const val STAGE = "hidden-selection-stage"
    }
}
