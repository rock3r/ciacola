package dev.sebastiano.ciacola

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import dev.bnorm.storyboard.easel.EaselWindow
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.inspector.StageInspectionRegistry
import dev.sebastiano.ciacola.inspector.design.DocumentThemeInspectorController
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorController
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintController
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintWindow
import dev.sebastiano.ciacola.review.SlideReviewWindow
import dev.sebastiano.ciacola.review.rememberReviewStageCoordinator
import dev.sebastiano.ciacola.studio.StudioWorkspaceController
import dev.sebastiano.ciacola.studio.rememberDeckMenuWindow
import dev.sebastiano.ciacola.studio.rememberStudioShellWindow
import dev.sebastiano.ciacola.timeline.DocumentTimelineController
import androidx.compose.ui.window.MenuScope
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * The Studio root and the windows it builds set their plain fields and slots once each frame is
 * applied, never while composing (#228). Each test reads a field in the same composition, right
 * after the call that used to set it there: it must still hold the value from before.
 */
@OptIn(ExperimentalTestApi::class)
class StudioRootCompositionPurityTest {

    private fun workspace(): StudioWorkspaceController {
        val store = DeckDocumentStore(loadFoundationTestDocument(), initialLoad = DeckLoadState.Loaded)
        return StudioWorkspaceController(
            store = store,
            timelineController = DocumentTimelineController(store),
            elementController = DocumentElementInspectorController(store),
            themeController = DocumentThemeInspectorController(store),
            lintController = DocumentDeckLintController(store),
        )
    }

    @Test
    fun theStudioShellWindowSwapsItsSlotsOnlyAfterTheFrameIsApplied() = runComposeUiTest {
        val workspace = workspace()
        val first: @Composable () -> Unit = {}
        val second: @Composable () -> Unit = {}
        var appBar by mutableStateOf(first)
        // Whether the window already held the new App Bar while the composition that passes it ran.
        val heldWhileComposing = mutableListOf<Boolean>()
        lateinit var shell: dev.sebastiano.ciacola.studio.StudioShellWindow
        setContent {
            val bar = appBar
            shell = rememberStudioShellWindow(workspace = workspace, appBar = bar, themeSheet = {})
            heldWhileComposing += Snapshot.withoutReadObservation { shell.appBar } === bar
        }
        waitForIdle()
        assertSame(first, shell.appBar)

        runOnIdle { appBar = second }
        waitForIdle()

        assertEquals(listOf(true, false), heldWhileComposing.take(2), "the swap waits for the frame to be applied")
        assertSame(second, shell.appBar, "the window holds the new App Bar once the frame is applied")
    }

    @Test
    fun theDeckMenuWindowChangesOnlyAfterTheFrameIsApplied() = runComposeUiTest {
        val decks = listOf(DeckEntry(id = "one", title = "One"), DeckEntry(id = "two", title = "Two"))
        var active by mutableStateOf(decks[0])
        val seenWhileComposing = mutableListOf<String>()
        lateinit var deckId: () -> String
        setContent {
            val current = active
            val window = rememberDeckMenuWindow(
                activeDeckProvider = { current },
                onSelectDeck = {},
                animaticProvider = { error("not used") },
                isTextInputActiveProvider = { false },
                isStudioOpenProvider = { false },
                entries = decks,
            )
            deckId = { window.activeDeckProvider().id }
            seenWhileComposing += Snapshot.withoutReadObservation { window.activeDeckProvider().id }
        }
        waitForIdle()
        runOnIdle { active = decks[1] }
        waitForIdle()

        assertEquals(listOf("one", "one"), seenWhileComposing.take(2), "the window changes after the frame is applied")
        assertEquals("two", deckId())
    }

    @Test
    fun theRootWiresTheWorkspaceOnlyAfterTheFrameIsApplied() = runComposeUiTest {
        val workspace = workspace()
        val defaultProvider = workspace.isTextInputActiveProvider
        val providerWhileComposing = mutableListOf<() -> Boolean>()
        var typing by mutableStateOf(false)
        var recompose by mutableIntStateOf(0)
        lateinit var textInputActive: () -> Boolean
        setContent {
            recompose
            val scope = rememberCoroutineScope()
            val coordinator = rememberReviewStageCoordinator()
            val local = typing
            textInputActive = rememberLatestProvider { local }
            BindStudioRootCallbacks(
                studioWorkspace = workspace,
                reviewStageCoordinator = coordinator,
                stageInspectionRegistry = StageInspectionRegistry(),
                reviewWindowRef = CommittedWindowRef<SlideReviewWindow>(),
                themeWindow = FakeWindow,
                lintWindow = DocumentDeckLintWindow(controller = workspace.lintController),
                presenterWindowProvider = { null },
                isAnyTextInputActive = textInputActive,
                documentRevision = { 0L },
                onSelectDeckByIndex = {},
                closeAuthoringChrome = {},
                restoreStageFocus = {},
                appScope = scope,
            )
            providerWhileComposing += Snapshot.withoutReadObservation { workspace.isTextInputActiveProvider }
        }
        waitForIdle()

        assertSame(defaultProvider, providerWhileComposing.first(), "the first composition does not wire the workspace")
        assertSame(textInputActive, workspace.isTextInputActiveProvider, "the workspace is wired once the frame is applied")
        val wired = workspace.isTextInputActiveProvider

        runOnIdle { typing = true }
        waitForIdle()
        runOnIdle { recompose++ }
        waitForIdle()
        assertSame(wired, workspace.isTextInputActiveProvider, "the provider is one lambda for the whole session")
        assertTrue(workspace.isTextInputActiveProvider(), "it calls the latest provider")
    }

    private object FakeWindow : EaselWindow {
        override val name: String = "Fake"
        override var visible: Boolean = false

        @Composable
        override fun MenuScope.Menu() = Unit

        @Composable
        override fun Content() = Unit
    }
}
