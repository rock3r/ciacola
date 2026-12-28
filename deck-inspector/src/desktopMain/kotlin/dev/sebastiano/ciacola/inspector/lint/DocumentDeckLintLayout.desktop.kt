package dev.sebastiano.ciacola.inspector.lint

import androidx.compose.runtime.Immutable
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import dev.sebastiano.ciacola.core.fonts.DeckFontResolver
import dev.sebastiano.ciacola.core.fonts.FontAxes
import dev.sebastiano.ciacola.document.CodePayload
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.NodeKind
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.PaddingSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlidePaletteSpec
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.SurfaceSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TextRun
import dev.sebastiano.ciacola.document.explicitPosition
import dev.sebastiano.ciacola.document.isWidthlessTextBox
import dev.sebastiano.ciacola.document.layoutFrameHeight
import dev.sebastiano.ciacola.inspector.document.DocumentThemeResolver
import dev.sebastiano.ciacola.inspector.document.ResolvedTypographyStyle
import dev.sebastiano.ciacola.theme.contrastRatio
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

internal const val OPAQUE_ALPHA_EPSILON = 0.999f

@Immutable
internal data class LaidOutNode(
    val node: NodeSpec,
    val bounds: Rect,
    val paintOrder: Int,
    val ancestorIds: Set<String>,
    val effectiveOpacity: Double,
    val hasActiveEffectAtBeat: Boolean,
    val ancestorOpaqueBackground: Color?,
    val ancestorsAreOpaqueSolidOrTransparent: Boolean,
    val surfaceOpaqueFill: Color?,
    val hasNonSolidSurfaceOrFill: Boolean,
    val hasApproximateFlowLayout: Boolean = false,
    /** The containers around this node that scale or turn it, outermost first. */
    val containers: List<TransformedContainer> = emptyList(),
)

/**
 * A color of drawn text, the highlight behind it if it has one, and the indices of the runs that use both
 * and need a contrast of [requiredRatio].
 */
@Immutable
internal data class DrawnTextColor(val foreground: Color, val highlight: Color?, val runs: List<Int>, val requiredRatio: Float)

@Immutable
internal sealed interface StaticContrastDecision {
    @Immutable
    data class Eligible(
        val foreground: Color,
        val background: Color,
        val ratio: Float,
        val requiredRatio: Float,
        val fontSizeUnits: Double,
        /** The indices of the runs that do not reach the contrast that their size and weight need. */
        val unreadableRuns: Set<Int> = emptySet(),
        /** Those of [unreadableRuns] that reach it in the foreground color of the theme. */
        val runsFixedByForeground: Set<Int> = emptySet(),
    ) : StaticContrastDecision

    @Immutable
    data class RequiresPixelRender(
        val reason: String,
        val foreground: Color?,
        val fontSizeUnits: Double,
    ) : StaticContrastDecision

    @Immutable
    data class Unknown(
        val reason: String,
    ) : StaticContrastDecision
}

/**
 * Pure resting-state analytical layout pass, static contrast eligibility checker,
 * code natural-size estimator, and resolved-style theme hasher.
 */
internal object DocumentDeckLintLayout {

    /**
     * Resolves all visible nodes on [slide] at resting [beat] and computes their stage-space
     * rectangles in paint order without mounting Compose trees.
     */
    fun layoutSlideAtBeat(
        slide: SlideSpec,
        beat: Int,
        document: DeckDocument,
        themeSpec: DeckThemeSpec,
    ): List<LaidOutNode> {
        val stageW = document.stage.width.toFloat().coerceAtLeast(1f)
        val stageH = document.stage.height.toFloat().coerceAtLeast(1f)
        val palette = slide.palette?.let { document.palettes[it] }

        val (slideBgColor, slideBgSolid) = resolveOpaqueSolidSlideBackground(slide, document, palette, themeSpec)

        val out = mutableListOf<LaidOutNode>()
        var nextPaintOrder = 0

        fun visitNode(
            rawNode: NodeSpec,
            parentContentRect: Rect,
            ancestorIds: Set<String>,
            inheritedOpacity: Double,
            inheritedEffect: Boolean,
            inheritedBg: Color?,
            inheritedSolidChain: Boolean,
            inheritedApproxFlow: Boolean = false,
            assignedRect: Rect? = null,
            containers: List<TransformedContainer> = emptyList(),
            defaultAlign: String? = null,
        ) {
            if (!isNodePresentAtBeat(rawNode, beat)) return
            val resolved = JsonMergePatch.resolveNodeAtBeat(rawNode, beat)
            val effectiveOpacity = inheritedOpacity * resolved.opacity.coerceIn(0.0, 1.0)
            if (effectiveOpacity <= INVISIBLE_ALPHA_THRESHOLD) return

            val nodeHasEffect = inheritedEffect || hasActiveVisualEffectAtBeat(rawNode, beat)
            val bounds = assignedRect ?: computeRectInStack(resolved, parentContentRect, beat, themeSpec, defaultAlign)
            val (surfaceColor, surfaceNonSolid, surfaceTransparent) = inspectNodeSurfaceFill(resolved, palette, themeSpec)

            val thisSolidChain = inheritedSolidChain && !surfaceNonSolid &&
                (surfaceTransparent || surfaceColor != null)
            val effectiveBgForChildren = when {
                surfaceNonSolid -> null
                surfaceColor != null -> surfaceColor
                else -> inheritedBg
            }

            val order = nextPaintOrder++
            out += LaidOutNode(
                node = resolved,
                bounds = bounds,
                paintOrder = order,
                ancestorIds = ancestorIds,
                effectiveOpacity = effectiveOpacity,
                hasActiveEffectAtBeat = nodeHasEffect,
                ancestorOpaqueBackground = effectiveBgForChildren,
                ancestorsAreOpaqueSolidOrTransparent = thisSolidChain,
                surfaceOpaqueFill = surfaceColor,
                hasNonSolidSurfaceOrFill = surfaceNonSolid,
                hasApproximateFlowLayout = inheritedApproxFlow,
                containers = containers,
            )

            val childAncestors = ancestorIds + resolved.id
            val childContainers = containers.plusTransformOf(resolved, bounds)
            when {
                resolved.stack != null -> {
                    val contentRect = insetRect(bounds, resolved.stack!!.padding, resolved.stack!!.surface?.padding)
                    for (child in resolved.stack!!.children) {
                        visitNode(
                            rawNode = child,
                            parentContentRect = contentRect,
                            ancestorIds = childAncestors,
                            inheritedOpacity = effectiveOpacity,
                            inheritedEffect = nodeHasEffect,
                            inheritedBg = effectiveBgForChildren,
                            inheritedSolidChain = thisSolidChain,
                            inheritedApproxFlow = inheritedApproxFlow,
                            containers = childContainers,
                            defaultAlign = resolved.stack!!.alignItems,
                        )
                    }
                }

                resolved.row != null -> {
                    val (childrenWithRects, hasApproxCodeChild) = layoutLinearContainer(
                        container = resolved.row!!,
                        bounds = bounds,
                        horizontal = true,
                        beat = beat,
                        themeSpec = themeSpec,
                    )
                    childrenWithRects.forEach { (child, childRect) ->
                        visitNode(
                            rawNode = child,
                            parentContentRect = childRect,
                            ancestorIds = childAncestors,
                            inheritedOpacity = effectiveOpacity,
                            inheritedEffect = nodeHasEffect,
                            inheritedBg = effectiveBgForChildren,
                            inheritedSolidChain = thisSolidChain,
                            inheritedApproxFlow = inheritedApproxFlow || hasApproxCodeChild,
                            assignedRect = childRect,
                            containers = childContainers,
                        )
                    }
                }

                resolved.column != null -> {
                    val (childrenWithRects, hasApproxCodeChild) = layoutLinearContainer(
                        container = resolved.column!!,
                        bounds = bounds,
                        horizontal = false,
                        beat = beat,
                        themeSpec = themeSpec,
                    )
                    childrenWithRects.forEach { (child, childRect) ->
                        visitNode(
                            rawNode = child,
                            parentContentRect = childRect,
                            ancestorIds = childAncestors,
                            inheritedOpacity = effectiveOpacity,
                            inheritedEffect = nodeHasEffect,
                            inheritedBg = effectiveBgForChildren,
                            inheritedSolidChain = thisSolidChain,
                            inheritedApproxFlow = inheritedApproxFlow || hasApproxCodeChild,
                            assignedRect = childRect,
                            containers = childContainers,
                        )
                    }
                }

                resolved.loupe != null -> {
                    // Loupe applies magnification over descendants; mark children as non-solid chain so pixel audit checks them.
                    for (child in resolved.loupe!!.children) {
                        visitNode(
                            rawNode = child,
                            parentContentRect = bounds,
                            ancestorIds = childAncestors,
                            inheritedOpacity = effectiveOpacity,
                            inheritedEffect = true,
                            inheritedBg = null,
                            inheritedSolidChain = false,
                            inheritedApproxFlow = inheritedApproxFlow,
                            containers = childContainers,
                        )
                    }
                }
            }
        }

        val rootRect = Rect(0f, 0f, stageW, stageH)
        for (rootNode in slide.nodes) {
            visitNode(
                rawNode = rootNode,
                parentContentRect = rootRect,
                ancestorIds = emptySet(),
                inheritedOpacity = 1.0,
                inheritedEffect = false,
                inheritedBg = slideBgColor,
                inheritedSolidChain = slideBgSolid,
            )
        }
        return out
    }

    /**
     * Evaluates static contrast eligibility for a text [entry].
     *
     * Eligible iff:
     * 1. Every ancestor is a container with no surface or an opaque solid fill, and either the
     *    slide background or an ancestor/node surface supplies an opaque solid color.
     * 2. The node and every ancestor have opacity 1 and no active visual effect at this beat.
     * 3. No non-ancestor node painted before this text overlaps its resting rectangle.
     */
    fun evaluateStaticContrast(
        entry: LaidOutNode,
        allNodes: List<LaidOutNode>,
        slide: SlideSpec,
        document: DeckDocument,
        themeSpec: DeckThemeSpec,
        fonts: DeckFontResolver? = null,
    ): StaticContrastDecision {
        val textPayload = entry.node.text
            ?: return StaticContrastDecision.Unknown("Not a text node.")
        if (textPayload.value.plainText.isBlank()) {
            return StaticContrastDecision.Unknown("Blank text.")
        }

        val palette = slide.palette?.let { document.palettes[it] }
        val resolvedStyle = DocumentThemeResolver.resolveTextStyle(textPayload.style, themeSpec)
        val fontSizeUnits = textPayload.size ?: resolvedStyle.size

        val foreground = resolveWorstTextForeground(textPayload, resolvedStyle.color, slide, document, palette, themeSpec)
        if (foreground == null) {
            return StaticContrastDecision.Unknown("Text color could not be resolved.")
        }

        // Check condition 2: opacity 1 and no active effect on node or ancestors.
        if (entry.effectiveOpacity < OPAQUE_ALPHA_EPSILON) {
            return StaticContrastDecision.RequiresPixelRender(
                reason = "Partial opacity (${entry.effectiveOpacity})",
                foreground = foreground,
                fontSizeUnits = fontSizeUnits,
            )
        }
        if (foreground.alpha < OPAQUE_ALPHA_EPSILON) {
            return StaticContrastDecision.RequiresPixelRender(
                reason = "Semi-transparent foreground color",
                foreground = foreground,
                fontSizeUnits = fontSizeUnits,
            )
        }
        if (entry.hasActiveEffectAtBeat) {
            return StaticContrastDecision.RequiresPixelRender(
                reason = "Active visual effect on node or ancestor at this build step",
                foreground = foreground,
                fontSizeUnits = fontSizeUnits,
            )
        }

        if (entry.hasApproximateFlowLayout) {
            return StaticContrastDecision.RequiresPixelRender(
                reason = "Flow container includes unframed code node with estimated bounds",
                foreground = foreground,
                fontSizeUnits = fontSizeUnits,
            )
        }

        // Check condition 1: opaque solid ancestor/surface/slide background chain.
        if (!entry.ancestorsAreOpaqueSolidOrTransparent || entry.hasNonSolidSurfaceOrFill) {
            return StaticContrastDecision.RequiresPixelRender(
                reason = "Non-solid or translucent background/surface (gradient, image, or alpha fill)",
                foreground = foreground,
                fontSizeUnits = fontSizeUnits,
            )
        }
        val bg = entry.ancestorOpaqueBackground
            ?: return StaticContrastDecision.RequiresPixelRender(
                reason = "No opaque solid background beneath text",
                foreground = foreground,
                fontSizeUnits = fontSizeUnits,
            )

        // Check condition 3: no non-ancestor node paints underneath the text rectangle.
        // Note: if the text node itself has its own opaque solid surface, siblings painted BEFORE
        // the text node are occluded by the text's own opaque surface — otherwise any overlapping
        // earlier non-ancestor node (or any earlier unframed code node with estimated bounds)
        // disqualifies the fast path.
        if (entry.surfaceOpaqueFill == null) {
            val drawnBounds = entry.drawnBounds()
            for (other in allNodes) {
                if (other.paintOrder >= entry.paintOrder) break
                if (other.node.id in entry.ancestorIds) continue
                val otherIsUnframedCode = other.node.kind == NodeKind.Code &&
                    (other.node.frame?.w == null || other.node.frame?.h == null)
                if (otherIsUnframedCode || rectsIntersectStrictly(other.drawnBounds(), drawnBounds)) {
                    return StaticContrastDecision.RequiresPixelRender(
                        reason = if (otherIsUnframedCode) {
                            "Preceded by unframed code node '${other.node.id}' with estimated bounds"
                        } else {
                            "Overlapped underneath by sibling '${other.node.id}' (${other.node.kind?.payloadKey})"
                        },
                        foreground = foreground,
                        fontSizeUnits = fontSizeUnits,
                    )
                }
            }
        }

        // If RichTextValue.Runs specifies a per-run background, check eligibility per run.
        val runs = (textPayload.value as? RichTextValue.Runs)?.runs
        if (runs != null) {
            for (run in runs) {
                if (run.text.isBlank()) continue
                val runFg = DocumentThemeResolver.resolveColor(run.color, palette, themeSpec) ?: foreground
                if (runFg.alpha < OPAQUE_ALPHA_EPSILON) {
                    return StaticContrastDecision.RequiresPixelRender(
                        reason = "Semi-transparent text run",
                        foreground = runFg,
                        fontSizeUnits = fontSizeUnits,
                    )
                }
                if (run.background != null) {
                    val parsed = DocumentThemeResolver.resolveColor(run.background, palette, themeSpec)
                    if (parsed == null || parsed.alpha < OPAQUE_ALPHA_EPSILON) {
                        return StaticContrastDecision.RequiresPixelRender(
                            reason = "Translucent text run background",
                            foreground = runFg,
                            fontSizeUnits = fontSizeUnits,
                        )
                    }
                }
            }
        }

        val drawn = drawnTextColors(textPayload, foreground, slide, document, themeSpec, fonts, entry.drawnTextScale())
            .mapNotNull { colors ->
                colors.measured({ themeForeground(slide, document, themeSpec) }) { contrastRatio(it.foreground, it.highlight ?: bg) }
            }
        val worst = drawn.worst()
        return StaticContrastDecision.Eligible(
            foreground = worst.colors.foreground,
            background = worst.colors.highlight ?: bg,
            ratio = worst.ratio,
            requiredRatio = worst.colors.requiredRatio,
            fontSizeUnits = fontSizeUnits,
            unreadableRuns = drawn.unreadableRuns(),
            runsFixedByForeground = drawn.runsFixedByForeground(),
        )
    }

    /**
     * Estimates natural width & height (in document units) for a `code` node, to place one without a
     * size. [DocumentTextOverflowLint.codeSize] measures the code of a fixed `frame.w` × `frame.h` box.
     */
    fun estimateCodeNaturalSize(node: NodeSpec, themeSpec: DeckThemeSpec): Pair<Double, Double> {
        val code = node.code ?: return 0.0 to 0.0
        val role = codeRole(code)
        val style = DocumentThemeResolver.resolveTypographyRole(role, themeSpec)
        val lines = code.value.lines()
        val maxCols = lines.maxOfOrNull { it.length } ?: 0
        val pad = code.surface?.padding ?: PaddingSpec(24.0)
        // Monospace average advance ~0.62 * fontSize; lineHeight ~1.35 * fontSize.
        val fullAdvance = style.size * 0.62
        val room = node.frame?.w?.let { it - pad.left - pad.right - 16.0 }
        val scale = if (code.fit == "shrinkToWidth" && room != null && maxCols > 0) {
            (room / (maxCols * fullAdvance)).coerceIn(0.6, 1.0)
        } else {
            1.0
        }
        val charAdvance = fullAdvance * scale
        val lineHeight = max(inheritedLineHeight(role, style, themeSpec), style.size * 1.3) * scale
        val naturalW = maxCols * charAdvance + pad.left + pad.right + 16.0
        val naturalH = lines.size.coerceAtLeast(1) * lineHeight + pad.top + pad.bottom + 16.0
        return naturalW to naturalH
    }

    /** The typography role that the renderer draws [code] with. */
    private fun codeRole(code: CodePayload): String = if (code.fit == "compact") "codeCompact" else "code"

    /** The line height that [role] gives to its text, `null` for no role: as in the renderer, a size without a line height drops the preset's. */
    private fun inheritedLineHeight(role: String?, style: ResolvedTypographyStyle, themeSpec: DeckThemeSpec): Double {
        val override = role?.let { themeSpec.typography[it] }
        return if (override?.size != null && override.lineHeight == null) 0.0 else style.lineHeight
    }

    /**
     * Computes a SHA-256 hash of [slide]'s **fully resolved node styles** under [themeName].
     *
     * A slide is deduplicated across themes ONLY when this hash matches — never merely because
     * `slide.palette != null`, because code cards, typography roles, and specimens still depend on
     * the active theme.
     */
    fun computeResolvedSlideStyleHash(
        slide: SlideSpec,
        document: DeckDocument,
        themeName: String,
    ): String {
        val themeSpec = DocumentThemeResolver.resolveThemeSpec(document, themeName)
        val themeColors = DocumentThemeResolver.resolveThemeColorMap(themeSpec)
        val palette = slide.palette?.let { document.palettes[it] }

        val sb = StringBuilder(512)
        sb.append("slide=").append(slide.id).append(';')
        val bgHex = resolveFillCanonical(slide.background, palette, themeSpec)
            ?: colorHex(DocumentThemeResolver.resolveSlideCanvasColor(slide, document, themeSpec))
        sb.append("bg=").append(bgHex).append(';')

        val beatCount = slide.beats.size.coerceAtLeast(1)
        for (beat in 0 until beatCount) {
            sb.append("b").append(beat).append('{')
            fun appendNodes(nodes: List<NodeSpec>) {
                for (raw in nodes) {
                    if (!isNodePresentAtBeat(raw, beat)) continue
                    val n = JsonMergePatch.resolveNodeAtBeat(raw, beat)
                    sb.append(n.id).append(':').append(n.kind?.payloadKey).append(':')
                        .append(n.opacity).append(':')
                    n.text?.let { t ->
                        val role = DocumentThemeResolver.resolveTextStyle(t.style, themeSpec)
                        val fg = resolveTextColor(t.color ?: role.color, slide, document, palette, themeSpec)
                        sb.append("font=").append(t.font ?: role.font)
                            .append(",sz=").append(t.size ?: role.size)
                            .append(",w=").append(t.weight ?: role.weight)
                            .append(",wght=").append(t.style?.let { themeSpec.typography[it]?.axes?.get(FontAxes.WEIGHT) })
                            .append(",lh=").append(t.lineHeight ?: role.lineHeight)
                            .append(",fg=").append(fg?.let(::colorHex))
                            .append(",surf=").append(resolveSurfaceCanonical(t.surface, palette, themeSpec))
                        (t.value as? RichTextValue.Runs)?.runs?.forEach { r ->
                            sb.append(",r=").append(r.color?.let { DocumentThemeResolver.resolveColor(it, palette, themeSpec)?.let(::colorHex) })
                                .append('/').append(r.background?.let { DocumentThemeResolver.resolveColor(it, palette, themeSpec)?.let(::colorHex) })
                        }
                    }
                    n.code?.let { c ->
                        val codeStyle = DocumentThemeResolver.resolveTypographyRole(codeRole(c), themeSpec)
                        sb.append("code=").append(codeStyle.font).append('/').append(codeStyle.size)
                            .append(",cbg=").append(themeColors["code.background"]?.let(::colorHex))
                            .append(",cfg=").append(themeColors["code.foreground"]?.let(::colorHex))
                            .append(",ckw=").append(themeColors["code.keyword"]?.let(::colorHex))
                            .append(",surf=").append(resolveSurfaceCanonical(c.surface, palette, themeSpec))
                    }
                    n.shape?.let { s ->
                        sb.append("fill=").append(resolveFillCanonical(s.fill, palette, themeSpec))
                            .append(",str=").append(s.stroke?.color?.let { DocumentThemeResolver.resolveColor(it, palette, themeSpec)?.let(::colorHex) })
                    }
                    n.specimen?.let { sp ->
                        // Specimens read theme directly (preset + full theme colors), so include resolved theme palette!
                        sb.append("spec=").append(sp.ref)
                            .append(",preset=").append(themeSpec.preset)
                            .append(",tbg=").append(themeColors["background"]?.let(::colorHex))
                            .append(",tfg=").append(themeColors["foreground"]?.let(::colorHex))
                            .append(",tacc=").append(themeColors["accent"]?.let(::colorHex))
                            .append(",tsurf=").append(themeColors["surface"]?.let(::colorHex))
                    }
                    n.stack?.surface?.let { sb.append(",stSurf=").append(resolveSurfaceCanonical(it, palette, themeSpec)) }
                    n.row?.surface?.let { sb.append(",rSurf=").append(resolveSurfaceCanonical(it, palette, themeSpec)) }
                    n.column?.surface?.let { sb.append(",cSurf=").append(resolveSurfaceCanonical(it, palette, themeSpec)) }
                    if (drawsOtherThemeValues(n)) sb.append(",theme=").append(themeSpec)
                    sb.append(';')
                    if (n.children.isNotEmpty()) appendNodes(n.children)
                }
            }
            appendNodes(slide.nodes)
            sb.append('}')
        }

        val digest = MessageDigest.getInstance("SHA-256")
            .digest(sb.toString().toByteArray(StandardCharsets.UTF_8))
        return digest.joinToString(separator = "") { b -> "%02x".format(b) }
    }

    /**
     * Whether [node] can draw theme colors or fonts that [computeResolvedSlideStyleHash] does not resolve one
     * by one, such as the series colors of a chart or the default fills of a table. Such a slide counts as the
     * same in two themes only when the themes themselves are the same.
     */
    private fun drawsOtherThemeValues(node: NodeSpec): Boolean = when (node.kind) {
        null, NodeKind.Text, NodeKind.Shape, NodeKind.Stack, NodeKind.Row, NodeKind.Column -> false
        NodeKind.Image -> node.image?.tint != null
        else -> true
    }

    /** The stage's own rule, so a node that leaves and enters again is checked again. */
    internal fun isNodePresentAtBeat(node: NodeSpec, beat: Int): Boolean = JsonMergePatch.isNodePresentAtBeat(node, beat)

    private fun hasActiveVisualEffectAtBeat(node: NodeSpec, beat: Int): Boolean =
        node.builds.any { build ->
            build.beat == beat && build is Build.Emphasis
        }

    private fun resolveOpaqueSolidSlideBackground(
        slide: SlideSpec,
        document: DeckDocument,
        palette: SlidePaletteSpec?,
        themeSpec: DeckThemeSpec,
    ): Pair<Color?, Boolean> {
        return when (val bg = slide.background) {
            null -> {
                val c = DocumentThemeResolver.resolveSlideCanvasColor(slide, document, themeSpec)
                if (c.alpha >= OPAQUE_ALPHA_EPSILON) c to true else null to false
            }

            is Fill.Solid -> {
                val c = DocumentThemeResolver.resolveColor(bg.color, palette, themeSpec)
                if (c != null && c.alpha >= OPAQUE_ALPHA_EPSILON) c to true else null to false
            }

            is Fill.Gradient, is Fill.Image -> null to false
        }
    }

    private data class SurfaceFillInspection(
        val opaqueColor: Color?,
        val isNonSolidOrTranslucent: Boolean,
        val isTransparent: Boolean,
    )

    private fun inspectNodeSurfaceFill(
        node: NodeSpec,
        palette: SlidePaletteSpec?,
        themeSpec: DeckThemeSpec,
    ): SurfaceFillInspection {
        val fill: Fill? = when {
            node.text != null -> node.text!!.surface?.fill
            node.code != null -> node.code!!.surface?.fill
            node.shape != null -> node.shape!!.fill
            node.stack != null -> node.stack!!.surface?.fill
            node.row != null -> node.row!!.surface?.fill
            node.column != null -> node.column!!.surface?.fill
            else -> null
        }
        return when (fill) {
            null -> SurfaceFillInspection(opaqueColor = null, isNonSolidOrTranslucent = false, isTransparent = true)
            is Fill.Solid -> {
                val c = DocumentThemeResolver.resolveColor(fill.color, palette, themeSpec)
                if (c != null && c.alpha >= OPAQUE_ALPHA_EPSILON) {
                    SurfaceFillInspection(opaqueColor = c, isNonSolidOrTranslucent = false, isTransparent = false)
                } else {
                    SurfaceFillInspection(opaqueColor = null, isNonSolidOrTranslucent = true, isTransparent = false)
                }
            }

            is Fill.Gradient, is Fill.Image ->
                SurfaceFillInspection(opaqueColor = null, isNonSolidOrTranslucent = true, isTransparent = false)
        }
    }

    /**
     * Where the stage places [node] in a stack: at its frame's position, with a missing `x` or `y` as 0
     * (see [explicitPosition]). Only a frame without both is aligned, with [defaultAlign] when the node
     * has no `align` of its own.
     */
    private fun computeRectInStack(
        node: NodeSpec,
        parentContentRect: Rect,
        beat: Int,
        themeSpec: DeckThemeSpec,
        defaultAlign: String?,
    ): Rect {
        val f = node.frame
        val position = f.explicitPosition
        // The room of a row, column, table or chart ends at the edge of the stack, however far in it starts.
        val room = if (node.row != null || node.column != null || node.table != null || node.chart != null) {
            Rect(
                left = 0f,
                top = 0f,
                right = (parentContentRect.width - (position?.x?.toFloat() ?: 0f)).coerceAtLeast(0f),
                bottom = (parentContentRect.height - (position?.y?.toFloat() ?: 0f)).coerceAtLeast(0f),
            )
        } else {
            parentContentRect
        }
        val estimated = estimateIntrinsicSize(node, room, beat, themeSpec)
        val w = (f?.w?.toFloat() ?: estimated.first).coerceAtLeast(1f)
        val h = (node.layoutFrameHeight?.toFloat() ?: estimated.second).coerceAtLeast(1f)
        val offX = node.offset?.x?.toFloat() ?: 0f
        val offY = node.offset?.y?.toFloat() ?: 0f

        val (alignX, alignY) = boxAlignFractions(node.align ?: defaultAlign)
        val left = parentContentRect.left + (position?.x?.toFloat() ?: ((parentContentRect.width - w) * alignX))
        val top = parentContentRect.top + (position?.y?.toFloat() ?: ((parentContentRect.height - h) * alignY))
        return Rect(left + offX, top + offY, left + offX + w, top + offY + h)
    }

    /**
     * How far along the free width and height a box alignment places a node: 0 is the start, 1 the end.
     * The names are those that the renderer accepts (`parseBoxAlignment`); any other name is the top start.
     */
    private fun boxAlignFractions(align: String?): Pair<Float, Float> = when (align?.lowercase()) {
        "topcenter", "top" -> 0.5f to 0f
        "topend", "topright" -> 1f to 0f
        "centerstart", "centerleft", "left", "start" -> 0f to 0.5f
        "center" -> 0.5f to 0.5f
        "centerend", "centerright", "right", "end" -> 1f to 0.5f
        "bottomstart", "bottomleft" -> 0f to 1f
        "bottomcenter", "bottom" -> 0.5f to 1f
        "bottomend", "bottomright" -> 1f to 1f
        else -> 0f to 0f
    }

    /**
     * Where the stage draws each child of a row or column. A child that is not on stage at [beat] is in the
     * list too, because the stage keeps its place empty.
     */
    private fun layoutLinearContainer(
        container: ContainerPayload,
        bounds: Rect,
        horizontal: Boolean,
        beat: Int,
        themeSpec: DeckThemeSpec,
    ): Pair<List<Pair<NodeSpec, Rect>>, Boolean> {
        val content = insetRect(bounds, container.padding, container.surface?.padding)
        val children = measureFlow(container, content, horizontal, beat, themeSpec).children
        if (children.isEmpty()) return emptyList<Pair<NodeSpec, Rect>>() to false
        val hasApproxCodeChild = children.any { sizeFollowsCode(it.resolved, beat) }
        val contentMain = if (horizontal) content.width else content.height
        val contentCross = if (horizontal) content.height else content.width
        val spacing = flowSpacing(container)
        val free = (contentMain - children.sumOf { it.slotMain.toDouble() }.toFloat() - spacing * (children.size - 1)).coerceAtLeast(0f)
        // The names are those that the renderer accepts (`parseHorizontalArrangement`, `parseVerticalArrangement`).
        val endOfMain = if (horizontal) "right" else "bottom"
        val endOfCross = if (horizontal) "bottom" else "right"
        val (start, between) = when (container.justify?.lowercase()) {
            "center" -> free / 2f to spacing
            "end", endOfMain -> free to spacing
            "spacebetween" -> 0f to free / (children.size - 1).coerceAtLeast(1)
            "spacearound" -> free / children.size / 2f to free / children.size
            "spaceevenly" -> free / (children.size + 1) to free / (children.size + 1)
            else -> 0f to spacing
        }
        val crossFraction = when (container.alignItems?.lowercase()) {
            "center" -> 0.5f
            "end", endOfCross -> 1f
            else -> 0f
        }

        var cursor = start
        // Only an estimate says that a child without a size is larger than its room, and the stage may well
        // show it whole. So the next children move on by the difference and are not placed over it.
        var pushed = 0f
        val placed = children.map { child ->
            val r = child.resolved
            val slotStart = min(cursor, contentMain - child.slotMain)
            val mainStart = slotStart + pushed
            cursor = slotStart + child.slotMain + between
            if (!r.hasOwnFlowSize(horizontal)) pushed += (child.drawnMain - child.slotMain).coerceAtLeast(0f)
            val slotCross = min(child.drawnCross, contentCross)
            val crossStart = (contentCross - slotCross) * crossFraction
            // The stage centers a child with a size of its own on its place, also when that place is smaller.
            val main = mainStart + if (r.hasOwnFlowSize(horizontal)) (child.slotMain - child.drawnMain) / 2f else 0f
            val cross = crossStart + if (r.hasOwnFlowSize(!horizontal)) (slotCross - child.drawnCross) / 2f else 0f
            val left = content.left + (if (horizontal) main else cross) + (r.offset?.x?.toFloat() ?: 0f)
            val top = content.top + (if (horizontal) cross else main) + (r.offset?.y?.toFloat() ?: 0f)
            val width = if (horizontal) child.drawnMain else child.drawnCross
            val height = if (horizontal) child.drawnCross else child.drawnMain
            child.raw to Rect(left, top, left + width, top + height)
        }
        return placed to hasApproxCodeChild
    }

    /** Whether the size of [node] comes from code, whose size is only estimated: its own, or that of code in a row or column without a size. */
    private fun sizeFollowsCode(node: NodeSpec, beat: Int): Boolean = (node.frame?.w == null || node.frame?.h == null) && when (node.kind) {
        NodeKind.Code -> true
        NodeKind.Row, NodeKind.Column -> node.children.any { sizeFollowsCode(JsonMergePatch.resolveNodeAtBeat(it, beat), beat) }
        else -> false
    }

    /** A child of a row or column: [slotMain] is the place it takes along the row or column, the others are its drawn size. */
    private data class FlowChild(
        val raw: NodeSpec,
        val resolved: NodeSpec,
        val slotMain: Float,
        val drawnMain: Float,
        val drawnCross: Float,
    )

    /** The children of a row or column, and the size of the area that they take together. */
    private class FlowMeasure(val children: List<FlowChild>, val main: Float, val cross: Float)

    /** The stage uses no `gap` with the three `justify` values that share out the free space. */
    private fun flowSpacing(container: ContainerPayload): Float = when (container.justify?.lowercase()) {
        "spacebetween", "spacearound", "spaceevenly" -> 0f
        else -> (container.gap ?: 0.0).toFloat()
    }

    private fun NodeSpec.hasOwnFlowSize(width: Boolean): Boolean = (if (width) frame?.w else layoutFrameHeight) != null

    /**
     * Measures the children of a row or column in the stage's order: first those without a weight, each in
     * the room that is left, and then the weighted ones, which share the rest.
     */
    private fun measureFlow(
        container: ContainerPayload,
        content: Rect,
        horizontal: Boolean,
        beat: Int,
        themeSpec: DeckThemeSpec,
    ): FlowMeasure {
        val spacing = flowSpacing(container)
        val maxMain = if (horizontal) content.width else content.height
        val maxCross = if (horizontal) content.height else content.width
        val nodes = container.children.map { it to JsonMergePatch.resolveNodeAtBeat(it, beat) }
        val measured = arrayOfNulls<FlowChild>(nodes.size)

        fun measure(index: Int, room: Float, isShare: Boolean): FlowChild {
            val (raw, r) = nodes[index]
            val space = if (horizontal) Rect(0f, 0f, room, maxCross) else Rect(0f, 0f, maxCross, room)
            val (width, height) = estimateIntrinsicSize(r, space, beat, themeSpec)
            val natural = (if (horizontal) width else height).coerceAtLeast(1f)
            val ownCross = (if (horizontal) r.layoutFrameHeight else r.frame?.w)?.toFloat()
            // A row does not limit the height of a text box: its text runs past the row.
            val limitCross = if (horizontal && r.text?.isTextBox == true) Float.POSITIVE_INFINITY else maxCross
            return FlowChild(
                raw = raw,
                resolved = r,
                slotMain = if (isShare) room else min(natural, room),
                drawnMain = if (isShare && !r.hasOwnFlowSize(horizontal)) room.coerceAtLeast(1f) else natural,
                drawnCross = (ownCross ?: min(if (horizontal) height else width, limitCross)).coerceAtLeast(1f),
            ).also { measured[index] = it }
        }

        var used = 0f
        var lastSpace = 0f
        val (weighted, fixed) = nodes.indices.partition { (nodes[it].second.weight ?: 0.0) > 0.0 }
        for (index in fixed) {
            val room = (maxMain - used).coerceAtLeast(0f)
            val slot = measure(index, room, isShare = false).slotMain
            lastSpace = min(spacing, room - slot)
            used += slot + lastSpace
        }
        if (weighted.isEmpty()) {
            used -= lastSpace
        } else {
            val totalWeight = weighted.sumOf { nodes[it].second.weight ?: 0.0 }
            val spaces = spacing * (weighted.size - 1)
            val rest = (maxMain - used - spaces).coerceAtLeast(0f)
            for (index in weighted) {
                measure(index, (rest * ((nodes[index].second.weight ?: 0.0) / totalWeight)).toFloat(), isShare = true)
            }
            used += rest + spaces
        }
        val children = measured.filterNotNull()
        return FlowMeasure(
            children = children,
            main = used.coerceIn(0f, maxMain),
            cross = (children.maxOfOrNull { it.drawnCross } ?: 0f).coerceAtMost(maxCross),
        )
    }

    private fun estimateIntrinsicSize(
        node: NodeSpec,
        parentRect: Rect,
        beat: Int,
        themeSpec: DeckThemeSpec,
    ): Pair<Float, Float> {
        val f = node.frame
        // Null for a text box: its height follows its text, also when the frame has a height.
        val frameHeight = node.layoutFrameHeight?.toFloat()
        if (f?.w != null && frameHeight != null) return f.w!!.toFloat() to frameHeight

        return when (node.kind) {
            NodeKind.Text -> {
                val t = node.text!!
                val style = DocumentThemeResolver.resolveTextStyle(t.style, themeSpec)
                val fontSize = (t.size ?: style.size).toFloat()
                val inherited = if (t.size != null) 0.0 else inheritedLineHeight(t.style, style, themeSpec)
                val lineHeight = max((t.lineHeight ?: inherited).toFloat(), fontSize * 1.25f)
                val pad = t.surface?.padding ?: PaddingSpec()
                val maxW = (f?.w?.toFloat() ?: parentRect.width.coerceAtLeast(64f)) - (pad.left + pad.right).toFloat()
                val rawLines = t.value.plainText.split('\n')
                val avgCharW = fontSize * 0.56f
                var wrappedLines = 0
                var widest = 0f
                for (line in rawLines) {
                    val lineW = line.length * avgCharW
                    widest = max(widest, min(lineW, maxW))
                    // The stage never wraps a text box without a width: it runs past its parent instead.
                    wrappedLines += if (node.isWidthlessTextBox) 1 else max(1, ceil((lineW / maxW.coerceAtLeast(1f)).toDouble()).toInt())
                }
                val w = f?.w?.toFloat() ?: (widest + (pad.left + pad.right).toFloat()).coerceIn(8f, parentRect.width.coerceAtLeast(8f))
                val h = frameHeight ?: (wrappedLines * lineHeight + (pad.top + pad.bottom).toFloat()).coerceAtLeast(lineHeight)
                w to h
            }

            NodeKind.Code -> {
                val (nw, nh) = estimateCodeNaturalSize(node, themeSpec)
                (f?.w?.toFloat() ?: nw.toFloat()) to (f?.h?.toFloat() ?: nh.toFloat())
            }

            // A row or column without a size is as large as its children, unlike a stack, which fills its parent.
            NodeKind.Row, NodeKind.Column -> {
                val horizontal = node.kind == NodeKind.Row
                val container = (if (horizontal) node.row else node.column)!!
                val box = Rect(0f, 0f, f?.w?.toFloat() ?: parentRect.width, f?.h?.toFloat() ?: parentRect.height)
                val content = insetRect(box, container.padding, container.surface?.padding)
                val flow = measureFlow(container, content, horizontal, beat, themeSpec)
                val w = (if (horizontal) flow.main else flow.cross) + box.width - content.width
                val h = (if (horizontal) flow.cross else flow.main) + box.height - content.height
                (f?.w?.toFloat() ?: w) to (f?.h?.toFloat() ?: h)
            }

            // A table or chart without a size fills its room, as these do.
            NodeKind.Stack, NodeKind.Loupe, NodeKind.Particles, NodeKind.Table, NodeKind.Chart -> {
                (f?.w?.toFloat() ?: parentRect.width) to (f?.h?.toFloat() ?: parentRect.height)
            }

            else -> {
                (f?.w?.toFloat() ?: 240f) to (f?.h?.toFloat() ?: 120f)
            }
        }
    }

    private fun insetRect(rect: Rect, padding: PaddingSpec?, surfacePadding: PaddingSpec?): Rect {
        val l = ((padding?.left ?: 0.0) + (surfacePadding?.left ?: 0.0)).toFloat()
        val t = ((padding?.top ?: 0.0) + (surfacePadding?.top ?: 0.0)).toFloat()
        val r = ((padding?.right ?: 0.0) + (surfacePadding?.right ?: 0.0)).toFloat()
        val b = ((padding?.bottom ?: 0.0) + (surfacePadding?.bottom ?: 0.0)).toFloat()
        val left = rect.left + l
        val top = rect.top + t
        val right = (rect.right - r).coerceAtLeast(left)
        val bottom = (rect.bottom - b).coerceAtLeast(top)
        return Rect(left, top, right, bottom)
    }

    private fun resolveWorstTextForeground(
        text: dev.sebastiano.ciacola.document.TextPayload,
        roleColor: String?,
        slide: SlideSpec,
        document: DeckDocument,
        palette: SlidePaletteSpec?,
        themeSpec: DeckThemeSpec,
    ): Color? = resolveTextColor(text.color ?: roleColor, slide, document, palette, themeSpec)

    private fun resolveTextColor(
        rawColor: String?,
        slide: SlideSpec,
        document: DeckDocument,
        palette: SlidePaletteSpec?,
        themeSpec: DeckThemeSpec,
    ): Color? {
        if (!rawColor.isNullOrBlank()) {
            DocumentThemeResolver.resolveColor(rawColor, palette, themeSpec)?.let { return it }
        }
        return DocumentThemeResolver.resolveDefaultInkColor(slide, document, themeSpec)
    }

    /** The color that text on [slide] gets from the token `foreground`, which the contrast fix writes. */
    fun themeForeground(slide: SlideSpec, document: DeckDocument, themeSpec: DeckThemeSpec): Color =
        DocumentThemeResolver.resolveColor("foreground", slide.palette?.let { document.palettes[it] }, themeSpec)
            ?: DocumentThemeResolver.resolveDefaultInkColor(slide, document, themeSpec)

    /**
     * The colors that [text] is drawn in, one for each different pair of text color and highlight, and
     * for each contrast that its runs need.
     * [fallback] is used when no run is visible. Without [fonts], each run counts at the weight that it asks for.
     * [scale] is how much larger or smaller than its font size the text is drawn.
     */
    fun drawnTextColors(
        text: TextPayload,
        fallback: Color,
        slide: SlideSpec,
        document: DeckDocument,
        themeSpec: DeckThemeSpec,
        fonts: DeckFontResolver? = null,
        scale: Double = 1.0,
    ): List<DrawnTextColor> {
        val style = DocumentThemeResolver.resolveTextStyle(text.style, themeSpec)
        fun requiredRatioOf(run: TextRun) = requiredContrast(text, run, style, themeSpec, fonts, scale)
        val ofBlock = TextRun(text = "")
        val runs = (text.value as? RichTextValue.Runs)?.runs ?: return listOf(DrawnTextColor(fallback, null, listOf(0), requiredRatioOf(ofBlock)))
        val palette = slide.palette?.let { document.palettes[it] }
        val base = resolveTextColor(text.color ?: style.color, slide, document, palette, themeSpec) ?: fallback
        return runs.indices.filter { runs[it].text.isNotBlank() }.groupBy { index ->
            val foreground = DocumentThemeResolver.resolveColor(runs[index].color, palette, themeSpec) ?: base
            val highlight = runs[index].background?.let { DocumentThemeResolver.resolveColor(it, palette, themeSpec) }
            Triple(foreground, highlight, requiredRatioOf(runs[index]))
        }.filterKeys { (foreground, _) -> foreground.alpha > 0.05f }
            .map { (drawn, indices) -> DrawnTextColor(drawn.first, drawn.second, indices, drawn.third) }
            .ifEmpty { listOf(DrawnTextColor(fallback, null, emptyList(), requiredRatioOf(ofBlock))) }
    }

    /**
     * The contrast that [run] of [text] needs at the size and weight that it is drawn at. As when it is drawn,
     * a run without a weight of its own takes the one that the text is drawn at.
     */
    private fun requiredContrast(
        text: TextPayload,
        run: TextRun,
        style: ResolvedTypographyStyle,
        themeSpec: DeckThemeSpec,
        fonts: DeckFontResolver?,
        scale: Double,
    ): Float {
        // Document units are 2x Compose dp/sp, so convert to sp for WCAG large-text threshold.
        val sizeSp = ((run.size ?: text.size ?: style.size) * scale / 2.0).toFloat()
        val styleAxes = text.style?.let { themeSpec.typography[it]?.axes }.orEmpty()
        val textAxes = FontAxes.merge(styleAxes, text.axes, text.weight)
        val textFont = text.font ?: style.font
        val textItalic = text.italic ?: style.italic
        fun drawnWeight(font: String?, weight: Int, axes: Map<String, Double>, italic: Boolean) =
            if (font == null) weight else fonts?.drawnWeight(font, weight, axes, italic) ?: weight
        val textWeight = drawnWeight(textFont, text.weight ?: style.weight, textAxes, textItalic)
        val weight = drawnWeight(run.font ?: textFont, run.weight ?: textWeight, FontAxes.merge(textAxes, run.axes, run.weight), run.italic ?: textItalic)
        val isBold = weight >= 700
        return if (sizeSp >= WCAG_LARGE_TEXT_SP || (isBold && sizeSp >= WCAG_LARGE_BOLD_TEXT_SP)) WCAG_LARGE_TEXT_RATIO else WCAG_NORMAL_TEXT_RATIO
    }

    /** Returns true when at least one non-blank run resolves to a visible foreground alpha. */
    fun hasVisibleTextColor(
        text: dev.sebastiano.ciacola.document.TextPayload,
        slide: SlideSpec,
        document: DeckDocument,
        themeSpec: DeckThemeSpec,
    ): Boolean {
        val palette = slide.palette?.let { document.palettes[it] }
        val roleColor = DocumentThemeResolver.resolveTextStyle(text.style, themeSpec).color
        val baseFg = DocumentThemeResolver.resolveColor(text.color ?: roleColor, palette, themeSpec)
        return when (val value = text.value) {
            is dev.sebastiano.ciacola.document.RichTextValue.Plain ->
                value.text.isNotBlank() && (baseFg == null || baseFg.alpha > 0.05f)
            is dev.sebastiano.ciacola.document.RichTextValue.Runs -> value.runs.any { run ->
                if (run.text.isBlank()) {
                    false
                } else {
                    val runFg = if (run.color != null) {
                        DocumentThemeResolver.resolveColor(run.color, palette, themeSpec)
                    } else {
                        baseFg
                    }
                    runFg == null || runFg.alpha > 0.05f
                }
            }
        }
    }

    private fun resolveFillCanonical(fill: Fill?, palette: SlidePaletteSpec?, themeSpec: DeckThemeSpec): String? =
        when (fill) {
            null -> null
            is Fill.Solid -> DocumentThemeResolver.resolveColor(fill.color, palette, themeSpec)?.let(::colorHex) ?: fill.color
            is Fill.Gradient -> buildString {
                append("grad(").append(fill.gradient.type.name).append(',')
                for (stop in fill.gradient.stops) {
                    append(stop.at).append(':')
                    append(DocumentThemeResolver.resolveColor(stop.color, palette, themeSpec)?.let(::colorHex) ?: stop.color)
                    append(',')
                }
                append(')')
            }

            is Fill.Image -> "img(${fill.image.src},${fill.image.tint?.let { DocumentThemeResolver.resolveColor(it, palette, themeSpec)?.let(::colorHex) }})"
        }

    private fun resolveSurfaceCanonical(surface: SurfaceSpec?, palette: SlidePaletteSpec?, themeSpec: DeckThemeSpec): String? {
        if (surface == null) return null
        val f = resolveFillCanonical(surface.fill, palette, themeSpec)
        val s = surface.stroke?.color?.let { DocumentThemeResolver.resolveColor(it, palette, themeSpec)?.let(::colorHex) ?: it }
        return "$f|$s|${surface.cornerRadius}"
    }

    private fun colorHex(color: Color): String = "#%08X".format(color.toArgb())

    private fun rectsIntersectStrictly(a: Rect, b: Rect): Boolean =
        a.right > b.left + 0.5f &&
            a.left < b.right - 0.5f &&
            a.bottom > b.top + 0.5f &&
            a.top < b.bottom - 0.5f
}
