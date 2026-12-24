package dev.sebastiano.ciacola

import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import dev.bnorm.storyboard.Storyboard
import dev.bnorm.storyboard.easel.EaselWindow
import dev.bnorm.storyboard.easel.rememberAnimatic
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckStructureEdits
import dev.sebastiano.ciacola.inspector.StageInspectionRegistry
import dev.sebastiano.ciacola.inspector.design.DocumentThemeInspectorController
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorController
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintController
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintWindow
import dev.sebastiano.ciacola.review.ReviewCommentStore
import dev.sebastiano.ciacola.review.ReviewStoreLeakRule
import dev.sebastiano.ciacola.review.ReviewTargetHit
import dev.sebastiano.ciacola.review.SlideReviewComment
import dev.sebastiano.ciacola.review.SlideReviewWindow
import dev.sebastiano.ciacola.review.rememberReviewStageCoordinator
import dev.sebastiano.ciacola.review.rememberSlideReviewWindow
import dev.sebastiano.ciacola.studio.StudioWorkspaceController
import dev.sebastiano.ciacola.studio.rememberDeckMenuWindow
import dev.sebastiano.ciacola.studio.rememberStudioShellWindow
import dev.sebastiano.ciacola.timeline.DocumentTimelineController
import androidx.compose.ui.window.MenuScope
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.junit.Rule

/**
 * The Studio root and the windows it builds set their plain fields and slots once each frame is
 * applied, never while composing (#228). Each test reads a field in the same composition, right
 * after the call that used to set it there: it must still hold the value from before.
 */
@OptIn(ExperimentalTestApi::class)
class StudioRootCompositionPurityTest {
    @get:Rule
    val reviewStores = ReviewStoreLeakRule()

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

    /** The root connects the open deck to its comments: they stay with their Build Step (see ReviewStepFollowingTest). */
    @Test
    fun aStepAddedInStudioMovesTheCommentsBehindIt() = runComposeUiTest {
        val workspace = workspace()
        val slide = workspace.store.document.slides.first { it.reprise == null }
        val folder = Files.createTempDirectory("ciacola-root-review-")
        try {
            val review = reviewStores.track(
                ReviewCommentStore(
                    storyboardDir = folder.resolve("talk"),
                    workspaceRoot = folder,
                    envProvider = { null },
                    systemPropertyProvider = { null },
                    useWatchService = false,
                    configFile = folder.resolve("config").resolve(ReviewCommentStore.CONFIG_FILE_NAME),
                ),
            )
            val comment = SlideReviewComment(
                id = "rc-1", sceneIndex = 0, frameIndex = 0, sceneCount = 1, frameCount = slide.beats.size,
                stageX = 0f, stageY = 0f, target = ReviewTargetHit(kind = "Stage", label = "Whole slide"),
                note = "placeholder", createdAt = "2026-12-24T00:00:00Z", slideId = slide.id,
            )
            runBlocking { review.submitComment(comment, dispatchImmediate = false) }
            setContent {
                val coordinator = rememberReviewStageCoordinator()
                val board = remember { Storyboard.build(title = "Root") { scene(frames = listOf(0)) {} } }
                val windowRef = remember { CommittedWindowRef<SlideReviewWindow>() }
                val window = rememberSlideReviewWindow(
                    animatic = rememberAnimatic(storyboard = { board }),
                    store = review,
                    stageCoordinator = coordinator,
                )
                SideEffect { windowRef.current = window }
                BindStudioRootCallbacks(
                    studioWorkspace = workspace,
                    reviewStageCoordinator = coordinator,
                    stageInspectionRegistry = remember { StageInspectionRegistry() },
                    reviewWindowRef = windowRef,
                    themeWindow = FakeWindow,
                    lintWindow = remember { DocumentDeckLintWindow(controller = workspace.lintController) },
                    presenterWindowProvider = { null },
                    isAnyTextInputActive = { false },
                    documentRevision = { 0L },
                    onSelectDeckByIndex = {},
                    closeAuthoringChrome = {},
                    restoreStageFocus = {},
                    appScope = rememberCoroutineScope(),
                )
            }
            waitForIdle()

            runOnIdle { assertTrue(workspace.store.edit("Insert beat") { DeckStructureEdits.insertBeat(it, slide.id, 0) }) }
            runBlocking { review.awaitIdle() }
            assertEquals(1, review.comments.single().frameIndex)
        } finally {
            reviewStores.closeAll()
            folder.toFile().deleteRecursively()
        }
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
