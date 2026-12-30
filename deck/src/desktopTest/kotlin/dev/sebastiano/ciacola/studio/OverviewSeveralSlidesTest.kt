package dev.sebastiano.ciacola.studio

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.click
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performMultiModalInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.rightClick
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.test.withKeyDown
import androidx.compose.ui.unit.dp
import dev.bnorm.storyboard.easel.Easel
import dev.bnorm.storyboard.easel.overview.EaselOverview
import dev.sebastiano.ciacola.createLoadedTestDeckStore
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.RenderSession
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.rememberDocumentAnimatic
import dev.sebastiano.ciacola.document.render.DocumentRenderConfig
import dev.sebastiano.ciacola.document.render.rememberDocumentStoryboard
import dev.sebastiano.ciacola.inspector.design.DocumentThemeInspectorController
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorController
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintController
import dev.sebastiano.ciacola.timeline.DocumentTimelineController
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Selecting several cards in Studio's Overview with the mouse and the keyboard, and the commands on them. */
@OptIn(ExperimentalTestApi::class)
class OverviewSeveralSlidesTest {
    /** Enough slides for the Overview to open as a grid. */
    private val document = DeckDocument(
        id = "several",
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
        defaultTheme = "dark",
        slides = List(14) { SlideSpec(id = "s$it", title = "Title $it") },
    )

    private val workspace: StudioWorkspaceController = run {
        val store = createLoadedTestDeckStore(document)
        StudioWorkspaceController(
            store = store,
            timelineController = DocumentTimelineController(store),
            elementController = DocumentElementInspectorController(store),
            themeController = DocumentThemeInspectorController(store),
            lintController = DocumentDeckLintController(store),
        )
    }

    @BeforeTest
    @AfterTest
    fun emptyClipboard() {
        StudioSlideClipboard.content = null
    }

    /** The open Overview, with the parts of Studio's root that move the stage after an edit. */
    private fun ComposeUiTest.showOverview() {
        workspace.overview.isVisible = true
        setContent {
            val store = workspace.store
            val shown = store.document
            val scope = rememberCoroutineScope()
            val storyboard = rememberDocumentStoryboard(
                session = remember { RenderSession.forPresent(store = store, freeClockMillis = { 0L }) },
                config = remember { DocumentRenderConfig() },
            )
            val animatic = rememberDocumentAnimatic(storyboard, shown)
            TimelineAnimaticSyncEffects(
                timelineController = workspace.timelineController,
                animatic = animatic,
                appScope = scope,
                pendingSlideJump = workspace.pendingSlideJump,
            )
            val playing = remember(shown) { shown.slides.filterNot { it.skipped } }
            PresentedLocationScope(animatic) { sceneIndex, beatIndex ->
                StudioWorkspaceSyncEffects(workspace, playing.getOrNull(sceneIndex)?.id, beatIndex, animatic, sceneIndex, scope)
            }
            val providers = rememberOverviewSlideProviders(playing, shown.slides)
            CiacolaJewelTheme(isDark = true) {
                CompositionLocalProvider(*providers.localValues(), *workspace.overviewSlideOperationValues()) {
                    Box(Modifier.size(1_280.dp, 800.dp).studioKeyTestHost(workspace)) {
                        EaselOverview(animatic, visibility = workspace.overview) { Easel(animatic) }
                    }
                }
            }
        }
        settle()
    }

    private fun ComposeUiTest.settle() {
        mainClock.advanceTimeBy(1_500)
        waitForIdle()
    }

    private fun ComposeUiTest.card(index: Int) = onNodeWithTag("easel-overview-grid-card-$index", useUnmergedTree = true)

    private fun ComposeUiTest.isSelected(index: Int): Boolean =
        card(index).fetchSemanticsNode().config.getOrElse(SemanticsProperties.Selected) { false }

    private fun ComposeUiTest.click(index: Int, modifier: Key? = null) {
        card(index).performMultiModalInput {
            if (modifier != null) key { keyDown(modifier) }
            mouse { click() }
            if (modifier != null) key { keyUp(modifier) }
        }
        settle()
    }

    private fun ComposeUiTest.press(key: Key, modifier: Key? = null) {
        onRoot().performKeyInput { if (modifier != null) withKeyDown(modifier) { pressKey(key) } else pressKey(key) }
        settle()
    }

    private fun ids() = workspace.store.document.slides.map { it.id }

    /** The slides that are selected together, as the commands see them. */
    private fun selected(): Set<Any> = workspace.slideCommandTargets().takeIf { it.size > 1 }.orEmpty().toSet()

    private fun keys(vararg ids: String): Set<Any> = ids.toSet()

    @Test
    fun clicksWithAModifierSelectSeveralCards() = runComposeUiTest {
        showOverview()
        click(2, Key.ShiftLeft)
        click(5, PrimaryModifierKey)
        assertEquals(keys("s0", "s1", "s2", "s5"), selected())
        click(1, PrimaryModifierKey)
        assertEquals(keys("s0", "s2", "s5"), selected())
        card(5).assertIsSelected()
        card(1).assertIsNotSelected()
        assertEquals(listOf("s0", "s2", "s5"), workspace.slideCommandTargets())

        click(3)
        assertEquals(emptySet(), selected())
        assertEquals(listOf("s3"), workspace.slideCommandTargets())
        assertEquals(document, workspace.store.document)
    }

    @Test
    fun theKeysCopyPasteAndCutAllSelectedSlides() = runComposeUiTest {
        showOverview()
        press(Key.DirectionRight, Key.ShiftLeft)
        press(Key.DirectionRight, Key.ShiftLeft)
        assertEquals(keys("s0", "s1", "s2"), selected())

        press(Key.C, PrimaryModifierKey)
        assertEquals(document, workspace.store.document)
        press(Key.V, PrimaryModifierKey)
        assertEquals(listOf("s0", "s1", "s2", "s0-copy", "s1-copy", "s2-copy", "s3"), ids().take(7))
        assertEquals(keys("s0-copy", "s1-copy", "s2-copy"), selected(), "the pasted slides stay selected")
        for (index in 3..5) card(index).assertIsSelected()
        card(2).assertIsNotSelected()

        press(Key.X, PrimaryModifierKey)
        assertEquals(document.slides.map { it.id }, ids())
        assertEquals(emptySet(), selected())
        card(3).assertIsSelected()
    }

    @Test
    fun selectAllSelectsEverySlideAndEscGoesBackToOne() = runComposeUiTest {
        showOverview()
        press(Key.DirectionRight)
        press(Key.A, PrimaryModifierKey)
        assertEquals(ids().toSet<Any>(), selected())

        press(Key.Escape)
        assertEquals(emptySet(), selected())
        assertTrue(workspace.overview.isVisible, "the first Esc only ends the selection")
        card(1).assertIsSelected()
        press(Key.Escape)
        assertFalse(workspace.overview.isVisible)
    }

    @Test
    fun theMenuOfASelectedCardActsOnAllOfThem() = runComposeUiTest {
        showOverview()
        click(2, Key.ShiftLeft)
        card(1).performMouseInput { rightClick() }
        settle()
        assertEquals(keys("s0", "s1", "s2"), selected(), "a right-click keeps the selection")
        onNodeWithText("Delete 3 Slides", useUnmergedTree = true).performClick()
        settle()
        assertEquals(document.slides.drop(3).map { it.id }, ids())
        assertEquals("Delete 3 slides", workspace.store.undoLabel)
    }

    @Test
    fun theMenuOfAnotherCardActsOnThatCard() = runComposeUiTest {
        showOverview()
        click(2, Key.ShiftLeft)
        card(4).performMouseInput { rightClick() }
        settle()
        onNodeWithText("Delete Slide", useUnmergedTree = true).performClick()
        settle()
        assertEquals(document.slides.map { it.id } - "s4", ids())
        assertEquals(keys("s0", "s1", "s2"), selected())
    }

    @Test
    fun undoTakesTheSlidesThatAreGoneOutOfTheSelection() = runComposeUiTest {
        showOverview()
        click(1, Key.ShiftLeft)
        press(Key.C, PrimaryModifierKey)
        press(Key.V, PrimaryModifierKey)
        assertEquals(keys("s0-copy", "s1-copy"), selected())
        runOnIdle { workspace.store.undo() }
        settle()
        assertEquals(document, workspace.store.document)
        assertEquals(emptySet(), selected())
        assertEquals(1, (0..5).count { isSelected(it) }, "only the current card")
    }

    @Test
    fun aClickAfterAPasteUsesTheNewCards() = runComposeUiTest {
        showOverview()
        press(Key.C, PrimaryModifierKey)
        press(Key.V, PrimaryModifierKey)
        assertEquals(listOf("s0", "s0-copy", "s1"), ids().take(3))
        click(3, PrimaryModifierKey)
        assertEquals(keys("s0-copy", "s2"), selected())
    }

    @Test
    fun aReadOnlyDeckSelectsAndCopiesOnly() = runComposeUiTest {
        workspace.store.loadInitial(document, readOnlyReason = "An example")
        showOverview()
        click(1, Key.ShiftLeft)
        press(Key.C, PrimaryModifierKey)
        assertEquals(2, StudioSlideClipboard.content?.copied?.size)
        press(Key.X, PrimaryModifierKey)
        press(Key.V, PrimaryModifierKey)
        assertEquals(document, workspace.store.document)
    }
}
