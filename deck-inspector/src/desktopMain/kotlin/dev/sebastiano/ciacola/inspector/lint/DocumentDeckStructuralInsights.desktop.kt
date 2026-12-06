package dev.sebastiano.ciacola.inspector.lint

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.NodeKind
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SegmentPlanner
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.SurfaceSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TrackKind
import dev.sebastiano.ciacola.inspector.design.humanizeTokenKey
import dev.sebastiano.ciacola.inspector.design.parseHexColorOrNull
import dev.sebastiano.ciacola.inspector.design.toHexString
import dev.sebastiano.ciacola.inspector.document.DocumentThemeResolver
import dev.sebastiano.ciacola.inspector.insights.InsightsIgnoreStore
import java.nio.file.Files
import java.nio.file.Path
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * Stable identifier constants for Tier 1 deterministic structural Insight rules.
 */
object StructuralInsightRules {
    const val TEMPLATE_REPETITION = "TEMPLATE_REPETITION"
    const val CARDITIS = "CARDITIS"
    const val DECORATIVE_EYEBROW = "DECORATIVE_EYEBROW"
    const val WEAK_TYPOGRAPHIC_HIERARCHY = "WEAK_TYPOGRAPHIC_HIERARCHY"
    const val STAGE_DENSITY = "STAGE_DENSITY"
    const val MARGIN_JITTER = "MARGIN_JITTER"
    const val THEME_TOKEN_BYPASS = "THEME_TOKEN_BYPASS"
    const val EMOJI_AS_ICON = "EMOJI_AS_ICON"
    const val ANIMATION_SPAM = "ANIMATION_SPAM"
}

/**
 * Deterministic Tier 1 structural Insights evaluated directly against [DeckDocument] without
 * model inference.
 */
internal object DocumentDeckStructuralInsights {

    const val RULE_TEMPLATE_REPETITION = StructuralInsightRules.TEMPLATE_REPETITION
    const val RULE_CARDITIS = StructuralInsightRules.CARDITIS
    const val RULE_DECORATIVE_EYEBROW = StructuralInsightRules.DECORATIVE_EYEBROW
    const val RULE_WEAK_TYPOGRAPHIC_HIERARCHY = StructuralInsightRules.WEAK_TYPOGRAPHIC_HIERARCHY
    const val RULE_STAGE_DENSITY = StructuralInsightRules.STAGE_DENSITY
    const val RULE_MARGIN_JITTER = StructuralInsightRules.MARGIN_JITTER
    const val RULE_THEME_TOKEN_BYPASS = StructuralInsightRules.THEME_TOKEN_BYPASS
    const val RULE_EMOJI_AS_ICON = StructuralInsightRules.EMOJI_AS_ICON
    const val RULE_ANIMATION_SPAM = StructuralInsightRules.ANIMATION_SPAM

    /**
     * Resolves an [InsightsIgnoreStore] when callers did not supply one explicitly, preferring the
     * deck-adjacent sidecar file and falling back to a bundled classpath sidecar for [deckId].
     */
    fun resolveDefaultIgnoreStore(
        deckId: String,
        deckDir: Path? = null,
        assetsDir: Path? = null,
    ): InsightsIgnoreStore? {
        val cleanId = deckId.trim()
        if (cleanId.isEmpty()) return null
        val candidateDirs = listOfNotNull(
            deckDir?.toAbsolutePath()?.normalize(),
            assetsDir?.toAbsolutePath()?.normalize()?.parent,
        ).distinct()
        for (dir in candidateDirs) {
            val sidecar = InsightsIgnoreStore.sidecarPathForDeckId(dir, cleanId)
            if (Files.isRegularFile(sidecar)) {
                return InsightsIgnoreStore(sidecarFile = sidecar)
            }
        }
        val classpathDeck = "decks/$cleanId.deck.json"
        val classpathSidecar = InsightsIgnoreStore.sidecarResourcePathForDeckResource(classpathDeck)
        val hasResource = DocumentDeckStructuralInsights::class.java.classLoader.getResource(classpathSidecar) != null
        return if (hasResource) InsightsIgnoreStore.forClasspathDeck(classpathDeck) else null
    }

    /**
     * Filters [issues] through [ignoreStore] for [DocumentLintSource.StructuralInsight] entries
     * while passing non-Insight lint diagnostics through untouched.
     */
    fun applyIgnores(
        issues: List<DocumentLintIssue>,
        ignoreStore: InsightsIgnoreStore?,
    ): List<DocumentLintIssue> {
        if (ignoreStore == null || issues.none { it.source == DocumentLintSource.StructuralInsight }) {
            return issues
        }
        val unignoredInsights = ignoreStore.filterUnignored(
            items = issues.filter { it.source == DocumentLintSource.StructuralInsight },
            ruleOf = { it.code },
            slideIdOf = { it.slideId },
            nodeIdOf = { it.nodeId },
        )
        val keptInsightIds = unignoredInsights.mapTo(HashSet(unignoredInsights.size)) { it.id }
        return issues.filter { it.source != DocumentLintSource.StructuralInsight || it.id in keptInsightIds }
    }

    data class DeckWideSlideSummary(
        val slideIndex: Int,
        val structuralSignature: String?,
        val firstForegroundNodeId: String?,
        val firstForegroundBounds: Rect?,
        val leftMarginAnchorNodeId: String?,
        val leftMarginAnchorBounds: Rect?,
    )

    internal data class DeckBackgroundColorStats(
        val anyTokenSolidBackground: Boolean,
        val rawHexSolidBackgroundCount: Int,
    ) {
        val cacheTag: String
            get() = "bg:$anyTokenSolidBackground:${rawHexSolidBackgroundCount.coerceAtMost(2)}"
    }

    internal fun deckBackgroundColorStats(document: DeckDocument): DeckBackgroundColorStats {
        var anyTokenSolid = false
        var rawHexSolidCount = 0
        for (s in document.slides) {
            val bg = (s.background as? Fill.Solid)?.color?.trim() ?: continue
            if (bg.startsWith("#")) rawHexSolidCount++ else anyTokenSolid = true
        }
        return DeckBackgroundColorStats(
            anyTokenSolidBackground = anyTokenSolid,
            rawHexSolidBackgroundCount = rawHexSolidCount,
        )
    }

    private fun hasNamedColorTokenInTextOrShape(target: SlideSpec): Boolean {
        fun scanNodes(nodes: List<NodeSpec>): Boolean {
            for (n in nodes) {
                val tc = n.text?.color?.trim()
                if (tc != null && !tc.startsWith("#")) return true
                val shFill = (n.shape?.fill as? Fill.Solid)?.color?.trim()
                if (shFill != null && !shFill.startsWith("#")) return true
                val shStroke = n.shape?.stroke?.color?.trim()
                if (shStroke != null && !shStroke.startsWith("#")) return true
                val surfs = listOfNotNull(n.text?.surface, n.stack?.surface, n.row?.surface, n.column?.surface)
                for (s in surfs) {
                    val sf = (s.fill as? Fill.Solid)?.color?.trim()
                    if (sf != null && !sf.startsWith("#")) return true
                    val ss = s.stroke?.color?.trim()
                    if (ss != null && !ss.startsWith("#")) return true
                }
                if (n.children.isNotEmpty() && scanNodes(n.children)) return true
            }
            return false
        }
        val bg = (target.background as? Fill.Solid)?.color?.trim()
        if (bg != null && !bg.startsWith("#")) return true
        return scanNodes(target.nodes)
    }

    /**
     * Evaluates all per-slide Tier 1 structural Insights for [slide] under [themeName], reusing
     * [precomputedRestingLaidOut] when supplied by [DocumentDeckLintEngine] to avoid redundant layout passes.
     */
    suspend fun evaluatePerSlide(
        document: DeckDocument,
        slide: SlideSpec,
        slideIndex: Int,
        themeName: String,
        precomputedRestingLaidOut: List<LaidOutNode>? = null,
    ): List<DocumentLintIssue> {
        if (slide.skipped) return emptyList()
        currentCoroutineContext().ensureActive()
        val themeSpec = DocumentThemeResolver.resolveThemeSpec(document, themeName)
        val restingBeat = (slide.beats.size - 1).coerceAtLeast(0)
        val laidOut = precomputedRestingLaidOut
            ?: DocumentDeckLintLayout.layoutSlideAtBeat(slide, restingBeat, document, themeSpec)
        val stageW = document.stage.width.toFloat().coerceAtLeast(1f)
        val stageH = document.stage.height.toFloat().coerceAtLeast(1f)
        val stageRect = Rect(0f, 0f, stageW, stageH)
        val issues = mutableListOf<DocumentLintIssue>()

        evaluateCarditis(slide, slideIndex, laidOut, restingBeat, stageRect, issues)
        evaluateDecorativeEyebrow(slide, slideIndex, themeSpec, laidOut, restingBeat, issues)
        evaluateHierarchyAndDensity(slide, slideIndex, themeSpec, laidOut, restingBeat, stageRect, issues)
        evaluateThemeTokenBypass(document, slide, slideIndex, themeName, themeSpec, laidOut, restingBeat, stageRect, issues)
        evaluateEmojiAsIcon(slide, slideIndex, themeSpec, laidOut, restingBeat, issues)
        evaluateAnimationSpam(document, slide, slideIndex, themeName, laidOut, restingBeat, stageRect, issues)

        return issues
    }

    /**
     * Evaluates only [RULE_THEME_TOKEN_BYPASS] for [slide] against [themeName]'s declared theme
     * tokens so visual theme deduplication never drops token-bypass diagnostics when two themes
     * render identically while declaring different unused color tokens.
     */
    fun evaluateThemeTokenBypassForSlide(
        document: DeckDocument,
        slide: SlideSpec,
        slideIndex: Int,
        themeName: String,
    ): List<DocumentLintIssue> {
        if (slide.skipped || slide.palette != null) return emptyList()
        val themeSpec = DocumentThemeResolver.resolveThemeSpec(document, themeName)
        if (themeSpec.colors.isEmpty()) return emptyList()
        val restingBeat = (slide.beats.size - 1).coerceAtLeast(0)
        val laidOut = DocumentDeckLintLayout.layoutSlideAtBeat(slide, restingBeat, document, themeSpec)
        val stageW = document.stage.width.toFloat().coerceAtLeast(1f)
        val stageH = document.stage.height.toFloat().coerceAtLeast(1f)
        val issues = mutableListOf<DocumentLintIssue>()
        evaluateThemeTokenBypass(
            document = document,
            slide = slide,
            slideIndex = slideIndex,
            themeName = themeName,
            themeSpec = themeSpec,
            laidOut = laidOut,
            beat = restingBeat,
            stageRect = Rect(0f, 0f, stageW, stageH),
            out = issues,
        )
        return issues
    }

    /**
     * Builds a tiny [DeckWideSlideSummary] from [laidOut] (the slide's resting beat layout) for
     * cross-slide structural checks without retaining full layout node trees across the deck.
     */
    fun summarizeForDeckWide(
        slideIndex: Int,
        laidOut: List<LaidOutNode>,
        themeSpec: DeckThemeSpec,
        stageWidth: Float,
        stageHeight: Float,
    ): DeckWideSlideSummary {
        val stageRect = Rect(0f, 0f, stageWidth.coerceAtLeast(1f), stageHeight.coerceAtLeast(1f))
        val firstFg = laidOut.firstOrNull { !isFullBleedOrBackdrop(it, stageRect) }
        val leftAnchor = laidOut.asSequence()
            .filter { entry ->
                val text = entry.node.text ?: return@filter false
                text.value.plainText.isNotBlank() &&
                    !isFullBleedOrBackdrop(entry, stageRect) &&
                    startsAtLeftEdge(text, themeSpec) &&
                    entry.bounds.width > 80f
            }
            .map { entry -> entry to textContentBoundsOnStage(entry) }
            .filter { (_, content) ->
                content.left in 16f..(stageRect.width * 0.25f) && content.top in 16f..(stageRect.height * 0.35f)
            }
            .minWithOrNull(compareBy<Pair<LaidOutNode, Rect>> { it.second.top }.thenBy { it.second.left })
        return DeckWideSlideSummary(
            slideIndex = slideIndex,
            structuralSignature = structuralSignature(laidOut, stageRect),
            firstForegroundNodeId = firstFg?.node?.id,
            firstForegroundBounds = firstFg?.bounds,
            leftMarginAnchorNodeId = leftAnchor?.first?.node?.id,
            leftMarginAnchorBounds = leftAnchor?.second,
        )
    }

    private fun startsAtLeftEdge(text: TextPayload, themeSpec: DeckThemeSpec): Boolean {
        val align = text.align ?: DocumentThemeResolver.resolveTypographyRole(text.style, themeSpec).align
        return align.lowercase() !in setOf("center", "end", "right")
    }

    /** The text's box after its left padding, with the node's own scale applied around its origin. */
    private fun textContentBoundsOnStage(entry: LaidOutNode): Rect {
        val bounds = entry.bounds
        val node = entry.node
        val scaleX = (node.scale?.scaleX ?: 1.0).toFloat()
        val scaleY = (node.scale?.scaleY ?: 1.0).toFloat()
        val pivotX = bounds.left + bounds.width * (node.origin?.x ?: 0.5).toFloat()
        val pivotY = bounds.top + bounds.height * (node.origin?.y ?: 0.5).toFloat()
        val contentLeft = bounds.left + (node.text?.surface?.padding?.left ?: 0.0).toFloat()
        return Rect(
            left = pivotX + (contentLeft - pivotX) * scaleX,
            top = pivotY + (bounds.top - pivotY) * scaleY,
            right = pivotX + (bounds.right - pivotX) * scaleX,
            bottom = pivotY + (bounds.bottom - pivotY) * scaleY,
        )
    }

    /**
     * Evaluates deck-wide Tier 1 structural Insights from precomputed [summaries].
     */
    fun evaluateDeckWideFromSummaries(
        document: DeckDocument,
        summaries: List<DeckWideSlideSummary>,
        targetSlideIndices: Set<Int>? = null,
    ): List<DocumentLintIssue> {
        if (summaries.size < 3) return emptyList()
        val ordered = summaries.sortedBy { it.slideIndex }
        val stageRect = Rect(
            0f,
            0f,
            document.stage.width.toFloat().coerceAtLeast(1f),
            document.stage.height.toFloat().coerceAtLeast(1f),
        )
        val issues = mutableListOf<DocumentLintIssue>()
        evaluateTemplateRepetition(document, ordered, targetSlideIndices, stageRect, issues)
        evaluateMarginJitter(document, ordered, targetSlideIndices, issues)
        return issues
    }

    private const val DECK_WIDE_NEIGHBORHOOD_RADIUS = 10

    /**
     * Returns the ordered active-slide indices in the bounded neighborhood window around
     * [targetSlideIndex] examined by [evaluateDeckWideNeighborhood].
     */
    fun deckWideNeighborhoodSlideIndices(
        document: DeckDocument,
        targetSlideIndex: Int,
        radius: Int = DECK_WIDE_NEIGHBORHOOD_RADIUS,
    ): List<Int> {
        val activeIndices = document.slides.indices.filter { !document.slides[it].skipped }
        val pos = activeIndices.indexOf(targetSlideIndex)
        if (pos < 0 || activeIndices.size < 3) return emptyList()
        val windowStart = (pos - radius).coerceAtLeast(0)
        val windowEnd = (pos + radius).coerceAtMost(activeIndices.lastIndex)
        return activeIndices.subList(windowStart, windowEnd + 1)
    }

    /**
     * Evaluates deck-wide Tier 1 structural Insights for [targetSlideIndex] by inspecting a bounded
     * local window of active neighbor slides so interactive single-slide linting stays O(1).
     *
     * When [reevaluateNeighborhood] is `true`, evaluates all deck-wide Insights anchored inside the
     * invalidated neighborhood window (`±10` active slides) using a wider `±20` active-slide
     * context window so unrelated runs or clusters in that window are recomputed cleanly instead
     * of being dropped.
     */
    suspend fun evaluateDeckWideNeighborhood(
        document: DeckDocument,
        themeName: String,
        targetSlideIndex: Int,
        reevaluateNeighborhood: Boolean = false,
        maybeYield: suspend () -> Unit = {},
    ): List<DocumentLintIssue> {
        val invalidatedIndices = deckWideNeighborhoodSlideIndices(document, targetSlideIndex)
        if (invalidatedIndices.size < 3) return emptyList()
        val contextIndices = if (reevaluateNeighborhood) {
            deckWideNeighborhoodSlideIndices(
                document = document,
                targetSlideIndex = targetSlideIndex,
                radius = DECK_WIDE_NEIGHBORHOOD_RADIUS * 2,
            )
        } else {
            invalidatedIndices
        }
        val themeSpec = DocumentThemeResolver.resolveThemeSpec(document, themeName)
        val stageW = document.stage.width.toFloat().coerceAtLeast(1f)
        val stageH = document.stage.height.toFloat().coerceAtLeast(1f)
        val summaries = ArrayList<DeckWideSlideSummary>(contextIndices.size)
        for (idx in contextIndices) {
            currentCoroutineContext().ensureActive()
            val slide = document.slides[idx]
            val restingBeat = (slide.beats.size - 1).coerceAtLeast(0)
            val laidOut = DocumentDeckLintLayout.layoutSlideAtBeat(slide, restingBeat, document, themeSpec)
            summaries += summarizeForDeckWide(idx, laidOut, themeSpec, stageW, stageH)
            maybeYield()
        }
        val targetIndices = if (reevaluateNeighborhood) invalidatedIndices.toSet() else setOf(targetSlideIndex)
        val evaluated = evaluateDeckWideFromSummaries(document, summaries, targetIndices)
        return if (reevaluateNeighborhood) {
            evaluated.filter { it.slideIndex in targetIndices }
        } else {
            evaluated
        }
    }

    private fun evaluateCarditis(
        slide: SlideSpec,
        slideIndex: Int,
        laidOut: List<LaidOutNode>,
        beat: Int,
        stageRect: Rect,
        out: MutableList<DocumentLintIssue>,
    ) {
        val byId = laidOut.associateBy { it.node.id }
        val fullStageArea = stageRect.width * stageRect.height

        fun isCardContainerOrBox(entry: LaidOutNode): Boolean {
            val n = entry.node
            if (isFullBleedOrBackdrop(entry, stageRect)) return false
            val boxArea = entry.bounds.width * entry.bounds.height
            if (boxArea <= 0f || boxArea >= fullStageArea * 0.72f) return false
            val directSurface: SurfaceSpec? = n.stack?.surface ?: n.row?.surface ?: n.column?.surface ?: n.text?.surface
            val hasStyledSurface = directSurface != null &&
                (directSurface.cornerRadius ?: 0.0) >= 4.0 &&
                (directSurface.fill != null || (directSurface.stroke != null && directSurface.stroke!!.width > 0.0))
            if (hasStyledSurface && n.kind != NodeKind.Code) return true
            if (n.kind == NodeKind.Stack || n.kind == NodeKind.Column || n.kind == NodeKind.Row) {
                val bgShape = n.children.firstOrNull { child ->
                    val sh = child.shape ?: return@firstOrNull false
                    sh.geometry == ShapeGeometry.Rect &&
                        (sh.cornerRadius ?: 0.0) >= 4.0 &&
                        (sh.fill != null || (sh.stroke != null && sh.stroke!!.width > 0.0))
                }
                if (bgShape != null) return true
            }
            return false
        }

        // Ignore node-box diagrams linked by connectors (e.g. AST graphs or flowcharts).
        val hasDiagramConnectors = slide.nodes.any { it.connector != null } ||
            laidOut.any { it.node.connector != null }

        val cardEntries = laidOut.filter(::isCardContainerOrBox)
        if (cardEntries.isEmpty()) return

        // 1. Nested rounded card surfaces (outer card containing inner card).
        val nestedCards = cardEntries.filter { entry ->
            entry.ancestorIds.any { ancId ->
                val anc = byId[ancId] ?: return@any false
                isCardContainerOrBox(anc)
            }
        }
        if (nestedCards.isNotEmpty()) {
            val primary = nestedCards.first()
            out += insightIssue(
                id = "insight:$RULE_CARDITIS:${slide.id}:${primary.node.id}",
                code = RULE_CARDITIS,
                slideIndex = slideIndex,
                slideId = slide.id,
                beatIndex = beat,
                nodeId = primary.node.id,
                title = "Card inside another card",
                detail = "A card sits inside another card; remove the outer one.",
                stageBounds = unionBounds(nestedCards.map { it.bounds }, primary.bounds),
            )
            return
        }

        if (hasDiagramConnectors) return

        // 2. All foreground text wrapped inside repeated card containers without free stage typography.
        val nonDecorativeTexts = laidOut.filter { entry ->
            entry.node.text != null &&
                entry.node.text!!.value.plainText.isNotBlank() &&
                !isFullBleedOrBackdrop(entry, stageRect)
        }
        val cardIds = cardEntries.mapTo(HashSet()) { it.node.id }
        val topLevelCards = cardEntries.filter { entry -> entry.ancestorIds.none { it in cardIds } }
        if (topLevelCards.size < 3 || nonDecorativeTexts.isEmpty()) return

        val uncoveredNonHeadingTexts = nonDecorativeTexts.filter { textEntry ->
            val insideCard = textEntry.node.id in cardIds || textEntry.ancestorIds.any { it in cardIds }
            if (insideCard) return@filter false
            // Allow a single slide title/headline outside the cards, flag if every content block is boxed.
            textEntry.bounds.top > stageRect.height * 0.24f
        }
        if (uncoveredNonHeadingTexts.isEmpty()) {
            val primary = topLevelCards.first()
            out += insightIssue(
                id = "insight:$RULE_CARDITIS:${slide.id}:${primary.node.id}",
                code = RULE_CARDITIS,
                slideIndex = slideIndex,
                slideId = slide.id,
                beatIndex = beat,
                nodeId = primary.node.id,
                title = "Every text block is boxed",
                detail = "Each text block sits in its own box; let the key points sit directly on the slide.",
                stageBounds = unionBounds(topLevelCards.map { it.bounds }, primary.bounds),
            )
        }
    }

    private fun evaluateDecorativeEyebrow(
        slide: SlideSpec,
        slideIndex: Int,
        themeSpec: DeckThemeSpec,
        laidOut: List<LaidOutNode>,
        beat: Int,
        out: MutableList<DocumentLintIssue>,
    ) {
        val textNodes = laidOut.filter { it.node.text != null && it.node.text!!.value.plainText.trim().isNotEmpty() }
        if (textNodes.size < 2) return

        for (candidate in textNodes) {
            val payload = candidate.node.text ?: continue
            val rawText = payload.value.plainText.trim()
            if ('\n' in rawText || rawText.length > 48) continue
            val roleStyle = DocumentThemeResolver.resolveTypographyRole(payload.style, themeSpec)
            val eyebrowSize = payload.size ?: roleStyle.size
            if (eyebrowSize > 44.0) continue

            val isNumberedOrUpper = isNumberedLabel(rawText) || isShortUppercaseLabel(rawText, payload.style)
            if (!isNumberedOrUpper) continue

            val heading = textNodes.firstOrNull { other ->
                if (other.node.id == candidate.node.id) return@firstOrNull false
                val otherPayload = other.node.text ?: return@firstOrNull false
                val otherText = otherPayload.value.plainText.trim()
                if (otherText.isEmpty()) return@firstOrNull false
                val otherSize = otherPayload.size ?: DocumentThemeResolver.resolveTypographyRole(otherPayload.style, themeSpec).size
                val isHeadingRole = otherPayload.style in HEADING_ROLES || otherSize >= max(72.0, eyebrowSize * 1.5)
                if (!isHeadingRole) return@firstOrNull false
                val verticalGap = other.bounds.top - candidate.bounds.bottom
                val horizontalOverlap = minOf(candidate.bounds.right, other.bounds.right) -
                    maxOf(candidate.bounds.left, other.bounds.left)
                verticalGap in -12f..104f &&
                    (horizontalOverlap > -40f || abs(candidate.bounds.left - other.bounds.left) <= 120f)
            } ?: continue

            val mergedBounds = unionBounds(listOf(candidate.bounds, heading.bounds), candidate.bounds)
            out += insightIssue(
                id = "insight:$RULE_DECORATIVE_EYEBROW:${slide.id}:${candidate.node.id}",
                code = RULE_DECORATIVE_EYEBROW,
                slideIndex = slideIndex,
                slideId = slide.id,
                beatIndex = beat,
                nodeId = candidate.node.id,
                title = "Label above the heading",
                detail = "A small label above the heading repeats what the heading already says; fold it in or remove it.",
                stageBounds = mergedBounds,
            )
            return
        }
    }

    private fun evaluateHierarchyAndDensity(
        slide: SlideSpec,
        slideIndex: Int,
        themeSpec: DeckThemeSpec,
        laidOut: List<LaidOutNode>,
        beat: Int,
        stageRect: Rect,
        out: MutableList<DocumentLintIssue>,
    ) {
        val textEntries = laidOut.filter { entry ->
            val t = entry.node.text ?: return@filter false
            t.value.plainText.isNotBlank() && !isFullBleedOrBackdrop(entry, stageRect)
        }
        if (textEntries.isEmpty()) return

        var totalWords = 0
        var bulletLines = 0
        var substantialProseEntry: LaidOutNode? = null
        var substantialProseSize = Double.MAX_VALUE
        var maxTextSize = 0.0
        var denseEntry: LaidOutNode? = null
        var denseEntryWords = 0

        val measured = textEntries.map { entry ->
            val payload = entry.node.text!!
            val resolved = DocumentThemeResolver.resolveTypographyRole(payload.style, themeSpec)
            val fontSize = payload.size ?: resolved.size
            val plain = payload.value.plainText.trim()
            val words = WORD_SPLIT.split(plain).count { it.isNotBlank() }
            val lines = plain.lineSequence().count { line ->
                val trimmed = line.trim()
                trimmed.startsWith("- ") || trimmed.startsWith("* ") || trimmed.startsWith("\u2022") || NUMBERED_LINE.containsMatchIn(trimmed)
            }
            totalWords += words
            bulletLines += lines
            if (fontSize > maxTextSize) maxTextSize = fontSize
            if (words > denseEntryWords) {
                denseEntryWords = words
                denseEntry = entry
            }
            if ((words >= 10 || lines >= 2) && fontSize < substantialProseSize) {
                substantialProseSize = fontSize
                substantialProseEntry = entry
            }
            Triple(entry, fontSize, words)
        }

        if (totalWords >= 60 || bulletLines >= 6) {
            val anchor = denseEntry ?: textEntries.first()
            out += insightIssue(
                id = "insight:$RULE_STAGE_DENSITY:${slide.id}:${anchor.node.id}",
                code = RULE_STAGE_DENSITY,
                slideIndex = slideIndex,
                slideId = slide.id,
                beatIndex = beat,
                nodeId = anchor.node.id,
                title = "Too much text on the slide",
                detail = "This slide shows $totalWords words; keep one takeaway and move the rest to speaker notes.",
                stageBounds = unionBounds(textEntries.map { it.bounds }, anchor.bounds),
            )
        }

        val proseTarget = substantialProseEntry
        if (measured.size >= 2 && proseTarget != null && substantialProseSize < Double.MAX_VALUE) {
            val headingCandidate = measured
                .filter { (entry, size, words) ->
                    val style = entry.node.text?.style
                    entry.node.id != proseTarget.node.id &&
                        style !in SMALL_META_ROLES &&
                        words in 1..14 &&
                        size >= substantialProseSize * 0.85 &&
                        entry.bounds.top <= proseTarget.bounds.top + 4f
                }
                .maxByOrNull { it.second }
            if (headingCandidate != null) {
                val ratio = if (substantialProseSize > 0.0) headingCandidate.second / substantialProseSize else 1.0
                if (ratio < 1.35) {
                    out += insightIssue(
                        id = "insight:$RULE_WEAK_TYPOGRAPHIC_HIERARCHY:${slide.id}:${proseTarget.node.id}",
                        code = RULE_WEAK_TYPOGRAPHIC_HIERARCHY,
                        slideIndex = slideIndex,
                        slideId = slide.id,
                        beatIndex = beat,
                        nodeId = proseTarget.node.id,
                        title = "Heading and body are almost the same size",
                        detail = "The heading barely stands out from the body text; make it noticeably larger.",
                        stageBounds = unionBounds(textEntries.map { it.bounds }, proseTarget.bounds),
                    )
                }
            }
        }
    }

    private fun evaluateThemeTokenBypass(
        document: DeckDocument,
        slide: SlideSpec,
        slideIndex: Int,
        themeName: String,
        themeSpec: DeckThemeSpec,
        laidOut: List<LaidOutNode>,
        beat: Int,
        stageRect: Rect,
        out: MutableList<DocumentLintIssue>,
    ) {
        val declaredTokens = themeSpec.colors.entries
            .mapNotNull { (name, rawHex) ->
                val color = parseHexColorOrNull(rawHex) ?: return@mapNotNull null
                if (color.alpha < 0.99f) return@mapNotNull null
                name to color
            }
        if (declaredTokens.isEmpty()) return

        // Slides that define an explicit named palette intentionally switch away from default theme colors.
        if (slide.palette != null) return

        // Skip background-inversion Keynote port slides (e.g. light `#EBEDEC` canvas on a deck whose
        // default theme is `"dark"` `#594548`) and pure-legacy Keynote exports where neither the slide
        // nor the deck references named theme color tokens at all.
        val slideBgSolid = (slide.background as? Fill.Solid)?.color
            ?.let { parseHexColorOrNull(it) }
        val themeCanvas = declaredTokens.firstOrNull { it.first in CANVAS_TOKENS }?.second
        val isInvertedLegacyBackdrop = slideBgSolid != null && themeCanvas != null &&
            (luminanceApprox(slideBgSolid) > 0.5) != (luminanceApprox(themeCanvas) > 0.5)
        if (isInvertedLegacyBackdrop) return

        val bgStats = deckBackgroundColorStats(document)
        val hasNamedColorTokenOnSlide = hasNamedColorTokenInTextOrShape(slide)
        val isLegacyRawHexDeck = slide.background is Fill.Solid &&
            (slide.background as Fill.Solid).color.trim().startsWith("#") &&
            !hasNamedColorTokenOnSlide &&
            !bgStats.anyTokenSolidBackground
        if (isLegacyRawHexDeck) return

        val bypassCandidates = mutableListOf<Triple<String, Rect, String>>()

        fun inspectRawColor(raw: String?, nodeId: String?, bounds: Rect) {
            if (raw == null) return
            val trimmed = raw.trim()
            if (!trimmed.startsWith("#")) return
            val parsed = parseHexColorOrNull(trimmed) ?: return
            if (parsed.alpha < 0.99f) return
            val match = findClosestToken(parsed, declaredTokens, maxRgbDistance = 6.0) ?: return
            val (tokenName, exact) = match
            val displayToken = humanizeTokenKey(tokenName).ifEmpty { tokenName }
            val hex = parsed.toHexString(includeAlpha = false)
            val msg = if (exact) {
                "This color ($hex) duplicates the $displayToken theme color; use the theme color instead."
            } else {
                "This color ($hex) is close to the $displayToken theme color; use the theme color so it follows theme changes."
            }
            bypassCandidates += Triple(nodeId ?: "<slide>", bounds, msg)
        }

        val bgSolid = slide.background as? Fill.Solid
        if (bgSolid != null && bgStats.rawHexSolidBackgroundCount <= 1) {
            inspectRawColor(bgSolid.color, null, stageRect)
        }

        for (entry in laidOut) {
            val n = entry.node
            n.text?.color?.let { inspectRawColor(it, n.id, entry.bounds) }
            val textVal = n.text?.value
            if (textVal is RichTextValue.Runs) {
                for (run in textVal.runs) {
                    inspectRawColor(run.color, n.id, entry.bounds)
                }
            }
            listOfNotNull(n.text?.surface, n.code?.surface, n.stack?.surface, n.row?.surface, n.column?.surface)
                .forEach { surf ->
                    (surf.fill as? Fill.Solid)?.color?.let { inspectRawColor(it, n.id, entry.bounds) }
                    surf.stroke?.color?.let { inspectRawColor(it, n.id, entry.bounds) }
                }
            // Top-level or card shapes (skip tiny nested chrome pieces inside grouped illustrations such as mock window buttons).
            if (entry.ancestorIds.isEmpty()) {
                n.shape?.let { sh ->
                    (sh.fill as? Fill.Solid)?.color?.let { inspectRawColor(it, n.id, entry.bounds) }
                    sh.stroke?.color?.let { inspectRawColor(it, n.id, entry.bounds) }
                }
            }
        }

        for ((nodeIdRaw, bounds, detailMsg) in bypassCandidates.distinctBy { it.first }) {
            val resolvedNodeId = nodeIdRaw.takeIf { it != "<slide>" }
            out += insightIssue(
                id = "insight:$RULE_THEME_TOKEN_BYPASS:${slide.id}:$nodeIdRaw:$themeName",
                code = RULE_THEME_TOKEN_BYPASS,
                slideIndex = slideIndex,
                slideId = slide.id,
                beatIndex = beat,
                nodeId = resolvedNodeId,
                themeName = themeName,
                title = "Color doesn't use the theme",
                detail = detailMsg,
                stageBounds = bounds,
            )
        }
    }

    private fun evaluateEmojiAsIcon(
        slide: SlideSpec,
        slideIndex: Int,
        themeSpec: DeckThemeSpec,
        laidOut: List<LaidOutNode>,
        beat: Int,
        out: MutableList<DocumentLintIssue>,
    ) {
        for (entry in laidOut) {
            val payload = entry.node.text ?: continue
            val plain = payload.value.plainText.trimStart()
            if (plain.isEmpty()) continue
            val firstCp = plain.codePointAt(0)
            if (!isEmojiCodePoint(firstCp)) continue
            val afterPrefix = stripLeadingEmojiSequence(plain).trimStart()
            // Standalone reaction emojis without accompanying text are intentional reactions, not icons.
            if (afterPrefix.isEmpty()) continue

            val fontSize = payload.size ?: DocumentThemeResolver.resolveTypographyRole(payload.style, themeSpec).size
            val isHeadingOrCardLabel = payload.style in HEADING_OR_CARD_ROLES || fontSize >= 20.0
            if (!isHeadingOrCardLabel) continue

            out += insightIssue(
                id = "insight:$RULE_EMOJI_AS_ICON:${slide.id}:${entry.node.id}",
                code = RULE_EMOJI_AS_ICON,
                slideIndex = slideIndex,
                slideId = slide.id,
                beatIndex = beat,
                nodeId = entry.node.id,
                title = "Emoji used as an icon",
                detail = "This text starts with a decorative emoji; use a real icon or plain text.",
                stageBounds = entry.bounds,
            )
        }
    }

    private fun evaluateAnimationSpam(
        document: DeckDocument,
        slide: SlideSpec,
        slideIndex: Int,
        themeName: String,
        laidOut: List<LaidOutNode>,
        beat: Int,
        stageRect: Rect,
        out: MutableList<DocumentLintIssue>,
    ) {
        val enterPlansByNodeAndBuildIdx = HashMap<Pair<String, Int>, Int>()
        val activeBeats = laidOut.asSequence()
            .flatMap { it.node.builds.asSequence() }
            .filterIsInstance<Build.Enter>()
            .map { it.beat }
            .distinct()
            .toList()
        for (enterBeat in activeBeats) {
            val plan = SegmentPlanner.planSegment(
                document = document,
                slideId = slide.id,
                beat = enterBeat,
                reducedMotion = false,
                themeName = themeName,
            )
            for (track in plan.tracks) {
                if (track.kind != TrackKind.Enter) continue
                val buildIdx = track.buildIndex ?: continue
                enterPlansByNodeAndBuildIdx[track.nodeId to buildIdx] = track.startMs
            }
        }

        val entranceTags = mutableListOf<Triple<LaidOutNode, String, Pair<Int, Int>>>()
        var hasSequencingChain = false
        for (entry in laidOut) {
            if (isFullBleedOrBackdrop(entry, stageRect)) continue
            if (entry.node.shape?.geometry == ShapeGeometry.Line || entry.node.connector != null) continue
            for ((buildIdx, build) in entry.node.builds.withIndex()) {
                if (build !is Build.Enter) continue
                val effect = build.effect.trim().ifEmpty { "appear" }
                if (effect == "appear" || effect == "lineDraw") continue
                val dir = build.direction.orEmpty()
                if (!build.after.isNullOrBlank()) hasSequencingChain = true
                val resolvedStartMs = enterPlansByNodeAndBuildIdx[entry.node.id to buildIdx] ?: (build.delayMs ?: 0)
                entranceTags += Triple(entry, "$effect:$dir", build.beat to resolvedStartMs)
            }
        }
        if (entranceTags.size < 3) return
        val grouped = entranceTags.groupBy { it.second }
        val dominant = grouped.maxByOrNull { it.value.size } ?: return
        // Only flag copied simultaneous entrances: progressive beats, distinct delays/stagger start times,
        // or `after` sequence chains indicate intentional pacing rather than copy-pasted animation spam.
        val distinctTimings = dominant.value.map { it.third }.toSet()
        if (dominant.value.size == entranceTags.size && distinctTimings.size <= 1 && !hasSequencingChain) {
            val anchor = dominant.value.first().first
            out += insightIssue(
                id = "insight:$RULE_ANIMATION_SPAM:${slide.id}",
                code = RULE_ANIMATION_SPAM,
                slideIndex = slideIndex,
                slideId = slide.id,
                beatIndex = beat,
                nodeId = anchor.node.id,
                title = "Every element enters the same way",
                detail = "${dominant.value.size} elements use the same entrance; animate only the one that matters most.",
                stageBounds = unionBounds(dominant.value.map { it.first.bounds }, anchor.bounds),
            )
        }
    }

    private fun evaluateTemplateRepetition(
        document: DeckDocument,
        summaries: List<DeckWideSlideSummary>,
        targetSlideIndices: Set<Int>?,
        stageRect: Rect,
        out: MutableList<DocumentLintIssue>,
    ) {
        var runStart = 0
        while (runStart < summaries.size) {
            val sig = summaries[runStart].structuralSignature
            var runEnd = runStart + 1
            while (runEnd < summaries.size && summaries[runEnd].structuralSignature == sig) {
                runEnd++
            }
            val runLen = runEnd - runStart
            if (sig != null && runLen >= 3) {
                val anchor = summaries[runStart + 2]
                if (targetSlideIndices == null || (runStart until runEnd).any { summaries[it].slideIndex in targetSlideIndices }) {
                    val slide = document.slides[anchor.slideIndex]
                    val beat = (slide.beats.size - 1).coerceAtLeast(0)
                    out += insightIssue(
                        id = "insight:$RULE_TEMPLATE_REPETITION:${slide.id}",
                        code = RULE_TEMPLATE_REPETITION,
                        slideIndex = anchor.slideIndex,
                        slideId = slide.id,
                        beatIndex = beat,
                        nodeId = anchor.firstForegroundNodeId,
                        title = "$runLen slides in a row share a layout",
                        detail = "$runLen slides in a row use the same layout; vary at least one to keep attention.",
                        stageBounds = anchor.firstForegroundBounds ?: stageRect,
                    )
                }
            }
            runStart = runEnd
        }
    }

    private fun evaluateMarginJitter(
        document: DeckDocument,
        summaries: List<DeckWideSlideSummary>,
        targetSlideIndices: Set<Int>?,
        out: MutableList<DocumentLintIssue>,
    ) {
        data class AnchorSample(val slideIndex: Int, val nodeId: String, val bounds: Rect, val x: Float)

        val samples = summaries.mapNotNull { summary ->
            val nodeId = summary.leftMarginAnchorNodeId ?: return@mapNotNull null
            val bounds = summary.leftMarginAnchorBounds ?: return@mapNotNull null
            AnchorSample(summary.slideIndex, nodeId, bounds, bounds.left)
        }
        if (samples.size < 3) return

        // Detect small unintentional jitter (3..28u spread across >= 3 sibling slides near the same column).
        val clusters = mutableListOf<MutableList<AnchorSample>>()
        for (sample in samples.sortedBy { it.x }) {
            val match = clusters.firstOrNull { cluster ->
                val minX = cluster.minOf { it.x }
                val maxX = cluster.maxOf { it.x }
                max(maxX, sample.x) - minOf(minX, sample.x) <= 28f
            }
            if (match != null) match += sample else clusters += mutableListOf(sample)
        }

        for (cluster in clusters) {
            if (cluster.size < 3) continue
            val xs = cluster.map { it.x.roundToInt() }.distinct().sorted()
            val spread = (xs.last() - xs.first())
            if (spread < 3) continue
            // Pick an outlier sample that deviates from the modal x coordinate.
            val modalX = cluster.groupBy { it.x.roundToInt() }.maxByOrNull { it.value.size }!!.key
            val jittered = cluster.firstOrNull { abs(it.x.roundToInt() - modalX) >= 2 } ?: cluster.last()
            if (targetSlideIndices != null && cluster.none { it.slideIndex in targetSlideIndices }) continue
            val slide = document.slides[jittered.slideIndex]
            val beat = (slide.beats.size - 1).coerceAtLeast(0)
            out += insightIssue(
                id = "insight:$RULE_MARGIN_JITTER:${slide.id}:${jittered.nodeId}",
                code = RULE_MARGIN_JITTER,
                slideIndex = jittered.slideIndex,
                slideId = slide.id,
                beatIndex = beat,
                nodeId = jittered.nodeId,
                title = "Left edges don't line up across slides",
                detail = "Left edges shift slightly between slides (${xs.take(3).joinToString(", ")}); align them to one position.",
                stageBounds = jittered.bounds,
            )
        }
    }

    private fun structuralSignature(laidOut: List<LaidOutNode>, stageRect: Rect): String? {
        val foreground = laidOut.filter { entry ->
            !isFullBleedOrBackdrop(entry, stageRect) &&
                entry.node.shape?.geometry != ShapeGeometry.Line &&
                entry.node.connector == null
        }
        // Single-node or two-node slides, or code+specimen live-coding step slides, are natural step
        // sequences rather than generic repeated card templates.
        if (foreground.size < 3) return null
        val hasCode = foreground.any { it.node.kind == NodeKind.Code }
        val hasSpecimen = foreground.any { it.node.kind == NodeKind.Specimen }
        if (hasCode && hasSpecimen) return null
        val hasStructuredMultiSlot = foreground.any {
            it.node.kind == NodeKind.Stack || it.node.kind == NodeKind.Column || it.node.kind == NodeKind.Row
        } || foreground.size >= 4
        if (!hasStructuredMultiSlot) return null

        val sw = stageRect.width.coerceAtLeast(1f)
        val sh = stageRect.height.coerceAtLeast(1f)
        return foreground
            .sortedWith(compareBy<LaidOutNode> { it.bounds.top.roundToInt() }.thenBy { it.bounds.left.roundToInt() })
            .joinToString("|") { entry ->
                val qx = ((entry.bounds.left / sw) * 20f).roundToInt()
                val qy = ((entry.bounds.top / sh) * 20f).roundToInt()
                val qw = ((entry.bounds.width / sw) * 20f).roundToInt()
                val qh = ((entry.bounds.height / sh) * 20f).roundToInt()
                val kindName = entry.node.kind?.name ?: "Unknown"
                "$kindName:$qx,$qy,$qw,$qh"
            }
    }

    private fun isFullBleedOrBackdrop(entry: LaidOutNode, stageRect: Rect): Boolean {
        if (entry.node.kind == NodeKind.Specimen || entry.node.kind == NodeKind.Shape || entry.node.kind == NodeKind.Image) {
            val coversWidth = entry.bounds.width >= stageRect.width * 0.85f
            val coversHeight = entry.bounds.height >= stageRect.height * 0.85f
            if (coversWidth && coversHeight) return true
        }
        return false
    }

    private fun findClosestToken(
        color: Color,
        tokens: List<Pair<String, Color>>,
        maxRgbDistance: Double,
    ): Pair<String, Boolean>? {
        val targetRgb = color.toArgb() and 0x00FFFFFF
        var bestToken: String? = null
        var bestDistance = Double.MAX_VALUE
        for ((name, tokenColor) in tokens) {
            val tokenRgb = tokenColor.toArgb() and 0x00FFFFFF
            if (tokenRgb == targetRgb) {
                return name to true
            }
            val dr = ((targetRgb ushr 16) and 0xFF) - ((tokenRgb ushr 16) and 0xFF)
            val dg = ((targetRgb ushr 8) and 0xFF) - ((tokenRgb ushr 8) and 0xFF)
            val db = (targetRgb and 0xFF) - (tokenRgb and 0xFF)
            val dist = sqrt((dr * dr + dg * dg + db * db).toDouble())
            if (dist <= maxRgbDistance && dist < bestDistance) {
                bestDistance = dist
                bestToken = name
            }
        }
        return bestToken?.let { it to false }
    }

    private fun isNumberedLabel(text: String): Boolean = NUMBERED_EYEBROW.containsMatchIn(text.trim())

    private fun isShortUppercaseLabel(text: String, style: String?): Boolean {
        val letters = text.filter { it.isLetter() }
        if (letters.length < 3 || letters.length > 36) return false
        if (!letters.all { it.isUpperCase() }) return false
        val wordCount = WORD_SPLIT.split(text.trim()).count { it.isNotBlank() }
        return wordCount in 1..6 && (style == "eyebrow" || style == "caption" || letters.length >= 4)
    }

    private fun isEmojiCodePoint(cp: Int): Boolean {
        // Common emoji blocks, excluding geometric bullets such as '✦' (U+2726) or '•'.
        if (cp in EXPLICIT_DECORATIVE_BULLETS) return false
        return cp in 0x1F300..0x1FAFF ||
            (cp in 0x2600..0x27BF && cp !in 0x2721..0x2728) ||
            cp in 0x23E9..0x23FA
    }

    private fun stripLeadingEmojiSequence(text: String): String {
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            val charCount = Character.charCount(cp)
            val isJoinerOrSelector = cp == 0x200D || cp == 0xFE0E || cp == 0xFE0F || cp in 0x1F3FB..0x1F3FF
            if (isEmojiCodePoint(cp) || isJoinerOrSelector) {
                i += charCount
            } else {
                break
            }
        }
        return text.substring(i)
    }

    private fun unionBounds(rects: List<Rect>, fallback: Rect): Rect {
        if (rects.isEmpty()) return fallback
        var left = rects.first().left
        var top = rects.first().top
        var right = rects.first().right
        var bottom = rects.first().bottom
        for (i in 1 until rects.size) {
            val r = rects[i]
            if (r.left < left) left = r.left
            if (r.top < top) top = r.top
            if (r.right > right) right = r.right
            if (r.bottom > bottom) bottom = r.bottom
        }
        return Rect(left, top, right, bottom)
    }

    private fun insightIssue(
        id: String,
        code: String,
        slideIndex: Int,
        slideId: String,
        beatIndex: Int,
        nodeId: String?,
        themeName: String? = null,
        title: String,
        detail: String,
        stageBounds: Rect,
    ): DocumentLintIssue = DocumentLintIssue(
        id = id,
        code = code,
        severity = LintSeverity.Insight,
        source = DocumentLintSource.StructuralInsight,
        slideIndex = slideIndex,
        slideId = slideId,
        beatIndex = beatIndex,
        nodeId = nodeId,
        themeName = themeName,
        title = title,
        detail = detail,
        stageBounds = stageBounds,
    )

    private fun luminanceApprox(c: Color): Float = 0.2126f * c.red + 0.7152f * c.green + 0.0722f * c.blue

    private val CANVAS_TOKENS = setOf("canvas", "background")
    private val HEADING_ROLES = setOf("hero", "title", "heading", "subheading")
    private val SMALL_META_ROLES = setOf("eyebrow", "caption")
    private val HEADING_OR_CARD_ROLES = setOf("hero", "title", "heading", "subheading", "cardTitle", "eyebrow", "callout")
    private val NUMBERED_EYEBROW = Regex("""^(?:\d{1,2}\s*[./:|\-–·]|\b(?:STEP|PART|SECTION|PHASE)\s*\d{1,2}\b)""", RegexOption.IGNORE_CASE)
    private val NUMBERED_LINE = Regex("""^\d+[.)]\s+\S""")
    private val WORD_SPLIT = Regex("""\s+""")
    private val EXPLICIT_DECORATIVE_BULLETS = setOf(0x2726, 0x2022, 0x25CF, 0x25CB, 0x25AA, 0x25B8, 0x25BA)
}
