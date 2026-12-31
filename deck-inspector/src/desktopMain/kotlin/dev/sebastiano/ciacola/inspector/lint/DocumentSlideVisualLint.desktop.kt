package dev.sebastiano.ciacola.inspector.lint

import androidx.compose.ui.geometry.Rect
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.hidesRepeatOriginal
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.render.createDocumentFontResolver
import dev.sebastiano.ciacola.inspector.document.DocumentThemeResolver
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintAssets.checkBounds
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintAssets.checkTinyText
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintAssets.contrastUnknownIssue
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintAssets.lowContrastIssue
import java.nio.file.Path
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** What a check of one slide in one theme found. [DocumentDeckLintEngine] keeps it in its cache. */
internal data class CachedSlideResult(
    val issues: List<DocumentLintIssue>,
    val staticContrastChecks: Int,
    val pixelContrastRenders: Int,
    val unknownContrastCount: Int,
    val deckWideSummary: DocumentDeckStructuralInsights.DeckWideSlideSummary? = null,
)

/**
 * The layout, text and contrast checks of one slide in one theme, on every beat. It keeps no results:
 * [DocumentDeckLintEngine] does that. Text whose background the static check cannot tell is checked on a
 * real render from [backdropRenderer].
 */
internal class DocumentSlideVisualLint(private val backdropRenderer: DocumentDeckLintBackdropRenderer) {
    suspend fun computeSlideVisualAndLayoutLint(
        document: DeckDocument,
        slide: SlideSpec,
        slideIndex: Int,
        themeName: String,
        deckDir: Path? = null,
        assetsDir: Path? = null,
        onBeforePixelRender: suspend () -> Unit = {},
        onAfterPixelRender: suspend () -> Unit = {},
    ): CachedSlideResult {
        val themeSpec = DocumentThemeResolver.resolveThemeSpec(document, themeName)
        val stageW = document.stage.width.toFloat().coerceAtLeast(1f)
        val stageH = document.stage.height.toFloat().coerceAtLeast(1f)
        val beatCount = slide.beats.size.coerceAtLeast(1)

        val issues = mutableListOf<DocumentLintIssue>()
        var staticChecks = 0
        var pixelRenders = 0
        var unknownCount = 0

        var restingLaidOut: List<LaidOutNode> = emptyList()
        val restingBeatIndex = (beatCount - 1).coerceAtLeast(0)
        val textOverflow = DocumentTextOverflowLint(document, slide, slideIndex, themeName, lintFontsDir(deckDir, assetsDir))
        val fonts = createDocumentFontResolver(document, lintFontsDir(deckDir, assetsDir)?.toAbsolutePath()?.toString())
        val pushed = PushedOutByContainer(slide, document, themeSpec)
        issues += DocumentOffSlideLint.check(slide, slideIndex, pushed, document, themeSpec)

        for (beat in 0 until beatCount) {
            currentCoroutineContext().ensureActive()
            val laidOut = pushed.laidOut(beat)
            if (beat == restingBeatIndex) {
                restingLaidOut = laidOut
            }
            val textEntries = laidOut.filter { entry ->
                val text = entry.node.text
                text != null &&
                    text.value.plainText.isNotBlank() &&
                    entry.effectiveOpacity > 0.05 &&
                    DocumentDeckLintLayout.hasVisibleTextColor(text, slide, document, themeSpec) &&
                    !pushed.isOutOfSight(entry, beat)
            }
            val pendingPixelEntries = mutableListOf<Pair<LaidOutNode, StaticContrastDecision.RequiresPixelRender>>()

            // Check layout rules for every present node.
            for (entry in laidOut) {
                val n = entry.node
                // 1. Out-of-bounds & safe-area checks for non-full-bleed leaf content.
                val drawnBounds = entry.drawnBounds()
                val isFullBleed = entry.overlapBounds().let { it.width >= stageW * 0.96f && it.height >= stageH * 0.96f }
                if (!isFullBleed && (n.text != null || n.code != null) && !pushed.isPushedOut(entry, beat)) {
                    checkBounds(slide, slideIndex, beat, entry.copy(bounds = drawnBounds), stageW, stageH, issues)
                }

                textOverflow.check(entry, beat)?.let { issues += it }
                // 2. Code node natural size exceeding fixed box.
                if (n.code != null && n.frame?.w != null && n.frame?.h != null) {
                    val (natW, natH) = textOverflow.codeSize(n)
                    if (natW > n.frame!!.w!! + 4.0 || natH > n.frame!!.h!! + 4.0) {
                        issues += DocumentLintIssue(
                            id = "code-overflow:${slide.id}:$beat:${n.id}:$themeName",
                            code = "CODE_NATURAL_SIZE_EXCEEDS_BOX",
                            severity = LintSeverity.Warning,
                            source = DocumentLintSource.Layout,
                            slideIndex = slideIndex,
                            slideId = slide.id,
                            beatIndex = beat,
                            nodeId = n.id,
                            themeName = themeName,
                            title = "Code content exceeds fixed box",
                            detail = "Natural size ${natW.roundToInt()}×${natH.roundToInt()} exceeds fixed frame " +
                                "${n.frame!!.w!!.roundToInt()}×${n.frame!!.h!!.roundToInt()}.",
                            stageBounds = entry.bounds,
                        )
                    }
                }

                if (pushed.isOutOfSight(entry, beat)) continue
                // 3. Text tiny-size + static contrast fast-path.
                if (n.text != null) {
                    when (val decision = DocumentDeckLintLayout.evaluateStaticContrast(entry, laidOut, slide, document, themeSpec, fonts)) {
                        is StaticContrastDecision.Eligible -> {
                            staticChecks++
                            checkTinyText(slide, slideIndex, beat, entry, decision.fontSizeUnits, document, themeSpec, issues)
                            if (decision.ratio < decision.requiredRatio) {
                                issues += lowContrastIssue(
                                    slide = slide,
                                    slideIndex = slideIndex,
                                    beat = beat,
                                    entry = entry,
                                    themeName = themeName,
                                    source = DocumentLintSource.StaticContrast,
                                    ratio = decision.ratio,
                                    requiredRatio = decision.requiredRatio,
                                    note = "static analytical contrast",
                                    unreadableRuns = decision.unreadableRuns,
                                    runsFixedByForeground = decision.runsFixedByForeground,
                                )
                            }
                        }

                        is StaticContrastDecision.RequiresPixelRender -> {
                            checkTinyText(slide, slideIndex, beat, entry, decision.fontSizeUnits, document, themeSpec, issues)
                            pendingPixelEntries += entry to decision
                        }

                        is StaticContrastDecision.Unknown -> {
                            unknownCount++
                        }
                    }
                }

                // 4. The same for the cells of a table.
                val table = n.table ?: continue
                val tableText = DocumentTableTextLint(entry, table, slide, beat, document, themeSpec)
                if (!tableText.hasVisibleText) continue
                DocumentDeckLintAssets.tinyTextIssue(slide, slideIndex, beat, entry, listOf(table.drawnTextSize))?.let { issues += it }
                val contrast = when (val backdrop = tableText.backdrop(laidOut)) {
                    is StaticContrastDecision.Eligible -> tableText.over(backdrop.background).also { staticChecks++ }
                    is StaticContrastDecision.RequiresPixelRender -> {
                        onBeforePixelRender()
                        currentCoroutineContext().ensureActive()
                        // Without the table and what is over it, the picture shows what is behind the cells.
                        val hidden = laidOut.filter { it.paintOrder >= entry.paintOrder }.mapTo(HashSet()) { it.node.id }
                        val missing = DocumentDeckLintAssets.findMissingBackdropAssetReason(entry, laidOut, slide, document.id, deckDir, assetsDir)
                        val picture = if (missing != null) {
                            null
                        } else {
                            backdropRenderer.renderRealSlideBackdropBuffer(document, slide, beat, themeName, deckDir, assetsDir, hidden)
                        }
                        pixelRenders++
                        onAfterPixelRender()
                        picture?.let { tableText.over(it, backdrop.reason) } ?: run {
                            val reason = missing ?: "Real 480x270 slide render failed (${backdrop.reason})"
                            if (!pushed.isOffSlide(entry)) issues += contrastUnknownIssue(slide, slideIndex, beat, entry, themeName, reason)
                            null
                        }
                    }
                    is StaticContrastDecision.Unknown -> null
                }
                if (contrast == null) {
                    unknownCount++
                } else if (contrast.contrast < contrast.required) {
                    issues += lowContrastIssue(
                        slide, slideIndex, beat, entry, themeName, contrast.source, contrast.contrast, contrast.required, contrast.note,
                        unreadableRuns = emptySet(),
                        runsFixedByForeground = emptySet(),
                    )
                }
            }

            // 5. Text-to-text overlap check.
            for (i in 0 until textEntries.size) {
                for (j in i + 1 until textEntries.size) {
                    val a = textEntries[i]
                    val b = textEntries[j]
                    if (a.node.id in b.ancestorIds || b.node.id in a.ancestorIds || a.node.hidesRepeatOriginal || b.node.hidesRepeatOriginal) continue
                    // Compare what is drawn: a node and its containers can be scaled and turned.
                    val aBounds = a.overlapBounds()
                    val bBounds = b.overlapBounds()
                    val inter = aBounds.intersect(bBounds)
                    if (inter.width > 1f && inter.height > 1f) {
                        val area = inter.width * inter.height
                        val minArea = min(aBounds.width * aBounds.height, bBounds.width * bBounds.height).coerceAtLeast(1f)
                        if (area / minArea >= OVERLAP_THRESHOLD_FRACTION) {
                            issues += DocumentLintIssue(
                                id = "overlap:${slide.id}:$beat:${a.node.id}:${b.node.id}",
                                code = "TEXT_OVERLAP",
                                severity = LintSeverity.Warning,
                                source = DocumentLintSource.Layout,
                                slideIndex = slideIndex,
                                slideId = slide.id,
                                beatIndex = beat,
                                nodeId = b.node.id,
                                themeName = themeName,
                                title = "Overlapping text nodes",
                                detail = "'${a.node.id}' and '${b.node.id}' overlap by ${((area / minArea) * 100f).roundToInt()}%.",
                                stageBounds = inter,
                            )
                        }
                    }
                }
            }

            // 6. Real 480x270 slide render via DocumentStoryboardHost ONLY for ineligible text nodes.
            if (pendingPixelEntries.isNotEmpty()) {
                onBeforePixelRender()
                currentCoroutineContext().ensureActive()

                val runTexts = laidOut.mapNotNull { it.node.text?.let { text -> it.node.id to text.value.runTexts() } }.toMap()
                val rendered = backdropRenderer.renderRealSlideBackdropBuffer(
                    document = document,
                    slide = slide,
                    beat = beat,
                    themeName = themeName,
                    deckDir = deckDir,
                    assetsDir = assetsDir,
                    runTextsByNodeId = runTexts,
                )
                pixelRenders++
                onAfterPixelRender()

                data class DeferredOverlaySample(
                    val entry: LaidOutNode,
                    val req: StaticContrastDecision.RequiresPixelRender,
                    val fg: androidx.compose.ui.graphics.Color,
                    val sampleRect: Rect,
                    val overlayIds: Set<String>,
                )

                val deferredOverlaySamples = mutableListOf<DeferredOverlaySample>()

                // Runs can have their own colors, so the worst one counts, not the color of the whole text.
                fun sampledContrast(
                    entry: LaidOutNode,
                    fg: androidx.compose.ui.graphics.Color,
                    sampleRect: Rect,
                    buffer: StagePixelBuffer,
                ): List<TextColorContrast>? {
                    val text = entry.node.text ?: return null
                    // The box around turned plain text is mostly empty, so its own area counts there too.
                    val areas = rendered?.runAreasByNodeId?.get(entry.node.id)
                        ?.takeIf { runs -> text.value is RichTextValue.Runs || runs.any { lines -> lines.any { it.isTurned } } }
                    return backdropRenderer.textContrast(
                        buffer = buffer,
                        colors = DocumentDeckLintLayout.drawnTextColors(text, fg, slide, document, themeSpec, fonts, entry.drawnTextScale()),
                        themeForeground = { DocumentDeckLintLayout.themeForeground(slide, document, themeSpec) },
                        runAreas = areas,
                        textRect = sampleRect,
                        stageWidth = stageW,
                        stageHeight = stageH,
                        opacity = entry.effectiveOpacity.toFloat(),
                    ).takeIf { it.isNotEmpty() }
                }

                fun recordSampledContrast(
                    entry: LaidOutNode,
                    req: StaticContrastDecision.RequiresPixelRender,
                    sampleRect: Rect,
                    sampled: List<TextColorContrast>?,
                ) {
                    if (sampled != null) {
                        val worst = sampled.worst()
                        if (worst.isUnreadable) {
                            issues += lowContrastIssue(
                                slide = slide,
                                slideIndex = slideIndex,
                                beat = beat,
                                entry = entry.copy(bounds = sampleRect),
                                themeName = themeName,
                                source = DocumentLintSource.PixelContrast480x270,
                                ratio = worst.ratio,
                                requiredRatio = worst.colors.requiredRatio,
                                note = "real 480x270 render (${req.reason})",
                                unreadableRuns = sampled.unreadableRuns(),
                                runsFixedByForeground = sampled.runsFixedByForeground(),
                            )
                        }
                    } else {
                        unknownCount++
                        if (!pushed.isOffSlide(entry)) issues += contrastUnknownIssue(
                            slide = slide,
                            slideIndex = slideIndex,
                            beat = beat,
                            entry = entry,
                            themeName = themeName,
                            reason = "Sample region outside 480x270 framebuffer (${req.reason})",
                        )
                    }
                }

                for ((entry, req) in pendingPixelEntries) {
                    val fg = req.foreground
                    val missingBackdropReason = DocumentDeckLintAssets.findMissingBackdropAssetReason(
                        entry = entry,
                        allNodes = laidOut,
                        slide = slide,
                        deckId = document.id,
                        deckDir = deckDir,
                        assetsDir = assetsDir,
                    )
                    if (rendered == null || fg == null || missingBackdropReason != null) {
                        unknownCount++
                        if (!pushed.isOffSlide(entry)) issues += contrastUnknownIssue(
                            slide = slide,
                            slideIndex = slideIndex,
                            beat = beat,
                            entry = entry,
                            themeName = themeName,
                            reason = missingBackdropReason ?: if (rendered == null) {
                                "Real 480x270 slide render failed (${req.reason})"
                            } else {
                                "Foreground color unresolved (${req.reason})"
                            },
                        )
                        continue
                    }

                    val sampleRect = rendered.glyphBoundsByNodeId[entry.node.id]
                        ?.takeIf { it.width > 1f && it.height > 1f }
                        ?: entry.bounds
                    val overlayIds = laidOut.asSequence()
                        .filter { other ->
                            other.paintOrder > entry.paintOrder &&
                                other.node.id != entry.node.id &&
                                other.node.id !in entry.ancestorIds &&
                                entry.node.id !in other.ancestorIds &&
                                other.node.text == null &&
                                DocumentDeckLintAssets.rectsIntersectStrictly(other.drawnBounds(), sampleRect)
                        }
                        .map { it.node.id }
                        .toSet()

                    if (overlayIds.isNotEmpty()) {
                        deferredOverlaySamples += DeferredOverlaySample(entry, req, fg, sampleRect, overlayIds)
                        continue
                    }

                    val sampled = sampledContrast(entry, fg, sampleRect, rendered.buffer)
                    recordSampledContrast(entry, req, sampleRect, sampled)
                }

                // Re-render backdrop excluding higher-z foreground overlays (e.g. strikeout strokes painted over text).
                for (deferred in deferredOverlaySamples) {
                    currentCoroutineContext().ensureActive()
                    val unoccluded = backdropRenderer.renderRealSlideBackdropBuffer(
                        document = document,
                        slide = slide,
                        beat = beat,
                        themeName = themeName,
                        deckDir = deckDir,
                        assetsDir = assetsDir,
                        excludedOverlayNodeIds = deferred.overlayIds,
                        runTextsByNodeId = runTexts,
                    )
                    if (unoccluded == null) {
                        unknownCount++
                        issues += contrastUnknownIssue(
                            slide = slide,
                            slideIndex = slideIndex,
                            beat = beat,
                            entry = deferred.entry,
                            themeName = themeName,
                            reason = "Real 480x270 backdrop render failed (${deferred.req.reason})",
                        )
                        continue
                    }
                    val sampled = sampledContrast(deferred.entry, deferred.fg, deferred.sampleRect, unoccluded.buffer)
                    recordSampledContrast(deferred.entry, deferred.req, deferred.sampleRect, sampled)
                }
            }
        }

        issues += DocumentDeckStructuralInsights.evaluatePerSlide(
            document = document,
            slide = slide,
            slideIndex = slideIndex,
            themeName = themeName,
            precomputedRestingLaidOut = restingLaidOut,
        )
        val summary =
            DocumentDeckStructuralInsights.summarizeForDeckWide(slideIndex, restingLaidOut, themeSpec, stageW, stageH)

        return CachedSlideResult(
            issues = issues,
            staticContrastChecks = staticChecks,
            pixelContrastRenders = pixelRenders,
            unknownContrastCount = unknownCount,
            deckWideSummary = summary,
        )
    }
}
