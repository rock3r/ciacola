package dev.sebastiano.ciacola.inspector.lint

import androidx.compose.runtime.Immutable
import androidx.compose.ui.geometry.Offset
import dev.sebastiano.ciacola.document.DeckDisplayNames
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.NodeDrawTransform
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.RichTextValueEdits
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.explicitPosition
import dev.sebastiano.ciacola.inspector.document.DocumentThemeResolver
import dev.sebastiano.ciacola.inspector.element.ContainerSpace
import dev.sebastiano.ciacola.inspector.element.DocumentElementArrangeOps
import dev.sebastiano.ciacola.inspector.element.InspectorDisplayNames
import java.nio.file.Path
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** What the Issues panel has checked so far (drives the empty state copy). */
enum class LintAuditScope { None, Slide, Deck }

/** Issues of one slide, shown under a collapsible `Slide N · "Title" · K issues` header. */
@Immutable
data class LintSlideGroup(
    val slideIndex: Int,
    val slideId: String,
    val slideTitle: String,
    val issues: List<DocumentLintIssue>,
    /** The number that the timeline shows for the slide, from 1; `null` for a skipped slide, which has none. */
    val slideNumber: Int? = slideIndex + 1,
) {
    val headerText: String
        get() = buildString {
            append(slideNumber?.let { "Slide $it" } ?: "Skipped slide")
            if (slideTitle.isNotBlank()) append(" · \u201C$slideTitle\u201D")
            append(" · ${issues.size} ${if (issues.size == 1) "issue" else "issues"}")
        }
}

/** Readable slide title: explicit title, else the first text excerpt, else empty. */
fun lintSlideTitle(slide: SlideSpec?): String {
    if (slide == null) return ""
    slide.title?.takeIf { it.isNotBlank() }?.let { return InspectorDisplayNames.excerpt(it, 36) }
    val firstText = DocumentThemeResolver.flattenNodes(slide.nodes).firstOrNull { it.text != null }
    return InspectorDisplayNames.excerpt(firstText?.text?.value?.plainText, 36)
}

/**
 * These issues with the position that their slide has in [document] now. An issue keeps the position
 * from its check, and slides can move after that. An issue of the whole deck keeps its own.
 */
internal fun List<DocumentLintIssue>.atCurrentPositions(document: DeckDocument): List<DocumentLintIssue> {
    val positions = document.slides.withIndex().associate { (index, slide) -> slide.id to index }
    return map { issue ->
        val position = positions[issue.slideId] ?: issue.slideIndex
        if (position == issue.slideIndex) issue else issue.copy(slideIndex = position)
    }
}

/** Groups [issues] by slide in the order of [document], keeping each slide's issues errors-first. */
fun groupLintIssuesBySlide(issues: List<DocumentLintIssue>, document: DeckDocument?): List<LintSlideGroup> {
    val playing = document?.slides.orEmpty().filterNot { it.skipped }.withIndex().associate { (index, slide) -> slide.id to index + 1 }
    return (if (document == null) issues else issues.atCurrentPositions(document))
        .groupBy { it.slideIndex to it.slideId }
        .entries
        .sortedBy { it.key.first }
        .map { (key, list) ->
            val slide = document?.slides?.firstOrNull { it.id == key.second }
            LintSlideGroup(
                slideIndex = key.first,
                slideId = key.second,
                slideTitle = lintSlideTitle(slide),
                issues = list.sortedWith(compareBy({ it.severity.ordinal }, { it.beatIndex }, { it.id })),
                slideNumber = if (slide == null) key.first + 1 else playing[slide.id],
            )
        }
}

/**
 * One row of the Issues list. The sentence, the fix and the hidden state are worked out once per
 * change of the issues or the document, not each time the row recomposes (#235).
 */
@Immutable
data class LintIssueRowModel(
    val issue: DocumentLintIssue,
    val sentence: String,
    val fixDescription: String?,
    val hidden: Boolean,
    val fixes: List<LintFixOption> = emptyList(),
)

/** One slide group of the Issues list with its ready-made rows. */
@Immutable
data class LintGroupModel(
    val group: LintSlideGroup,
    val rows: List<LintIssueRowModel>,
)

/** Groups [issues] by slide like [groupLintIssuesBySlide] and builds each row's [LintIssueRowModel]. */
fun lintGroupModels(
    issues: List<DocumentLintIssue>,
    document: DeckDocument?,
    isHidden: (DocumentLintIssue) -> Boolean = { false },
): List<LintGroupModel> = lintGroupModels(issues, document, LintFixBasis(), isHidden)

/** The same with the [basis] of the last checks, so that a row offers no fix that only works after a new check. */
internal fun lintGroupModels(
    issues: List<DocumentLintIssue>,
    document: DeckDocument?,
    basis: LintFixBasis,
    isHidden: (DocumentLintIssue) -> Boolean,
): List<LintGroupModel> =
    groupLintIssuesBySlide(issues, document).map { group ->
        val sameSteps = if (document == null) Int.MAX_VALUE else basis.sameSteps(document, group.slideId)
        LintGroupModel(
            group = group,
            rows = group.issues.map { issue ->
                val fixes = lintFixOptions(issue).filter {
                    issue.beatIndex < sameSteps && !basis.isRefused(issue, it.id) && fixChangesDocument(it, issue, document)
                }
                LintIssueRowModel(
                    issue = issue,
                    sentence = plainLintSentence(issue, document),
                    fixDescription = lintFixDescription(fixes),
                    hidden = isHidden(issue),
                    fixes = fixes,
                )
            },
        )
    }

/** `52 errors · 270 warnings` (never `52E · 270W`). */
fun humanLintSummary(errorCount: Int, warningCount: Int): String =
    "$errorCount ${if (errorCount == 1) "error" else "errors"} · $warningCount ${if (warningCount == 1) "warning" else "warnings"}"

private fun quoted(name: String) = "\u201C$name\u201D"

/** Plain display name for a lint issue's node (text excerpt / readable type), else the humanized ID. */
fun lintNodeName(document: DeckDocument?, slideId: String, nodeId: String?): String {
    if (nodeId == null) return "This element"
    val slide = document?.drawnSlide(slideId)
    val node = slide?.let { DocumentThemeResolver.findNode(it.nodes, nodeId) }
    return node?.let { InspectorDisplayNames.nodeDisplayName(it) }
        ?: InspectorDisplayNames.humanizeIdentifier(nodeId.substringAfterLast(':'))
}

private val RATIO_IN_TITLE = Regex("""\(([0-9]+(?:\.[0-9]+)?):1\)""")
private val REQUIRED_RATIO = Regex("""WCAG ([0-9]+(?:\.[0-9]+)?):1""")
private val QUOTED_IDS = Regex("""'([^']+)'""")
private val OVERLAP_PERCENT = Regex("""overlap by ([0-9]+)%""")
private val HIDDEN_BUILD = Regex("""The (\w+) build of .* its container '(.+)' is not on the slide""")
private val CONNECTOR_END = Regex("""Connector '.*' (starts|ends) at '(.+)', which is no longer on the slide""")
private val LOUPE_TARGET = Regex("""Loupe '.*' magnifies '(.+)', which is not on the slide""")
private val FONT_SP = Regex("""\(([0-9]+(?:\.[0-9]+)?)sp\) is below ([0-9]+)sp""")

private fun trimRatio(raw: String): String = raw.toDoubleOrNull()?.let {
    val one = Math.round(it * 10) / 10.0
    if (one == Math.floor(one)) one.toInt().toString() else one.toString()
} ?: raw

/**
 * One plain-English sentence per issue (no duplicated title + detail, no raw codes), e.g.
 * `“compute” is hard to read: contrast 2.6:1, needs 3:1.`
 */
fun plainLintSentence(issue: DocumentLintIssue, document: DeckDocument? = null): String {
    val name = quoted(lintNodeName(document, issue.slideId, issue.nodeId))
    return when (issue.code) {
        "LOW_CONTRAST" -> {
            val ratio = RATIO_IN_TITLE.find(issue.title)?.groupValues?.get(1)?.let(::trimRatio)
            val needed = REQUIRED_RATIO.find(issue.detail)?.groupValues?.get(1)?.let(::trimRatio)
            if (ratio != null && needed != null) "$name is hard to read: contrast $ratio:1, needs $needed:1."
            else "$name is hard to read against its background."
        }
        "CONTRAST_UNKNOWN" -> "Couldn\u2019t measure the contrast of $name."
        "STAGE_OUT_OF_BOUNDS" -> "$name extends past the edge of the slide."
        "SAFE_AREA_BLEED" -> "$name sits inside the safe margin near the slide edge."
        "TEXT_OVERLAP" -> {
            val ids = QUOTED_IDS.findAll(issue.detail).map { it.groupValues[1] }.toList()
            val pct = OVERLAP_PERCENT.find(issue.detail)?.groupValues?.get(1)
            if (ids.size >= 2) {
                val a = quoted(lintNodeName(document, issue.slideId, ids[0]))
                val b = quoted(lintNodeName(document, issue.slideId, ids[1]))
                "$a and $b overlap" + (pct?.let { " by $it%." } ?: ".")
            } else {
                "Two text elements overlap."
            }
        }
        "TINY_STAGE_TEXT" -> {
            val m = FONT_SP.find(issue.detail)
            val subject = if (issue.detail.startsWith(TINY_PART_PREFIX)) "Part of $name" else name
            val scaled = if (issue.detail.removeSuffix(".").endsWith(TINY_SCALED_SUFFIX)) TINY_SCALED_SUFFIX else ""
            if (m != null) "$subject is too small to read from the room (${m.groupValues[1]}sp$scaled, needs ${m.groupValues[2]}sp)."
            else "$subject is too small to read from the room."
        }
        "CODE_NATURAL_SIZE_EXCEEDS_BOX" -> "The code in $name doesn\u2019t fit inside its box."
        DocumentTextOverflowLint.CODE -> "The text in $name doesn\u2019t fit inside its frame."
        "BUILD_CONTAINER_NOT_ON_SLIDE" -> {
            val (kind, containerId) = HIDDEN_BUILD.find(issue.detail)?.destructured ?: return "An animation of $name doesn\u2019t show."
            val container = quoted(lintNodeName(document, issue.slideId, containerId))
            "The ${kind.replaceFirstChar { it.uppercaseChar() }} animation of $name on ${DeckDisplayNames.beatDisplayName(issue.beatIndex)} " +
                "doesn\u2019t show: $container, which contains it, isn\u2019t on the slide then."
        }
        "CONNECTOR_END_LEFT" -> {
            val (verb, targetId) = CONNECTOR_END.find(issue.detail)?.destructured ?: return "$name points at an element that left the slide."
            "$name $verb at ${quoted(lintNodeName(document, issue.slideId, targetId))}, " +
                "which is no longer on the slide on ${DeckDisplayNames.beatDisplayName(issue.beatIndex)}."
        }
        "LOUPE_TARGET_NOT_ON_SLIDE" -> {
            val (targetId) = LOUPE_TARGET.find(issue.detail)?.destructured ?: return "$name magnifies an element that isn\u2019t on the slide."
            "$name magnifies ${quoted(lintNodeName(document, issue.slideId, targetId))}, " +
                "which isn\u2019t on the slide on ${DeckDisplayNames.beatDisplayName(issue.beatIndex)}."
        }
        "TODO_VIDEO" -> "$name is still a video placeholder; replace it with a live specimen."
        else -> {
            val isDirectInsight = issue.source == DocumentLintSource.StructuralInsight ||
                issue.source == DocumentLintSource.CopyInsight ||
                issue.source == DocumentLintSource.VisualInsight ||
                issue.source == DocumentLintSource.PlaybackPerformance
            val body = if (isDirectInsight) {
                issue.detail.trim()
            } else {
                issue.detail.substringAfter(": ", issue.detail).trim()
            }
            namesForQuotedNodeIds(body, document, issue.slideId)
                .replaceFirstChar { it.uppercaseChar() }
                .let { if (it.endsWith('.')) it else "$it." }
        }
    }
}

/**
 * Replaces each quoted node id in a lint [detail] (`'hero-title'`, `'s1/hero-title'`) with the
 * element's display name in curly quotes, so the Issues panel never shows a raw id (#180). Quoted
 * text that names no element on the slide stays as it is.
 */
internal fun namesForQuotedNodeIds(detail: String, document: DeckDocument?, slideId: String): String {
    val slide = document?.drawnSlide(slideId) ?: return detail
    return QUOTED_IDS.replace(detail) { match ->
        val node = DocumentThemeResolver.findNode(slide.nodes, match.groupValues[1].substringAfterLast('/'))
        if (node != null) quoted(InspectorDisplayNames.nodeDisplayName(node)) else match.value
    }
}

/**
 * One automatic fix the Issues panel offers for an issue. [label] names it in the `Fix` menu when an
 * issue has more than one fix, and [description] says what it does.
 */
@Immutable
data class LintFixOption(val id: String, val label: String, val description: String)

/** The id of the one fix an issue code offers by itself (see [lintFixDescription]). */
internal const val DEFAULT_LINT_FIX: String = "fix"

/** The automatic fixes for [issue], best first, or none. */
fun lintFixOptions(issue: DocumentLintIssue): List<LintFixOption> {
    if (issue.nodeId == null) return emptyList()
    if (issue.code == DocumentTextOverflowLint.CODE) {
        return issue.fixes.mapNotNull { id ->
            when (id) {
                TextOverflowFixes.FIT_FRAME ->
                    LintFixOption(id, "Fit frame to text", "Make it a text box, so the frame grows with its text")
                TextOverflowFixes.SHRINK_TEXT ->
                    LintFixOption(id, "Reduce font size to fit", "Set the font size once to the largest size that fits the frame")
                else -> null
            }
        }
    }
    return lintStandardFixDescription(issue)?.let { listOf(LintFixOption(DEFAULT_LINT_FIX, "Fix", it)) }.orEmpty()
}

/** Short tooltip describing what `Fix` will do, or `null` when the issue has no automatic fix. */
fun lintFixDescription(issue: DocumentLintIssue): String? = lintFixDescription(lintFixOptions(issue))

private fun lintFixDescription(options: List<LintFixOption>): String? = when (options.size) {
    0 -> null
    1 -> options.single().description
    else -> "Choose how to fix it"
}

/**
 * Whether [option] has something to change for [issue], so its button does not do nothing. The text
 * overflow fixes are checked when the issue is found, and measuring the text again here is slow.
 */
private fun fixChangesDocument(option: LintFixOption, issue: DocumentLintIssue, document: DeckDocument?): Boolean =
    document == null || option.id != DEFAULT_LINT_FIX || lintFixPatch(issue, document) != null

private fun lintStandardFixDescription(issue: DocumentLintIssue): String? = when (issue.code) {
    "STAGE_OUT_OF_BOUNDS" -> "Move it back inside the slide"
    "SAFE_AREA_BLEED" -> "Move it inside the safe margin"
    "LOW_CONTRAST" -> "Use the theme\u2019s foreground text color"
    else -> null
}

/**
 * The undo label for applying fix [fixId] to [issue]. A text overflow fix names the element by its
 * display name; the other fixes keep `Fix issue`.
 */
internal fun lintFixUndoLabel(issue: DocumentLintIssue, fixId: String, document: DeckDocument?): String {
    val name = quoted(lintNodeName(document, issue.slideId, issue.nodeId))
    return when (fixId) {
        TextOverflowFixes.FIT_FRAME -> "Fit $name frame to text"
        TextOverflowFixes.SHRINK_TEXT -> "Reduce $name font size to fit"
        else -> "Fix issue"
    }
}

/**
 * Computes the beat-aware merge patch that fixes [issue], or `null` when there is no automatic fix
 * (or the node is not found). Pure; applied by [DocumentDeckLintController.fixIssue] on the step that
 * [lintFixPlan] gives. It trusts the measurements in [issue]: see [LintFixBasis.upToDate] for new ones.
 */
internal fun lintFixPatch(
    issue: DocumentLintIssue,
    document: DeckDocument,
    fixId: String = DEFAULT_LINT_FIX,
    fontsDir: Path? = null,
): JsonObject? {
    val nodeId = issue.nodeId ?: return null
    val slide = document.slides.firstOrNull { it.id == issue.slideId } ?: return null
    // A return slide stores no elements: the element is on its hub, where a fix would change other slides.
    if (slide.reprise != null) return null
    val base = DocumentThemeResolver.findNode(slide.nodes, nodeId) ?: return null
    val node = JsonMergePatch.resolveNodeAtBeat(base, issue.beatIndex)
    if (issue.code == DocumentTextOverflowLint.CODE) {
        if (fixId !in issue.fixes) return null
        val themeName = issue.themeName ?: DocumentThemeResolver.resolveActiveThemeName(document)
        val tools = DocumentTextOverflowLint.sharedTextFitTools(document, themeName, fontsDir)
        return TextOverflowFixes.patch(fixId, node, tools.measurer, tools.fitter)
    }
    if (fixId != DEFAULT_LINT_FIX) return null
    return when (issue.code) {
        "STAGE_OUT_OF_BOUNDS", "SAFE_AREA_BLEED" -> moveInsidePatch(issue, document, slide, node)
        "LOW_CONTRAST" -> contrastPatch(issue, node, slide, document)
        else -> null
    }
}

/**
 * Moves [node] the shortest way that puts its drawn box inside the safe margin. For an element outside the
 * slide, a direction in which it does not fit between the margins only gets it inside the slide.
 * `null` when no move of its frame does that: its row or column places it, a container is scaled to 0,
 * its box is larger than the space, or its position in its container is not known.
 */
private fun moveInsidePatch(issue: DocumentLintIssue, document: DeckDocument, slide: SlideSpec, node: NodeSpec): JsonObject? {
    if (DocumentElementArrangeOps.isFlowChild(slide, node.id)) return null
    val f = node.frame ?: return null
    val position = f.explicitPosition
    val parentOrigin = DocumentElementArrangeOps.parentContentStageOrigin(slide, issue.beatIndex, node.id)
    val measured = issue.stageBounds.width > 0f || issue.stageBounds.height > 0f
    // The measured box is the drawn one: a scaled or turned node has another size than its frame.
    val w = f.w?.takeUnless { measured } ?: issue.stageBounds.width.toDouble()
    val h = f.h?.takeUnless { measured } ?: issue.stageBounds.height.toDouble()
    val stageX = if (measured || position == null) issue.stageBounds.left.toDouble() else parentOrigin.x + position.x
    val stageY = if (measured || position == null) issue.stageBounds.top.toDouble() else parentOrigin.y + position.y

    val stageW = document.stage.width.toDouble()
    val stageH = document.stage.height.toDouble()
    val marginOnly = issue.code == "SAFE_AREA_BLEED"
    val hasMargin = marginOnly || isCheckedForSafeMargin(node, w, h, stageW, stageH)
    fun move(start: Double, size: Double, stage: Double): Double? {
        val intoMargin = if (hasMargin) moveInside(start, size, stage, SAFE_AREA_MARGIN_PX.toDouble()) else null
        return intoMargin ?: if (marginOnly) null else moveInside(start, size, stage, limit = 0.0)
    }
    val dx = move(stageX, w, stageW) ?: return null
    val dy = move(stageY, h, stageH) ?: return null
    // The frame moves in the space of its containers, which can be scaled and turned.
    val space = ContainerSpace.of(slide, issue.beatIndex, node.id)
    val drawn = Offset(dx.toFloat(), dy.toFloat())
    val move = space.toFrame(drawn)
    if (move == Offset.Zero && drawn != Offset.Zero) return null
    // A node placed by its `align` has only its drawn box, which is its position when nothing transforms it.
    if (position == null && !drawnWhereLaidOut(slide, issue.beatIndex, node)) return null
    val localX = position?.x ?: (stageX - parentOrigin.x)
    val localY = position?.y ?: (stageY - parentOrigin.y)
    return buildJsonObject {
        put("frame", buildJsonObject {
            put("x", space.snap(localX + move.x))
            put("y", space.snap(localY + move.y))
        })
    }
}

/** Whether the check warns when this element, drawn [w] by [h], is in the safe margin: a full-bleed one belongs there. */
private fun isCheckedForSafeMargin(node: NodeSpec, w: Double, h: Double, stageW: Double, stageH: Double): Boolean =
    (node.text != null || node.code != null) && !(w >= stageW * 0.96 && h >= stageH * 0.96)

/**
 * How far a box of [size] at [start] moves to lie at least [limit] inside a side of [stage] units, or
 * `null` when it is too large for that. With a [limit] the box goes one unit further in, if it can.
 */
private fun moveInside(start: Double, size: Double, stage: Double, limit: Double): Double? {
    val free = stage - 2 * limit - size
    if (free < 0.0) return null
    val inset = limit + if (limit > 0.0) minOf(1.0, free / 2) else 0.0
    return start.coerceIn(inset, maxOf(inset, stage - inset - size)) - start
}

/** Whether [node] and its containers draw without a transform, in containers whose position the document gives. */
private fun drawnWhereLaidOut(slide: SlideSpec, beat: Int, node: NodeSpec): Boolean {
    if (NodeDrawTransform.hasTransform(node)) return false
    val containers = DocumentElementArrangeOps.findAncestorChain(slide.nodes, node.id).orEmpty().dropLast(1)
    return containers.all { raw ->
        val container = JsonMergePatch.resolveNodeAtBeat(raw, beat)
        !NodeDrawTransform.hasTransform(container) &&
            !DocumentElementArrangeOps.isFlowChild(slide, container.id) &&
            (container.frame.explicitPosition != null || container.align == null)
    }
}

/**
 * Gives the words of [node] that are hard to read the foreground colour, and leaves the other words as
 * they are. It changes only words that the check found readable in that colour. `null` when there are none,
 * or when they already draw in it.
 */
private fun contrastPatch(issue: DocumentLintIssue, node: NodeSpec, slide: SlideSpec, document: DeckDocument): JsonObject? {
    val text = node.text ?: return null
    val runs = (text.value as? RichTextValue.Runs)?.runs
    if (runs == null) {
        if (issue.runsFixedByForeground?.isEmpty() == true || drawsInForeground(node, slide, document, issue.themeName)) return null
        return buildJsonObject { put("text", buildJsonObject { put("color", JsonPrimitive("foreground")) }) }
    }
    val theme = DocumentThemeResolver.resolveThemeSpec(document, issue.themeName)
    val ink = DocumentThemeResolver.resolveDefaultInkColor(slide, document, theme)
    val foreground = DocumentDeckLintLayout.themeForeground(slide, document, theme)
    val unreadable = DocumentDeckLintLayout.drawnTextColors(text, ink, slide, document, theme)
        .filter { it.foreground != foreground }
        .flatMapTo(HashSet()) { it.runs }
    if (issue.unreadableRuns.isNotEmpty()) unreadable.retainAll(issue.unreadableRuns)
    issue.runsFixedByForeground?.let { unreadable.retainAll(it) }
    if (unreadable.isEmpty()) return null
    val fixed = runs.mapIndexed { index, run -> if (index in unreadable) run.copy(color = "foreground") else run }
    return buildJsonObject {
        put("text", buildJsonObject { put("value", RichTextValueEdits.encodeJson(RichTextValue.Runs(fixed))) })
    }
}

/** Whether text [node] already draws in the foreground colour of the theme that its finding is about. */
private fun drawsInForeground(node: NodeSpec, slide: SlideSpec, document: DeckDocument, themeName: String?): Boolean {
    val text = node.text ?: return false
    val theme = DocumentThemeResolver.resolveThemeSpec(document, themeName)
    val palette = slide.palette?.let { document.palettes[it] }
    fun colorOf(raw: String?) = DocumentThemeResolver.resolveColor(raw, palette, theme)
        ?: DocumentThemeResolver.resolveDefaultInkColor(slide, document, theme)
    val current = text.color ?: DocumentThemeResolver.resolveTextStyle(text.style, theme).color
    return colorOf(current) == colorOf("foreground")
}

/**
 * Canonical content fingerprint for a [DocumentLintSource.CopyInsight] issue on [document], or
 * `null` when the targeted slide/beat/node/notes no longer resolves to visible evaluable copy.
 * Used to retain unchanged CopyInsight findings across structural re-lints while automatically
 * invalidating findings whose underlying slide copy or speaker notes changed or were removed.
 */
internal fun copyInsightContentFingerprint(
    document: DeckDocument,
    issue: DocumentLintIssue,
): String? {
    val slide = document.slides.firstOrNull { it.id == issue.slideId } ?: return null
    if (slide.skipped) return null
    val beatCount = slide.beats.size.coerceAtLeast(1)
    if (issue.beatIndex !in 0 until beatCount) return null
    val themeName = DocumentThemeResolver.resolveActiveThemeName(document)
    val themeSpec = DocumentThemeResolver.resolveThemeSpec(document, themeName)
    val laidOut = DocumentDeckLintLayout.layoutSlideAtBeat(
        slide = slide,
        beat = issue.beatIndex,
        document = document,
        themeSpec = themeSpec,
    )
    val visibleTextEntries = laidOut.filter { entry ->
        val text = entry.node.text ?: return@filter false
        text.value.plainText.isNotBlank() &&
            DocumentDeckLintLayout.hasVisibleTextColor(text, slide, document, themeSpec)
    }
    val nodeId = issue.nodeId
    if (nodeId != null) {
        val entry = visibleTextEntries.firstOrNull { it.node.id == nodeId } ?: return null
        val text = entry.node.text?.value?.plainText?.trim().orEmpty()
        if (text.isEmpty()) return null
        return "node:$nodeId:${text}\u0000bounds:${entry.bounds.left},${entry.bounds.top},${entry.bounds.right},${entry.bounds.bottom}"
    }
    val beatNotes = slide.beats.getOrNull(issue.beatIndex)?.notes?.trim().orEmpty()
    val beatSlideText = visibleTextEntries
        .mapNotNull { it.node.text?.value?.plainText?.trim()?.takeIf(String::isNotEmpty) }
        .joinToString("\n")
    if (beatNotes.isEmpty() || beatSlideText.isEmpty()) return null
    return "notes:$beatNotes\u0000slide:$beatSlideText"
}
