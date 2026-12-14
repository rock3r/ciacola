package dev.sebastiano.ciacola.qa

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.IntSize
import dev.bnorm.storyboard.ContentDecorator
import dev.bnorm.storyboard.easel.Animatic
import dev.bnorm.storyboard.easel.LocalOverviewOpen
import dev.sebastiano.ciacola.DeckEntry
import dev.sebastiano.ciacola.decks.DeckSource
import dev.sebastiano.ciacola.decks.loadClasspathDeckDocument
import dev.sebastiano.ciacola.decks.resolveDeckSource
import dev.sebastiano.ciacola.document.DeckDecodeResult
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentCodec
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckMigrations
import dev.sebastiano.ciacola.document.DeckSpecimenRegistry
import dev.sebastiano.ciacola.document.RenderSession
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorController
import dev.sebastiano.ciacola.inspector.element.DocumentStageDirectEditOverlay
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintController
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintStageOverlay
import dev.sebastiano.ciacola.review.ReviewStageCoordinator
import dev.sebastiano.ciacola.studio.StudioWorkspaceController
import dev.sebastiano.ciacola.timeline.DocumentTimelineController
import dev.sebastiano.ciacola.timeline.DocumentTimelineStageOverlay
import java.nio.file.Files
import java.nio.file.Path
import kotlinx.coroutines.CoroutineScope

/** The source of [deck]: its file in [decksDir] when one is given, otherwise the bundled resource. */
internal fun qaDeckSource(deck: DeckEntry, decksDir: Path?): DeckSource =
    if (decksDir != null) {
        resolveDeckSource(deck, decksDirProperty = decksDir.toString())
    } else {
        DeckSource.Resource(
            resourcePath = deck.resourcePath,
            assetsResourceDir = deck.assetsResourceDir,
        )
    }

/** The folder or resource folder that holds the assets of [deck]. */
internal fun qaAssetsRootDir(deckSource: DeckSource, deck: DeckEntry): String =
    when (deckSource) {
        is DeckSource.File -> (deckSource.assetsDir ?: deckSource.file.toAbsolutePath().normalize().parent)?.toString()
            ?: deck.assetsResourceDir
        is DeckSource.Resource -> deckSource.assetsResourceDir
    }

/**
 * The document that a QA Studio session opens with, and its specimens: from [documentFactory] when
 * a test passes one, otherwise decoded from the deck file or loaded from the classpath.
 */
internal fun qaInitialDocument(
    deck: DeckEntry,
    documentFactory: QaDocumentFactory?,
    deckSource: DeckSource,
): Pair<DeckDocument, DeckSpecimenRegistry> =
    if (documentFactory != null) {
        documentFactory()
    } else if (deckSource is DeckSource.File) {
        val raw = Files.readString(deckSource.file, java.nio.charset.StandardCharsets.UTF_8)
        val decoded = DeckDocumentCodec.decode(
            rawText = raw,
            specimens = deck.specimens,
            migrations = DeckMigrations.Default,
        )
        val doc = (decoded as? DeckDecodeResult.Success)?.document
            ?: loadClasspathDeckDocument(deck)
        doc to deck.specimens
    } else {
        loadClasspathDeckDocument(deck) to deck.specimens
    }

/**
 * The stage decorator for direct editing: the element, timeline and lint overlays and the stage
 * preview over the slide, as in the app.
 */
internal fun qaDirectEditStageDecorator(
    store: DeckDocumentStore,
    elementController: DocumentElementInspectorController,
    timelineController: DocumentTimelineController,
    lintController: DocumentDeckLintController,
    studioWorkspace: StudioWorkspaceController,
    reviewStageCoordinator: ReviewStageCoordinator,
    overlayAnimaticRef: Array<Animatic?>,
    appScope: CoroutineScope,
): ContentDecorator =
    ContentDecorator { inner ->
        val overviewOpen = LocalOverviewOpen.current
        val reviewOwnsClick = reviewStageCoordinator.inspectModeEnabled ||
            reviewStageCoordinator.pendingSelection != null ||
            reviewStageCoordinator.selectedPinCommentId != null
        val stageSpec = store.document.stage
        DocumentStageDirectEditOverlay(
            controller = elementController,
            enabled = studioWorkspace.isElementPickingEnabled && !overviewOpen && !reviewOwnsClick,
            inlineEditBlockedProvider = { studioWorkspace.inlineEditBlockedProvider() },
            onRestoreStageFocus = { studioWorkspace.onRestoreStageFocus?.invoke() },
        ) {
            Box(Modifier.fillMaxSize()) {
                inner()
                DocumentTimelineStageOverlay(
                    controller = timelineController,
                    enabled = studioWorkspace.isStudioOpen,
                    stageSelectedNodeIds = elementController.selectedNodeIds,
                )
                DocumentDeckLintStageOverlay(
                    controller = lintController,
                    activeSlideId = timelineController.currentPresentedSlideId ?: elementController.activeSlideId,
                    activeBeatIndex = timelineController.currentPresentedBeatIndex,
                    isInspectionVisible = studioWorkspace.isLinterVisible,
                    stageFormatSize = IntSize(stageSpec.width, stageSpec.height),
                    onSelectIssue = { issue ->
                        val activeAnimatic = overlayAnimaticRef[0] ?: return@DocumentDeckLintStageOverlay
                        studioWorkspace.openNodeInElementInspector(
                            nodeId = issue.nodeId,
                            animatic = activeAnimatic,
                            scope = appScope,
                            sceneIndex = store.document.slides
                                .filterNot { it.skipped }
                                .indexOfFirst { it.id == issue.slideId }
                                .takeIf { it >= 0 },
                            beatIndex = issue.beatIndex,
                        )
                    },
                )
                dev.sebastiano.ciacola.studio.StagePreviewOverlay(
                    preview = timelineController.stagePreview,
                    document = store.document,
                    presentedSlideId = timelineController.currentPresentedSlideId,
                    presentedStep = timelineController.currentPresentedBeatIndex,
                    onFinished = { done -> if (timelineController.stagePreview == done) timelineController.stagePreview = null },
                )
                dev.sebastiano.ciacola.timeline.StopPlayOncePreviewOnInterrupt(timelineController)
            }
        }
    }

/**
 * A Presenter preview session. It follows the playhead while Studio is open or a timeline gesture
 * runs, and the sub-composition scrub of the timeline.
 */
internal fun qaPresenterPreviewSession(
    store: DeckDocumentStore,
    studioWorkspace: StudioWorkspaceController,
    timelineController: DocumentTimelineController,
    freeClockMillis: () -> Long,
): RenderSession =
    RenderSession.forPresent(
        store = store,
        freeClockMillis = freeClockMillis,
        masterPlayheadMillis = {
            if (studioWorkspace.isStudioOpen || timelineController.hasActiveGesture) {
                timelineController.playheadMs.toLong()
            } else {
                null
            }
        },
        subCompositionScrubMillis = { timelineController.subCompositionScrubMillis },
    )
