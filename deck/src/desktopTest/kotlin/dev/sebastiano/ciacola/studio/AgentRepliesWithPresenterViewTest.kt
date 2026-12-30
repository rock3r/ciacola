package dev.sebastiano.ciacola.studio

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.bnorm.storyboard.Storyboard
import dev.bnorm.storyboard.easel.Easel
import dev.bnorm.storyboard.easel.LocalOverviewOpen
import dev.bnorm.storyboard.easel.LocalPresentingFullscreen
import dev.bnorm.storyboard.easel.rememberAnimatic
import dev.bnorm.storyboard.plus
import dev.bnorm.storyboard.text.Text
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.inspector.StageInspectionRegistry
import dev.sebastiano.ciacola.inspector.design.DocumentThemeInspectorController
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorController
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintController
import dev.sebastiano.ciacola.loadFoundationTestDocument
import dev.sebastiano.ciacola.review.ReviewCommentStatus
import dev.sebastiano.ciacola.review.ReviewCommentStore
import dev.sebastiano.ciacola.review.ReviewStoreLeakRule
import dev.sebastiano.ciacola.review.ReviewTargetHit
import dev.sebastiano.ciacola.review.SlideReviewComment
import dev.sebastiano.ciacola.review.rememberReviewStageCoordinator
import dev.sebastiano.ciacola.review.rememberSlideReviewWindow
import dev.sebastiano.ciacola.timeline.DocumentTimelineController
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Rule

/**
 * The agent's replies reach Studio through review disk polling. An open Presenter View alone must
 * not pause it while Studio is in Edit mode; Present mode still does.
 */
@OptIn(ExperimentalTestApi::class)
class AgentRepliesWithPresenterViewTest {
    @get:Rule
    val reviewStores = ReviewStoreLeakRule()

    private val reviewJson = Json {
        prettyPrint = true
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private fun comment(id: String, status: ReviewCommentStatus) = SlideReviewComment(
        id = id,
        sceneIndex = 0,
        frameIndex = 0,
        sceneCount = 1,
        frameCount = 1,
        sceneTitle = "Slide 1",
        sceneHeader = "Slide 1",
        themePreset = "StageDark",
        stageX = 240f,
        stageY = 180f,
        target = ReviewTargetHit(kind = "Text", label = "Headline"),
        note = "Fix spacing",
        status = status,
        createdAt = "2026-12-09T00:00:00Z",
    )

    private var mtimeBumpMs = 5_000L

    private fun writeComments(file: Path, comments: List<SlideReviewComment>) {
        Files.createDirectories(file.parent)
        file.writeText(reviewJson.encodeToString(comments))
        mtimeBumpMs += 5_000L
        Files.setLastModifiedTime(file, FileTime.fromMillis(System.currentTimeMillis() + mtimeBumpMs))
    }

    @Test
    fun agentRepliesArriveInEditModeWhileThePresenterViewIsOpenButNotWhilePresenting() = runComposeUiTest {
        mainClock.autoAdvance = false
        val tempDir = Files.createTempDirectory("ciacola-agent-replies-presenter-view-")
        val reviewStore = reviewStores.track(
            ReviewCommentStore(
                storyboardDir = tempDir.resolve(".storyboard"),
                workspaceRoot = tempDir,
                envProvider = { null },
                systemPropertyProvider = { null },
            ),
        )
        val docStore = DeckDocumentStore(loadFoundationTestDocument(), initialLoad = DeckLoadState.Loaded)
        val lintController = DocumentDeckLintController(docStore)
        var presenterOpen by mutableStateOf(true)
        lateinit var workspace: StudioWorkspaceController

        // The disk polling can change the list at any time: toList() is the list at one moment.
        fun statusOf(id: String) = reviewStore.comments.toList().firstOrNull { it.id == id }?.status

        try {
            setContent {
                val appScope = rememberCoroutineScope()
                workspace = remember {
                    StudioWorkspaceController(
                        store = docStore,
                        timelineController = DocumentTimelineController(docStore),
                        elementController = DocumentElementInspectorController(docStore),
                        themeController = DocumentThemeInspectorController(docStore),
                        lintController = lintController,
                    ).apply { isPresenterVisibleProvider = { presenterOpen } }
                }
                val coordinator = rememberReviewStageCoordinator()
                val deck = remember {
                    Storyboard.build(title = "AgentRepliesPresenterView") {
                        scene(frames = listOf(0)) { Text("Slide 1") }
                    }
                }
                val animatic = rememberAnimatic(storyboard = { deck })
                val reviewWindow = rememberSlideReviewWindow(
                    animatic = animatic,
                    store = reviewStore,
                    stageCoordinator = coordinator,
                )
                wireReviewAndWorkspaceCallbacks(
                    reviewStageCoordinator = coordinator,
                    stageInspectionRegistry = remember { StageInspectionRegistry() },
                    studioWorkspace = workspace,
                    reviewWindowHolderProvider = { reviewWindow },
                    appScope = appScope,
                    isAnyTextInputActive = { false },
                    documentRevision = { 0L },
                    closeAuthoringChrome = {},
                    restoreStageFocus = {},
                )
                val shellWindow = rememberStudioShellWindow(
                    workspace = workspace,
                    appBar = { Box(Modifier.size(1.dp)) },
                    themeSheet = { Box(Modifier.size(1.dp)) },
                )
                CompositionLocalProvider(
                    LocalOverviewOpen provides false,
                    LocalPresentingFullscreen provides false,
                ) {
                    CiacolaJewelTheme(isDark = true) {
                        Box(Modifier.size(800.dp, 500.dp)) {
                            (shellWindow.decorator + reviewWindow.decorator).decorate { Easel(animatic) }
                        }
                    }
                }
            }
            mainClock.advanceTimeByFrame()
            mainClock.advanceTimeByFrame()

            // Edit mode with the Presenter View open: the agent's reply is read from disk.
            writeComments(reviewStore.commentsFile, listOf(comment("rc-1", ReviewCommentStatus.Applied)))
            waitUntil(timeoutMillis = 5_000) {
                mainClock.advanceTimeByFrame()
                statusOf("rc-1") == ReviewCommentStatus.Applied
            }

            // Present mode (Presenter View still open): polling pauses, so a new reply waits.
            runOnIdle { workspace.switchMode(StudioMode.Present) }
            repeat(3) { mainClock.advanceTimeByFrame() }
            writeComments(
                reviewStore.commentsFile,
                listOf(comment("rc-1", ReviewCommentStatus.Applied), comment("rc-2", ReviewCommentStatus.Applied)),
            )
            mainClock.advanceTimeBy(1_000L)
            Thread.sleep(1_000L)
            mainClock.advanceTimeByFrame()
            assertEquals(null, statusOf("rc-2"), "review disk polling must stay paused in Present mode")

            // Back to Edit with the Presenter View still open: the waiting reply arrives.
            runOnIdle { workspace.switchMode(StudioMode.Edit) }
            waitUntil(timeoutMillis = 5_000) {
                mainClock.advanceTimeByFrame()
                statusOf("rc-2") == ReviewCommentStatus.Applied
            }
        } finally {
            reviewStores.closeAll()
            lintController.close()
            tempDir.toFile().deleteRecursively()
        }
    }
}
