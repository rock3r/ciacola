package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.LoupePayload
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextFormatToggle
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * An element in a container that is not on the active build is not on the stage. Studio treats it as an
 * element that is not on the build itself, also when the element has no builds of its own.
 */
@OptIn(ExperimentalTestApi::class)
class ChildOfHiddenContainerTest {

    private fun text(id: String, vararg builds: Build) = NodeSpec(
        id = id,
        frame = FrameSpec(x = 100.0, y = 100.0, w = 400.0, h = 100.0),
        text = TextPayload(value = RichTextValue.Plain(id)),
        builds = builds.toList(),
    )

    private fun group(id: String, child: NodeSpec, vararg builds: Build) = NodeSpec(
        id = id,
        frame = FrameSpec(x = 50.0, y = 50.0, w = 800.0, h = 600.0),
        stack = ContainerPayload(children = listOf(child)),
        builds = builds.toList(),
    )

    private fun enter(beat: Int) = Build.Enter(beat = beat, effect = "dissolve")

    private fun exit(beat: Int) = Build.Exit(beat = beat, effect = "dissolve")

    private fun controller(vararg nodes: NodeSpec, beat: Int = 0, select: Set<String> = setOf("child")): DocumentElementInspectorController {
        val slide = SlideSpec(id = "s1", beats = List(3) { BeatSpec() }, nodes = nodes.toList())
        val store = DeckDocumentStore(DeckDocument(id = "d", title = "d", slides = listOf(slide)), initialLoad = DeckLoadState.Loaded)
        return DocumentElementInspectorController(store).apply {
            selectLocation("s1", beat)
            selectNodes(select)
        }
    }

    private fun DocumentElementInspectorController.node(id: String): NodeSpec {
        fun find(nodes: List<NodeSpec>): NodeSpec? = nodes.firstNotNullOfOrNull { if (it.id == id) it else find(it.children) }
        return checkNotNull(find(store.document.slides.single().nodes))
    }

    private fun ComposeUiTest.showInspector(c: DocumentElementInspectorController) {
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(380.dp, 1600.dp)) { DocumentElementInspectorUi(controller = c, onCopyText = { true }) }
            }
        }
        waitForIdle()
    }

    private fun ComposeUiTest.showStage(c: DocumentElementInspectorController) {
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(960.dp, 540.dp)) {
                    DocumentStageDirectEditOverlay(controller = c, stageScale = 0.5f) {
                        Box(Modifier.fillMaxSize().testTag("hidden-container-stage").focusable())
                    }
                }
            }
        }
        waitForIdle()
        onNodeWithTag("hidden-container-stage").requestFocus()
        waitForIdle()
    }

    private fun ComposeUiTest.press(key: Key) {
        onNodeWithTag("hidden-container-stage").requestFocus()
        onNodeWithTag("hidden-container-stage").performKeyInput { pressKey(key) }
        waitForIdle()
    }

    private fun ComposeUiTest.assertNotice(expected: Boolean) {
        val notice = onNodeWithTag("ciacola-doc-node-not-present", useUnmergedTree = true)
        val fields = onNodeWithTag("ciacola-doc-inspector-frame-section", useUnmergedTree = true)
        if (expected) {
            notice.assertExists()
            fields.assertDoesNotExist()
        } else {
            notice.assertDoesNotExist()
            fields.assertExists()
        }
    }

    @Test
    fun `the inspector says that the element is not on the build and leads to the one that shows it`() = runComposeUiTest {
        val c = controller(group("group", text("child"), enter(1)))
        c.onNavigateToBeat = { c.selectLocation("s1", it) }
        showInspector(c)
        assertNotice(true)

        onNodeWithTag("ciacola-doc-go-to-build", useUnmergedTree = true).performClick()
        waitForIdle()

        assertEquals(1, c.activeBeat)
        assertEquals("child", c.selectedNodeId, "it stays selected")
        assertNotice(false)
    }

    @Test
    fun `the same after the container left, and two containers up`() = runComposeUiTest {
        val inner = group("inner", text("child"))
        val c = controller(group("outer", inner, enter(0), exit(2)), beat = 2)
        showInspector(c)
        assertNotice(true)
        runOnIdle { c.selectLocation("s1", 1) }
        waitForIdle()
        assertNotice(false)
    }

    @Test
    fun `an edit of a mixed selection leaves the hidden element alone`() = runComposeUiTest {
        val c = controller(text("shown"), group("group", text("child"), enter(1)), select = setOf("shown", "child"))
        showInspector(c)
        onNodeWithTag("ciacola-doc-absent-banner", useUnmergedTree = true).assertExists()

        runOnIdle { c.applyPatchAtCurrentBeat("Edit opacity", buildJsonObject { put("opacity", 0.5) }) }

        assertEquals(0.5, c.node("shown").opacity)
        assertEquals(1.0, c.node("child").opacity)
    }

    @Test
    fun `an arrow key on the stage does not move the hidden element`() = runComposeUiTest {
        val c = controller(group("group", text("child"), enter(1)))
        val before = c.store.document
        showStage(c)
        assertFalse(c.canNudgeSelection(), "the arrows stay with slide navigation")
        press(Key.DirectionRight)
        assertEquals(before, c.store.document)

        runOnIdle { c.selectLocation("s1", 1); c.selectNode("child") }
        waitForIdle()
        press(Key.DirectionRight)
        assertNotEquals(before, c.store.document, "on the build that shows it, the arrow moves it")
    }

    @Test
    fun `Enter on the stage does not open an editor for text that is not there`() = runComposeUiTest {
        val c = controller(group("group", text("child"), enter(1)))
        showStage(c)
        press(Key.Enter)
        assertNull(c.inlineEditingNodeId)

        runOnIdle { c.selectLocation("s1", 1); c.selectNode("child") }
        waitForIdle()
        press(Key.Enter)
        assertEquals("child", c.inlineEditingNodeId)
    }

    @Test
    fun `the text toolbar and the context menu do not offer text edits of the hidden element`() {
        fun offersEditText(c: DocumentElementInspectorController) =
            DocumentElementArrangeOps.buildNodeContextMenuItems(c, setOf("child")).any { it.label == "Edit Text" }

        val c = controller(group("group", text("child"), enter(1)))
        val before = c.store.document
        assertNull(StageTextFormatOps.blockTargetId(c))
        assertFalse(StageTextFormatOps.toggleBlock(c, TextFormatToggle.Bold))
        assertEquals(before, c.store.document)
        assertFalse(offersEditText(c))

        c.selectLocation("s1", 1)
        c.selectNode("child")
        assertEquals("child", StageTextFormatOps.blockTargetId(c))
        assertTrue(offersEditText(c))
    }

    @Test
    fun `an element that is itself not on the build and one in a hidden container behave the same`() {
        for (c in listOf(controller(text("child", enter(1))), controller(group("group", text("child"), enter(1))))) {
            assertEquals("child", c.selectedNodeId, "it can be selected")
            assertEquals(emptyList(), DocumentElementArrangeOps.presentTargetIds(c))
            // With nothing else selected, a command still edits it, as before.
            c.applyPatchAtCurrentBeat("Edit opacity", buildJsonObject { put("opacity", 0.5) })
            assertEquals(0.5, c.node("child").opacity)
        }
    }

    @Test
    fun `a loupe without its lens does not hide what is inside it`() = runComposeUiTest {
        val loupe = NodeSpec(
            id = "loupe",
            frame = FrameSpec(x = 50.0, y = 50.0, w = 800.0, h = 600.0),
            loupe = LoupePayload(children = listOf(text("child")), target = "child"),
            builds = listOf(enter(1)),
        )
        val c = controller(loupe)
        assertEquals(listOf("child"), DocumentElementArrangeOps.presentTargetIds(c))
        assertEquals("child", StageTextFormatOps.blockTargetId(c))
        showInspector(c)
        onNodeWithTag("ciacola-doc-node-not-present", useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun `an element that no build shows can still be edited on its own builds`() = runComposeUiTest {
        val c = controller(group("group", text("child", enter(2)), enter(0), exit(1)), beat = 2)
        showInspector(c)
        assertNotice(false)
        runOnIdle { c.selectLocation("s1", 1) }
        waitForIdle()
        assertNotice(true)
    }
}
