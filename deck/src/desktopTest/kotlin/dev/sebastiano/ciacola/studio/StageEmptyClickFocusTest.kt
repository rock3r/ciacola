package dev.sebastiano.ciacola.studio

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.click
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.test.withKeyDown
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import dev.bnorm.storyboard.ContentDecorator
import dev.bnorm.storyboard.easel.Animatic
import dev.bnorm.storyboard.easel.Easel
import dev.bnorm.storyboard.easel.overview.EaselOverview
import dev.bnorm.storyboard.easel.rememberAnimatic
import dev.bnorm.storyboard.plus
import dev.sebastiano.ciacola.buildFoundationTestStoryboard
import dev.sebastiano.ciacola.createLoadedTestDeckStore
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.render.DocumentKeyboardCaptureController
import dev.sebastiano.ciacola.inspector.LocalStageInspectionRegistry
import dev.sebastiano.ciacola.inspector.StageInspectionRegistry
import dev.sebastiano.ciacola.inspector.design.DocumentThemeInspectorController
import dev.sebastiano.ciacola.inspector.element.DocumentElementArrangeOps
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorController
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintController
import dev.sebastiano.ciacola.rememberDirectEditStageDecorator
import dev.sebastiano.ciacola.review.ReviewCommentStore
import dev.sebastiano.ciacola.review.ReviewStageCoordinator
import dev.sebastiano.ciacola.review.ReviewStoreLeakRule
import dev.sebastiano.ciacola.review.ReviewTargetHit
import dev.sebastiano.ciacola.review.SlideReviewComment
import dev.sebastiano.ciacola.review.rememberSlideReviewWindow
import dev.sebastiano.ciacola.timeline.DocumentTimelineController
import dev.sebastiano.ciacola.timeline.rememberDocumentTimelineWindow
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import dev.sebastiano.ciacola.ui.shortcut.LocalStudioFocusRegionTracker
import dev.sebastiano.ciacola.ui.shortcut.StudioFocusRegion
import dev.sebastiano.ciacola.ui.shortcut.StudioKeymap
import dev.sebastiano.ciacola.ui.shortcut.studioFocusRegion
import java.awt.Shape
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.jetbrains.jewel.foundation.JewelFlags
import org.jetbrains.jewel.ui.component.LocalPopupRenderer
import org.jetbrains.jewel.ui.component.PopupRenderer
import org.junit.Rule

/**
 * A click on an empty part of the slide leaves the keyboard on the stage, so Paste and the other
 * stage keys work right after it. The stage is Studio's own, inside the real slide surface
 * ([EaselOverview]), which takes the keyboard on every press that nothing consumes.
 *
 * The stage then also keeps its focus behind a review popup (the Ask Agent composer or a pin's popup),
 * so no key may act on the slide while one is open.
 */
@OptIn(ExperimentalTestApi::class)
class StageEmptyClickFocusTest {
    @get:Rule
    val reviewStores = ReviewStoreLeakRule()

    // The element clipboard is shared by the whole process.
    @BeforeTest
    @AfterTest
    fun emptyClipboard() = DocumentElementArrangeOps.clearNodeClipboardForTests()

    private class Scene(
        val store: DeckDocumentStore,
        val workspace: StudioWorkspaceController,
        val review: ReviewStageCoordinator,
    ) {
        val element: DocumentElementInspectorController get() = workspace.elementController

        lateinit var animatic: Animatic
        lateinit var appScope: CoroutineScope
        var comments: ReviewCommentStore? = null

        /** In the slide, as a live specimen's field is, and beside it, as the Speaker Notes are. */
        val slideField = Field()
        val windowField = Field()

        val popupOpen: Boolean get() = review.pendingSelection != null || review.selectedPinCommentId != null

        /** Whether the slide surface or anything in it, the stage included, holds the keyboard. */
        var storyHasFocus = false

        fun nodeIds(): List<String> = store.document.slides[0].nodes.map { it.id }
    }

    private fun document() = DeckDocument(
        id = "stage-empty-click",
        title = "Stage empty click",
        defaultTheme = "dark",
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
        slides = listOf(
            SlideSpec(
                id = "s1",
                beats = listOf(BeatSpec()),
                nodes = listOf(
                    NodeSpec(
                        id = "headline",
                        frame = FrameSpec(100.0, 100.0, 600.0, 120.0),
                        text = TextPayload(value = RichTextValue.Plain("Hello Stage")),
                    ),
                    NodeSpec(
                        id = "card",
                        frame = FrameSpec(800.0, 500.0, 300.0, 200.0),
                        shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid("accent")),
                    ),
                ),
            ),
            // Somewhere to go for a key that steps the slide.
            SlideSpec(id = "s2", beats = listOf(BeatSpec()), nodes = emptyList()),
        ),
    )

    /**
     * Studio's stage in the slide surface, with a focusable panel below it, under the Story window's
     * keys. [withReview] adds the Review overlay, which shows the review popups, and two text fields.
     * [popups] replaces the renderer of the popups.
     */
    private fun ComposeUiTest.showStage(withReview: Boolean = false, popups: PopupRenderer? = null): Scene {
        val comments = if (withReview) {
            val root = Files.createTempDirectory("ciacola-stage-review")
            reviewStores.track(
                ReviewCommentStore(storyboardDir = Files.createDirectories(root.resolve(".storyboard")), workspaceRoot = root),
            )
        } else {
            null
        }
        val store = createLoadedTestDeckStore(document())
        val review = ReviewStageCoordinator()
        val capture = DocumentKeyboardCaptureController()
        val timeline = DocumentTimelineController(store = store)
        val lint = DocumentDeckLintController(store = store)
        val workspace = StudioWorkspaceController(
            store = store,
            elementController = DocumentElementInspectorController(store = store),
            themeController = DocumentThemeInspectorController(store = store),
            timelineController = timeline,
            lintController = lint,
            keyboardController = capture,
            keymap = StudioKeymap(isMac = false),
        )
        val scene = Scene(store, workspace, review)
        scene.comments = comments
        // As in the app (wireReviewAndWorkspaceCallbacks and the main root bindings).
        workspace.isStageFocusedProvider = { review.stageHasFocus }
        workspace.onRestoreStageFocus = { runCatching { review.stageFocusRequester.requestFocus() } }
        workspace.isTextInputActiveProvider = { scene.popupOpen }
        review.claimFocusOnPressProvider = { stagePressTakesKeyboard(workspace, review) }
        review.isAudiencePresentingProvider = workspace.stageShownToAudienceProvider
        review.holdToInspectAllowedProvider = { false }
        val animaticRef = arrayOfNulls<Animatic>(1)
        val inspection = StageInspectionRegistry()
        setContent {
            workspace.timelineWindow = rememberDocumentTimelineWindow(controller = timeline, initialDocked = true)
            scene.appScope = rememberCoroutineScope()
            val directEdit = rememberDirectEditStageDecorator(
                store = store,
                elementController = workspace.elementController,
                timelineController = timeline,
                lintController = lint,
                studioWorkspace = workspace,
                reviewStageCoordinator = review,
                keyboardController = capture,
                animaticRef = animaticRef,
                appScope = scene.appScope,
            )
            val storyboard = remember {
                buildFoundationTestStoryboard(
                    document = store.document,
                    store = store,
                    stageDecorator = review.stageDecorator + directEdit + ContentDecorator { slide ->
                        Box {
                            slide()
                            if (withReview) scene.slideField.Show(SLIDE_FIELD)
                        }
                    },
                )
            }
            val animatic = rememberAnimatic(storyboard = { storyboard })
            animaticRef[0] = animatic
            scene.animatic = animatic
            val overlay = comments?.let { rememberSlideReviewWindow(animatic = animatic, store = it, stageCoordinator = review) }
            CiacolaJewelTheme(isDark = true) {
                SettleStageFocus(workspace)
                CompositionLocalProvider(LocalStudioFocusRegionTracker provides workspace.focusRegions) {
                    Column(Modifier.size(960.dp, 600.dp).studioKeyTestHost(workspace)) {
                        Box(
                            Modifier.size(960.dp, 540.dp).onFocusChanged { scene.storyHasFocus = it.hasFocus }
                                .studioFocusRegion(StudioFocusRegion.Stage),
                        ) {
                            // As in the main window: the inline editor reads where its text is drawn from here.
                            CompositionLocalProvider(LocalStageInspectionRegistry provides inspection) {
                                CompositionLocalProvider(LocalPopupRenderer provides (popups ?: LocalPopupRenderer.current)) {
                                    (overlay?.decorator ?: ContentDecorator.None).decorate { EaselOverview(animatic) { Easel(animatic) } }
                                }
                            }
                        }
                        Row {
                            Box(Modifier.size(800.dp, 40.dp).focusable().testTag(PANEL))
                            if (withReview) scene.windowField.Show(WINDOW_FIELD)
                        }
                    }
                }
            }
        }
        waitForIdle()
        runOnIdle { workspace.elementController.selectLocation("s1", 0) }
        waitForIdle()
        return scene
    }

    /** Where the slide point ([x], [y]) is in the window. */
    private fun ComposeUiTest.onSlide(x: Float, y: Float): Offset {
        val stage = onNodeWithTag(STAGE, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        return Offset(stage.left + x / 1920f * stage.width, stage.top + y / 1080f * stage.height)
    }

    private fun ComposeUiTest.clickEmptySlide() {
        val at = onSlide(EMPTY.x, EMPTY.y)
        onRoot().performMouseInput { click(at) }
        waitForIdle()
    }

    /** Selects and copies the card, and focuses the stage. */
    private fun ComposeUiTest.selectTheCardOnTheStage(scene: Scene) {
        runOnIdle {
            scene.element.selectNode("card")
            DocumentElementArrangeOps.copySelectedNodes(scene.element)
            scene.review.stageFocusRequester.requestFocus()
        }
        waitForIdle()
        assertTrue(scene.review.stageHasFocus, "precondition: the stage has the keyboard")
    }

    private fun ComposeUiTest.askAgentAboutTheCard(scene: Scene) {
        selectTheCardOnTheStage(scene)
        runOnIdle { assertTrue(scene.review.openComposerForElement(scene.appScope, "card")) }
        waitUntil(timeoutMillis = 5_000) { scene.review.pendingSelection != null }
        waitForIdle()
        mainClock.advanceTimeBy(250)
        waitForIdle()
    }

    /** Leaves a comment on the slide and opens its pin's popup, with the card selected and the stage focused. */
    private fun ComposeUiTest.openPinPopup(scene: Scene) {
        val comments = checkNotNull(scene.comments)
        val comment = SlideReviewComment(
            id = "rc-1",
            sceneIndex = 0,
            frameIndex = 0,
            sceneCount = 2,
            frameCount = 1,
            stageX = 1500f,
            stageY = 300f,
            target = ReviewTargetHit(kind = "Text", label = "Title"),
            note = "make it bigger",
            createdAt = "2026-12-04T10:00:00Z",
        )
        runOnIdle { scene.appScope.launch { comments.submitComment(comment, dispatchImmediate = false) } }
        waitUntil(timeoutMillis = 5_000) { comments.comments.size == 1 }
        selectTheCardOnTheStage(scene)
        runOnIdle { scene.review.selectedPinCommentId = "rc-1" }
        waitForIdle()
        mainClock.advanceTimeBy(250)
        waitForIdle()
        assertTrue(scene.popupOpen, "precondition: the pin's popup is open")
    }

    /** Presses each of [keys], and checks after each one that neither the slide nor the focus changed. */
    private fun ComposeUiTest.pressWithoutEffect(scene: Scene, keys: List<Key>, modifier: Key? = null) {
        val document = scene.store.document
        val index = scene.animatic.targetIndex
        val stageFocused = scene.review.stageHasFocus
        for (key in keys) {
            onNodeWithTag(STAGE, useUnmergedTree = true).performKeyInput {
                if (modifier == null) pressKey(key) else withKeyDown(modifier) { pressKey(key) }
            }
            waitForIdle()
            assertEquals(index, scene.animatic.targetIndex, "$key does not step the slide")
            assertEquals(document, scene.store.document, "$key does not change the deck")
            assertEquals(setOf("card"), scene.element.selectedNodeIds, "$key does not change the selection")
            assertTrue(scene.storyHasFocus, "$key does not take the keyboard from the slide")
            assertEquals(stageFocused, scene.review.stageHasFocus, "$key does not move focus in the Story window")
            assertTrue(scene.popupOpen, "$key does not close the popup")
        }
    }

    private fun ComposeUiTest.focusPanel(scene: Scene) {
        onNodeWithTag(PANEL).requestFocus()
        waitForIdle()
        assertFalse(scene.review.stageHasFocus, "precondition: the panel has the keyboard")
    }

    @Test
    fun pasteWorksRightAfterTheDeckOpens() = runComposeUiTest {
        val scene = showStage()
        assertTrue(scene.review.stageHasFocus, "the stage has the keyboard")
        assertTrue(scene.workspace.stageEditKeysLive(), "the Edit menu shows the keys")
        runOnIdle {
            scene.element.selectNode("card")
            DocumentElementArrangeOps.copySelectedNodes(scene.element)
        }

        onRoot().performKeyInput { withKeyDown(Key.CtrlLeft) { pressKey(Key.V) } }
        waitForIdle()
        assertEquals(3, scene.nodeIds().size, "Paste adds the copied element: ${scene.nodeIds()}")
    }

    @Test
    fun aClickOnAnEmptyPartOfTheSlideDeselectsAndPasteWorksRightAfterIt() = runComposeUiTest {
        val scene = showStage()
        runOnIdle {
            scene.element.selectNode("card")
            DocumentElementArrangeOps.copySelectedNodes(scene.element)
        }
        focusPanel(scene)

        clickEmptySlide()
        assertTrue(scene.element.selectedNodeIds.isEmpty(), "the click clears the selection")
        assertTrue(scene.review.stageHasFocus, "the stage has the keyboard after the click")

        // Again, now that the stage already has the keyboard.
        clickEmptySlide()
        assertTrue(scene.review.stageHasFocus, "a second click leaves the keyboard on the stage")

        onRoot().performKeyInput { withKeyDown(Key.CtrlLeft) { pressKey(Key.V) } }
        waitForIdle()
        assertEquals(3, scene.nodeIds().size, "Paste, a stage-only key, adds the copied element: ${scene.nodeIds()}")
    }

    /**
     * Studio leaves the keyboard alone while presenting, so this also shows what the slide surface
     * does with a press: it takes the keyboard from the stage, and no node shows focus.
     */
    @Test
    fun whilePresentingTheClickLeavesTheKeyboardOnTheSlideSurface() = runComposeUiTest {
        val scene = showStage()
        runOnIdle { scene.workspace.markPresentMode() }
        waitForIdle()
        assertTrue(scene.workspace.isStudioOpen, "precondition: only the Present guard is in the way")
        runOnIdle { scene.review.stageFocusRequester.requestFocus() }
        waitForIdle()
        assertTrue(scene.review.stageHasFocus, "precondition: the stage has the keyboard")

        clickEmptySlide()
        assertFalse(scene.review.stageHasFocus, "the stage does not take the keyboard back while presenting")
        assertTrue(scene.storyHasFocus, "the slide surface has it")
        val focused = onAllNodes(isFocused(), useUnmergedTree = true).fetchSemanticsNodes()
        assertTrue(focused.isEmpty(), "and shows no focus")
    }

    @Test
    fun aClickInTheInlineEditorKeepsItsFocusAndAClickOutsideCommitsAndFocusesTheStage() = runComposeUiTest {
        val scene = showStage()
        runOnIdle { assertTrue(scene.element.startInlineTextEdit("headline")) }
        waitForIdle()
        onNodeWithTag(INLINE_FIELD, useUnmergedTree = true).assertIsFocused()

        // The editor's field covers the drawn text, which is smaller than the element's frame.
        val text = onNodeWithTag(INLINE_FIELD, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        onRoot().performMouseInput { click(text.center) }
        waitForIdle()
        assertEquals("headline", scene.element.inlineEditingNodeId, "a click in the text keeps the editor open")
        onNodeWithTag(INLINE_FIELD, useUnmergedTree = true).assertIsFocused()

        clickEmptySlide()
        assertNull(scene.element.inlineEditingNodeId, "a click outside the text ends the edit")
        assertTrue(scene.review.stageHasFocus, "and the stage has the keyboard")
    }

    @Test
    fun aMarqueeStillSelectsAndNeverTakesBackFocusThatMovedDuringTheDrag() = runComposeUiTest {
        val scene = showStage()
        val from = onSlide(EMPTY.x, EMPTY.y)
        val to = onSlide(1200f, 400f)
        onRoot().performMouseInput {
            moveTo(from)
            press()
        }
        waitForIdle()
        assertTrue(scene.review.stageHasFocus, "the press gives the stage the keyboard")
        focusPanel(scene)

        onRoot().performMouseInput {
            moveTo((from + to) / 2f)
            moveTo(to)
            release()
        }
        waitForIdle()
        assertEquals(setOf("card"), scene.element.selectedNodeIds, "the marquee selects the card")
        onNodeWithTag(PANEL).assertIsFocused()
    }

    @Test
    fun keysInTheAskAgentComposerLeaveTheStageBehindItAlone() = runComposeUiTest {
        val scene = showStage(withReview = true)
        askAgentAboutTheCard(scene)
        onNodeWithTag(NOTE).assertIsFocused()
        assertTrue(scene.review.stageHasFocus, "the stage keeps its focus behind the composer, which is a scene of its own")

        // Tab comes last: it moves on to a button, which Enter or Space would press.
        pressWithoutEffect(scene, SlideKeys + EditKeys + Key.Tab)
        pressWithoutEffect(scene, listOf(Key.Tab), modifier = Key.ShiftLeft)
    }

    @Test
    fun askAgentPickedWhileAFieldHasTheKeyboardGivesItToTheComposer() = runComposeUiTest {
        val scene = showStage(withReview = true)
        wireAskAgent(scene.workspace, scene.review, scene.appScope) { scene.animatic }
        scene.review.isExternalTextInputActiveProvider = { true } // As in the app while a field is focused.
        runOnIdle { scene.element.selectNode("card") }
        onNodeWithTag(WINDOW_FIELD, useUnmergedTree = true).requestFocus()
        waitForIdle()
        onNodeWithTag(WINDOW_FIELD, useUnmergedTree = true).assertIsFocused()

        runOnIdle { assertTrue(scene.workspace.askAgentAbout(), "the composer opens") }
        waitUntil(timeoutMillis = 5_000) { scene.review.pendingSelection != null }
        waitForIdle()
        mainClock.advanceTimeBy(250)
        waitForIdle()

        onNodeWithTag(NOTE).assertIsFocused()
        assertEquals("ab", scene.windowField.state.text.toString(), "the field keeps its text")
    }

    @Test
    fun keysInAPinsPopupLeaveTheStageBehindItAlone() = runComposeUiTest {
        val scene = showStage(withReview = true)
        openPinPopup(scene)
        onNodeWithTag(PIN_POPUP).assertExists()

        pressWithoutEffect(scene, SlideKeys + EditKeys + Key.Tab)
        pressWithoutEffect(scene, listOf(Key.Tab), modifier = Key.ShiftLeft)
    }

    @Test
    fun keysThatReachTheStoryWindowUnderTheAskAgentComposerDoNothingButEsc() =
        keysUnderAPopupDoNothingButEsc { askAgentAboutTheCard(it) }

    @Test
    fun keysThatReachTheStoryWindowUnderAPinsPopupDoNothingButEsc() =
        keysUnderAPopupDoNothingButEsc { openPinPopup(it) }

    /**
     * In the app a review popup is a native window, which takes the keyboard a moment after it shows. Until
     * then the Story window gets the keys. The popup here is a stand-in for that window: it is not in
     * this scene, so every key goes to the Story window's content.
     */
    private fun keysUnderAPopupDoNothingButEsc(openPopup: ComposeUiTest.(Scene) -> Unit) = withPopupsElsewhere { scene ->
        openPopup(scene)
        pressWithoutEffect(scene, SlideKeys + EditKeys + Key.Tab)
        pressWithoutEffect(scene, listOf(Key.Tab), modifier = Key.ShiftLeft)
        pressWithoutEffect(scene, listOf(Key.V, Key.X, Key.D, Key.A), modifier = Key.CtrlLeft)

        // Now with the keyboard on the slide surface around the stage, where a click can leave it.
        scene.review.claimFocusOnPressProvider = { false }
        clickEmptySlide()
        assertTrue(scene.storyHasFocus && !scene.review.stageHasFocus, "precondition: the slide surface has the keyboard")
        pressWithoutEffect(scene, SlideKeys + EditKeys + Key.Tab)

        val stage = onNodeWithTag(STAGE, useUnmergedTree = true)
        stage.performKeyInput { pressKey(Key.Escape) }
        waitForIdle()
        assertFalse(scene.popupOpen, "Esc closes the popup")
        assertTrue(scene.review.stageHasFocus, "and the stage has the keyboard")

        // The same key steps the slide again: the popup was what held it back.
        stage.performKeyInput { pressKey(Key.PageDown) }
        waitForIdle()
        assertEquals(1, scene.animatic.targetIndex.sceneIndex, "Page Down steps the slide once the popup is closed")
    }

    /**
     * A review popup can stay open while a field in the Story window has the keyboard: the click that
     * brings Studio back from another application does not close the composer.
     */
    @Test
    fun aFocusedTextFieldKeepsItsKeysUnderTheAskAgentComposer() =
        textFieldsKeepTheirKeysUnderAPopup { askAgentAboutTheCard(it) }

    @Test
    fun aFocusedTextFieldKeepsItsKeysUnderAPinsPopup() =
        textFieldsKeepTheirKeysUnderAPopup { openPinPopup(it) }

    private fun textFieldsKeepTheirKeysUnderAPopup(openPopup: ComposeUiTest.(Scene) -> Unit) =
        withPopupsElsewhere { scene ->
            openPopup(scene)
            val index = scene.animatic.targetIndex
            for ((tag, field) in listOf(SLIDE_FIELD to scene.slideField, WINDOW_FIELD to scene.windowField)) {
                onNodeWithTag(tag, useUnmergedTree = true).requestFocus()
                waitForIdle()
                val keys = listOf(Key.DirectionLeft, Key.Backspace, Key.Spacebar, Key.DirectionRight, Key.DirectionDown)
                onNodeWithTag(tag, useUnmergedTree = true).performKeyInput { keys.forEach { pressKey(it) } }
                waitForIdle()
                assertEquals(keys, field.keys, "$tag gets every key")
                assertEquals("b", field.state.text.toString().trim(), "$tag: Left, then Backspace, deletes the first letter")
                onNodeWithTag(tag, useUnmergedTree = true).assertIsFocused()
                assertEquals(index, scene.animatic.targetIndex, "$tag: no key steps the slide")
                assertTrue(scene.popupOpen, "$tag: the popup stays open")
            }
        }

    private fun withPopupsElsewhere(block: ComposeUiTest.(Scene) -> Unit) = runComposeUiTest {
        val previousFlag = JewelFlags.useCustomPopupRenderer
        JewelFlags.useCustomPopupRenderer = true
        try {
            block(showStage(withReview = true, popups = PopupElsewhere))
        } finally {
            JewelFlags.useCustomPopupRenderer = previousFlag
        }
    }

    /** A text field that notes every key that reaches it. */
    private class Field {
        val state = TextFieldState("ab")
        val keys = mutableListOf<Key>()

        @Composable
        fun Show(tag: String) = BasicTextField(
            state = state,
            lineLimits = TextFieldLineLimits.SingleLine,
            modifier = Modifier.size(120.dp, 40.dp).testTag(tag).onPreviewKeyEvent {
                if (it.type == KeyEventType.KeyDown) keys += it.key
                false
            },
        )
    }

    /** Shows no popup in this scene, as when the popup is a native window of its own. */
    private object PopupElsewhere : PopupRenderer {
        @Composable
        override fun Popup(
            popupPositionProvider: PopupPositionProvider,
            properties: PopupProperties,
            onDismissRequest: ((InputMode) -> Unit)?,
            onPreviewKeyEvent: ((KeyEvent) -> Boolean)?,
            onKeyEvent: ((KeyEvent) -> Boolean)?,
            cornerSize: CornerSize,
            windowShape: ((IntSize) -> Shape)?,
            content: @Composable () -> Unit,
        ) = Unit
    }

    private companion object {
        const val STAGE = "ciacola-review-stage"
        const val NOTE = "ciacola-review-note-input"
        const val PIN_POPUP = "ciacola-review-pin-popup"
        const val PANEL = "panel"
        const val SLIDE_FIELD = "slide-field"
        const val WINDOW_FIELD = "window-field"
        const val INLINE_FIELD = "ciacola-doc-inline-text-field"

        /** A slide point with no element under it, near the bottom left corner. */
        val EMPTY = Offset(60f, 1020f)

        /** The keys the slide surface steps the slide with. */
        val SlideKeys = listOf(
            Key.DirectionRight, Key.DirectionLeft, Key.DirectionDown, Key.DirectionUp,
            Key.PageDown, Key.PageUp, Key.Spacebar, Key.Enter, Key.Backspace,
        )

        /** Delete, and single letters with a stage or timeline binding. */
        val EditKeys = listOf(Key.Delete, Key.C, Key.K)
    }
}
