package dev.sebastiano.ciacola.studio

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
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
import androidx.compose.ui.unit.dp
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
import dev.sebastiano.ciacola.review.ReviewStageCoordinator
import dev.sebastiano.ciacola.timeline.DocumentTimelineController
import dev.sebastiano.ciacola.timeline.rememberDocumentTimelineWindow
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import dev.sebastiano.ciacola.ui.shortcut.StudioKeymap
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A click on an empty part of the slide leaves the keyboard on the stage, so Paste and the other
 * stage keys work right after it. The stage is Studio's own, inside the real slide surface
 * ([EaselOverview]), which takes the keyboard on every press that nothing consumes.
 */
@OptIn(ExperimentalTestApi::class)
class StageEmptyClickFocusTest {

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
        ),
    )

    /** Studio's stage in the slide surface, with a focusable panel below it, under the Story window's keys. */
    private fun ComposeUiTest.showStage(): Scene {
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
        // As in the app (wireReviewAndWorkspaceCallbacks and the main root bindings).
        workspace.isStageFocusedProvider = { review.stageHasFocus }
        workspace.onRestoreStageFocus = { runCatching { review.stageFocusRequester.requestFocus() } }
        review.claimFocusOnPressProvider = { stagePressTakesKeyboard(workspace, review) }
        review.isAudiencePresentingProvider = workspace.stageShownToAudienceProvider
        review.holdToInspectAllowedProvider = { false }
        val animaticRef = arrayOfNulls<Animatic>(1)
        val inspection = StageInspectionRegistry()
        setContent {
            workspace.timelineWindow = rememberDocumentTimelineWindow(controller = timeline, initialDocked = true)
            val directEdit = rememberDirectEditStageDecorator(
                store = store,
                elementController = workspace.elementController,
                timelineController = timeline,
                lintController = lint,
                studioWorkspace = workspace,
                reviewStageCoordinator = review,
                keyboardController = capture,
                animaticRef = animaticRef,
                appScope = rememberCoroutineScope(),
            )
            val storyboard = remember {
                buildFoundationTestStoryboard(
                    document = store.document,
                    store = store,
                    stageDecorator = review.stageDecorator + directEdit,
                )
            }
            val animatic = rememberAnimatic(storyboard = { storyboard })
            animaticRef[0] = animatic
            CiacolaJewelTheme(isDark = true) {
                Column(Modifier.size(960.dp, 600.dp).studioKeyTestHost(workspace)) {
                    Box(Modifier.size(960.dp, 540.dp).onFocusChanged { scene.storyHasFocus = it.hasFocus }) {
                        // As in the main window: the inline editor reads where its text is drawn from here.
                        CompositionLocalProvider(LocalStageInspectionRegistry provides inspection) {
                            EaselOverview(animatic) { Easel(animatic) }
                        }
                    }
                    Box(Modifier.size(960.dp, 40.dp).focusable().testTag(PANEL))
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
        val stage = onNodeWithTag("ciacola-review-stage", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        return Offset(stage.left + x / 1920f * stage.width, stage.top + y / 1080f * stage.height)
    }

    private fun ComposeUiTest.clickEmptySlide() {
        val at = onSlide(EMPTY.x, EMPTY.y)
        onRoot().performMouseInput { click(at) }
        waitForIdle()
    }

    private fun ComposeUiTest.focusPanel(scene: Scene) {
        onNodeWithTag(PANEL).requestFocus()
        waitForIdle()
        assertFalse(scene.review.stageHasFocus, "precondition: the panel has the keyboard")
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

    private companion object {
        const val PANEL = "panel"
        const val INLINE_FIELD = "ciacola-doc-inline-text-field"

        /** A slide point with no element under it, near the bottom left corner. */
        val EMPTY = Offset(60f, 1020f)
    }
}
