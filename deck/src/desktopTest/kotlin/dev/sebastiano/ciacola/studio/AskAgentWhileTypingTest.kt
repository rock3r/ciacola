package dev.sebastiano.ciacola.studio

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TextRangeEdit
import dev.sebastiano.ciacola.inspector.design.DocumentThemeInspectorController
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorController
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorUi
import dev.sebastiano.ciacola.inspector.element.MagicMoveSectionTags
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintController
import dev.sebastiano.ciacola.review.ReviewAnimationKind
import dev.sebastiano.ciacola.review.ReviewAnimationRef
import dev.sebastiano.ciacola.review.ReviewAnimationRequest
import dev.sebastiano.ciacola.review.ReviewStageCoordinator
import dev.sebastiano.ciacola.timeline.DocumentTimelineController
import dev.sebastiano.ciacola.ui.AuthoringTextInputFocusTracker
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import dev.sebastiano.ciacola.ui.LocalAuthoringTextInputTracker
import dev.sebastiano.ciacola.ui.LocalPendingTextEdits
import dev.sebastiano.ciacola.ui.shortcut.rememberStudioShortcutHost
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers

/**
 * Review mode and "Ask Agent…", picked while an inspector field or the stage editor holds typed text.
 * The text is saved first, as one undo step, and "Ask Agent…" opens the composer.
 */
@OptIn(ExperimentalTestApi::class)
class AskAgentWhileTypingTest {

    private class Studio(document: DeckDocument = document(), slideId: String = "s1") {
        val store = DeckDocumentStore(document, initialLoad = DeckLoadState.Loaded)
        val element = DocumentElementInspectorController(store)
        val workspace = StudioWorkspaceController(
            store = store,
            timelineController = DocumentTimelineController(store = store),
            elementController = element,
            themeController = DocumentThemeInspectorController(store = store),
            lintController = DocumentDeckLintController(store = store),
        )
        val textInputs = AuthoringTextInputFocusTracker()
        val review = ReviewStageCoordinator()
        lateinit var focus: FocusManager

        init {
            // As in the app: the pin key waits while any text input has the keyboard.
            review.isExternalTextInputActiveProvider = { textInputs.hasFocusedTextInput || element.textInputHasFocus }
            review.fallbackNodeBoundsResolver = { Rect(100f, 100f, 500f, 180f) }
            workspace.onCaptureReviewTargetNodeId = { review.preferredTargetNodeId = it }
            // Unconfined: the composer opens before the command returns.
            wireAskAgent(workspace, review, CoroutineScope(Dispatchers.Unconfined)) { null }
            workspace.timelineController.updatePresentedLocation(slideId, document.slides.indexOfFirst { it.id == slideId }, 0)
            element.selectLocation(slideId, 0)
            element.selectNode("title")
        }

        val node: NodeSpec get() = store.document.slides.single().nodes.single()
        val text: String? get() = node.text?.value?.plainText
    }

    /** One way out of the field: a command, and the element it is about once it has run. */
    private class Way(val name: String, val command: (Studio) -> Unit, val target: (Studio) -> String?)

    private val ways = listOf(
        Way("Review", { it.workspace.switchMode(StudioMode.Review) }, { it.review.preferredTargetNodeId }),
        Way(
            "Ask Agent about an element",
            { assertTrue(it.workspace.askAgentAbout(), "the composer opens") },
            { assertNotNull(it.review.pendingSelection).target.nodeId },
        ),
        Way(
            "Ask Agent about an animation",
            {
                val animation = ReviewAnimationRef(slideId = "s1", nodeId = "title", buildIndex = 0)
                val request = ReviewAnimationRequest(animation, sceneIndex = 0, frameIndex = 0)
                assertTrue(it.workspace.askAgentAboutAnimation(request), "the composer opens")
            },
            { assertNotNull(it.review.pendingSelection).animation?.nodeId },
        ),
    )

    private fun ComposeUiTest.showInspector(studio: Studio) {
        setContent {
            studio.focus = LocalFocusManager.current
            CompositionLocalProvider(
                LocalPendingTextEdits provides studio.workspace.pendingTextEdits,
                LocalAuthoringTextInputTracker provides studio.textInputs,
            ) {
                StudioWorkspaceSyncEffects(studio.workspace, activeSlideId = studio.element.activeSlideId, activeBeatIndex = 0)
                CiacolaJewelTheme(isDark = true) {
                    Column(Modifier.then(rememberStudioShortcutHost().resolverRootModifier).size(480.dp, 1_400.dp)) {
                        StudioModeSegmentedControl(
                            mode = studio.workspace.mode,
                            onSelectMode = studio.workspace::switchMode,
                        )
                        DocumentElementInspectorUi(controller = studio.element, onCopyText = { true })
                    }
                }
            }
        }
        waitForIdle()
    }

    private fun ComposeUiTest.typeInTheTextField(studio: Studio) {
        showInspector(studio)
        val field = onNodeWithTag("ciacola-doc-text-value-input", useUnmergedTree = true)
        field.requestFocus()
        field.performTextInput(" XY")
        waitForIdle()
        field.assertIsFocused()
        assertEquals("Hello XY", studio.text, "typing edits live")
        assertTrue(studio.store.hasOpenTransaction, "and the edit is still open")
    }

    /** Runs [way], checks [saved] at once, then takes the keyboard from the field as the composer does. */
    private fun ComposeUiTest.leave(studio: Studio, way: Way, saved: () -> Unit) {
        runOnUiThread {
            way.command(studio)
            saved()
        }
        waitForIdle()
        runOnUiThread { studio.focus.clearFocus(force = true) }
        waitForIdle()
        saved()
        assertFalse(studio.store.hasOpenTransaction, "${way.name}: no edit stays open")
        assertEquals(1, studio.store.undoHistoryLabels().size, "${way.name}: one undo step: ${studio.store.undoHistoryLabels()}")
    }

    @Test
    fun theTextFieldKeepsWhatWasTypedAsOneUndoStep() {
        for (way in ways) runComposeUiTest {
            val studio = Studio()
            typeInTheTextField(studio)

            leave(studio, way) { assertEquals("Hello XY", studio.text, "${way.name} keeps the typed text") }

            assertEquals("title", way.target(studio), way.name)
            runOnUiThread { studio.store.undo() }
            assertEquals("Hello", studio.text, "${way.name}: one undo takes the text back")
        }
    }

    @Test
    fun aNumberFieldKeepsWhatWasTypedAsOneUndoStep() {
        for (way in ways) runComposeUiTest {
            val studio = Studio()
            showInspector(studio)
            val field = onNodeWithTag("ciacola-scrub-input-ciacola-doc-frame-x", useUnmergedTree = true)
            field.performClick()
            field.performTextReplacement("321")
            waitForIdle()
            assertEquals(100.0, studio.node.frame?.x, "the typed value is not confirmed yet")

            leave(studio, way) { assertEquals(321.0, studio.node.frame?.x, "${way.name} keeps the typed number") }
        }
    }

    @Test
    fun theElementIsFoundUnderTheIdJustTyped() {
        for (way in ways) runComposeUiTest {
            val studio = Studio()
            showInspector(studio)
            onNodeWithTag("${MagicMoveSectionTags.SECTION}-header").performScrollTo().performClick()
            waitForIdle()
            val field = onNodeWithTag(MagicMoveSectionTags.ID_FIELD, useUnmergedTree = true)
            field.performScrollTo().performClick()
            field.performTextReplacement("hero")
            waitForIdle()
            assertEquals("title", studio.node.id, "the typed id is not confirmed yet")

            leave(studio, way) { assertEquals("hero", studio.node.id, "${way.name} keeps the typed id") }

            assertEquals("hero", way.target(studio), "${way.name} is about the renamed element")
        }
    }

    /** The slides of a Magic Move share their element ids, and a typed id renames only the element of the slide on stage. */
    @Test
    fun aMagicMoveIsAskedAboutUnderTheIdJustTypedOnlyWhenItsElementIsOnTheSlideOnStage() {
        for ((slideId, expected) in listOf("s1" to "title", "s2" to "hero")) runComposeUiTest {
            val slide = document().slides.single()
            val studio = Studio(document().copy(slides = listOf(slide, slide.copy(id = "s2"))), slideId)
            showInspector(studio)
            onNodeWithTag("${MagicMoveSectionTags.SECTION}-header").performScrollTo().performClick()
            waitForIdle()
            val field = onNodeWithTag(MagicMoveSectionTags.ID_FIELD, useUnmergedTree = true)
            field.performScrollTo().performClick()
            field.performTextReplacement("hero")
            waitForIdle()

            val move = ReviewAnimationRef(ReviewAnimationKind.Transition, slideId = "s1", nodeId = "title", toSlideId = "s2", nodeSlideId = "s2")
            runOnUiThread { assertTrue(studio.workspace.askAgentAboutAnimation(ReviewAnimationRequest(move, sceneIndex = 0, frameIndex = 0))) }
            waitForIdle()

            assertEquals("hero", studio.store.document.slides.first { it.id == slideId }.nodes.single().id, "the typed id is kept")
            assertEquals(expected, assertNotNull(studio.review.pendingSelection).animation?.nodeId, "typed on $slideId")
        }
    }

    /** A click on the App Bar's mode switch, which can leave the keyboard in the field. */
    @Test
    fun aClickOnReviewInTheAppBarKeepsTheTypedText() = runComposeUiTest {
        val studio = Studio()
        typeInTheTextField(studio)

        onNodeWithTag("ciacola-app-bar-mode-review").performClick()
        waitForIdle()

        assertEquals(StudioMode.Review, studio.workspace.mode)
        assertEquals("Hello XY", studio.text)
        assertEquals(1, studio.store.undoHistoryLabels().size)
    }

    /** A guard: the text typed on the stage was already kept. */
    @Test
    fun theStageEditorKeepsWhatWasTypedAsOneUndoStep() {
        for (way in ways) {
            val studio = Studio()
            assertTrue(studio.element.startInlineTextEdit("title"))
            val typed = listOf(TextRangeEdit(start = 5, removedLength = 0, insertedText = " world"))
            assertTrue(studio.element.previewInlineTextEdits(typed, "Hello world"))

            way.command(studio)

            assertEquals("Hello world", studio.text, way.name)
            assertNull(studio.element.inlineEditingNodeId, "${way.name} closes the editor")
            assertFalse(studio.store.hasOpenTransaction, way.name)
            assertEquals(1, studio.store.undoHistoryLabels().size, way.name)
        }
    }

    /** A guard: an open drag is still dropped, not saved. */
    @Test
    fun anOpenDragIsDropped() {
        for (way in ways) {
            val studio = Studio()
            val before = studio.store.document
            studio.element.beginMultiDrag("title")
            studio.element.updateMultiDrag(40.0, 0.0)

            way.command(studio)

            assertNull(studio.element.dragPreviewNodeId, "${way.name} ends the move")
            assertEquals(before, studio.store.document, way.name)
            assertFalse(studio.store.canUndo, way.name)
        }
    }

    private companion object {
        fun document() = DeckDocument(
            format = 1,
            id = "ask-agent-while-typing",
            title = "Ask Agent while typing",
            defaultTheme = "dark",
            themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
            slides = listOf(
                SlideSpec(
                    id = "s1",
                    beats = listOf(BeatSpec()),
                    nodes = listOf(
                        NodeSpec(
                            id = "title",
                            frame = FrameSpec(x = 100.0, y = 100.0, w = 400.0, h = 80.0),
                            text = TextPayload(value = RichTextValue.Plain("Hello")),
                            builds = listOf(Build.Emphasis(beat = 0, effect = "pulse")),
                        ),
                    ),
                ),
            ),
        )
    }
}
