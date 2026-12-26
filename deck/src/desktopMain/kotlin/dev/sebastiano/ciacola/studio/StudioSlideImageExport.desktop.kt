package dev.sebastiano.ciacola.studio

import dev.bnorm.storyboard.Storyboard
import dev.bnorm.storyboard.easel.Animatic
import dev.bnorm.storyboard.easel.DesktopExportActions
import dev.bnorm.storyboard.easel.export.exportFileName
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.ZoomNavigation
import dev.sebastiano.ciacola.inspector.element.saveOpenTextEdits

/**
 * File > Export > Current Slide as Image…: saves the slide on stage, at its current build step, as a
 * PNG or JPEG image. The stage's position comes from [Animatic.presentedLocation], the same place
 * the App Bar breadcrumb and the timeline read it, so the image shows the build step they show.
 */
internal fun requestCurrentSlideImageExport(
    exportActions: DesktopExportActions?,
    animatic: Animatic,
    document: DeckDocument,
    deckName: String,
) {
    val actions = exportActions ?: return
    val frame = animatic.currentSlideImageFrame()
    actions.exportImage(frame, slideImageFileName(document, deckName, frame))
}

/** The suggested file name for [frame] of [document], with the build steps that its slide plays. */
internal fun slideImageFileName(document: DeckDocument, deckName: String, frame: Storyboard.Index): String =
    slideImageFileName(
        deckName = deckName,
        slideNumber = frame.sceneIndex + 1,
        buildNumber = frame.frameIndex + 1,
        buildCount = ZoomNavigation.playedSlides(document).getOrNull(frame.sceneIndex)?.beats?.size ?: 1,
    )

/** The storyboard state Export Current Slide as Image… draws: the slide and build step on stage. */
internal fun Animatic.currentSlideImageFrame(): Storyboard.Index {
    val (sceneIndex, beatIndex) = presentedLocation()
    return Storyboard.Index(sceneIndex, beatIndex)
}

/**
 * The file name the save dialog suggests, without an extension: the deck name, the slide number and,
 * on a slide with more than one build step, the build step. For example `Ciacola - Slide 3 - Build 2`.
 * [exportFileName] makes the deck name safe for a file.
 */
internal fun slideImageFileName(deckName: String, slideNumber: Int, buildNumber: Int, buildCount: Int): String {
    val deck = exportFileName(deckName, fallback = "Slide")
    return buildString {
        append(deck).append(" - Slide ").append(slideNumber)
        if (buildCount > 1) append(" - Build ").append(buildNumber)
    }
}

/**
 * Runs [export] once every text still being typed is in the document. A field saves when it loses the
 * keyboard, and the system menu bar does not take the keyboard from it, so without this the file would
 * show the value from before. Does nothing without [actions] or while another export runs.
 */
internal fun exportWithTypedText(
    workspace: StudioWorkspaceController,
    actions: DesktopExportActions?,
    export: (DesktopExportActions) -> Unit,
) {
    if (actions == null || actions.isExporting()) return
    workspace.elementController.saveOpenTextEdits()
    workspace.pendingTextEdits.flushAll()
    export(actions)
}
