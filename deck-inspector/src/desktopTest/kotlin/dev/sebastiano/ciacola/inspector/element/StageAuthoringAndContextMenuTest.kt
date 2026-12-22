package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.MouseButton
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.StageSize
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.ui.CiacolaContextMenuEntry
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import dev.sebastiano.ciacola.ui.shortcut.StudioKeymap
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class StageAuthoringAndContextMenuTest {

    @BeforeTest
    fun resetClipboard() {
        DocumentElementArrangeOps.clearNodeClipboardForTests()
    }

    @AfterTest
    fun cleanupClipboard() {
        DocumentElementArrangeOps.clearNodeClipboardForTests()
    }

    private fun twoSlideDoc(): DeckDocument = DeckDocument(
        id = "stage-authoring",
        title = "Stage Authoring",
        stage = StageSize(960, 540),
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
        defaultTheme = "dark",
        slides = listOf(
            SlideSpec(
                id = "s1",
                title = "Slide 1",
                beats = listOf(BeatSpec()),
                nodes = listOf(
                    NodeSpec(
                        id = "headline",
                        frame = FrameSpec(100.0, 80.0, 320.0, 64.0),
                        text = TextPayload(value = RichTextValue.Plain("Hello Stage")),
                    ),
                    NodeSpec(
                        id = "card",
                        frame = FrameSpec(100.0, 200.0, 200.0, 120.0),
                        shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid("accent")),
                    ),
                ),
            ),
            SlideSpec(
                id = "s2",
                title = "Slide 2",
                beats = listOf(BeatSpec()),
                nodes = emptyList(),
            ),
        ),
    )

    @Test
    fun arrangeShortcutsRequireStageFocusAndRespectOsModifiersAndTextInput() {
        val store = DeckDocumentStore(twoSlideDoc(), initialLoad = DeckLoadState.Loaded)
        val controller = DocumentElementInspectorController(store)
        controller.selectLocation("s1", 0)
        controller.selectNode("headline")

        // When stage is NOT focused, Delete/Backspace/Duplicate/Copy/Z-order are ignored.
        assertFalse(
            DocumentElementArrangeOps.handleShortcut(
                controller = controller,
                key = Key.Delete,
                isStageFocused = false,
            ),
        )
        assertEquals(2, store.document.slides[0].nodes.size)

        // When textInputHasFocus is true, Delete/Cmd+D are ignored.
        assertFalse(
            DocumentElementArrangeOps.handleShortcut(
                controller = controller,
                key = Key.Delete,
                isStageFocused = true,
                textInputHasFocus = true,
            ),
        )
        assertFalse(
            DocumentElementArrangeOps.handleShortcut(
                controller = controller,
                key = Key.D,
                isCtrlPressed = true,
                isStageFocused = true,
                textInputHasFocus = true,
                osName = "Linux",
            ),
        )

        // OS-aware chord check: Meta+D on Linux does not trigger; Ctrl+D on Linux does; Meta+D on macOS does.
        assertFalse(
            DocumentElementArrangeOps.handleShortcut(
                controller = controller,
                key = Key.D,
                isCtrlPressed = false,
                isMetaPressed = true,
                isStageFocused = true,
                osName = "Linux",
            ),
        )
        assertTrue(
            DocumentElementArrangeOps.handleShortcut(
                controller = controller,
                key = Key.D,
                isCtrlPressed = true,
                isMetaPressed = false,
                isStageFocused = true,
                osName = "Linux",
            ),
        )
        assertEquals(3, store.document.slides[0].nodes.size)
        val dupId = controller.selectedNodeId!!
        assertNotEquals("headline", dupId)

        // macOS Meta+D duplicates with Meta.
        assertTrue(
            DocumentElementArrangeOps.handleShortcut(
                controller = controller,
                key = Key.D,
                isCtrlPressed = false,
                isMetaPressed = true,
                isStageFocused = true,
                osName = "Mac OS X",
            ),
        )
        assertEquals(4, store.document.slides[0].nodes.size)

        // Delete & Backspace remove selected nodes cleanly.
        assertTrue(DocumentElementArrangeOps.handleShortcut(controller, Key.Backspace, isStageFocused = true))
        assertEquals(3, store.document.slides[0].nodes.size)
        controller.selectNode(dupId)
        assertTrue(DocumentElementArrangeOps.handleShortcut(controller, Key.Delete, isStageFocused = true))
        assertEquals(2, store.document.slides[0].nodes.size)

        // Copy + Paste onto another slide.
        controller.selectNode("headline")
        assertTrue(DocumentElementArrangeOps.handleShortcut(controller, Key.C, isCtrlPressed = true, isStageFocused = true, osName = "Linux"))
        controller.selectLocation("s2", 0)
        assertTrue(DocumentElementArrangeOps.handleShortcut(controller, Key.V, isCtrlPressed = true, isStageFocused = true, osName = "Linux"))
        assertEquals(1, store.document.slides[1].nodes.size)
        assertNotEquals("headline", store.document.slides[1].nodes[0].id)

        // Cut removes from source and pastes back.
        controller.selectLocation("s1", 0)
        controller.selectNode("card")
        assertTrue(DocumentElementArrangeOps.handleShortcut(controller, Key.X, isCtrlPressed = true, isStageFocused = true, osName = "Linux"))
        assertEquals(1, store.document.slides[0].nodes.size)
        assertTrue(DocumentElementArrangeOps.handleShortcut(controller, Key.V, isCtrlPressed = true, isStageFocused = true, osName = "Linux"))
        assertEquals(2, store.document.slides[0].nodes.size)

        // Bring forward / Send backward via Ctrl+] / Ctrl+[.
        controller.selectNode("headline")
        assertEquals(0, store.document.slides[0].nodes.indexOfFirst { it.id == "headline" })
        assertTrue(DocumentElementArrangeOps.handleShortcut(controller, Key.RightBracket, isCtrlPressed = true, isStageFocused = true, osName = "Linux"))
        assertEquals(1, store.document.slides[0].nodes.indexOfFirst { it.id == "headline" })
        assertTrue(DocumentElementArrangeOps.handleShortcut(controller, Key.LeftBracket, isCtrlPressed = true, isStageFocused = true, osName = "Linux"))
        assertEquals(0, store.document.slides[0].nodes.indexOfFirst { it.id == "headline" })

        // Ctrl/Cmd+Shift+A triggers onAddAnimation.
        var addAnimTarget: String? = null
        assertTrue(
            DocumentElementArrangeOps.handleShortcut(
                controller = controller,
                key = Key.A,
                isCtrlPressed = false,
                isMetaPressed = true,
                isShiftPressed = true,
                isStageFocused = true,
                osName = "Mac OS X",
                onAddAnimation = { addAnimTarget = it },
            ),
        )
        assertEquals("headline", addAnimTarget)
    }

    @Test
    fun stageContextMenuCoversElementsAndEmptyCanvas() = runComposeUiTest {
        val store = DeckDocumentStore(twoSlideDoc(), initialLoad = DeckLoadState.Loaded)
        val controller = DocumentElementInspectorController(store)
        controller.selectLocation("s1", 0)
        var addAnimId: String? = null
        var insertSlideCalls = 0
        var pickCount = 0
        var pickedAssetResult: String? = "assets/picked.png"
        DocumentElementArrangeOps.registerHostCallbacks(
            controller,
            StageHostCallbacks(
                isStageFocused = { true },
                onAddAnimation = { addAnimId = it },
                onInsertSlide = { insertSlideCalls++ },
                onPickImageAsset = {
                    pickCount++
                    pickedAssetResult
                },
            ),
        )
        val stageFocus = FocusRequester()

        try {
            setContent {
                CiacolaJewelTheme(isDark = true) {
                    Box(Modifier.size(960.dp, 540.dp)) {
                        DocumentStageDirectEditOverlay(
                            controller = controller,
                            stageScale = density.density,
                        ) {
                            Box(Modifier.fillMaxSize().focusRequester(stageFocus).focusable())
                        }
                    }
                }
            }
            waitForIdle()
            stageFocus.requestFocus()
            waitForIdle()

            // Right-click on "headline" element (around x=200, y=110).
            val px = density.density
            onNodeWithTag("ciacola-doc-stage-direct-edit").performMouseInput {
                moveTo(Offset(200f * px, 110f * px))
                press(MouseButton.Secondary)
            }
            waitForIdle()
            assertEquals("headline", controller.selectedNodeId, "Secondary press on headline should select headline")
            onNodeWithTag("ciacola-doc-stage-direct-edit").performMouseInput {
                release(MouseButton.Secondary)
            }
            waitForIdle()

            onNodeWithText("Cut", useUnmergedTree = true).assertIsDisplayed()
            onNodeWithText("Copy", useUnmergedTree = true).assertIsDisplayed()
            onNodeWithText("Duplicate", useUnmergedTree = true).assertIsDisplayed()
            // On Linux/Windows, the Delete item's right-aligned shortcut hint is also "Delete".
            onAllNodesWithText("Delete", useUnmergedTree = true).onFirst().assertIsDisplayed()
            onNodeWithText("Bring Forward", useUnmergedTree = true).assertIsDisplayed()
            onNodeWithText("Edit Text", useUnmergedTree = true).assertIsDisplayed()
            onNodeWithText("Add Animation…", useUnmergedTree = true).performClick()
            waitForIdle()
            assertEquals("headline", addAnimId)

            // Right-click on empty slide canvas (around x=750, y=420).
            onNodeWithTag("ciacola-doc-stage-direct-edit").performMouseInput {
                moveTo(Offset(750f * px, 420f * px))
                press(MouseButton.Secondary)
                release(MouseButton.Secondary)
            }
            waitForIdle()
            onNodeWithText("Insert Shape", useUnmergedTree = true).assertIsDisplayed()
            onNodeWithText("Insert Image…", useUnmergedTree = true).assertIsDisplayed()
            onNodeWithText("Insert Slide", useUnmergedTree = true).assertIsDisplayed()
            onNodeWithText("Insert Text", useUnmergedTree = true).performClick()
            waitForIdle()
            assertEquals(3, store.document.slides[0].nodes.size)
            assertTrue(store.document.slides[0].nodes.last().text != null)
            // The new text box opens in in-place editing. This host has no keymap for Esc, so end the session directly.
            assertEquals(store.document.slides[0].nodes.last().id, controller.inlineEditingNodeId)
            runOnIdle { controller.commitInlineTextEdit(controller.inlineOriginalText) }
            waitForIdle()
            assertEquals(null, controller.inlineEditingNodeId)

            // Right-click a separate empty canvas spot (around x=150, y=420) -> Insert Slide invokes callback.
            onNodeWithTag("ciacola-doc-stage-direct-edit").performMouseInput {
                moveTo(Offset(150f * px, 420f * px))
                press(MouseButton.Secondary)
                release(MouseButton.Secondary)
            }
            waitForIdle()
            onNodeWithText("Insert Slide", useUnmergedTree = true).performClick()
            waitForIdle()
            assertEquals(1, insertSlideCalls)

            // Right-click empty canvas -> Insert Image… picks real asset via onPickImageAsset.
            onNodeWithTag("ciacola-doc-stage-direct-edit").performMouseInput {
                moveTo(Offset(150f * px, 420f * px))
                press(MouseButton.Secondary)
                release(MouseButton.Secondary)
            }
            waitForIdle()
            onNodeWithText("Insert Image…", useUnmergedTree = true).performClick()
            waitForIdle()
            assertEquals(1, pickCount)
            assertEquals(4, store.document.slides[0].nodes.size)
            assertEquals("assets/picked.png", store.document.slides[0].nodes.last().image?.src)

            // Cancelled image picker inserts 0 nodes (right-click empty top-right corner x=880, y=100).
            pickedAssetResult = null
            onNodeWithTag("ciacola-doc-stage-direct-edit").performMouseInput {
                moveTo(Offset(880f * px, 100f * px))
                press(MouseButton.Secondary)
                release(MouseButton.Secondary)
            }
            waitForIdle()
            onNodeWithText("Insert Image…", useUnmergedTree = true).performClick()
            waitForIdle()
            assertEquals(2, pickCount)
            assertEquals(4, store.document.slides[0].nodes.size)
        } finally {
            DocumentElementArrangeOps.unregisterHostCallbacks(controller)
        }
    }

    @Test
    fun layersRowContextMenuSupportsDuplicateDeleteAndAddAnimation() = runComposeUiTest {
        val store = DeckDocumentStore(twoSlideDoc(), initialLoad = DeckLoadState.Loaded)
        val controller = DocumentElementInspectorController(store)
        controller.selectLocation("s1", 0)
        var addAnimId: String? = null
        DocumentElementArrangeOps.registerHostCallbacks(
            controller,
            StageHostCallbacks(onAddAnimation = { addAnimId = it }),
        )

        try {
            setContent {
                CiacolaJewelTheme(isDark = false) {
                    Box(Modifier.size(320.dp, 300.dp)) {
                        DocumentLayersTree(controller = controller)
                    }
                }
            }
            waitForIdle()

            onNodeWithTag("ciacola-doc-node-item-card", useUnmergedTree = true).performMouseInput {
                moveTo(center)
                press(MouseButton.Secondary)
                release(MouseButton.Secondary)
            }
            waitForIdle()
            assertEquals("card", controller.selectedNodeId)
            onNodeWithText("Send Backward", useUnmergedTree = true).assertIsDisplayed()
            onNodeWithText("Duplicate", useUnmergedTree = true).performClick()
            waitForIdle()
            assertEquals(3, store.document.slides[0].nodes.size)

            onNodeWithTag("ciacola-doc-node-item-headline", useUnmergedTree = true).performMouseInput {
                moveTo(center)
                press(MouseButton.Secondary)
                release(MouseButton.Secondary)
            }
            waitForIdle()
            onNodeWithText("Add Animation…", useUnmergedTree = true).performClick()
            waitForIdle()
            assertEquals("headline", addAnimId)

            onNodeWithTag("ciacola-doc-node-item-card", useUnmergedTree = true).performMouseInput {
                moveTo(center)
                press(MouseButton.Secondary)
                release(MouseButton.Secondary)
            }
            waitForIdle()
            onAllNodesWithText("Delete", useUnmergedTree = true).onFirst().performClick()
            waitForIdle()
            assertNull(store.document.slides[0].nodes.firstOrNull { it.id == "card" })
        } finally {
            DocumentElementArrangeOps.unregisterHostCallbacks(controller)
        }
    }

    @Test
    fun clipboardIsScopedPerWorkspaceAndCascadesRepeatedCrossSlidePastes() {
        val storeA = DeckDocumentStore(twoSlideDoc(), initialLoad = DeckLoadState.Loaded)
        val controllerA = DocumentElementInspectorController(storeA)
        controllerA.selectLocation("s1", 0)
        controllerA.selectNode("card")

        val otherDoc = twoSlideDoc().copy(id = "other-deck")
        val storeB = DeckDocumentStore(otherDoc, initialLoad = DeckLoadState.Loaded)
        val controllerB = DocumentElementInspectorController(storeB)
        controllerB.selectLocation("s2", 0)

        assertTrue(DocumentElementArrangeOps.copySelectedNodes(controllerA))
        assertTrue(DocumentElementArrangeOps.canPasteNodes(controllerA))
        assertFalse(
            DocumentElementArrangeOps.canPasteNodes(controllerB),
            "Clipboard must not leak across workspaces/decks",
        )
        assertFalse(DocumentElementArrangeOps.pasteNodes(controllerB))
        assertTrue(storeB.document.slides[1].nodes.isEmpty())

        // Cross-slide pastes inside the same workspace land cleanly first, then cascade +24 on repeats.
        controllerA.selectLocation("s2", 0)
        assertTrue(DocumentElementArrangeOps.pasteNodes(controllerA))
        assertTrue(DocumentElementArrangeOps.pasteNodes(controllerA))
        val pasted = storeA.document.slides[1].nodes
        assertEquals(2, pasted.size)
        assertEquals(100.0, pasted[0].frame?.x)
        assertEquals(200.0, pasted[0].frame?.y)
        assertEquals(124.0, pasted[1].frame?.x)
        assertEquals(224.0, pasted[1].frame?.y)
    }

    @Test
    fun contextMenuHidesHostBoundActionsWhenCallbacksAreUnset() {
        val store = DeckDocumentStore(twoSlideDoc(), initialLoad = DeckLoadState.Loaded)
        val controller = DocumentElementInspectorController(store)
        controller.selectLocation("s1", 0)
        controller.selectNode("headline")

        val nodeLabels = DocumentElementArrangeOps.buildNodeContextMenuItems(controller, setOf("headline"))
            .map { it.label }
        assertFalse("Add Animation…" in nodeLabels)
        assertTrue("Copy" in nodeLabels)

        val canvasLabels = DocumentElementArrangeOps.buildCanvasContextMenuItems(controller, Offset(100f, 100f))
            .map { it.label }
        assertFalse("Insert Slide" in canvasLabels)
        assertFalse("Insert Image…" in canvasLabels)
        assertTrue("Insert Text" in canvasLabels)
        assertTrue("Insert Shape" in canvasLabels)
    }

    @Test
    fun structuredContextMenuEntriesIncludeSectionDividersAndOsShortcutHints() {
        val store = DeckDocumentStore(twoSlideDoc(), initialLoad = DeckLoadState.Loaded)
        val controller = DocumentElementInspectorController(store)
        controller.selectLocation("s1", 0)
        controller.selectNode("headline")
        DocumentElementArrangeOps.registerHostCallbacks(
            controller,
            StageHostCallbacks(
                onAddAnimation = {},
                onInsertSlide = {},
            ),
        )
        try {
            val nodeEntries = DocumentElementArrangeOps.buildNodeContextMenuEntries(controller, setOf("headline"))
            assertTrue(nodeEntries.first() is CiacolaContextMenuEntry.Action)
            assertTrue(nodeEntries.last() is CiacolaContextMenuEntry.Action)
            assertEquals(3, nodeEntries.count { it is CiacolaContextMenuEntry.Divider })
            val actions = nodeEntries.filterIsInstance<CiacolaContextMenuEntry.Action>().associateBy { it.label }
            assertEquals(StudioKeymap.Default.shortcutText(StudioActions.CutElements), actions.getValue("Cut").shortcutHint)
            assertEquals(StudioKeymap.Default.shortcutText(StudioActions.CopyElements), actions.getValue("Copy").shortcutHint)
            assertEquals(StudioKeymap.Default.shortcutText(StudioActions.DuplicateElements), actions.getValue("Duplicate").shortcutHint)
            assertEquals(StudioKeymap.Default.shortcutText(StudioActions.DeleteElements), actions.getValue("Delete").shortcutHint)
            assertEquals(StudioKeymap.Default.shortcutText(StudioActions.BringElementsForward), actions.getValue("Bring Forward").shortcutHint)
            assertEquals(StudioKeymap.Default.shortcutText(StudioActions.EditText), actions.getValue("Edit Text").shortcutHint)
            assertEquals(StudioKeymap.Default.shortcutText(StudioActions.AddAnimation), actions.getValue("Add Animation…").shortcutHint)

            val canvasEntries = DocumentElementArrangeOps.buildCanvasContextMenuEntries(controller, Offset(100f, 100f))
            assertEquals(1, canvasEntries.count { it is CiacolaContextMenuEntry.Divider })
            assertTrue(canvasEntries.last() is CiacolaContextMenuEntry.Action)
        } finally {
            DocumentElementArrangeOps.unregisterHostCallbacks(controller)
        }
    }

    @Test
    fun copySelectedNodesPreservesSourcePaintOrderRegardlessOfSelectionOrder() {
        val doc = DeckDocument(
            id = "paint-order-copy",
            title = "Paint Order Copy",
            stage = StageSize(960, 540),
            themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
            defaultTheme = "dark",
            slides = listOf(
                SlideSpec(
                    id = "s1",
                    title = "Slide 1",
                    beats = listOf(BeatSpec()),
                    nodes = listOf(
                        NodeSpec(
                            id = "bg-card",
                            frame = FrameSpec(x = 100.0, y = 100.0, w = 300.0, h = 200.0),
                            shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid("#1E293B")),
                        ),
                        NodeSpec(
                            id = "mid-card",
                            frame = FrameSpec(x = 120.0, y = 120.0, w = 240.0, h = 160.0),
                            shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid("#334155")),
                        ),
                        NodeSpec(
                            id = "fg-badge",
                            frame = FrameSpec(x = 140.0, y = 140.0, w = 120.0, h = 60.0),
                            shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid("#3574F0")),
                        ),
                    ),
                ),
            ),
        )
        val store = DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded)
        val controller = DocumentElementInspectorController(store)
        controller.selectLocation("s1", 0)
        // Select bg-card, mid-card, then fg-badge so fg-badge becomes primary (first in editTargetIds()).
        controller.selectNodes(linkedSetOf("bg-card", "mid-card", "fg-badge"), primaryId = "fg-badge")
        assertEquals("fg-badge", controller.editTargetIds().first())

        assertTrue(DocumentElementArrangeOps.copySelectedNodes(controller))
        assertTrue(DocumentElementArrangeOps.pasteNodes(controller))

        val pasted = store.document.slides[0].nodes.drop(3)
        assertEquals(3, pasted.size)
        assertEquals(
            listOf("#1E293B", "#334155", "#3574F0"),
            pasted.map { (it.shape?.fill as? Fill.Solid)?.color },
            "Pasted elements must preserve slide paint order (bg -> mid -> fg), not primary-first selection order",
        )
    }

    @Test
    fun copyNestedChildNormalizesFrameAndChangeBuildsToStageCoordinates() {
        val childChange = dev.sebastiano.ciacola.document.Build.Change(
            beat = 1,
            durationMs = 300,
            set = kotlinx.serialization.json.buildJsonObject {
                put(
                    "frame",
                    kotlinx.serialization.json.buildJsonObject {
                        put("x", kotlinx.serialization.json.JsonPrimitive(60.0))
                        put("y", kotlinx.serialization.json.JsonPrimitive(40.0))
                    },
                )
            },
        )
        val doc = DeckDocument(
            id = "nested-copy-coords",
            title = "Nested Copy Coords",
            stage = StageSize(960, 540),
            themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
            defaultTheme = "dark",
            slides = listOf(
                SlideSpec(
                    id = "s1",
                    title = "Slide 1",
                    beats = listOf(BeatSpec(), BeatSpec()),
                    nodes = listOf(
                        NodeSpec(
                            id = "outer-stack",
                            frame = FrameSpec(x = 500.0, y = 300.0, w = 400.0, h = 260.0),
                            stack = dev.sebastiano.ciacola.document.ContainerPayload(
                                padding = dev.sebastiano.ciacola.document.PaddingSpec(16.0),
                                children = listOf(
                                    NodeSpec(
                                        id = "nested-box",
                                        frame = FrameSpec(x = 20.0, y = 20.0, w = 120.0, h = 40.0),
                                        shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid("#EF4444")),
                                        builds = listOf(childChange),
                                    ),
                                ),
                            ),
                        ),
                        NodeSpec(
                            id = "flow-row",
                            frame = FrameSpec(x = 100.0, y = 600.0, w = 500.0, h = 80.0),
                            row = dev.sebastiano.ciacola.document.ContainerPayload(
                                children = listOf(
                                    NodeSpec(
                                        id = "flow-chip",
                                        shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid("#22C55E")),
                                    ),
                                    NodeSpec(
                                        id = "flow-chip-stale-frame",
                                        frame = FrameSpec(x = 999.0, y = 888.0, w = 140.0, h = 48.0),
                                        shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid("#EAB308")),
                                        builds = listOf(
                                            dev.sebastiano.ciacola.document.Build.Change(
                                                id = "move-only",
                                                beat = 1,
                                                durationMs = 250,
                                                set = kotlinx.serialization.json.buildJsonObject {
                                                    put(
                                                        "frame",
                                                        kotlinx.serialization.json.buildJsonObject {
                                                            put("x", kotlinx.serialization.json.JsonPrimitive(555.0))
                                                            put("y", kotlinx.serialization.json.JsonPrimitive(444.0))
                                                        },
                                                    )
                                                },
                                            ),
                                            dev.sebastiano.ciacola.document.Build.Change(
                                                beat = 1,
                                                durationMs = 300,
                                                after = "flow-chip-stale-frame#move-only",
                                                set = kotlinx.serialization.json.buildJsonObject {
                                                    put(
                                                        "frame",
                                                        kotlinx.serialization.json.buildJsonObject {
                                                            put("x", kotlinx.serialization.json.JsonPrimitive(777.0))
                                                            put("w", kotlinx.serialization.json.JsonPrimitive(180.0))
                                                        },
                                                    )
                                                },
                                            ),
                                        ),
                                    ),
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )
        val store = DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded)
        val controller = DocumentElementInspectorController(store).apply {
            stageBoundsProvider = { id ->
                when (id) {
                    "flow-chip" -> androidx.compose.ui.geometry.Rect(240f, 612f, 360f, 668f)
                    "flow-chip-stale-frame" -> androidx.compose.ui.geometry.Rect(380f, 616f, 520f, 664f)
                    else -> null
                }
            }
        }
        controller.selectLocation("s1", 0)
        controller.selectNode("nested-box")

        assertTrue(DocumentElementArrangeOps.copySelectedNodes(controller))
        assertTrue(DocumentElementArrangeOps.pasteNodes(controller))

        val pastedNested = store.document.slides[0].nodes.last()
        // Parent (500, 300) + padding (16, 16) + child (20, 20) + same-slide paste cascade (24, 24) = (560, 360).
        assertEquals(560.0, pastedNested.frame?.x)
        assertEquals(360.0, pastedNested.frame?.y)
        val pastedChange = pastedNested.builds.single() as dev.sebastiano.ciacola.document.Build.Change
        val pastedFramePatch = pastedChange.set["frame"] as kotlinx.serialization.json.JsonObject
        assertEquals(600.0, (pastedFramePatch["x"] as kotlinx.serialization.json.JsonPrimitive).content.toDouble())
        assertEquals(380.0, (pastedFramePatch["y"] as kotlinx.serialization.json.JsonPrimitive).content.toDouble())

        // Detached flow child without explicit frame.x/y uses stageBoundsProvider (240, 612, 120x56) + cascade (24, 24).
        controller.selectNode("flow-chip")
        assertTrue(DocumentElementArrangeOps.copySelectedNodes(controller))
        assertTrue(DocumentElementArrangeOps.pasteNodes(controller))
        val pastedFlow = store.document.slides[0].nodes.last()
        assertEquals(264.0, pastedFlow.frame?.x)
        assertEquals(636.0, pastedFlow.frame?.y)
        assertEquals(120.0, pastedFlow.frame?.w)
        assertEquals(56.0, pastedFlow.frame?.h)

        // Detached flow child carrying stale frame.x/y ignores them in favor of stageBoundsProvider (380, 616) + cascade (24, 24),
        // strips ignored frame.x/y keys from Build.Change while keeping frame.w, and retains position-only Change entries so
        // timing and downstream `after` references remain valid.
        controller.selectNode("flow-chip-stale-frame")
        assertTrue(DocumentElementArrangeOps.copySelectedNodes(controller))
        assertTrue(DocumentElementArrangeOps.pasteNodes(controller))
        val pastedStaleFlow = store.document.slides[0].nodes.last()
        assertEquals(404.0, pastedStaleFlow.frame?.x)
        assertEquals(640.0, pastedStaleFlow.frame?.y)
        assertEquals(140.0, pastedStaleFlow.frame?.w)
        assertEquals(48.0, pastedStaleFlow.frame?.h)
        assertEquals(2, pastedStaleFlow.builds.size)
        val retainedMoveOnly = pastedStaleFlow.builds[0] as dev.sebastiano.ciacola.document.Build.Change
        assertEquals("move-only", retainedMoveOnly.id)
        assertEquals(250, retainedMoveOnly.durationMs)
        assertTrue(retainedMoveOnly.set.isEmpty())
        val staleFlowChange = pastedStaleFlow.builds[1] as dev.sebastiano.ciacola.document.Build.Change
        assertEquals("${pastedStaleFlow.id}#move-only", staleFlowChange.after)
        val staleFlowFramePatch = staleFlowChange.set["frame"] as kotlinx.serialization.json.JsonObject
        assertFalse("x" in staleFlowFramePatch)
        assertFalse("y" in staleFlowFramePatch)
        assertEquals(180.0, (staleFlowFramePatch["w"] as kotlinx.serialization.json.JsonPrimitive).content.toDouble())
        val validation = dev.sebastiano.ciacola.document.DeckDocumentCodec.validate(store.document)
        assertTrue(validation.none { it.code == "DANGLING_AFTER_BUILD" }, "Unexpected DANGLING_AFTER_BUILD: $validation")
    }

    @Test
    fun askAgentClosesTheElementMenuAndAimsAtThePrimaryElement() {
        val store = DeckDocumentStore(twoSlideDoc(), initialLoad = DeckLoadState.Loaded)
        val controller = DocumentElementInspectorController(store)
        controller.selectLocation("s1", 0)
        controller.selectNode("headline")
        val asked = mutableListOf<String?>()
        DocumentElementArrangeOps.registerHostCallbacks(
            controller,
            StageHostCallbacks(onAskAgent = dev.sebastiano.ciacola.review.ReviewAgentRequester { asked += it; true }),
        )
        try {
            val entries = DocumentElementArrangeOps.buildNodeContextMenuEntries(controller, setOf("headline"))
            // Last, in its own section: it changes nothing in the deck, unlike everything above it.
            val last = entries.last() as CiacolaContextMenuEntry.Action
            assertEquals("Ask Agent…", last.label)
            assertTrue(entries[entries.size - 2] is CiacolaContextMenuEntry.Divider)
            last.onClick()
            assertEquals(listOf<String?>("headline"), asked)
        } finally {
            DocumentElementArrangeOps.unregisterHostCallbacks(controller)
        }

        // No host to ask: no row.
        val labels = DocumentElementArrangeOps.buildNodeContextMenuEntries(controller, setOf("headline"))
            .filterIsInstance<CiacolaContextMenuEntry.Action>().map { it.label }
        assertFalse("Ask Agent…" in labels)
    }
}
