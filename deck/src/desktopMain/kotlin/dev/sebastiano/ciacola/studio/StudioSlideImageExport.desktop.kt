package dev.sebastiano.ciacola.studio

import dev.bnorm.storyboard.Storyboard
import dev.bnorm.storyboard.easel.Animatic
import dev.bnorm.storyboard.easel.DesktopExportActions
import dev.sebastiano.ciacola.document.DeckDocument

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
    val slide = document.slides.filterNot { it.skipped }.getOrNull(frame.sceneIndex)
    val name = slideImageFileName(
        deckName = deckName,
        slideNumber = frame.sceneIndex + 1,
        buildNumber = frame.frameIndex + 1,
        buildCount = slide?.beats?.size ?: 1,
    )
    actions.exportImage(frame, name)
}

/** The storyboard state Export Current Slide as Image… draws: the slide and build step on stage. */
internal fun Animatic.currentSlideImageFrame(): Storyboard.Index {
    val (sceneIndex, beatIndex) = presentedLocation()
    return Storyboard.Index(sceneIndex, beatIndex)
}

/**
 * The file name the save dialog suggests, without an extension: the deck name, the slide number and,
 * on a slide with more than one build step, the build step. For example `Ciacola - Slide 3 - Build 2`.
 * Characters that file systems reject are replaced with `-`.
 */
internal fun slideImageFileName(deckName: String, slideNumber: Int, buildNumber: Int, buildCount: Int): String {
    val deck = deckName.replace(UnsafeFileNameChars, "-").trim().trim('.').ifBlank { "Slide" }
    return buildString {
        append(deck).append(" - Slide ").append(slideNumber)
        if (buildCount > 1) append(" - Build ").append(buildNumber)
    }
}

private val UnsafeFileNameChars = Regex("""[\\/:*?"<>|\p{Cntrl}]""")
