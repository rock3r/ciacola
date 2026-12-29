package dev.sebastiano.ciacola.inspector.lint

import androidx.compose.ui.geometry.Rect
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.render.createDocumentFontResolver
import dev.sebastiano.ciacola.inspector.document.DocumentThemeResolver
import dev.sebastiano.ciacola.inspector.element.DocumentElementArrangeOps
import dev.sebastiano.ciacola.inspector.element.textFrameOverflow
import java.nio.file.Path

/** What became of a finding since the check that found it, see [LintFixBasis.upToDate]. */
internal sealed interface LintFindingNow {
    /** It is still there. [issue] has the measurements of now. */
    data class Present(val issue: DocumentLintIssue) : LintFindingNow

    /** An edit solved it. */
    data object Solved : LintFindingNow

    /** Only a new check can tell. */
    data object NeedsCheck : LintFindingNow
}

/**
 * What the quick fixes of the Issues panel know about the last checks: the version of the deck that each
 * slide was checked on ([checkedOn], by slide id), and the fixes that need a new check before they can
 * work ([refused]).
 *
 * An edit can come after a check, for example while the checks are paused. A finding then has an old
 * measurement and the number of an old step. The rows of the list are built again after each edit, so they
 * only use [sameSteps] and [isRefused], which measure nothing. A click on a fix uses [upToDate], which
 * measures again. A slide that is not in [checkedOn] counts as unchanged.
 */
internal class LintFixBasis(
    private val checkedOn: Map<String, DeckDocument> = emptyMap(),
    private val refused: Set<RefusedFix> = emptySet(),
) {
    internal data class RefusedFix(val slideId: String, val issueId: String, val fixId: String)

    /** The basis after a check of slide [slideIndex] of [document]. Its findings join those of the other slides if [keepOthers]. */
    fun afterSlideCheck(document: DeckDocument, slideIndex: Int, keepOthers: Boolean): LintFixBasis {
        val id = document.slides.getOrNull(slideIndex)?.id
        val checked: Map<String, DeckDocument> = if (id == null) emptyMap() else mapOf(id to document)
        return if (keepOthers) LintFixBasis(checkedOn + checked, refused.filterTo(HashSet()) { it.slideId != id }) else LintFixBasis(checked)
    }

    /** The basis after fix [fixId] of [issue] could not work: it is not offered until the next check of the slide. */
    fun refusing(issue: DocumentLintIssue, fixId: String): LintFixBasis =
        LintFixBasis(checkedOn, refused + RefusedFix(issue.slideId, issue.id, fixId))

    fun isRefused(issue: DocumentLintIssue, fixId: String): Boolean = RefusedFix(issue.slideId, issue.id, fixId) in refused

    /**
     * How many steps at the start of slide [slideId] are still the ones that were checked, or
     * [Int.MAX_VALUE] when all of them are. Steps have no id, but an edit keeps the object of each step
     * that it does not change (see `SlideStepMoves`). Equal content is not enough: two steps without notes
     * are equal.
     */
    fun sameSteps(document: DeckDocument, slideId: String): Int {
        val checked = checkedOn[slideId]?.slides?.firstOrNull { it.id == slideId } ?: return Int.MAX_VALUE
        val now = document.slides.firstOrNull { it.id == slideId } ?: return Int.MAX_VALUE
        if (checked.beats === now.beats) return Int.MAX_VALUE
        if (checked.beats.size != now.beats.size) return 0
        val same = now.beats.indices.takeWhile { checked.beats[it] === now.beats[it] }.size
        // A deck that was read from its file again has new objects only.
        return if (same == now.beats.size || checked == now) Int.MAX_VALUE else same
    }

    /** What became of [issue] in [document]. This lays the slide out, or measures the text, when it changed since the check. */
    fun upToDate(issue: DocumentLintIssue, document: DeckDocument, fontsDir: Path?): LintFindingNow {
        val checked = checkedOn[issue.slideId] ?: return LintFindingNow.Present(issue)
        val checkedSlide = checked.slides.firstOrNull { it.id == issue.slideId } ?: return LintFindingNow.Present(issue)
        val slide = document.slides.firstOrNull { it.id == issue.slideId } ?: return LintFindingNow.NeedsCheck
        if (slide.reprise != null || issue.beatIndex >= sameSteps(document, issue.slideId)) return LintFindingNow.NeedsCheck
        val sameSetup = checked.stage == document.stage && checked.themes == document.themes &&
            checked.palettes == document.palettes && checked.fonts == document.fonts
        if (sameSetup && checkedSlide === slide) return LintFindingNow.Present(issue)
        return when (issue.code) {
            "STAGE_OUT_OF_BOUNDS", "SAFE_AREA_BLEED" -> boundsNow(issue, document, slide)
            "LOW_CONTRAST" -> contrastNow(issue, document, slide, fontsDir) {
                sameSetup && checkedSlide.background == slide.background && checkedSlide.palette == slide.palette &&
                    drawnAround(checked, checkedSlide, issue) == drawnAround(document, slide, issue)
            }
            DocumentOffSlideLint.CODE -> DocumentOffSlideLint.now(issue, document)
                ?.let { LintFindingNow.Present(issue.copy(stageBounds = it.stageBounds, beatIndex = it.beatIndex)) }
                ?: LintFindingNow.Solved
            DocumentTextOverflowLint.CODE -> overflowNow(issue, document, slide, fontsDir)
            else -> LintFindingNow.Present(issue)
        }
    }

    private fun boundsNow(issue: DocumentLintIssue, document: DeckDocument, slide: SlideSpec): LintFindingNow {
        // The finding does not say in which theme the element was outside.
        val active = DocumentThemeResolver.resolveActiveThemeName(document)
        val now = (listOf(active) + document.themes.keys).distinct().firstNotNullOfOrNull { themeName ->
            val pushed = PushedOutByContainer(slide, document, DocumentThemeResolver.resolveThemeSpec(document, themeName))
            val entry = pushed.laidOut(issue.beatIndex).firstOrNull { it.node.id == issue.nodeId }
            val found = mutableListOf<DocumentLintIssue>()
            if (entry != null && !pushed.isPushedOut(entry, issue.beatIndex)) {
                DocumentDeckLintAssets.checkBounds(
                    slide = slide,
                    slideIndex = issue.slideIndex,
                    beat = issue.beatIndex,
                    entry = entry.copy(bounds = entry.drawnBounds()),
                    stageW = document.stage.width.toFloat().coerceAtLeast(1f),
                    stageH = document.stage.height.toFloat().coerceAtLeast(1f),
                    out = found,
                )
            }
            // An element outside the slide is outside the safe margin too, but not the other way round.
            found.firstOrNull { it.code == issue.code || it.code == "STAGE_OUT_OF_BOUNDS" }
        }
        return if (now == null) LintFindingNow.Solved else LintFindingNow.Present(issue.copy(stageBounds = now.stageBounds))
    }

    private fun contrastNow(
        issue: DocumentLintIssue,
        document: DeckDocument,
        slide: SlideSpec,
        fontsDir: Path?,
        looksTheSame: () -> Boolean,
    ): LintFindingNow {
        val theme = DocumentThemeResolver.resolveThemeSpec(document, issue.themeName)
        val pushed = PushedOutByContainer(slide, document, theme)
        val laidOut = pushed.laidOut(issue.beatIndex)
        // Text that does not show on this step any more is not hard to read.
        val entry = laidOut.firstOrNull { it.node.id == issue.nodeId } ?: return LintFindingNow.Solved
        if (pushed.isOutOfSight(entry, issue.beatIndex)) return LintFindingNow.Solved
        val fonts = createDocumentFontResolver(document, fontsDir?.toAbsolutePath()?.toString())
        return when (val decision = DocumentDeckLintLayout.evaluateStaticContrast(entry, laidOut, slide, document, theme, fonts)) {
            is StaticContrastDecision.Eligible ->
                if (decision.ratio < decision.requiredRatio) {
                    LintFindingNow.Present(issue.copy(unreadableRuns = decision.unreadableRuns, runsFixedByForeground = decision.runsFixedByForeground))
                } else {
                    LintFindingNow.Solved
                }
            // The check read these colors from a picture of the slide. They still hold when that part of it did not change.
            is StaticContrastDecision.RequiresPixelRender ->
                if (looksTheSame()) LintFindingNow.Present(issue) else LintFindingNow.NeedsCheck
            is StaticContrastDecision.Unknown -> LintFindingNow.NeedsCheck
        }
    }

    private fun overflowNow(issue: DocumentLintIssue, document: DeckDocument, slide: SlideSpec, fontsDir: Path?): LintFindingNow {
        val node = issue.nodeId?.let { DocumentThemeResolver.findNode(slide.nodes, it) }
            ?.let { JsonMergePatch.resolveNodeAtBeat(it, issue.beatIndex) }
        val text = node?.text ?: return LintFindingNow.Solved
        val themeName = issue.themeName ?: DocumentThemeResolver.resolveActiveThemeName(document)
        val measurer = DocumentTextOverflowLint.sharedTextFitTools(document, themeName, fontsDir).measurer
        return if (textFrameOverflow(text, node.frame, measurer) > 0.0) LintFindingNow.Present(issue) else LintFindingNow.Solved
    }

    private data class DrawnPart(val node: NodeSpec, val bounds: Rect, val opacity: Double, val hasEffect: Boolean)

    /** All that is drawn where the element of [issue] is, itself and its containers included, in paint order. */
    private fun drawnAround(document: DeckDocument, slide: SlideSpec, issue: DocumentLintIssue): List<DrawnPart>? {
        val laidOut = layout(document, slide, issue.beatIndex, issue.themeName)
        val entry = laidOut.firstOrNull { it.node.id == issue.nodeId } ?: return null
        val box = entry.drawnBounds()
        return laidOut
            .filter { it === entry || it.node.id in entry.ancestorIds || it.drawnBounds().overlaps(box) }
            .map { DrawnPart(it.withoutContent(), it.drawnBounds(), it.effectiveOpacity, it.hasActiveEffectAtBeat) }
    }

    /** The node without its children, which are listed on their own, and without builds that do not show here. */
    private fun LaidOutNode.withoutContent(): NodeSpec = node.copy(
        stack = node.stack?.copy(children = emptyList()),
        row = node.row?.copy(children = emptyList()),
        column = node.column?.copy(children = emptyList()),
        loupe = node.loupe?.copy(children = emptyList()),
        builds = if (hasActiveEffectAtBeat) node.builds else emptyList(),
    )

    private fun layout(document: DeckDocument, slide: SlideSpec, beat: Int, themeName: String?): List<LaidOutNode> =
        DocumentDeckLintLayout.layoutSlideAtBeat(slide, beat, document, DocumentThemeResolver.resolveThemeSpec(document, themeName))

    companion object {
        /** The basis after a check of all slides of [document]. */
        fun afterDeckCheck(document: DeckDocument): LintFixBasis = LintFixBasis(document.slides.associate { it.id to document })
    }
}

/**
 * This list after a fix of [issue], which was [now] right before it. The issue leaves the list, unless the
 * fix could not help all of its words: then it stays for the other ones, with no fix.
 */
internal fun List<DocumentLintIssue>.afterFix(issue: DocumentLintIssue, now: LintFindingNow): List<DocumentLintIssue> {
    val fixed = (now as? LintFindingNow.Present)?.issue
    val left = fixed?.runsFixedByForeground?.let { fixed.unreadableRuns - it }.orEmpty()
    if (left.isEmpty()) return filterNot { it.id == issue.id }
    return map { if (it.id == issue.id) it.copy(unreadableRuns = left, runsFixedByForeground = emptySet()) else it }
}

/**
 * The step that a fix of [issue] writes to: 0, the element's own values, or the step of the issue.
 *
 * An element that shows for the first time on the step of the issue, and that no change made wrong, was
 * always wrong. A change on that step would let it enter wrong and then move to its place, so the fix
 * corrects the element itself. No earlier step shows it, so none looks different.
 */
internal fun lintFixBeat(issue: DocumentLintIssue, slide: SlideSpec): Int {
    val beat = issue.beatIndex
    val chain = issue.nodeId?.let { DocumentElementArrangeOps.findAncestorChain(slide.nodes, it) }
    if (beat <= 0 || chain == null) return beat
    val causes = if (issue.code == "LOW_CONTRAST") CONTRAST_KEYS else BOX_KEYS
    val wasChanged = chain.last().builds.any { it is Build.Change && it.beat in 1..beat && it.set.keys.any(causes::contains) }
    return if (wasChanged || (0 until beat).any { isShownDuring(chain, it) }) beat else 0
}

/** The values that decide the color of text. */
private val CONTRAST_KEYS = setOf("text")

/** The values that decide where an element is drawn, and whether its text fits. */
private val BOX_KEYS = setOf("frame", "align", "offset", "rotation", "scale", "origin", "text")

/** Whether the last node of [chain], inside the others, shows at some time on [beat], also when it leaves on it. */
private fun isShownDuring(chain: List<NodeSpec>, beat: Int): Boolean {
    val opacity = chain.fold(1.0) { product, node -> product * JsonMergePatch.resolveNodeAtBeat(node, beat).opacity.coerceIn(0.0, 1.0) }
    return opacity > INVISIBLE_ALPHA_THRESHOLD && chain.all { node ->
        JsonMergePatch.isNodePresentAtBeat(node, beat) || node.builds.any { (it is Build.Enter || it is Build.Exit) && it.beat == beat }
    }
}
