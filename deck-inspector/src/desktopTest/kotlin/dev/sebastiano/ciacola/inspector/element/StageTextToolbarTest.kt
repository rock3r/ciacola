package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.KeyInjectionScope
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertContentDescriptionContains
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.test.performTextInputSelection
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.test.withKeyDown
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.FormatState
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextFormat
import dev.sebastiano.ciacola.document.TextFormatToggle
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TextRun
import dev.sebastiano.ciacola.document.TextStyleOverride
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The floating text toolbar on the stage (#162, phase 3): its actions on the document (selection or
 * whole text, This build or All builds, one undo step each), where it sits, its mixed state, and how
 * the keyboard reaches it and leaves it.
 */
@OptIn(ExperimentalTestApi::class, InternalComposeUiApi::class, ExperimentalComposeUiApi::class)
class StageTextToolbarTest {

    private fun controller(beats: Int = 1, beat: Int = 0, text: RichTextValue = RichTextValue.Plain("Initial")): DocumentElementInspectorController {
        val doc = DeckDocument(
            id = "text-toolbar",
            title = "Text toolbar",
            themes = mapOf("dark" to DeckThemeSpec()),
            defaultTheme = "dark",
            slides = listOf(
                SlideSpec(
                    id = "s1",
                    beats = List(beats) { BeatSpec() },
                    nodes = listOf(
                        NodeSpec(
                            id = "s1:headline",
                            frame = FrameSpec(x = 120.0, y = 300.0, w = 420.0, h = 80.0),
                            text = TextPayload(value = text),
                        ),
                    ),
                ),
            ),
        )
        return DocumentElementInspectorController(DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded)).apply { selectLocation("s1", beat) }
    }

    private fun DocumentElementInspectorController.headline(beat: Int = 0): TextPayload {
        val node = store.document.slides.first().nodes.first { it.id == "s1:headline" }
        return JsonMergePatch.resolveNodeAtBeat(node, beat).text!!
    }

    // --- The whole block, while a text element is selected and not edited ---------------------------

    @Test
    fun eachBlockActionFormatsTheWholeTextAsOneUndoStep() {
        val controller = controller()
        controller.selectNode("s1:headline")
        assertEquals("s1:headline", StageTextFormatOps.blockTargetId(controller))

        assertTrue(StageTextFormatOps.toggleBlock(controller, TextFormatToggle.Bold))
        assertTrue(StageTextFormatOps.applyToBlock(controller, TextFormat.Color("accent")))
        assertTrue(StageTextFormatOps.applyToBlock(controller, TextFormat.Size(64.0)))
        assertTrue(StageTextFormatOps.applyToBlock(controller, TextFormat.Font("JetBrains Mono")))
        assertTrue(StageTextFormatOps.applyToBlock(controller, TextFormat.Style("title")))
        val done = controller.headline()
        assertEquals(700, done.weight)
        assertEquals("accent", done.color)
        assertEquals(64.0, done.size)
        assertEquals("JetBrains Mono", done.font)
        assertEquals("title", done.style)
        assertEquals("Initial", done.value.plainText)

        for (field in listOf("style", "font", "size", "color", "bold")) {
            assertTrue(controller.store.canUndo, "$field has its own undo step")
            controller.performUndo()
        }
        assertEquals(TextPayload(value = RichTextValue.Plain("Initial")), controller.headline())
        assertFalse(controller.store.canUndo, "five actions, five undo steps")
    }

    @Test
    fun anEmptySelectedTextKeepsEachBlockFormatForTheTextTypedLater() = runComposeUiTest {
        val controller = controller(text = RichTextValue.Plain(""))
        controller.selectNode("s1:headline")
        assertTrue(StageTextFormatOps.applyToBlock(controller, TextFormat.Font("JetBrains Mono")))
        assertTrue(StageTextFormatOps.applyToBlock(controller, TextFormat.Size(64.0)))
        assertTrue(StageTextFormatOps.applyToBlock(controller, TextFormat.Color("accent")))
        assertTrue(StageTextFormatOps.toggleBlock(controller, TextFormatToggle.Bold))
        assertTrue(StageTextFormatOps.toggleBlock(controller, TextFormatToggle.Italic))
        val block = TextPayload(value = RichTextValue.Plain(""), weight = 700, italic = true, color = "accent", size = 64.0, font = "JetBrains Mono")
        assertEquals(block, controller.headline(), "each format is a block attribute of the empty text")

        // Text typed later in the editor carries them.
        openEditor(controller)
        typeAtCaret("Hi")
        keys { pressKey(Key.Escape) }
        assertNull(controller.inlineEditingNodeId)
        assertEquals(block.copy(value = RichTextValue.Plain("Hi")), controller.headline())
    }

    @Test
    fun aBlockToggleOverMixedTextTurnsTheFormatOnForAllOfIt() {
        val controller = controller(text = RichTextValue.Runs(listOf(TextRun(text = "Hello", italic = true), TextRun(text = " world"))))
        controller.selectNode("s1:headline")
        StageTextFormatOps.toggleBlock(controller, TextFormatToggle.Italic)
        assertEquals(TextPayload(value = RichTextValue.Plain("Hello world"), italic = true), controller.headline())
        StageTextFormatOps.toggleBlock(controller, TextFormatToggle.Italic)
        assertEquals(TextPayload(value = RichTextValue.Plain("Hello world")), controller.headline())
    }

    @Test
    fun onALaterBuildStepAllBuildsFormatsEveryStepAndThisBuildOnlyThatStep() {
        val all = controller(beats = 2, beat = 1)
        all.selectNode("s1:headline")
        assertTrue(all.editAllBuilds)
        StageTextFormatOps.applyToBlock(all, TextFormat.Color("accent"))
        assertEquals("accent", all.headline(beat = 0).color, "All builds: the first step has the colour too")
        assertEquals("accent", all.headline(beat = 1).color)
        all.performUndo()
        assertNull(all.headline(beat = 0).color, "one undo step takes it back from every step")
        assertNull(all.headline(beat = 1).color)

        val one = controller(beats = 2, beat = 1)
        one.selectNode("s1:headline")
        one.editAllBuilds = false
        StageTextFormatOps.toggleBlock(one, TextFormatToggle.Underline)
        assertEquals(RichTextValue.Plain("Initial"), one.headline(beat = 0).value, "This build: the first step keeps its text")
        assertEquals(RichTextValue.Runs(listOf(TextRun(text = "Initial", underline = true))), one.headline(beat = 1).value)
    }

    @Test
    fun noBlockTargetWithoutOneSelectedTextElement() {
        val controller = controller()
        assertNull(StageTextFormatOps.blockTargetId(controller), "nothing selected")
        controller.selectNode("s1:headline")
        assertEquals("s1:headline", StageTextFormatOps.blockTargetId(controller))
        controller.selectNode(null)
        assertNull(StageTextFormatOps.blockTargetId(controller), "nothing selected again")
    }

    @Test
    fun toolbarValuesShowMixedAndEveryValueOfTheRange() {
        val controller = controller()
        val payload = TextPayload(
            value = RichTextValue.Runs(listOf(TextRun(text = "Hello", weight = 700, color = "accent"), TextRun(text = " world", size = 40.0))),
            size = 30.0,
        )
        val all = toolbarValuesFor(controller.store.document, payload, 0, 11) { null }
        assertEquals(FormatState.Mixed, all.bold)
        assertEquals(FormatState.Off, all.italic)
        assertEquals(listOf("accent", null), all.colors)
        assertEquals(listOf(30.0, 40.0), all.sizes)
        val first = toolbarValuesFor(controller.store.document, payload, 0, 5) { null }
        assertEquals(FormatState.On, first.bold)
        assertEquals(listOf(30.0), first.sizes)
        // At a caret the toggles show the pending style of the text typed next.
        val caret = toolbarValuesFor(controller.store.document, payload, 3, 3, { if (it == TextFormatToggle.Italic) true else null })
        assertEquals(FormatState.On, caret.italic)
    }

    // --- Placement ----------------------------------------------------------------------------------

    @Test
    fun theToolbarSitsAboveTheTextThenBelowItAndStaysInsideTheStage() {
        val stage = IntSize(1000, 600)
        val toolbar = IntSize(400, 40)
        val above = textToolbarOffset(Rect(100f, 300f, 500f, 380f), null, toolbar, stage, gapPx = 6, marginPx = 4)
        assertEquals(IntOffset(100, 254), above, "above the text when there is room")
        val below = textToolbarOffset(Rect(100f, 20f, 500f, 100f), null, toolbar, stage, gapPx = 6, marginPx = 4)
        assertEquals(IntOffset(100, 106), below, "below the text when there is no room above")
        val clamped = textToolbarOffset(Rect(900f, 300f, 990f, 380f), null, toolbar, stage, gapPx = 6, marginPx = 4)
        assertEquals(596, clamped.x, "never past the stage's right edge")
        // A block as tall as the stage: the toolbar goes next to the selection and never covers it.
        val selection = Rect(200f, 300f, 260f, 330f)
        val tall = textToolbarOffset(Rect(100f, 10f, 500f, 590f), selection, toolbar, stage, gapPx = 6, marginPx = 4)
        assertEquals(254, tall.y)
        assertTrue(tall.y + toolbar.height <= selection.top)
    }

    // --- On the stage -------------------------------------------------------------------------------

    private fun ComposeUiTest.showStage(controller: DocumentElementInspectorController, width: Int = 960, height: Int = 540) {
        val stageFocus = FocusRequester()
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Column {
                    Box(Modifier.size(width.dp, height.dp)) {
                        DocumentStageDirectEditOverlay(
                            controller = controller,
                            stageScale = 0.5f,
                            onRestoreStageFocus = { runCatching { stageFocus.requestFocus() } },
                        ) {
                            Box(Modifier.fillMaxSize().focusRequester(stageFocus).focusable().testTag(STAGE))
                        }
                    }
                    // A control outside the stage that takes the keyboard but has no text, as the timeline header.
                    Box(Modifier.size(80.dp, 24.dp).focusable().testTag(OTHER))
                }
            }
        }
        waitForIdle()
        runOnIdle { controller.selectNode("s1:headline") }
        waitForIdle()
    }

    private fun ComposeUiTest.openEditor(controller: DocumentElementInspectorController, width: Int = 960) {
        showStage(controller, width)
        onNodeWithTag(STAGE).requestFocus()
        onNodeWithTag(STAGE).performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        assertEquals("s1:headline", controller.inlineEditingNodeId)
        onNodeWithTag(FIELD).assertIsFocused()
    }

    private fun ComposeUiTest.keys(tag: String = FIELD, block: KeyInjectionScope.() -> Unit) {
        onNodeWithTag(tag).performKeyInput(block)
        waitForIdle()
    }

    private fun KeyInjectionScope.selectBack(count: Int) = withKeyDown(Key.ShiftLeft) { repeat(count) { pressKey(Key.DirectionLeft) } }

    private fun KeyInjectionScope.focusToolbar() = withKeyDown(Key.AltLeft) { pressKey(Key.F10) }

    private fun ComposeUiTest.stateOf(tag: String): String? =
        onNodeWithTag(tag).fetchSemanticsNode().config.getOrNull(SemanticsProperties.StateDescription)

    @Test
    fun theToolbarShowsAboveTheEditedTextAndInsideTheStage() = runComposeUiTest {
        val controller = controller()
        openEditor(controller)
        val bar = onNodeWithTag(TOOLBAR).getBoundsInRoot()
        val text = onNodeWithTag(FIELD).getBoundsInRoot()
        assertTrue(bar.bottom <= text.top, "the toolbar is above the text: $bar, $text")
        assertTrue(bar.left >= 0.dp && bar.right <= 960.dp && bar.top >= 0.dp, "the toolbar is inside the stage: $bar")
    }

    @Test
    fun aToolbarClickFormatsTheSelectionAndTheTextKeepsTheKeyboard() = runComposeUiTest {
        val controller = controller()
        openEditor(controller)
        keys { selectBack(3) }
        onNodeWithTag("$TOOLBAR-bold").performClick()
        waitForIdle()
        onNodeWithTag(FIELD).assertIsFocused()
        assertEquals("s1:headline", controller.inlineEditingNodeId, "the click does not end the edit")
        assertEquals(RichTextValue.Runs(listOf(TextRun(text = "Init"), TextRun(text = "ial", weight = 700))), controller.headline().value)
        assertEquals("On", stateOf("$TOOLBAR-bold"))

        // Partly bold: the toggle shows the mixed state.
        keys { selectBack(3) }
        assertEquals("Mixed", stateOf("$TOOLBAR-bold"))
    }

    @Test
    fun theKeyboardReachesTheToolbarWithItsKeyAndEscGivesItBackToTheText() = runComposeUiTest {
        val controller = controller()
        openEditor(controller)
        keys { selectBack(3) }
        keys { focusToolbar() }
        onNodeWithTag(TOOLBAR).assertIsFocused()
        assertEquals("s1:headline", controller.inlineEditingNodeId, "moving to the toolbar keeps editing")

        // Style, Font, Size, then Bold: the arrows move, Enter runs the control.
        keys(TOOLBAR) { repeat(3) { pressKey(Key.DirectionRight) } }
        keys(TOOLBAR) { pressKey(Key.Enter) }
        assertEquals(RichTextValue.Runs(listOf(TextRun(text = "Init"), TextRun(text = "ial", weight = 700))), controller.headline().value)
        onNodeWithTag(TOOLBAR).assertIsFocused()

        keys(TOOLBAR) { pressKey(Key.Escape) }
        onNodeWithTag(FIELD).assertIsFocused()
        assertEquals("s1:headline", controller.inlineEditingNodeId, "Esc in the toolbar gives the keyboard back and keeps editing")

        keys { pressKey(Key.Escape) }
        assertNull(controller.inlineEditingNodeId, "Esc in the text still leaves editing")
        assertEquals(RichTextValue.Runs(listOf(TextRun(text = "Init"), TextRun(text = "ial", weight = 700))), controller.headline().value)
        controller.performUndo()
        assertEquals(RichTextValue.Plain("Initial"), controller.headline().value, "one undo step")
    }

    @Test
    fun aToolbarSizeAndStyleOnTheSelectionAreOneUndoStepEach() = runComposeUiTest {
        val controller = controller()
        openEditor(controller)
        keys { selectBack(3) }
        onNodeWithTag("$TOOLBAR-size").performClick()
        waitForIdle()
        onNodeWithTag("$TOOLBAR-size-choice-48", useUnmergedTree = true).performClick()
        waitForIdle()
        assertEquals(RichTextValue.Runs(listOf(TextRun(text = "Init"), TextRun(text = "ial", size = 48.0))), controller.headline().value)
        assertEquals("s1:headline", controller.inlineEditingNodeId, "a picker keeps the edit open")

        onNodeWithTag("$TOOLBAR-style").performClick()
        waitForIdle()
        onNodeWithTag("$TOOLBAR-style-choice-title", useUnmergedTree = true).performClick()
        waitForIdle()
        assertEquals("title", controller.headline().style)
        onNodeWithTag(FIELD).assertIsFocused()

        keys { pressKey(Key.Escape) }
        assertNull(controller.inlineEditingNodeId)
        controller.performUndo()
        waitForIdle()
        assertNull(controller.headline().style, "the first undo takes back the style")
        assertEquals(48.0, (controller.headline().value as RichTextValue.Runs).runs.last().size)
        controller.performUndo()
        waitForIdle()
        assertEquals(RichTextValue.Plain("Initial"), controller.headline().value, "the next undo takes back the size")
        assertFalse(controller.store.canUndo)
    }

    @Test
    fun aSelectedTextElementShowsTheToolbarForTheWholeText() = runComposeUiTest {
        val controller = controller()
        showStage(controller)
        onNodeWithTag(STAGE).requestFocus()
        onNodeWithTag("$TOOLBAR-italic").performClick()
        waitForIdle()
        assertEquals(true, controller.headline().italic)
        assertNull(controller.inlineEditingNodeId)

        keys(STAGE) { focusToolbar() }
        onNodeWithTag(TOOLBAR).assertIsFocused()
        assertTrue(controller.textInputHasFocus, "stage keys stay off while the toolbar has the keyboard")
        keys(TOOLBAR) { pressKey(Key.Escape) }
        onNodeWithTag(TOOLBAR).assertIsNotFocused()
        assertFalse(controller.textInputHasFocus)
        assertEquals(listOf("s1:headline"), controller.selectedNodeIds.toList(), "Esc in the toolbar keeps the selection")
    }

    /** The rows that the [menu] of the toolbar shows as selected. */
    private fun ComposeUiTest.selectedIn(controller: DocumentElementInspectorController, menu: String): List<String> {
        onNodeWithTag("$TOOLBAR-$menu").performClick()
        waitForIdle()
        val rows = onAllNodes(SemanticsMatcher.expectValue(SemanticsProperties.Selected, true) and hasAnyAncestor(hasTestTag("$TOOLBAR-$menu-popup")))
            .fetchSemanticsNodes()
            .map { row -> row.config[SemanticsProperties.Text].joinToString("") { it.text } }
        runOnIdle { StageTextToolbars.of(controller)!!.openPicker = null }
        waitForIdle()
        return rows
    }

    @Test
    fun theSizeMenuSelectsStyleSizeUnlessTheTextSetsItsOwn() = runComposeUiTest {
        val controller = controller()
        showStage(controller)
        assertEquals(listOf("Style size"), selectedIn(controller, "size"))
        runOnIdle { StageTextFormatOps.applyToBlock(controller, TextFormat.Size(48.0)) }
        assertEquals(listOf("48"), selectedIn(controller, "size"))
        runOnIdle { StageTextFormatOps.applyToBlock(controller, TextFormat.Size(null)) }
        assertEquals(listOf("Style size"), selectedIn(controller, "size"))
    }

    @Test
    fun theSizeMenuSelectsNothingForMixedSizesAndFollowsTheCaret() = runComposeUiTest {
        val controller = controller(text = RichTextValue.Runs(listOf(TextRun(text = "Init"), TextRun(text = "ial", size = 48.0))))
        openEditor(controller)
        assertEquals(listOf("48"), selectedIn(controller, "size"), "the caret is at the end")
        runOnIdle { StageTextToolbars.of(controller)!!.apply(TextFormat.Size(null)) }
        assertEquals(listOf("Style size"), selectedIn(controller, "size"), "the text typed next takes the style's size")
        keys { selectBack(5) }
        assertEquals(emptyList(), selectedIn(controller, "size"), "the selection has both")
    }

    @Test
    fun theColourPickerStartsFromTheFirstColourOfTheSelectionAndWritesNothingUntilAPick() = runComposeUiTest {
        val blueThenRed = RichTextValue.Runs(listOf(TextRun(text = "Init", color = "#0000FF"), TextRun(text = "ial", color = "#FF0000")))
        val controller = controller(text = blueThenRed)
        openEditor(controller)
        keys { selectBack(5) }
        onNodeWithTag("$TOOLBAR-color").performClick()
        waitForIdle()
        assertEquals("240 degrees", stateOf("$TOOLBAR-color-hue-bar"), "the hue of blue")
        onNodeWithTag("$TOOLBAR-color-input", useUnmergedTree = true).assertTextEquals("")
        onNodeWithTag("$TOOLBAR-color").assertContentDescriptionContains("Mixed", substring = true)
        assertEquals(blueThenRed, controller.headline().value)

        runOnIdle { StageTextToolbars.of(controller)!!.openPicker = null }
        waitForIdle()
        keys { pressKey(Key.Escape) }
        assertEquals(blueThenRed, controller.headline().value)
        assertFalse(controller.store.canUndo, "nothing was picked, so there is nothing to undo")
    }

    private fun ComposeUiTest.pickStyle(style: String) {
        onNodeWithTag("$TOOLBAR-style").performClick()
        waitForIdle()
        onNodeWithTag("$TOOLBAR-style-choice-$style", useUnmergedTree = true).performClick()
        waitForIdle()
    }

    @Test
    fun theStyleMenuTellsNoStyleFromBodyAndSetsEachInOneUndoStep() = runComposeUiTest {
        val controller = controller()
        showStage(controller)
        assertEquals(listOf("None"), selectedIn(controller, "style"))

        pickStyle("body")
        assertEquals("body", controller.headline().style, "Body is a change on a text without a style")
        assertEquals(listOf("Body"), selectedIn(controller, "style"))

        pickStyle("none")
        assertNull(controller.headline().style)
        assertEquals(listOf("None"), selectedIn(controller, "style"))

        controller.performUndo()
        assertEquals("body", controller.headline().style, "one undo step brings Body back")
        controller.performUndo()
        assertNull(controller.headline().style)
        assertFalse(controller.store.canUndo)
    }

    @Test
    fun noStyleOnALaterBuildStepFollowsAllBuildsAndThisBuild() {
        for (allBuilds in listOf(true, false)) {
            val controller = controller(beats = 2, beat = 1)
            controller.selectNode("s1:headline")
            StageTextFormatOps.applyToBlock(controller, TextFormat.Style("body"))
            assertEquals("body", controller.headline(beat = 0).style)
            controller.editAllBuilds = allBuilds
            assertTrue(StageTextFormatOps.applyToBlock(controller, TextFormat.Style(null)))
            assertEquals(if (allBuilds) null else "body", controller.headline(beat = 0).style, "all builds: $allBuilds")
            assertNull(controller.headline(beat = 1).style)
            controller.performUndo()
            assertEquals(listOf<String?>("body", "body"), listOf(controller.headline(beat = 0).style, controller.headline(beat = 1).style))
        }
    }

    @Test
    fun theFontMenuSelectsThemeDefaultForAFontThatComesFromTheTheme() = runComposeUiTest {
        val controller = controller()
        controller.store.edit("Theme font") { doc ->
            doc.copy(themes = mapOf("dark" to DeckThemeSpec(typography = mapOf("title" to TextStyleOverride(font = "JetBrains Mono")))))
        }
        showStage(controller)
        runOnIdle { StageTextFormatOps.applyToBlock(controller, TextFormat.Style("title")) }
        assertEquals(listOf("Theme default"), selectedIn(controller, "font"))
        runOnIdle { StageTextFormatOps.applyToBlock(controller, TextFormat.Font("JetBrains Mono")) }
        assertEquals(listOf("JetBrains Mono"), selectedIn(controller, "font"))
    }

    private fun KeyInjectionScope.undoKey() = withKeyDown(PrimaryModifierKey) { pressKey(Key.Z) }

    private fun KeyInjectionScope.redoKey() = withKeyDown(PrimaryModifierKey) { withKeyDown(Key.ShiftLeft) { pressKey(Key.Z) } }

    @Test
    fun aClickBackIntoTheTextAfterTheToolbarKeyKeepsEditing() = runComposeUiTest {
        val controller = controller()
        openEditor(controller)
        keys { focusToolbar() }
        onNodeWithTag(TOOLBAR).assertIsFocused()

        // A press on the edited text places the caret, then focuses the field. Without a renderer here,
        // the press itself cannot reach the text, so this step does what it does: place the caret, focus.
        onNodeWithTag(FIELD).performTextInputSelection(TextRange(4))
        onNodeWithTag(FIELD).requestFocus()
        waitForIdle()
        mainClock.advanceTimeByFrame()
        waitForIdle()
        onNodeWithTag(FIELD).assertIsFocused()
        assertEquals("s1:headline", controller.inlineEditingNodeId, "focus back in the text keeps the edit open")

        typeAtCaret("X")
        assertEquals("s1:headline", controller.inlineEditingNodeId)
        assertEquals("InitXial", controller.headline().value.plainText, "typing goes in at the placed caret")

        // Focus that leaves the editing surface still saves and ends the edit.
        keys { focusToolbar() }
        onNodeWithTag(STAGE).requestFocus()
        waitForIdle()
        mainClock.advanceTimeByFrame()
        waitForIdle()
        assertNull(controller.inlineEditingNodeId, "leaving the toolbar for elsewhere ends the edit")
        assertEquals("InitXial", controller.headline().value.plainText, "and keeps the text")
    }

    private fun ComposeUiTest.typeThenFocusToolbar(controller: DocumentElementInspectorController) {
        openEditor(controller)
        typeAtCaret("!")
        keys { focusToolbar() }
        onNodeWithTag(TOOLBAR).assertIsFocused()
        assertEquals("s1:headline", controller.inlineEditingNodeId)
    }

    private fun ComposeUiTest.settleFrames() {
        repeat(3) {
            mainClock.advanceTimeByFrame()
            waitForIdle()
        }
    }

    @Test
    fun tabFromTheToolbarToAnotherControlSavesTheEditAndLeavesTheKeyboardThere() = runComposeUiTest {
        val controller = controller()
        typeThenFocusToolbar(controller)
        keys(TOOLBAR) { pressKey(Key.Tab) }
        settleFrames()
        onNodeWithTag(OTHER).assertIsFocused()
        assertNull(controller.inlineEditingNodeId, "Tab out of the toolbar ends the edit")
        assertEquals("Initial!", controller.headline().value.plainText, "and keeps the text")
        onNodeWithTag(STAGE).assertIsNotFocused()
    }

    @Test
    fun aClickFromTheToolbarToAnotherControlSavesTheEditAndLeavesTheKeyboardThere() = runComposeUiTest {
        val controller = controller()
        typeThenFocusToolbar(controller)
        // A press on a control focuses it; this box has no press handling, so focus it as the press would.
        onNodeWithTag(OTHER).requestFocus()
        settleFrames()
        onNodeWithTag(OTHER).assertIsFocused()
        assertNull(controller.inlineEditingNodeId, "leaving the toolbar for another control ends the edit")
        assertEquals("Initial!", controller.headline().value.plainText)
        onNodeWithTag(STAGE).assertIsNotFocused()
    }

    @Test
    fun aPickerOpenedFromTheKeyboardForASelectedElementReturnsToTheToolbar() = runComposeUiTest {
        val controller = controller()
        showStage(controller)
        onNodeWithTag(STAGE).requestFocus()
        keys(STAGE) { focusToolbar() }
        onNodeWithTag(TOOLBAR).assertIsFocused()
        // Style is the first control: Enter opens its list.
        keys(TOOLBAR) { pressKey(Key.Enter) }
        onNodeWithTag("$TOOLBAR-style-popup").assertExists()
        onNodeWithTag("$TOOLBAR-style-choice-title", useUnmergedTree = true).performClick()
        settleFrames()
        assertEquals("title", controller.headline().style)
        onNodeWithTag(TOOLBAR).assertIsFocused()
        assertTrue(controller.textInputHasFocus, "the stage keys stay off while the toolbar has the keyboard")
        keys(TOOLBAR) { pressKey(Key.Escape) }
        onNodeWithTag(STAGE).assertIsFocused()
        assertFalse(controller.textInputHasFocus, "Esc gives the keyboard back to the stage")
    }

    @Test
    fun aPickerOpenedFromTheKeyboardWhileEditingKeepsTheEdit() = runComposeUiTest {
        val controller = controller()
        openEditor(controller)
        keys { selectBack(3) }
        keys { focusToolbar() }
        keys(TOOLBAR) { pressKey(Key.Enter) }
        onNodeWithTag("$TOOLBAR-style-popup").assertExists()
        assertEquals("s1:headline", controller.inlineEditingNodeId, "the open list keeps the edit")
        onNodeWithTag("$TOOLBAR-style-choice-title", useUnmergedTree = true).performClick()
        settleFrames()
        assertEquals("title", controller.headline().style)
        assertEquals("s1:headline", controller.inlineEditingNodeId, "the choice keeps the edit")
        // The keyboard comes back to the toolbar it opened the list from; Esc then gives it to the text.
        onNodeWithTag(TOOLBAR).assertIsFocused()
        keys(TOOLBAR) { pressKey(Key.Escape) }
        onNodeWithTag(FIELD).assertIsFocused()
        assertEquals("s1:headline", controller.inlineEditingNodeId)
    }

    @Test
    fun undoAndRedoFromTheToolbarStepTheEditSessionOneStepEach() = runComposeUiTest {
        val controller = controller()
        openEditor(controller)
        keys { selectBack(3) }
        onNodeWithTag("$TOOLBAR-bold").performClick()
        waitForIdle()
        onNodeWithTag("$TOOLBAR-italic").performClick()
        waitForIdle()
        val both = RichTextValue.Runs(listOf(TextRun(text = "Init"), TextRun(text = "ial", weight = 700, italic = true)))
        assertEquals(both, controller.headline().value)

        keys { focusToolbar() }
        onNodeWithTag(TOOLBAR).assertIsFocused()
        keys(TOOLBAR) { undoKey() }
        val bold = RichTextValue.Runs(listOf(TextRun(text = "Init"), TextRun(text = "ial", weight = 700)))
        assertEquals(bold, controller.headline().value, "one undo takes back one step")
        keys(TOOLBAR) { redoKey() }
        assertEquals(both, controller.headline().value, "redo brings it back")
        keys(TOOLBAR) { undoKey() }
        keys(TOOLBAR) { undoKey() }
        assertEquals(RichTextValue.Plain("Initial"), controller.headline().value)
        onNodeWithTag(TOOLBAR).assertIsFocused()
        assertEquals("s1:headline", controller.inlineEditingNodeId, "undo from the toolbar keeps editing")

        // The selection the toolbar formats is still the last word.
        keys(TOOLBAR) { redoKey() }
        assertEquals(bold, controller.headline().value)
        keys(TOOLBAR) { pressKey(Key.Escape) }
        onNodeWithTag(FIELD).assertIsFocused()
        assertEquals(1, leaveAndCountUndoSteps(controller), "only the redone bold is left")
    }

    @Test
    fun undoAndRedoFromTheToolbarStepTheDocumentForASelectedElement() = runComposeUiTest {
        val controller = controller()
        showStage(controller)
        onNodeWithTag(STAGE).requestFocus()
        onNodeWithTag("$TOOLBAR-italic").performClick()
        waitForIdle()
        onNodeWithTag("$TOOLBAR-bold").performClick()
        waitForIdle()
        assertEquals(true, controller.headline().italic)
        assertEquals(700, controller.headline().weight)

        keys(STAGE) { focusToolbar() }
        onNodeWithTag(TOOLBAR).assertIsFocused()
        keys(TOOLBAR) { undoKey() }
        assertNull(controller.headline().weight, "one undo takes back the bold")
        assertEquals(true, controller.headline().italic)
        keys(TOOLBAR) { redoKey() }
        assertEquals(700, controller.headline().weight, "redo brings it back")
        keys(TOOLBAR) { undoKey() }
        keys(TOOLBAR) { undoKey() }
        assertEquals(TextPayload(value = RichTextValue.Plain("Initial")), controller.headline())
        assertFalse(controller.store.canUndo)
        onNodeWithTag(TOOLBAR).assertIsFocused()
    }

    // --- Formats at a caret, on an empty block, and on a narrow stage ------------------------------

    private fun ComposeUiTest.typeAtCaret(text: String) {
        onNodeWithTag(FIELD).performTextInput(text)
        waitForIdle()
    }

    private fun ComposeUiTest.leaveAndCountUndoSteps(controller: DocumentElementInspectorController): Int {
        keys { pressKey(Key.Escape) }
        assertNull(controller.inlineEditingNodeId)
        var steps = 0
        while (controller.store.canUndo) {
            runOnIdle { controller.performUndo() }
            waitForIdle()
            steps++
        }
        return steps
    }

    @Test
    fun colourSizeAndFontAtACaretStyleTheTextTypedNextAsOneUndoStep() = runComposeUiTest {
        val controller = controller()
        openEditor(controller)
        // The caret is at the end. A size from the toolbar list changes nothing yet.
        onNodeWithTag("$TOOLBAR-size").performClick()
        waitForIdle()
        onNodeWithTag("$TOOLBAR-size-choice-48", useUnmergedTree = true).performClick()
        waitForIdle()
        runOnIdle {
            StageTextToolbars.of(controller)!!.apply(TextFormat.Color("accent"))
            StageTextToolbars.of(controller)!!.apply(TextFormat.Font("JetBrains Mono"))
        }
        waitForIdle()
        assertEquals(RichTextValue.Plain("Initial"), controller.headline().value, "formats at a caret change nothing yet")
        assertEquals(TextPayload(value = RichTextValue.Plain("Initial")), controller.headline(), "the whole text keeps its format")
        // The toolbar shows the pending size: what typing at the caret gets.
        onNode(hasText("48") and hasAnyAncestor(hasTestTag("$TOOLBAR-size")), useUnmergedTree = true).assertExists()

        typeAtCaret("!")
        assertEquals(
            RichTextValue.Runs(listOf(TextRun(text = "Initial"), TextRun(text = "!", font = "JetBrains Mono", size = 48.0, color = "accent"))),
            controller.headline().value,
            "the text typed next gets the colour, size and font",
        )
        assertEquals(1, leaveAndCountUndoSteps(controller), "the typing and its format are one undo step")
        assertEquals(RichTextValue.Plain("Initial"), controller.headline().value)
    }

    @Test
    fun aStyleOrFontChosenOnAnEmptyBlockAppliesToTheTextTypedNext() = runComposeUiTest {
        val controller = controller()
        openEditor(controller)
        keys { withKeyDown(PrimaryModifierKey) { pressKey(Key.A) } }
        keys { pressKey(Key.Backspace) }
        assertEquals("", controller.headline().value.plainText)

        onNodeWithTag("$TOOLBAR-style").performClick()
        waitForIdle()
        onNodeWithTag("$TOOLBAR-style-choice-title", useUnmergedTree = true).performClick()
        waitForIdle()
        assertEquals("title", controller.headline().style, "a style on an empty block is kept")
        onNodeWithTag("$TOOLBAR-font").performClick()
        waitForIdle()
        onNodeWithTag("$TOOLBAR-font-choice-default", useUnmergedTree = true).assertExists()
        runOnIdle { StageTextToolbars.of(controller)!!.apply(TextFormat.Font("JetBrains Mono")) }
        runOnIdle { StageTextToolbars.of(controller)!!.openPicker = null }
        waitForIdle()

        typeAtCaret("New")
        val typed = controller.headline()
        assertEquals("title", typed.style)
        assertEquals("New", typed.value.plainText)
        assertEquals("JetBrains Mono", typed.font ?: (typed.value as? RichTextValue.Runs)?.runs?.single()?.font, "the typed text has the new font")
        // Deleting, the style, and the typing with its font: three undo steps.
        assertEquals(3, leaveAndCountUndoSteps(controller))
        assertEquals(TextPayload(value = RichTextValue.Plain("Initial")), controller.headline())
    }

    @Test
    fun onANarrowStageThePickersMoveIntoMoreInOrderAndTheTogglesStay() {
        val wide = textToolbarItems(900f)
        assertEquals(TextToolbarItem.entries - TextToolbarItem.More, wide)
        val all = TextToolbarItem.entries - TextToolbarItem.More
        val fullWidth = textToolbarWidth(all)
        val oneLess = textToolbarItems(fullWidth - 1f)
        assertEquals(TextToolbarItem.More, oneLess.first())
        assertFalse(TextToolbarItem.Style in oneLess, "Style moves first")
        assertTrue(TextToolbarItem.Font in oneLess && TextToolbarItem.Size in oneLess)
        val narrow = textToolbarItems(260f)
        assertEquals(listOf(TextToolbarItem.More, TextToolbarItem.Bold, TextToolbarItem.Italic, TextToolbarItem.Underline, TextToolbarItem.Strike, TextToolbarItem.Color, TextToolbarItem.Marks), narrow)
        assertTrue(textToolbarWidth(narrow) <= 260f)
        for (width in listOf(250f, 300f, 400f, 500f, 600f)) {
            val items = textToolbarItems(width)
            assertTrue(textToolbarWidth(items) <= width, "the toolbar fits in $width dp: $items")
        }
    }

    @Test
    fun onANarrowStageEveryControlIsReachableByPointerAndKeyboard() = runComposeUiTest {
        val controller = controller()
        openEditor(controller, width = 260)
        val bar = onNodeWithTag(TOOLBAR).getBoundsInRoot()
        assertTrue(bar.left >= 0.dp && bar.right <= 260.dp, "the toolbar fits the stage: $bar")
        onNodeWithTag("$TOOLBAR-style").assertDoesNotExist()
        onNodeWithTag("$TOOLBAR-font").assertDoesNotExist()
        onNodeWithTag("$TOOLBAR-size").assertDoesNotExist()
        for (tag in listOf("more", "bold", "italic", "underline", "strike", "color", "marks")) {
            val box = onNodeWithTag("$TOOLBAR-$tag").getBoundsInRoot()
            assertTrue(box.right <= bar.right && box.left >= bar.left && box.right > box.left, "$tag is whole inside the toolbar: $box")
        }

        // Pointer: More, then the Style list it lists, then a style.
        keys { selectBack(3) }
        onNodeWithTag("$TOOLBAR-more").performClick()
        waitForIdle()
        onNodeWithTag("$TOOLBAR-more-style", useUnmergedTree = true).performClick()
        waitForIdle()
        onNodeWithTag("$TOOLBAR-style-choice-title", useUnmergedTree = true).performClick()
        waitForIdle()
        assertEquals("title", controller.headline().style)
        assertEquals("s1:headline", controller.inlineEditingNodeId)

        // Keyboard: ⌥F10, then More is the first control; Enter opens it.
        keys { focusToolbar() }
        onNodeWithTag(TOOLBAR).assertIsFocused()
        keys(TOOLBAR) { pressKey(Key.MoveHome) }
        keys(TOOLBAR) { pressKey(Key.Enter) }
        onNodeWithTag("$TOOLBAR-more-popup").assertExists()
        onNodeWithTag("$TOOLBAR-more-size", useUnmergedTree = true).performClick()
        waitForIdle()
        onNodeWithTag("$TOOLBAR-size-choice-48", useUnmergedTree = true).performClick()
        waitForIdle()
        assertEquals(48.0, (controller.headline().value as RichTextValue.Runs).runs.last().size, "the size from the More menu formats the selection")
        // The toggles after More are reached with the arrows: More, then Bold.
        keys { focusToolbar() }
        keys(TOOLBAR) { pressKey(Key.MoveHome) }
        keys(TOOLBAR) { pressKey(Key.DirectionRight) }
        keys(TOOLBAR) { pressKey(Key.Enter) }
        // The Title style is bold, so Bold on the selection turns it off there.
        assertEquals(400, (controller.headline().value as RichTextValue.Runs).runs.last().weight)
        keys(TOOLBAR) { pressKey(Key.Escape) }
        onNodeWithTag(FIELD).assertIsFocused()
        assertEquals(3, leaveAndCountUndoSteps(controller), "style, size and bold: one undo step each")
    }

    private companion object {
        const val FIELD = "ciacola-doc-inline-text-field"
        const val STAGE = "test-stage-root"
        const val TOOLBAR = "ciacola-text-toolbar"
        const val OTHER = "test-other-control"
    }
}
