package dev.sebastiano.ciacola.studio

import androidx.compose.runtime.ProvidedValue
import dev.bnorm.storyboard.easel.overview.LocalOverviewLayoutToggle
import dev.bnorm.storyboard.easel.overview.LocalOverviewQuickJumpField
import dev.bnorm.storyboard.easel.overview.LocalOverviewSlideBadgeProvider
import dev.bnorm.storyboard.easel.overview.LocalOverviewSlideKeyProvider
import dev.bnorm.storyboard.easel.overview.LocalOverviewSlideSearchTextProvider
import dev.bnorm.storyboard.easel.overview.LocalOverviewSlideTitleProvider
import dev.bnorm.storyboard.easel.overview.LocalOverviewThumbnailFrameProvider
import dev.bnorm.storyboard.easel.overview.OverviewSlideSearchText
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import dev.bnorm.storyboard.ContentDecorator
import dev.bnorm.storyboard.Frame
import dev.bnorm.storyboard.Render
import dev.bnorm.storyboard.Scene
import dev.bnorm.storyboard.SceneContent
import dev.bnorm.storyboard.SceneFormat
import dev.bnorm.storyboard.Storyboard
import dev.bnorm.storyboard.easel.LocalExportEmittedFrameIndex
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.ColorLiterals
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.NodeKind
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RenderSession
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.SurfaceSpec
import dev.sebastiano.ciacola.document.ZoomNavigation
import dev.sebastiano.ciacola.document.render.DocumentRenderConfig
import dev.sebastiano.ciacola.document.render.buildDocumentStoryboard
import dev.sebastiano.ciacola.document.render.documentSceneZIndex
import dev.sebastiano.ciacola.studio.warmup.ShownSlides
import dev.sebastiano.ciacola.studio.warmup.presentationWarmUpSceneKey
import java.awt.Desktop
import javax.swing.SwingUtilities

/**
 * Picks the earliest beat on [slide] that maximizes visible populated content so multi-beat
 * slides whose hero content enters on Beat 2+ render populated thumbnails in Grid Overview
 * instead of blank Beat-0 canvases. A container counts by its children, and by itself only when its
 * surface paints something.
 */
internal fun representativeOverviewBeatIndex(slide: SlideSpec): Int {
    val beatCount = slide.beats.size
    if (beatCount <= 1) return 0

    fun countVisibleNodes(nodes: List<NodeSpec>, beat: Int): Int {
        var count = 0
        for (node in nodes) {
            if (!JsonMergePatch.isNodePresentAtBeat(node, beat)) continue
            val resolved = JsonMergePatch.resolveNodeAtBeat(node, beat)
            if (resolved.opacity <= 0.01) continue
            val container = resolved.stack ?: resolved.row ?: resolved.column
            if (container == null || container.surface.isPainted()) count += 1
            if (resolved.children.isNotEmpty()) {
                count += countVisibleNodes(resolved.children, beat)
            }
        }
        return count
    }

    if (countVisibleNodes(slide.nodes, 0) > 0) return 0
    for (beat in 1 until beatCount) {
        if (countVisibleNodes(slide.nodes, beat) > 0) return beat
    }
    return 0
}

/** Whether this surface draws anything: a fill or a stroke that is not written as fully transparent. */
private fun SurfaceSpec?.isPainted(): Boolean {
    fun paints(color: String) = color.trim() != "transparent" && ColorLiterals.parse(color)?.alpha != 0f
    val fillPaints = when (val fill = this?.fill) {
        null -> false
        is Fill.Solid -> paints(fill.color)
        is Fill.Gradient -> fill.gradient.stops.any { paints(it.color) }
        is Fill.Image -> true
    }
    return fillPaints || this?.stroke?.let { it.width > 0.0 && paints(it.color) } == true
}

/**
 * "Return to <hub title>" for each reprise in [nonSkippedSlides]; the hub's title comes from
 * [allSlides], since a hub can be skipped while its reprises play.
 */
internal fun buildOverviewSlideBadges(nonSkippedSlides: List<SlideSpec>, allSlides: List<SlideSpec> = nonSkippedSlides): List<String?> {
    val byId = allSlides.associateBy { it.id }
    return nonSkippedSlides.map { ZoomNavigation.repriseBadge(it, byId) }
}

/**
 * Precomputes one representative frame index per slide in [nonSkippedSlides] so Grid Overview
 * thumbnail rendering reads cached beat indices without scanning merge patches per frame.
 */
internal fun buildRepresentativeOverviewBeatIndices(nonSkippedSlides: List<SlideSpec>): List<Int> =
    nonSkippedSlides.map(::representativeOverviewBeatIndex)

/**
 * What Quick Jump searches on each slide in [nonSkippedSlides]: the plain text of its text nodes
 * and table cells, nested ones included, with what builds change them to, and its speaker notes.
 * Code, chart and specimen text is not indexed. A reprise has the text it shows: its hub's, from
 * [allSlides] (a hub can be skipped while its reprises play), with the reprise's own overrides.
 */
internal fun buildOverviewSlideSearchTexts(
    nonSkippedSlides: List<SlideSpec>,
    allSlides: List<SlideSpec> = nonSkippedSlides,
): List<OverviewSlideSearchText> {
    val byId = allSlides.associateBy { it.id }
    return nonSkippedSlides.map { slide ->
        val shown = ZoomNavigation.resolveReprise(slide, byId)
        OverviewSlideSearchText(
            body = shown.nodes.flatMap(::textNodePlainTexts).joinToString(separator = " "),
            notes = slide.beats.mapNotNull { it.notes?.takeIf(String::isNotBlank) }.joinToString(separator = " "),
        )
    }
}

private fun textNodePlainTexts(node: NodeSpec): List<String> {
    val texts = listOfNotNull(node.text?.value?.plainText?.takeIf(String::isNotBlank)) +
        node.table?.rows.orEmpty().flatten().filter(String::isNotBlank) +
        node.children.flatMap(::textNodePlainTexts)
    val changedTexts = node.builds
        .filter { build -> build is Build.Change && build.set.keys.any(TextBearingPayloadKeys::contains) }
        .map { it.beat }
        .distinct()
        .flatMap { beat -> textNodePlainTexts(JsonMergePatch.resolveNodeAtBeat(node, beat).copy(builds = emptyList())) }
        .distinct()
    return texts + (changedTexts - texts.toSet())
}

/** The payloads that hold a node's own text, its table cells or its children ([NodeSpec.children]). */
private val TextBearingPayloadKeys: Set<String> =
    setOf(NodeKind.Text, NodeKind.Table, NodeKind.Stack, NodeKind.Row, NodeKind.Column, NodeKind.Loupe).mapTo(HashSet()) { it.payloadKey }

@Stable
internal class OverviewSlideProviders(
    val titleProvider: (Int) -> String?,
    val thumbnailFrameProvider: (Int, Int) -> Int,
    /** "Return to <hub title>" on reprise slides (zoom navigation). */
    val badgeProvider: (Int) -> String? = { null },
    /** Slide text and speaker notes for Quick Jump. */
    val searchTextProvider: (Int) -> OverviewSlideSearchText? = { null },
    /** The slide's id, so its grid card stays with it when slides move. */
    val keyProvider: (Int) -> Any? = { null },
) {
    /** Every Overview composition local the Studio provides, Jewel Quick Jump field and layout control included. */
    fun localValues(): Array<ProvidedValue<*>> = arrayOf(
        LocalOverviewSlideTitleProvider provides titleProvider,
        LocalOverviewSlideBadgeProvider provides badgeProvider,
        LocalOverviewSlideKeyProvider provides keyProvider,
        LocalOverviewSlideSearchTextProvider provides searchTextProvider,
        LocalOverviewThumbnailFrameProvider provides thumbnailFrameProvider,
        LocalOverviewQuickJumpField provides StudioQuickJumpFieldSlot,
        LocalOverviewLayoutToggle provides StudioOverviewLayoutToggleSlot,
    )
}

@Composable
internal fun rememberOverviewSlideProviders(nonSkippedSlides: List<SlideSpec>, allSlides: List<SlideSpec> = nonSkippedSlides): OverviewSlideProviders {
    val titles = remember(nonSkippedSlides) { nonSkippedSlides.map { it.title?.takeIf { t -> t.isNotBlank() } } }
    val repBeats = remember(nonSkippedSlides) { buildRepresentativeOverviewBeatIndices(nonSkippedSlides) }
    val badges = remember(nonSkippedSlides, allSlides) { buildOverviewSlideBadges(nonSkippedSlides, allSlides) }
    val searchTexts = remember(nonSkippedSlides, allSlides) { buildOverviewSlideSearchTexts(nonSkippedSlides, allSlides) }
    val ids = remember(nonSkippedSlides) { nonSkippedSlides.map { it.id } }
    return remember(titles, repBeats, badges, searchTexts, ids) {
        OverviewSlideProviders(
            titleProvider = { idx -> titles.getOrNull(idx) },
            thumbnailFrameProvider = { idx, currentFrameIdx ->
                if (currentFrameIdx > 0) currentFrameIdx else repBeats.getOrElse(idx) { currentFrameIdx }
            },
            badgeProvider = { idx -> badges.getOrNull(idx) },
            searchTextProvider = { idx -> searchTexts.getOrNull(idx) },
            keyProvider = { idx -> ids.getOrNull(idx) },
        )
    }
}

/**
 * The Overview's storyboard for [frozenDoc] (see [buildPerThumbnailOverviewStoryboard]). Slides that
 * look the same as in the previous document keep their thumbnail instead of drawing it again.
 */
@Composable
internal fun rememberOverviewStoryboard(
    frozenDoc: DeckDocument,
    config: DocumentRenderConfig,
    sessionFactory: (DeckDocument) -> RenderSession = { RenderSession.forStill(documentSnapshot = it) },
): Storyboard {
    // The deck's id decides which folders its fonts load from, so another deck starts afresh.
    val thumbnails = remember(config, frozenDoc.id) { HashMap<Any?, SceneContent<Int>>() }
    return remember(frozenDoc, config) {
        buildPerThumbnailOverviewStoryboard(frozenDoc, config, thumbnails, sessionFactory)
    }
}

/**
 * Builds an Overview [Storyboard] where every rendered slide/beat thumbnail receives its own
 * isolated [RenderSession.forStill] instance.
 *
 * Isolating thumbnails per `(slideId, beatIdx)` ensures that stateful specimens' `retained` store
 * and `movableContentOf` slots never cross-talk across Overview cards.
 *
 * [thumbnails] holds the thumbnails of the previous build with the same [config], by what decides
 * how each slide looks ([presentationWarmUpSceneKey]). A slide whose key is there keeps its
 * thumbnail; afterwards the map holds the thumbnails of this build only.
 */
internal fun buildPerThumbnailOverviewStoryboard(
    frozenDoc: DeckDocument,
    config: DocumentRenderConfig,
    thumbnails: MutableMap<Any?, SceneContent<Int>> = HashMap(),
    sessionFactory: (DeckDocument) -> RenderSession = { RenderSession.forStill(documentSnapshot = it) },
): Storyboard {
    val nonSkipped = ZoomNavigation.playedSlides(frozenDoc)
    val shownSlides = ShownSlides(frozenDoc)
    val lookOf = presentationWarmUpSceneKey(frozenDoc.withoutNotes(), config.themeName)
    val looks = nonSkipped.indices.map(lookOf)
    thumbnails.keys.retainAll(looks.toSet())
    val format = SceneFormat(
        size = IntSize(frozenDoc.stage.width, frozenDoc.stage.height),
        density = Density(
            density = config.baseDensity,
            fontScale = config.fontScale,
        ),
    )

    return Storyboard.build(
        title = frozenDoc.title.ifBlank { frozenDoc.id },
        format = format,
        decorator = ContentDecorator.None,
    ) {
        if (nonSkipped.isEmpty()) {
            scene(
                frames = listOf(0),
                enterTransition = { EnterTransition.None },
                exitTransition = { ExitTransition.None },
            ) {
                Box(Modifier.fillMaxSize())
            }
        } else {
            nonSkipped.forEachIndexed { index, slide ->
                val beatCount = slide.beats.size.coerceAtLeast(1)
                scene(
                    frames = List(beatCount) { it },
                    enterTransition = { EnterTransition.None },
                    exitTransition = { ExitTransition.None },
                    content = thumbnails.getOrPut(looks[index]) {
                        // The slide first, then the slides it draws: its zoom targets and the hub it reprises.
                        val thumbnailDoc = frozenDoc.copy(slides = shownSlides.of(slide))
                        overviewThumbnail(thumbnailDoc, beatCount, config, sessionFactory)
                    },
                )
            }
        }
    }
}

/** Notes are not drawn, so editing them must not change how a slide looks. */
private fun DeckDocument.withoutNotes(): DeckDocument =
    copy(slides = slides.map { slide -> slide.copy(beats = slide.beats.map { it.copy(notes = null) }) })

/** Draws the first slide of [thumbnailDoc] in a session of its own per build. */
private fun overviewThumbnail(
    thumbnailDoc: DeckDocument,
    beatCount: Int,
    config: DocumentRenderConfig,
    sessionFactory: (DeckDocument) -> RenderSession,
): SceneContent<Int> = SceneContent {
    val frameState = transition.currentState
    val beatIdx = when (frameState) {
        is Frame.Value -> frameState.value.coerceIn(0, beatCount - 1)
        Frame.Start -> 0
        Frame.End -> (beatCount - 1).coerceAtLeast(0)
    }
    val thumbStoryboard = remember(thumbnailDoc, beatIdx, config) {
        val thumbSession = sessionFactory(thumbnailDoc)
        buildDocumentStoryboard(session = thumbSession, config = config)
    }
    @Suppress("UNCHECKED_CAST")
    val thumbScene = thumbStoryboard.scenes.first() as Scene<Int>
    thumbStoryboard.decorator.decorate {
        Render(thumbScene.content)
    }
}

/**
 * Builds a Video Export [Storyboard] that isolates `StoryboardVideoExporter`'s measurement pass
 * (`LocalExportEmittedFrameIndex.current == null`) and real video render pass
 * (`LocalExportEmittedFrameIndex.current != null`) onto two completely independent
 * [RenderSession.forVideo] instances.
 */
internal fun buildDualPassVideoStoryboard(
    frozenDoc: DeckDocument,
    config: DocumentRenderConfig,
    measurementSession: RenderSession = RenderSession.forVideo(documentSnapshot = frozenDoc),
    renderSession: RenderSession = RenderSession.forVideo(documentSnapshot = frozenDoc),
): Storyboard {
    val measurementSb = buildDocumentStoryboard(session = measurementSession, config = config)
    val renderSb = buildDocumentStoryboard(session = renderSession, config = config)
    val activePassSession = ActiveSessionBox(measurementSession)

    val dualDecorator = ContentDecorator { content ->
        val isRenderPass = LocalExportEmittedFrameIndex.current != null
        activePassSession.current = if (isRenderPass) renderSession else measurementSession
        val delegate = if (isRenderPass) renderSb else measurementSb
        delegate.decorator.decorate(content)
    }

    return Storyboard.build(
        title = renderSb.title,
        format = renderSb.format,
        decorator = dualDecorator,
        sceneZIndex = { index ->
            documentSceneZIndex(
                session = activePassSession.current,
                config = config,
                index = index,
            )
        },
    ) {
        for (sceneIdx in renderSb.scenes.indices) {
            @Suppress("UNCHECKED_CAST")
            val mScene = measurementSb.scenes[sceneIdx] as Scene<Int>
            @Suppress("UNCHECKED_CAST")
            val rScene = renderSb.scenes[sceneIdx] as Scene<Int>
            scene(
                frames = rScene.frames,
                enterTransition = { EnterTransition.None },
                exitTransition = { ExitTransition.None },
            ) {
                val target = if (LocalExportEmittedFrameIndex.current != null) rScene else mScene
                Render(target.content)
            }
        }
    }
}

private class ActiveSessionBox(
    @Volatile
    var current: RenderSession,
)

/**
 * Installs a macOS / AWT application quit handler (`⌘Q`, Dock Quit, menu Quit) that routes quit
 * requests through [onQuitRequested] so the close-hold dialog and flush guard run before exit.
 *
 * Returns `true` when the desktop platform supported and installed the quit handler.
 */
internal fun installDesktopQuitHandler(
    onQuitRequested: () -> Unit,
): Boolean = runCatching {
    if (!Desktop.isDesktopSupported()) return@runCatching false
    val desktop = Desktop.getDesktop()
    if (!desktop.isSupported(Desktop.Action.APP_QUIT_HANDLER)) return@runCatching false
    desktop.setQuitHandler { _, response ->
        // Cancel AWT's immediate hard exit and let Compose's guarded requestExitApplication()
        // flush cleanly or present the close-hold dialog before calling exitApplication().
        response.cancelQuit()
        SwingUtilities.invokeLater { onQuitRequested() }
    }
    true
}.getOrDefault(false)

/** Clears any previously installed AWT application quit handler. */
internal fun clearDesktopQuitHandler() {
    runCatching {
        if (Desktop.isDesktopSupported()) {
            val desktop = Desktop.getDesktop()
            if (desktop.isSupported(Desktop.Action.APP_QUIT_HANDLER)) {
                desktop.setQuitHandler(null)
            }
        }
    }
}
