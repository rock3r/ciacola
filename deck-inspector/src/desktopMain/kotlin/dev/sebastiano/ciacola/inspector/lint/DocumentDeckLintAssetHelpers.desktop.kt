package dev.sebastiano.ciacola.inspector.lint

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.geometry.Rect
import dev.sebastiano.ciacola.core.logging.CiacolaLoggers
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.DocumentIssue
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.IssueSeverity
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlidePaletteSpec
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.StageSize
import dev.sebastiano.ciacola.inspector.document.DocumentThemeResolver
import dev.sebastiano.ciacola.inspector.insights.InsightsIgnoreScope
import java.net.URL
import java.nio.file.Files
import java.nio.file.Path
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

internal data class DeckWideSummaryKey(
    val stage: StageSize,
    val themeSpec: DeckThemeSpec,
    val paletteSpec: SlidePaletteSpec?,
    val slide: SlideSpec,
)

/** How the detail of a `TINY_STAGE_TEXT` finding starts when only some of the words are too small. */
internal const val TINY_PART_PREFIX = "Part of "

/** How that detail ends when a scale is part of the size. */
internal const val TINY_SCALED_SUFFIX = " with its scale"

private const val SIZE_TOLERANCE_SP = 0.05

internal object DocumentDeckLintAssets {

    fun findMissingBackdropAssetReason(
        entry: LaidOutNode,
        allNodes: List<LaidOutNode>,
        slide: SlideSpec,
        deckId: String,
        deckDir: Path?,
        assetsDir: Path?,
    ): String? {
        fun assetMissing(src: String): Boolean =
            resolveAssetPathOnDisk(deckId, src, deckDir, assetsDir) == null &&
                !hasClasspathAsset(deckId, src)

        val ownSurfaceImg = entry.node.text?.surface?.fill as? Fill.Image
        if (ownSurfaceImg != null && assetMissing(ownSurfaceImg.image.src)) {
            return "Missing surface image asset '${ownSurfaceImg.image.src}'"
        }
        if (entry.surfaceOpaqueFill != null) return null

        val slideBgImg = slide.background as? Fill.Image
        if (slideBgImg != null && assetMissing(slideBgImg.image.src)) {
            return "Missing slide background image asset '${slideBgImg.image.src}'"
        }

        for (other in allNodes) {
            if (other.paintOrder >= entry.paintOrder) break
            val imgSrc = other.node.image?.src
                ?: (other.node.shape?.fill as? Fill.Image)?.image?.src
                ?: (other.node.stack?.surface?.fill as? Fill.Image)?.image?.src
                ?: (other.node.row?.surface?.fill as? Fill.Image)?.image?.src
                ?: (other.node.column?.surface?.fill as? Fill.Image)?.image?.src
            if (imgSrc != null && rectsIntersectStrictly(other.drawnBounds(), entry.drawnBounds()) && assetMissing(imgSrc)) {
                return "Missing overlapping image asset '$imgSrc' on '${other.node.id}'"
            }
        }
        return null
    }

    fun buildAssetExistsFn(
        deckId: String,
        deckDir: Path?,
        assetsDir: Path?,
    ): ((String) -> Boolean)? {
        if (deckDir == null && assetsDir == null) return null
        return { rel ->
            resolveAssetPathOnDisk(deckId, rel, deckDir, assetsDir) != null ||
                hasClasspathAsset(deckId, rel)
        }
    }

    fun resolveAssetPathOnDisk(
        deckId: String,
        src: String,
        deckDir: Path?,
        assetsDir: Path?,
    ): Path? {
        val clean = src.trim().removePrefix("/")
        if (clean.isEmpty()) return null
        val candidates = buildList {
            if (assetsDir != null) {
                add(assetsDir.resolve(clean).normalize())
            }
            if (deckDir != null) {
                add(deckDir.resolve("$deckId.assets").resolve(clean).normalize())
                add(deckDir.resolve(clean).normalize())
            }
            // The renderer looks here too, for images and for fonts.
            System.getProperty("ciacola.decks.dir")?.takeIf { it.isNotBlank() }?.let(Path::of)?.let { decks ->
                add(decks.resolve("$deckId.assets").resolve(clean).normalize())
                add(decks.resolve(clean).normalize())
            }
        }
        return candidates.firstOrNull { Files.isRegularFile(it) }
    }

    fun hasClasspathAsset(deckId: String, src: String): Boolean = classpathAssetUrl(deckId, src) != null

    /** The content of the image [src] of the built-in deck [deckId], or `null` when the app has none. */
    fun classpathAsset(deckId: String, src: String): ByteArray? = classpathAssetUrl(deckId, src)?.openStream()?.use { it.readBytes() }

    private fun classpathAssetUrl(deckId: String, src: String): URL? {
        val clean = src.trim().removePrefix("/")
        if (clean.isEmpty()) return null
        val cpCandidates = listOf(
            "decks/$deckId.assets/$clean",
            "$deckId.assets/$clean",
            clean,
        )
        val loaders = listOfNotNull(
            Thread.currentThread().contextClassLoader,
            DocumentDeckLintEngine::class.java.classLoader,
        ).distinct()
        return cpCandidates.firstNotNullOfOrNull { cp -> loaders.firstNotNullOfOrNull { it.getResource(cp) } }
    }

    fun rectsIntersectStrictly(a: Rect, b: Rect): Boolean =
        a.left < b.right - 0.5f &&
            a.right > b.left + 0.5f &&
            a.top < b.bottom - 0.5f &&
            a.bottom > b.top + 0.5f

    fun checkBounds(
        slide: SlideSpec,
        slideIndex: Int,
        beat: Int,
        entry: LaidOutNode,
        stageW: Float,
        stageH: Float,
        out: MutableList<DocumentLintIssue>,
    ) {
        val b = entry.bounds
        if (b.left < -0.5f || b.top < -0.5f || b.right > stageW + 0.5f || b.bottom > stageH + 0.5f) {
            out += DocumentLintIssue(
                id = "oob:${slide.id}:$beat:${entry.node.id}",
                code = "STAGE_OUT_OF_BOUNDS",
                severity = LintSeverity.Error,
                source = DocumentLintSource.Layout,
                slideIndex = slideIndex,
                slideId = slide.id,
                beatIndex = beat,
                nodeId = entry.node.id,
                title = "Node extends outside stage",
                detail = "'${entry.node.id}' rect [${b.left.roundToInt()},${b.top.roundToInt()}..${b.right.roundToInt()},${b.bottom.roundToInt()}] exceeds ${stageW.roundToInt()}×${stageH.roundToInt()}.",
                stageBounds = b,
            )
        } else if (
            b.left < SAFE_AREA_MARGIN_PX ||
            b.top < SAFE_AREA_MARGIN_PX ||
            b.right > stageW - SAFE_AREA_MARGIN_PX ||
            b.bottom > stageH - SAFE_AREA_MARGIN_PX
        ) {
            out += DocumentLintIssue(
                id = "safe-area:${slide.id}:$beat:${entry.node.id}",
                code = "SAFE_AREA_BLEED",
                severity = LintSeverity.Warning,
                source = DocumentLintSource.Layout,
                slideIndex = slideIndex,
                slideId = slide.id,
                beatIndex = beat,
                nodeId = entry.node.id,
                title = "Node enters stage safe-area margin",
                detail = "'${entry.node.id}' lies within ${SAFE_AREA_MARGIN_PX.roundToInt()} units of the stage edge.",
                stageBounds = b,
            )
        }
    }

    /**
     * Warns when some of the text of [entry] is drawn smaller than [TINY_TEXT_MIN_SP]. Words can have a
     * size of their own, and the text and its containers can be scaled, so the size that counts is the
     * smallest one as the slide shows it. [fontSizeUnits] is the size of the words without their own.
     */
    fun checkTinyText(
        slide: SlideSpec,
        slideIndex: Int,
        beat: Int,
        entry: LaidOutNode,
        fontSizeUnits: Double,
        document: DeckDocument,
        themeSpec: DeckThemeSpec,
        out: MutableList<DocumentLintIssue>,
    ) {
        val text = entry.node.text ?: return
        val runs = (text.value as? RichTextValue.Runs)?.runs
        // Words in a transparent color do not show.
        val sizes = if (runs == null) {
            listOf(fontSizeUnits)
        } else {
            DocumentDeckLintLayout.drawnTextColors(text, Color.White, slide, document, themeSpec).flatMap { it.runs }.map { runs[it].size ?: fontSizeUnits }
        }
        tinyTextIssue(slide, slideIndex, beat, entry, sizes)?.let { out += it }
    }

    /** The warning about [entry] when one of the [sizes] of its text, in slide units, is drawn too small. */
    fun tinyTextIssue(slide: SlideSpec, slideIndex: Int, beat: Int, entry: LaidOutNode, sizes: List<Double>): DocumentLintIssue? {
        val scale = entry.drawnTextScale()
        // Text at size or scale 0 does not show.
        val drawnSp = sizes.map { it * scale / 2.0 }.filter { it > 0.0 }
        val smallest = drawnSp.minOrNull() ?: return null
        // 40 units at 70% are 14 sp, but not exactly so in binary.
        fun isTiny(sp: Double) = sp < TINY_TEXT_MIN_SP - SIZE_TOLERANCE_SP
        if (!isTiny(smallest)) return null
        val subject = if (drawnSp.all(::isTiny)) "'${entry.node.id}'" else "$TINY_PART_PREFIX'${entry.node.id}'"
        val scaled = if (abs(scale - 1.0) > 0.001) TINY_SCALED_SUFFIX else ""
        return DocumentLintIssue(
            id = "tiny-text:${slide.id}:$beat:${entry.node.id}",
            code = "TINY_STAGE_TEXT",
            severity = LintSeverity.Warning,
            source = DocumentLintSource.Layout,
            slideIndex = slideIndex,
            slideId = slide.id,
            beatIndex = beat,
            nodeId = entry.node.id,
            title = "Text smaller than stage minimum",
            detail = "$subject font size ${sizeLabel(smallest * 2.0)}u (${sizeLabel(smallest)}sp) is below ${TINY_TEXT_MIN_SP.roundToInt()}sp$scaled.",
            stageBounds = entry.bounds,
        )
    }

    /** [size] with one decimal at most, so that 13.6 does not read as 14. */
    private fun sizeLabel(size: Double): String = String.format(Locale.ROOT, "%.1f", size).removeSuffix(".0")

    fun lowContrastIssue(
        slide: SlideSpec,
        slideIndex: Int,
        beat: Int,
        entry: LaidOutNode,
        themeName: String,
        source: DocumentLintSource,
        ratio: Float,
        requiredRatio: Float,
        note: String,
        unreadableRuns: Set<Int>,
        runsFixedByForeground: Set<Int>,
    ): DocumentLintIssue = DocumentLintIssue(
        id = "contrast:${slide.id}:$beat:${entry.node.id}:$themeName",
        code = "LOW_CONTRAST",
        severity = if (ratio < WCAG_LARGE_TEXT_RATIO) LintSeverity.Error else LintSeverity.Warning,
        source = source,
        slideIndex = slideIndex,
        slideId = slide.id,
        beatIndex = beat,
        nodeId = entry.node.id,
        themeName = themeName,
        title = "Low text contrast (${"%.2f".format(Locale.US, ratio)}:1)",
        detail = "[$themeName] '${entry.node.id}' contrast ${"%.2f".format(Locale.US, ratio)}:1 < WCAG ${"%.1f".format(Locale.US, requiredRatio)}:1 ($note).",
        stageBounds = entry.bounds,
        unreadableRuns = unreadableRuns,
        runsFixedByForeground = runsFixedByForeground,
    )

    fun contrastUnknownIssue(
        slide: SlideSpec,
        slideIndex: Int,
        beat: Int,
        entry: LaidOutNode,
        themeName: String,
        reason: String,
    ): DocumentLintIssue = DocumentLintIssue(
        id = "contrast-unknown:${slide.id}:$beat:${entry.node.id}:$themeName",
        code = "CONTRAST_UNKNOWN",
        severity = LintSeverity.Warning,
        source = DocumentLintSource.PixelContrast480x270,
        slideIndex = slideIndex,
        slideId = slide.id,
        beatIndex = beat,
        nodeId = entry.node.id,
        themeName = themeName,
        title = "Contrast could not be determined",
        detail = "[$themeName] '${entry.node.id}': $reason.",
        stageBounds = entry.bounds,
    )

    fun collectTodoVideoIssues(
        slide: SlideSpec,
        slideIndex: Int,
        out: MutableMap<String, DocumentLintIssue>,
    ) {
        for (node in DocumentThemeResolver.flattenNodes(slide.nodes)) {
            val sp = node.specimen ?: continue
            if (sp.ref == "todo.video") {
                val src = sp.params["src"]?.toString() ?: "(unspecified asset)"
                val issue = DocumentLintIssue(
                    id = "todo-video:${slide.id}:${node.id}",
                    code = "TODO_VIDEO",
                    severity = LintSeverity.Warning,
                    source = DocumentLintSource.TodoVideo,
                    slideIndex = slideIndex,
                    slideId = slide.id,
                    nodeId = node.id,
                    title = "Unconverted video specimen placeholder (todo.video)",
                    detail = "Node '${node.id}' references todo.video for $src; replace with a live specimen.",
                )
                out.putIfAbsent(issue.id, issue)
            }
        }
    }

    fun mapDocumentIssue(
        issue: DocumentIssue,
        document: DeckDocument,
        defaultSlideIndex: Int,
        source: DocumentLintSource = DocumentLintSource.StaticValidation,
    ): DocumentLintIssue {
        val matchedSlideIndex = issue.slideIndexIn(document) ?: defaultSlideIndex
        val slideId = document.slides.getOrNull(matchedSlideIndex)?.id ?: "<deck>"
        val severity = when (issue.severity) {
            IssueSeverity.LoadError, IssueSeverity.LintError -> LintSeverity.Error
            IssueSeverity.LintWarning -> LintSeverity.Warning
        }
        return DocumentLintIssue(
            id = "$DOCUMENT_ISSUE_ID_PREFIX${issue.code}:${issue.address}:${issue.message.hashCode()}",
            code = issue.code,
            severity = severity,
            source = source,
            slideIndex = matchedSlideIndex,
            slideId = slideId,
            beatIndex = issue.beat ?: 0,
            nodeId = issue.nodeId,
            title = issue.code,
            detail = "${issue.address}: ${issue.message}",
        )
    }

    /** Errors first, then by slide, beat, code and id. */
    fun sortIssues(issues: Collection<DocumentLintIssue>): List<DocumentLintIssue> =
        issues.sortedWith(
            compareBy<DocumentLintIssue> { it.severity.ordinal }
                .thenBy { it.slideIndex }
                .thenBy { it.beatIndex }
                .thenBy { it.code }
                .thenBy { it.id },
        )

    fun slideDeckWideSummaryKey(
        document: DeckDocument,
        slide: SlideSpec,
        themeName: String,
    ): DeckWideSummaryKey = DeckWideSummaryKey(
        stage = document.stage,
        themeSpec = DocumentThemeResolver.resolveThemeSpec(document, themeName),
        paletteSpec = slide.palette?.let { document.palettes[it] },
        slide = slide,
    )
}

/**
 * The position of the slide this issue is on, or null when its address names no slide of [document].
 *
 * An address starts with the slide id: `hub`, `hub/title#fade`, `hub@beat1`, or `hub->next/title` for a
 * pair of slides. The whole id must match: `hub-2/title` is not on the slide `hub`.
 */
internal fun DocumentIssue.slideIndexIn(document: DeckDocument): Int? {
    var match = -1
    document.slides.forEachIndexed { index, slide ->
        val id = slide.id
        val longer = match < 0 || id.length > document.slides[match].id.length
        if (id.isNotEmpty() && longer && address.startsWith(id) && endsSlideId(address, id.length)) match = index
    }
    return match.takeIf { it >= 0 }
}

private fun endsSlideId(address: String, end: Int): Boolean =
    end == address.length || address[end] in "/@#[." || address.startsWith("->", end)

/**
 * These findings without those that a check of one slide of [document] makes out of date, on whichever
 * slide they are listed:
 * - the findings of a slide that is no longer in the deck;
 * - the findings about a pair of slides that no longer follow each other;
 * - the findings about an element off the slide that another slide now brings onto the stage;
 * - the static findings about the whole deck, because each slide check lists the current ones again.
 */
internal fun List<DocumentLintIssue>.withoutOutdated(document: DeckDocument): List<DocumentLintIssue> {
    val slideIds = document.slides.mapTo(HashSet()) { it.id }
    val pairs = document.slides.filter { !it.skipped }.zipWithNext { from, to -> "${from.id}->${to.id}/" }
    return DocumentOffSlideLint.withoutTravellers(this, document).filter { issue ->
        issue.slideId in slideIds && when (issue.source) {
            DocumentLintSource.CrossSlide, DocumentLintSource.Motion -> !issue.isAboutPair() || issue.isAboutPairIn(pairs)
            // The detail starts with the address: see [DocumentDeckLintAssets.mapDocumentIssue].
            DocumentLintSource.StaticValidation -> !issue.detail.startsWith("<root>")
            else -> true
        }
    }
}

/**
 * Whether this issue is about the deck as a whole, not one slide: its address is `<root>` or under it
 * (`<root>/themes/…`, `<root>/fonts/…`, `<root>/loopConfigs/…`).
 */
internal fun DocumentIssue.isDeckWide(): Boolean = address == "<root>" || address.startsWith("<root>/")

/**
 * [issues] without those about the deck as a whole, as a check of the full deck lists them. A slide check
 * reads the whole document for these, so it also knows the current ones of the slides it does not check.
 */
internal fun staticIssuesOnSlides(issues: List<DocumentIssue>, document: DeckDocument): List<DocumentLintIssue> =
    issues.filterNot { it.isDeckWide() }.map { DocumentDeckLintAssets.mapDocumentIssue(it, document, defaultSlideIndex = 0) }

/**
 * Whether each slide check lists this finding again when it still holds, on whichever slide it is (see
 * [staticIssuesOnSlides]). The clip, loupe, connector and shader checks read only the slide that is
 * checked, so their findings on other slides must stay.
 */
internal fun DocumentLintIssue.isStaticOnAnySlide(): Boolean =
    source == DocumentLintSource.StaticValidation && id.startsWith(DOCUMENT_ISSUE_ID_PREFIX) && code != SKSL_GPU_DRAW_FAILED

/** Why an insight cannot be hidden when Studio has no file to save hidden insights in. */
internal const val HIDING_UNAVAILABLE: String =
    "Studio can\u2019t hide insights for this deck, because it can\u2019t save the list of hidden insights next to the deck file."

/** Why an insight cannot be hidden for [scope]: it does not belong to one element or one slide. */
internal fun cannotHideReason(scope: InsightsIgnoreScope): String = when (scope) {
    InsightsIgnoreScope.Element -> "This insight is not about one element. Hide it for the slide or the whole deck instead."
    InsightsIgnoreScope.Slide -> "This insight is not about one slide. Hide it for the whole deck instead."
    InsightsIgnoreScope.Deck -> "Studio can\u2019t hide this insight."
}

/**
 * What the Issues panel shows when a deck check stops on [error]. The log gets only the kind of the
 * error, because its message can quote the deck.
 */
internal fun checkFailureText(error: Throwable): String {
    CiacolaLoggers.Insights.warn("The deck check stopped: {}", error::class.qualifiedName)
    return "Studio could not finish the check. Try again."
}

/** The start of the id of each finding made from a [DocumentIssue]. */
internal const val DOCUMENT_ISSUE_ID_PREFIX = "doc:"
