package dev.sebastiano.ciacola.inspector.lint

import androidx.compose.ui.geometry.Rect
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.inspector.document.DocumentThemeResolver

/** The words that a [DocumentLintSource.CopyInsight] finding is about, as a [fingerprint], and their place on the slide. */
private class CopyInsightContent(val fingerprint: String, val bounds: Rect)

/**
 * Canonical content fingerprint for a [DocumentLintSource.CopyInsight] issue on [document], or
 * `null` when the targeted slide/beat/node/notes no longer resolves to visible evaluable copy.
 * Used to retain unchanged CopyInsight findings across structural re-lints while automatically
 * invalidating findings whose underlying slide copy or speaker notes changed or were removed.
 *
 * It holds the words only. The place and the size of the text do not change what the check said about them.
 */
internal fun copyInsightContentFingerprint(document: DeckDocument, issue: DocumentLintIssue): String? =
    copyInsightContent(document, issue)?.fingerprint

/**
 * This [DocumentLintSource.CopyInsight] finding at the current place of its text, or `null` when its words
 * changed or no longer show.
 */
internal fun DocumentLintIssue.withCurrentCopy(document: DeckDocument): DocumentLintIssue? {
    val expected = evaluatedContentFingerprint ?: return null
    val now = copyInsightContent(document, this)?.takeIf { it.fingerprint == expected } ?: return null
    return if (now.bounds == stageBounds) this else copy(stageBounds = now.bounds)
}

private fun copyInsightContent(document: DeckDocument, issue: DocumentLintIssue): CopyInsightContent? {
    val slide = document.drawnSlide(issue.slideId) ?: return null
    if (slide.skipped) return null
    val beatCount = slide.beats.size.coerceAtLeast(1)
    if (issue.beatIndex !in 0 until beatCount) return null
    val themeName = DocumentThemeResolver.resolveActiveThemeName(document)
    val themeSpec = DocumentThemeResolver.resolveThemeSpec(document, themeName)
    val visibleTextEntries = visibleTextsAtBeat(slide, issue.beatIndex, document, themeSpec)
    val nodeId = issue.nodeId
    if (nodeId != null) {
        val entry = visibleTextEntries.firstOrNull { it.node.id == nodeId } ?: return null
        val text = entry.node.text?.value?.plainText?.trim().orEmpty()
        if (text.isEmpty()) return null
        return CopyInsightContent("node:$nodeId:$text", entry.bounds)
    }
    val beatNotes = slide.beats.getOrNull(issue.beatIndex)?.notes?.trim().orEmpty()
    val beatSlideText = visibleTextEntries
        .mapNotNull { it.node.text?.value?.plainText?.trim()?.takeIf(String::isNotEmpty) }
        .joinToString("\n")
    if (beatNotes.isEmpty() || beatSlideText.isEmpty()) return null
    // Notes have no place on the slide.
    return CopyInsightContent("notes:$beatNotes\u0000slide:$beatSlideText", issue.stageBounds)
}

/** The elements of [slide] with text that can be read at [beat]. A return slide must be filled in first (see [drawnSlide]). */
internal fun visibleTextsAtBeat(slide: SlideSpec, beat: Int, document: DeckDocument, themeSpec: DeckThemeSpec): List<LaidOutNode> =
    DocumentDeckLintLayout.layoutSlideAtBeat(slide = slide, beat = beat, document = document, themeSpec = themeSpec).filter { entry ->
        val text = entry.node.text ?: return@filter false
        text.value.plainText.isNotBlank() && DocumentDeckLintLayout.hasVisibleTextColor(text, slide, document, themeSpec)
    }

/**
 * The texts of the hub of return slide [slide] on its last step, each as element id and words. A copy check reads
 * them on the hub, so it does not list them again on the return slide. Empty for any other slide, and for
 * a hub that is skipped, because no check reads that.
 */
internal fun textsCheckedOnHub(document: DeckDocument, slide: SlideSpec, themeSpec: DeckThemeSpec): Set<Pair<String, String>> {
    val hub = document.slides.firstOrNull { it.id == slide.reprise }?.takeIf { it.reprise == null && !it.skipped } ?: return emptySet()
    return visibleTextsAtBeat(hub, hub.beats.lastIndex.coerceAtLeast(0), document, themeSpec)
        .mapTo(HashSet()) { it.node.id to it.node.text?.value?.plainText?.trim().orEmpty() }
}
