package dev.sebastiano.ciacola.inspector.lint

import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.ZoomNavigation

/**
 * What the checks read for a return slide, which stores no elements of its own.
 *
 * [drawn] is the slide as the stage draws it. [ofHub] is the last step of its hub without the changes
 * of the return slide: an issue that is there too belongs to the hub. It is `null` when the hub is
 * skipped, because the deck check then does not list the issues of the hub.
 */
internal class ReturnSlideContent(val drawn: SlideSpec, val ofHub: SlideSpec?)

/**
 * The content to check for [slide], or `null` when there is nothing to check besides the slide as it is
 * stored: it is not a return slide, its hub is not valid, or it draws the same as its hub.
 */
internal fun returnSlideContent(document: DeckDocument, slide: SlideSpec): ReturnSlideContent? {
    val hubId = slide.reprise ?: return null
    val byId = document.slides.associateBy { it.id }
    val hub = byId[hubId]?.takeIf { it.reprise == null } ?: return null
    val changesHub = slide.overrides.isNotEmpty() ||
        (slide.palette != null && slide.palette != hub.palette) ||
        (slide.background != null && slide.background != hub.background)
    if (!changesHub && !hub.skipped) return null
    // Filled in, so nothing may fill it in again from the hub.
    fun filledIn(returning: SlideSpec) =
        ZoomNavigation.resolveReprise(returning, byId).copy(reprise = null, overrides = emptyMap())
    return ReturnSlideContent(
        drawn = filledIn(slide),
        ofHub = if (hub.skipped) null else filledIn(SlideSpec(id = hub.id, reprise = hub.id)),
    )
}

/**
 * The issues in [drawn], from a check of [ReturnSlideContent.drawn], that are not in [ofHub], from a check
 * of [ReturnSlideContent.ofHub]. They offer no automatic fix: the element is stored on the hub.
 */
internal fun issuesOfReturnSlide(drawn: List<DocumentLintIssue>, ofHub: List<DocumentLintIssue>): List<DocumentLintIssue> {
    val known = ofHub.mapTo(HashSet()) { it.finding() }
    return drawn.filter { it.finding() !in known }.map { if (it.fixes.isEmpty()) it else it.copy(fixes = emptyList()) }
}

/** What an issue says, without the slide it is on. */
private fun DocumentLintIssue.finding(): List<Any?> =
    listOf(code, nodeId, themeName, title, detail, stageBounds.takeIf { severity != LintSeverity.Insight })

/**
 * These issues with those about what the return slides in [checked] draw replaced by the new ones there
 * (see [DocumentDeckLintEngine.lintReturnSlidesOf]). Their other issues stay.
 */
internal fun List<DocumentLintIssue>.withReturnSlideIssues(checked: Map<String, List<DocumentLintIssue>>): List<DocumentLintIssue> =
    if (checked.isEmpty()) this else filterNot { it.slideId in checked && it.isAboutSlideContent() } + checked.values.flatten()

private fun DocumentLintIssue.isAboutSlideContent(): Boolean = when (source) {
    DocumentLintSource.StaticContrast, DocumentLintSource.PixelContrast480x270, DocumentLintSource.Layout -> true
    DocumentLintSource.StructuralInsight ->
        code != StructuralInsightRules.TEMPLATE_REPETITION && code != StructuralInsightRules.MARGIN_JITTER
    else -> false
}

/** [slideId] of this deck as the stage draws it: a return slide is filled in from its hub. */
internal fun DeckDocument.drawnSlide(slideId: String): SlideSpec? {
    val slide = slides.firstOrNull { it.id == slideId } ?: return null
    return if (slide.reprise == null) slide else ZoomNavigation.resolveReprise(slide, slides.associateBy { it.id })
}

/**
 * The element to select for this issue, or `null` when its slide does not store the element. A return slide
 * stores none, so nothing on it can be selected.
 */
fun DocumentLintIssue.selectableNodeId(document: DeckDocument): String? =
    nodeId?.takeIf { document.slides.none { it.id == slideId && it.reprise != null } }
