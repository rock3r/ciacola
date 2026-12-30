package dev.sebastiano.ciacola.document.render

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.BoundsTransform
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.Transition
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.createChildTransition
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicText
import dev.bnorm.storyboard.text.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.bnorm.storyboard.Agsl as WarpAgslLanguage
import dev.bnorm.storyboard.BasicCode
import dev.bnorm.storyboard.C as WarpCLanguage
import dev.bnorm.storyboard.CSharp as WarpCSharpLanguage
import dev.bnorm.storyboard.Cpp as WarpCppLanguage
import dev.bnorm.storyboard.Css as WarpCssLanguage
import dev.bnorm.storyboard.Dart as WarpDartLanguage
import dev.bnorm.storyboard.Diff as WarpDiffLanguage
import dev.bnorm.storyboard.DiffContents
import dev.bnorm.storyboard.Dockerfile as WarpDockerfileLanguage
import dev.bnorm.storyboard.Frame
import dev.bnorm.storyboard.Glsl as WarpGlslLanguage
import dev.bnorm.storyboard.Go as WarpGoLanguage
import dev.bnorm.storyboard.Groovy as WarpGroovyLanguage
import dev.bnorm.storyboard.Hcl as WarpHclLanguage
import dev.bnorm.storyboard.Html as WarpHtmlLanguage
import dev.bnorm.storyboard.Java as WarpJavaLanguage
import dev.bnorm.storyboard.JavaScript as WarpJavaScriptLanguage
import dev.bnorm.storyboard.Json as WarpJsonLanguage
import dev.bnorm.storyboard.Kotlin as WarpKotlinLanguage
import dev.bnorm.storyboard.Language as WarpLanguage
import dev.bnorm.storyboard.Markdown as WarpMarkdownLanguage
import dev.bnorm.storyboard.Php as WarpPhpLanguage
import dev.bnorm.storyboard.PowerShell as WarpPowerShellLanguage
import dev.bnorm.storyboard.Protobuf as WarpProtobufLanguage
import dev.bnorm.storyboard.Python as WarpPythonLanguage
import dev.bnorm.storyboard.Ruby as WarpRubyLanguage
import dev.bnorm.storyboard.Rust as WarpRustLanguage
import dev.bnorm.storyboard.Shell as WarpShellLanguage
import dev.bnorm.storyboard.Sksl as WarpSkslLanguage
import dev.bnorm.storyboard.Sql as WarpSqlLanguage
import dev.bnorm.storyboard.State as WarpTokenState
import dev.bnorm.storyboard.Swift as WarpSwiftLanguage
import dev.bnorm.storyboard.Token
import dev.bnorm.storyboard.Toml as WarpTomlLanguage
import dev.bnorm.storyboard.TypeScript as WarpTypeScriptLanguage
import dev.bnorm.storyboard.Xml as WarpXmlLanguage
import dev.bnorm.storyboard.Yaml as WarpYamlLanguage
import dev.bnorm.storyboard.buildDiffList
import dev.bnorm.storyboard.content
import dev.bnorm.storyboard.easel.LocalStoryboardTransition
import dev.bnorm.storyboard.easel.stableSegment
import dev.sebastiano.ciacola.core.fonts.FontAxes
import dev.sebastiano.ciacola.document.CodePayload
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.NodeContentExtent
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.PaddingSpec
import dev.sebastiano.ciacola.document.Part
import dev.sebastiano.ciacola.document.SegmentPlan
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.SurfaceSpec
import dev.sebastiano.ciacola.document.TrackKind
import dev.sebastiano.ciacola.document.drawn
import dev.sebastiano.ciacola.document.forStyle
import dev.sebastiano.ciacola.document.mirroredWarpWindow
import dev.sebastiano.ciacola.document.rootSegmentStructure
import dev.sebastiano.ciacola.effects.LocalWarpSegmentObserver
import dev.sebastiano.ciacola.syntax.SyntaxLanguage
import dev.sebastiano.ciacola.theme.DeckCodePalette
import dev.sebastiano.ciacola.theme.DeckTheme
import kotlin.math.roundToInt

/**
 * Diagnostic snapshot of the animation windows mounted by [WarpCodeAdapter] for a transitioning
 * `code` node, observed via [LocalWarpTimingObserver] in tests.
 */
@Immutable
internal data class WarpMountedTimingSnapshot(
    val nodeId: String,
    val fromIdx: Int,
    val toIdx: Int,
    val isBackwardRoot: Boolean,
    val reducedMotion: Boolean,
    val effectiveStartMs: Int,
    val totalSpanMs: Int,
    val leaveDelayMs: Int,
    val leaveDurationMs: Int,
    val moveDelayMs: Int,
    val moveDurationMs: Int,
    val arriveDelayMs: Int,
    val arriveDurationMs: Int,
)

/** Optional test observer invoked inside [SideEffect] with mounted Warp animation windows. */
internal val LocalWarpTimingObserver = compositionLocalOf<((WarpMountedTimingSnapshot) -> Unit)?> { null }

/** Optional test observer invoked during [DocWarpStateHost] measure with the child [Constraints]. */
internal val LocalWarpChildConstraintsObserver = compositionLocalOf<((String, Constraints) -> Unit)?> { null }

/** The card of code that no step changes. Only the live chrome draws an image fill itself. */
internal fun Modifier.codeCardChrome(
    surface: SurfaceSpec,
    colorResolver: DocumentColorResolver,
    density: Density,
    deckId: String?,
    assetsRootDir: String?,
): Modifier = if (surface.fill is Fill.Image) {
    applyDocumentSurfaceChrome(
        surfaceProvider = { surface },
        fallbackSurface = surface,
        colorResolver = colorResolver,
        density = density,
        deckId = deckId,
        assetsRootDir = assetsRootDir,
    )
} else {
    applyDocumentSurfaceChrome(surface, colorResolver, density)
}

/**
 * Document renderer adapter for `code` nodes backed by Storyboard Warp.
 *
 * Guarantees:
 * - Reads zero legacy element/timeline override or harvest state.
 * - Derives 100 % of Warp timing from [SegmentPlan]'s `change` track `warpSchedule` and `startMs`
 *   (plus [mirroredWarpWindow] on backward playback) — never falls back to `theme.motion`.
 * - Ensures `effectiveDurationNanos == plan.segmentMs * 1_000_000L` across every duration
 *   (`10 ms`, `60 ms`, delayed, `highlightLines`-only, `reducedMotion = true`) and both directions
 *   (`forward`, `backward`, `← → ←`).
 * - Reserves a fixed outer `w x h` box when explicit dimensions are declared (`frame.w` / `frame.h`),
 *   keeping sibling layout in `Row`/`Column` 100 % stationary while the inner card surface animates
 *   smoothly at top-left clipped to `w x h` with bounded child constraints.
 */
@Composable
fun WarpCodeAdapter(
    rawNode: NodeSpec,
    resolvedNode: NodeSpec,
    slide: SlideSpec,
    frameTransition: Transition<out Frame<Int>>?,
    segmentPlan: SegmentPlan,
    theme: DeckTheme,
    colorResolver: DocumentColorResolver,
    reducedMotion: Boolean,
    modifier: Modifier = Modifier,
    fontResolverHandle: Any? = null,
    resolvedNodeProvider: (() -> NodeSpec)? = null,
    /**
     * Receives the card's size when it draws less than the node's box (a `fit` other than
     * `fillWidth` / `compact` hugs the code), so Studio outlines the card, not the empty frame.
     */
    contentExtent: NodeContentExtent? = null,
    /** The deck and the folder that an image fill of the card is loaded from. Without a deck, no image draws. */
    deckId: String? = null,
    assetsRootDir: String? = null,
) {
    val beatCount = slide.beats.size.coerceAtLeast(1)
    val density = LocalDensity.current

    // Resolve per-beat code payloads & deduplicate adjacent identical snippets so beats where
    // code does not change map to the exact same state index (0 ns contributed to transition).
    val codeTimeline = remember(rawNode, beatCount) {
        buildCodeStateTimeline(rawNode, beatCount)
    }

    val payload = resolvedNode.code ?: return
    val diffList: List<DiffContents> = remember(codeTimeline.states, codeTimeline.languagesByState) { codeTimeline.diffList() }

    // Determine fixed reserved outer box in pixels when explicit frame dimensions exist.
    val fixedWidthPx: Int? = resolvedNode.frame?.w?.roundToInt()?.coerceAtLeast(1)
    val fixedHeightPx: Int? = resolvedNode.frame?.h?.roundToInt()?.coerceAtLeast(1)

    // Derive child Transition<Int> from the scene's frameTransition when animating, or render still.
    val stateTransition: Transition<Int>? = frameTransition?.createChildTransition(
        label = "DocWarpCode:${rawNode.id}",
    ) { frame ->
        val beatIdx = when (frame) {
            Frame.Start -> 0
            Frame.End -> (beatCount - 1).coerceAtLeast(0)
            is Frame.Value -> frame.value.coerceIn(0, beatCount - 1)
        }
        codeTimeline.beatToStateIndex[beatIdx]
    }

    val (rawFromIdx, rawToIdx) = stateTransition?.stableSegment() ?: run {
        val matchedStateIdx = codeTimeline.stateIndexOf(payload)
        matchedStateIdx to matchedStateIdx
    }
    val fromIdx = rawFromIdx.coerceIn(0, diffList.lastIndex)
    val toIdx = rawToIdx.coerceIn(0, diffList.lastIndex)

    val segmentObserver = LocalWarpSegmentObserver.current
    if (segmentObserver != null) {
        SideEffect {
            segmentObserver.invoke(rawNode.id, fromIdx, toIdx)
        }
    }

    // Resolve the authoritative WarpSchedule & start delay strictly from SegmentPlan (applied ONCE!).
    val rootSegment = LocalStoryboardTransition.current?.rootSegmentStructure()
    val isBackwardRoot = rootSegment != null && rootSegment.to < rootSegment.from
    val changeTrack = segmentPlan.tracks.firstOrNull {
        it.nodeId == rawNode.id && it.kind == TrackKind.Change && it.warpSchedule != null
    }
    val ws = changeTrack?.warpSchedule
    val forwardStartMs = changeTrack?.startMs ?: 0
    val effectiveStartMs = if (ws != null && isBackwardRoot && segmentPlan.segmentMs > 0) {
        mirroredWarpWindow(
            segmentMs = segmentPlan.segmentMs,
            trackStartMs = forwardStartMs,
            totalSpanMs = ws.totalSpanMs,
        ).first
    } else {
        forwardStartMs
    }

    val timingObserver = LocalWarpTimingObserver.current
    if (timingObserver != null && stateTransition != null && fromIdx != toIdx && ws != null) {
        val snapshot = if (reducedMotion) {
            WarpMountedTimingSnapshot(
                nodeId = rawNode.id,
                fromIdx = fromIdx,
                toIdx = toIdx,
                isBackwardRoot = isBackwardRoot,
                reducedMotion = true,
                effectiveStartMs = effectiveStartMs,
                totalSpanMs = ws.totalSpanMs,
                leaveDelayMs = effectiveStartMs + ws.moving.startMs,
                leaveDurationMs = ws.moving.durationMs,
                moveDelayMs = effectiveStartMs + ws.moving.startMs,
                moveDurationMs = ws.moving.durationMs,
                arriveDelayMs = effectiveStartMs + ws.moving.startMs,
                arriveDurationMs = ws.moving.durationMs,
            )
        } else {
            WarpMountedTimingSnapshot(
                nodeId = rawNode.id,
                fromIdx = fromIdx,
                toIdx = toIdx,
                isBackwardRoot = isBackwardRoot,
                reducedMotion = false,
                effectiveStartMs = effectiveStartMs,
                totalSpanMs = ws.totalSpanMs,
                leaveDelayMs = effectiveStartMs + ws.leaving.startMs,
                leaveDurationMs = ws.leaving.durationMs,
                moveDelayMs = effectiveStartMs + ws.moving.startMs,
                moveDurationMs = ws.moving.durationMs,
                arriveDelayMs = effectiveStartMs + ws.arriving.startMs,
                arriveDurationMs = ws.arriving.durationMs,
            )
        }
        SideEffect {
            timingObserver.invoke(snapshot)
        }
    }

    val surface: SurfaceSpec = payload.surface ?: drawnCodeCard(theme, density.density)
    val effectivePadding = surface.padding?.toPaddingValues(density)
        ?: androidx.compose.foundation.layout.PaddingValues(theme.styles.codeCard.padding)
    val codePalette: DeckCodePalette = theme.colors.code
    val baseTextStyle: TextStyle = remember(theme.typography, colorResolver.themeSpec, payload.fit, density, fontResolverHandle) {
        resolveDocumentCodeTextStyle(
            theme = theme,
            colorResolver = colorResolver,
            fit = payload.fit,
            density = density,
            fontResolverHandle = fontResolverHandle,
        )
    }

    val textMeasurer = rememberTextMeasurer()
    val horizontalPadPx = with(density) {
        (surface.padding?.drawn()?.let { (it.left + it.right).roundToInt() }
            ?: (theme.styles.codeCard.padding * 2).roundToPx())
    }
    val innerMaxWidthPx = fixedWidthPx?.let { (it - horizontalPadPx).coerceAtLeast(1) } ?: Int.MAX_VALUE
    val fittedStyle = remember(diffList, baseTextStyle, payload.fit, innerMaxWidthPx, density) {
        computeFittedCodeStyle(
            diffList = diffList,
            baseStyle = baseTextStyle,
            fit = payload.fit,
            innerMaxWidthPx = innerMaxWidthPx,
            textMeasurer = textMeasurer,
        )
    }

    val fromKeys = remember(diffList, fromIdx) { collectStableKeys(diffList[fromIdx]) }
    val toKeys = remember(diffList, toIdx) { collectStableKeys(diffList[toIdx]) }
    val sharedKeys = remember(fromKeys, toKeys) { fromKeys intersect toKeys }
    val fromRowByKey = remember(diffList, fromIdx) { collectKeyRowMap(diffList[fromIdx]) }
    // Another language, or a comment or a string that opens around them, can give new colours to words that
    // stay, so those go from one to the other.
    val fromTokenByKey = remember(diffList, fromIdx) { collectKeyTokenMap(diffList[fromIdx]) }

    fun lineAlphaFor(stateIdx: Int, rowIdx: Int): Float =
        codeLineAlpha(codeTimeline.highlightsByState.getOrNull(stateIdx).orEmpty(), rowIdx)

    // A word that stays can only move from its old place if it was laid out there before the step starts. So code
    // that changes keeps the words of its current step in the shared layout at rest too. Mounted with the step,
    // they would stand at their new places at once, and the card, which grows on the `moving` clock, would cut
    // them off.
    val keepsWordsMounted = !reducedMotion && codeTimeline.states.size > 1 && (fromIdx == toIdx || ws != null)

    // Outer fixed reserved layout box: reports exact `w x h` when declared so Row/Column
    // siblings never shift during code morphs; inner card surface animates at (0, 0) clipped to box.
    val isGhost = LocalIsGhostSubtree.current
    val tagPrefix = if (isGhost) "doc-ghost-warp" else "doc-warp"
    Layout(
        modifier = modifier
            .testTag("$tagPrefix-box-${rawNode.id}")
            .clipToBounds(),
        content = {
            val cardSurfaceMod = if (resolvedNodeProvider != null) {
                val defaultSurface = remember(theme, density) { drawnCodeCard(theme, density.density) }
                Modifier
                    .testTag("$tagPrefix-surface-${rawNode.id}")
                    .applyDocumentSurfaceChrome(
                        surfaceProvider = { resolvedNodeProvider().code?.surface ?: defaultSurface },
                        fallbackSurface = surface,
                        colorResolver = colorResolver,
                        density = density,
                        deckId = deckId,
                        assetsRootDir = assetsRootDir,
                    )
                    .deferredPadding(density) { resolvedNodeProvider().code?.drawnPadding(defaultSurface.padding) ?: defaultSurface.padding }
            } else {
                Modifier
                    .testTag("$tagPrefix-surface-${rawNode.id}")
                    .codeCardChrome(surface, colorResolver, density, deckId, assetsRootDir)
                    .padding(effectivePadding)
            }
            Box(
                modifier = cardSurfaceMod,
            ) {
                if (stateTransition == null || (!keepsWordsMounted && (fromIdx == toIdx || ws == null))) {
                    StaticWarpCodeRows(
                        diffContents = diffList[toIdx],
                        style = fittedStyle,
                        palette = codePalette,
                        lineAlpha = { rowIdx -> lineAlphaFor(toIdx, rowIdx) },
                    )
                } else if (reducedMotion && ws != null) {
                    val fadeSpec = tween<Float>(
                        durationMillis = ws.moving.durationMs,
                        delayMillis = effectiveStartMs + ws.moving.startMs,
                        easing = ws.moving.easing,
                    )
                    stateTransition.DocWarpStateHost(
                        nodeId = rawNode.id,
                        fromIdx = fromIdx,
                        toIdx = toIdx,
                        maxStateIndex = diffList.lastIndex,
                        sizeSpec = fadeSpec,
                        enter = fadeIn(fadeSpec),
                        exit = fadeOut(fadeSpec),
                    ) { clampedIdx, _ ->
                        StaticWarpCodeRows(
                            diffContents = diffList[clampedIdx],
                            style = fittedStyle,
                            palette = codePalette,
                            lineAlpha = { rowIdx -> lineAlphaFor(clampedIdx, rowIdx) },
                        )
                    }
                } else {
                    // At rest there may be no schedule, and nothing moves or fades.
                    val moveFloatSpec = ws?.moving.animationSpec<Float>(effectiveStartMs)
                    val boundsTransform = BoundsTransform { _, _ -> ws?.moving.animationSpec(effectiveStartMs) }

                    SharedTransitionLayout {
                        stateTransition.DocWarpStateHost(
                            nodeId = rawNode.id,
                            fromIdx = fromIdx,
                            toIdx = toIdx,
                            maxStateIndex = diffList.lastIndex,
                            sizeSpec = moveFloatSpec,
                            enter = if (ws == null) EnterTransition.None else fadeIn(ws.arriving.animationSpec(effectiveStartMs)),
                            exit = if (ws == null) ExitTransition.None else fadeOut(ws.leaving.animationSpec(effectiveStartMs)),
                        ) { clampedIdx, morphProgress ->
                            val diffContents = diffList[clampedIdx]
                            Column {
                                diffContents.rows.forEachIndexed { rowIdx, rowStates ->
                                    val rowAlpha = lineAlphaFor(clampedIdx, rowIdx)
                                    if (rowStates.isEmpty()) {
                                        Text(
                                            text = " ",
                                            style = fittedStyle,
                                            softWrap = false,
                                            maxLines = 1,
                                        )
                                    } else {
                                        Row {
                                            rowStates.forEachIndexed { colIdx, tokenState ->
                                                if (tokenState == WarpTokenState.Empty) return@forEachIndexed
                                                val text = tokenState.content()
                                                if (text.isBlank()) {
                                                    Text(
                                                        text = text,
                                                        style = fittedStyle,
                                                        softWrap = false,
                                                        maxLines = 1,
                                                    )
                                                } else {
                                                    val stableKey = tokenState.docWarpStableKey()
                                                    val isRetained = fromIdx == toIdx ||
                                                        (stableKey != null && stableKey in sharedKeys) ||
                                                        (tokenState is WarpTokenState.Match && stableKey == null)
                                                    val colorToken = tokenState.docResolveColorToken()
                                                    if (isRetained) {
                                                        val sharedKey = stableKey
                                                            ?: (tokenState as? WarpTokenState.Match)
                                                                ?.docSharedKey(rowIdx, colIdx)
                                                            ?: "doc-warp:$rowIdx:$colIdx"
                                                        val fromRowIdx = stableKey?.let { fromRowByKey[it] } ?: rowIdx
                                                        val fromA = lineAlphaFor(fromIdx, fromRowIdx)
                                                        val toA = lineAlphaFor(toIdx, rowIdx)
                                                        val wordStyle = colorToken.docStyleIn(codePalette)
                                                        val color = wordStyle.color
                                                        val fromColor = stableKey?.let { fromTokenByKey[it] }?.docStyleIn(codePalette)?.color ?: color
                                                        with(this@SharedTransitionLayout) {
                                                            BasicText(
                                                                text = text,
                                                                style = fittedStyle.merge(wordStyle),
                                                                softWrap = false,
                                                                maxLines = 1,
                                                                color = { if (fromColor == color) color else lerp(fromColor, color, morphProgress().coerceIn(0f, 1f)) },
                                                                modifier = Modifier
                                                                    .sharedElement(
                                                                        sharedContentState = rememberSharedContentState(key = sharedKey),
                                                                        animatedVisibilityScope = this@DocWarpStateHost,
                                                                        boundsTransform = boundsTransform,
                                                                    )
                                                                    .graphicsLayer {
                                                                        val p = morphProgress().coerceIn(0f, 1f)
                                                                        alpha = fromA + (toA - fromA) * p
                                                                    },
                                                            )
                                                        }
                                                    } else {
                                                        // The host already fades the whole state in and out, so a token has only its line's opacity.
                                                        Text(
                                                            text = text,
                                                            style = fittedStyle.merge(colorToken.docStyleIn(codePalette)),
                                                            softWrap = false,
                                                            maxLines = 1,
                                                            modifier = Modifier.graphicsLayer { alpha = rowAlpha },
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
    ) { measurables, constraints ->
        val liveNode = resolvedNodeProvider?.invoke()
        val liveFit = liveNode?.code?.fit ?: payload.fit
        val liveWidthPx = liveNode?.frame?.w?.roundToInt()?.coerceAtLeast(1) ?: fixedWidthPx
        val liveHeightPx = liveNode?.frame?.h?.roundToInt()?.coerceAtLeast(1) ?: fixedHeightPx
        val fillBoxWidth = liveFit == "fillWidth" || liveFit == "compact"
        val resolvedMaxW = liveWidthPx ?: constraints.maxWidth
        // The card fills a declared frame height (text stays top-aligned), so what is drawn matches
        // the node's frame and its Studio outline. Width still follows `fit`.
        // Without a frame width, a weighted row cell still gives the card a fixed width to fill.
        val fillsKnownWidth = fillBoxWidth && (liveWidthPx != null || constraints.hasFixedWidth)
        val innerConstraints = Constraints(
            minWidth = if (fillsKnownWidth) resolvedMaxW else 0,
            maxWidth = resolvedMaxW,
            minHeight = liveHeightPx ?: 0,
            maxHeight = liveHeightPx ?: constraints.maxHeight,
        )
        val placeable = measurables.first().measure(innerConstraints)
        val outW = (liveWidthPx ?: placeable.width).coerceIn(constraints.minWidth, constraints.maxWidth)
        val outH = (liveHeightPx ?: placeable.height).coerceIn(constraints.minHeight, constraints.maxHeight)
        // The card sits at the top-left corner. When it is narrower or shorter than the box, the
        // part of the box to its right or below it is empty slide; report what the card covers.
        contentExtent?.update(
            if (placeable.width < outW || placeable.height < outH) {
                Size(placeable.width.coerceAtMost(outW).toFloat(), placeable.height.coerceAtMost(outH).toFloat())
            } else {
                null
            },
        )
        layout(outW, outH) {
            placeable.place(0, 0)
        }
    }
}

/** This part of a code change as an animation, in a track that starts at [trackStartMs]. No part: no animation. */
private fun <T> Part?.animationSpec(trackStartMs: Int): FiniteAnimationSpec<T> =
    if (this == null) snap() else tween(durationMillis = durationMs, delayMillis = trackStartMs + startMs, easing = easing)

@Composable
private fun StaticWarpCodeRows(
    diffContents: DiffContents,
    style: TextStyle,
    palette: DeckCodePalette,
    lineAlpha: (rowIdx: Int) -> Float,
) {
    Column {
        diffContents.rows.forEachIndexed { rowIdx, rowStates ->
            val rowAlpha = lineAlpha(rowIdx)
            if (rowStates.isEmpty()) {
                Text(text = " ", style = style, softWrap = false, maxLines = 1)
            } else {
                Row {
                    rowStates.forEach { state ->
                        if (state == WarpTokenState.Empty) return@forEach
                        val text = state.content()
                        if (text.isBlank()) {
                            Text(text = text, style = style, softWrap = false, maxLines = 1)
                        } else {
                            val colorToken = state.docResolveColorToken()
                            Text(
                                text = text,
                                style = style.merge(colorToken.docStyleIn(palette)),
                                softWrap = false,
                                maxLines = 1,
                                modifier = Modifier.graphicsLayer { alpha = rowAlpha },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Transition<Int>.DocWarpStateHost(
    nodeId: String,
    fromIdx: Int,
    toIdx: Int,
    maxStateIndex: Int,
    sizeSpec: FiniteAnimationSpec<Float>,
    enter: EnterTransition,
    exit: ExitTransition,
    content: @Composable AnimatedVisibilityScope.(stateIdx: Int, morphProgress: () -> Float) -> Unit,
) {
    val active = if (fromIdx == toIdx) listOf(toIdx) else listOf(fromIdx, toIdx)
    val sizeProgressHolder = remember { arrayOfNulls<State<Float>>(1) }
    if (active.size < 2) sizeProgressHolder[0] = null
    val morphProgress: () -> Float = { sizeProgressHolder[0]?.value ?: 1f }
    val constraintsObserver = LocalWarpChildConstraintsObserver.current

    Layout(
        content = {
            for (stateIdx in active) {
                key(stateIdx) {
                    AnimatedVisibility(
                        visible = { raw -> raw.coerceIn(0, maxStateIndex) == stateIdx },
                        enter = enter,
                        exit = exit,
                    ) {
                        if (active.size == 2 && stateIdx == toIdx) {
                            sizeProgressHolder[0] = transition.animateFloat(
                                transitionSpec = { sizeSpec },
                                label = "DocWarpSizeProgress",
                            ) { enterExit ->
                                if (enterExit == EnterExitState.Visible) 1f else 0f
                            }
                        }
                        content(stateIdx, morphProgress)
                    }
                }
            }
        },
    ) { measurables, constraints ->
        // Preserve bounded width/height constraints so code morphs never measure with Constraints.Infinity.
        val childConstraints = constraints.copy(minWidth = 0, minHeight = 0)
        constraintsObserver?.invoke(nodeId, childConstraints)
        val placeables = measurables.map { it.measure(childConstraints) }
        val (width, height) = if (placeables.size == 2) {
            if (isLookingAhead) {
                placeables[1].width to placeables[1].height
            } else {
                val p = (sizeProgressHolder[0]?.value ?: 1f).coerceIn(0f, 1f)
                val w = placeables[0].width + (placeables[1].width - placeables[0].width) * p
                val h = placeables[0].height + (placeables[1].height - placeables[0].height) * p
                w.roundToInt() to h.roundToInt()
            }
        } else {
            (placeables.firstOrNull()?.width ?: 0) to (placeables.firstOrNull()?.height ?: 0)
        }
        layout(
            width = width.coerceIn(constraints.minWidth, constraints.maxWidth),
            height = height.coerceIn(constraints.minHeight, constraints.maxHeight),
        ) {
            placeables.forEach { it.place(0, 0) }
        }
    }
}

internal data class CodeStateTimeline(
    val states: List<String>,
    val highlightsByState: List<Set<Int>>,
    val languagesByState: List<WarpLanguage>,
    val beatToStateIndex: IntArray,
) {
    /** The rows and tokens of each state. */
    fun diffList(): List<DiffContents> {
        val blocks = states.map(::BasicCode)
        return if (blocks.size == 1) buildDiffList(blocks + blocks, languagesByState + languagesByState) else buildDiffList(blocks, languagesByState)
    }

    /** The state that shows [payload], or the closest one: its code matters most, then its language. */
    fun stateIndexOf(payload: CodePayload): Int {
        val language = resolveWarpLanguage(payload.language)
        val highlights = payload.existingHighlightLines()
        val sameCode = states.indices.filter { states[it] == payload.value }
        val sameLanguage = sameCode.filter { languagesByState[it] == language }
        return sameLanguage.firstOrNull { highlightsByState[it] == highlights }
            ?: sameLanguage.firstOrNull()
            ?: sameCode.firstOrNull()
            ?: beatToStateIndex.firstOrNull()
            ?: 0
    }
}

/** The highlighted lines that the code has. Any other number would dim every line and highlight none. */
internal fun CodePayload.existingHighlightLines(): Set<Int> {
    val lastLine = value.lineSequence().count() - 1
    return highlightLines.filterTo(mutableSetOf()) { it in 0..lastLine }
}

/** The opacity of line [row]: the other lines are dimmed when some are highlighted. */
internal fun codeLineAlpha(highlights: Set<Int>, row: Int): Float = if (highlights.isEmpty() || row in highlights) 1f else 0.35f

internal fun buildCodeStateTimeline(rawNode: NodeSpec, beatCount: Int): CodeStateTimeline {
    val states = ArrayList<String>(beatCount)
    val highlights = ArrayList<Set<Int>>(beatCount)
    val languages = ArrayList<WarpLanguage>(beatCount)
    val beatToIdx = IntArray(beatCount)
    for (b in 0 until beatCount) {
        val resolved = JsonMergePatch.resolveNodeAtBeat(rawNode, b).code
        val codeText = resolved?.value.orEmpty()
        val hl = resolved?.existingHighlightLines().orEmpty()
        val language = resolveWarpLanguage(resolved?.language)
        val lastIdx = states.lastIndex
        if (lastIdx >= 0 && states[lastIdx] == codeText && highlights[lastIdx] == hl && languages[lastIdx] == language) {
            beatToIdx[b] = lastIdx
        } else {
            beatToIdx[b] = states.size
            states += codeText
            highlights += hl
            languages += language
        }
    }
    if (states.isEmpty()) {
        states.add("")
        highlights.add(emptySet())
        languages.add(WarpKotlinLanguage)
    }
    return CodeStateTimeline(states, highlights, languages, beatToIdx)
}

internal fun resolveWarpLanguage(language: String?): WarpLanguage =
    when (language?.let(SyntaxLanguage::fromNameOrAlias)) {
        SyntaxLanguage.Kotlin, null -> WarpKotlinLanguage
        SyntaxLanguage.Xml -> WarpXmlLanguage
        SyntaxLanguage.Json -> WarpJsonLanguage
        SyntaxLanguage.Html -> WarpHtmlLanguage
        SyntaxLanguage.Css -> WarpCssLanguage
        SyntaxLanguage.JavaScript -> WarpJavaScriptLanguage
        SyntaxLanguage.TypeScript -> WarpTypeScriptLanguage
        SyntaxLanguage.Rust -> WarpRustLanguage
        SyntaxLanguage.Go -> WarpGoLanguage
        SyntaxLanguage.Python -> WarpPythonLanguage
        SyntaxLanguage.Toml -> WarpTomlLanguage
        SyntaxLanguage.Java -> WarpJavaLanguage
        SyntaxLanguage.C -> WarpCLanguage
        SyntaxLanguage.Cpp -> WarpCppLanguage
        SyntaxLanguage.Glsl -> WarpGlslLanguage
        SyntaxLanguage.Sksl -> WarpSkslLanguage
        SyntaxLanguage.Agsl -> WarpAgslLanguage
        SyntaxLanguage.Yaml -> WarpYamlLanguage
        SyntaxLanguage.Sql -> WarpSqlLanguage
        SyntaxLanguage.Shell -> WarpShellLanguage
        SyntaxLanguage.CSharp -> WarpCSharpLanguage
        SyntaxLanguage.Php -> WarpPhpLanguage
        SyntaxLanguage.Swift -> WarpSwiftLanguage
        SyntaxLanguage.Ruby -> WarpRubyLanguage
        SyntaxLanguage.Dart -> WarpDartLanguage
        SyntaxLanguage.Groovy -> WarpGroovyLanguage
        SyntaxLanguage.PowerShell -> WarpPowerShellLanguage
        SyntaxLanguage.Dockerfile -> WarpDockerfileLanguage
        SyntaxLanguage.Diff -> WarpDiffLanguage
        SyntaxLanguage.Markdown -> WarpMarkdownLanguage
        SyntaxLanguage.Protobuf -> WarpProtobufLanguage
        SyntaxLanguage.Hcl -> WarpHclLanguage
    }

internal fun resolveDocumentCodeTextStyle(
    theme: DeckTheme,
    colorResolver: DocumentColorResolver,
    fit: String?,
    density: Density,
    fontResolverHandle: Any? = null,
): TextStyle {
    val isCompact = fit == "compact"
    val fallback = if (isCompact) theme.typography.codeCompact else theme.typography.code
    val roles = colorResolver.themeSpec?.typography.orEmpty()
    val override = roles.forStyle(if (isCompact) "codeCompact" else "code")
    val base = if (override != null) {
        val fontSizeSp = override.size?.toStageSp(density) ?: fallback.fontSize
        // A text style throws for a negative line height, so it counts as none.
        val explicitLineHeight = override.lineHeight?.takeIf { it >= 0.0 }
        val lineHeightSp = when {
            explicitLineHeight != null -> if (explicitLineHeight < 6.0) {
                (explicitLineHeight * fontSizeSp.value.toDouble()).coerceAtLeast(0.0).sp
            } else {
                explicitLineHeight.toStageSp(density)
            }
            override.size != null -> (fontSizeSp.value * 1.35f).coerceAtLeast(0f).sp
            else -> fallback.lineHeight
        }
        fallback.copy(
            fontSize = fontSizeSp,
            lineHeight = lineHeightSp,
            fontWeight = override.weight?.let { FontWeight(it.coerceIn(1, 1000)) } ?: fallback.fontWeight,
            fontStyle = override.italic?.let { if (it) FontStyle.Italic else FontStyle.Normal } ?: fallback.fontStyle,
            letterSpacing = override.tracking?.toStageSp(density) ?: fallback.letterSpacing,
        )
    } else if (isCompact) {
        fallback.copy(fontSize = 18.sp, lineHeight = 26.sp)
    } else {
        fallback
    }
    val fontFamilyName = override?.font ?: roles.forStyle("code")?.font
    val axes = FontAxes.merge(roles.forStyle("code")?.axes.orEmpty(), override?.axes.orEmpty(), override?.weight)
    return resolveDocumentFontStyle(fontResolverHandle, fontFamilyName, base, axes)
}

/** The padding this code draws with: [default] where it has none of its own, blended while it changes. */
private fun CodePayload.drawnPadding(default: PaddingSpec?): PaddingSpec? {
    val blend = paddingBlend ?: return surface?.padding ?: default
    return interpolateDocumentPadding(blend.from ?: default, blend.to ?: default, blend.share)
}

internal fun computeFittedCodeStyle(
    diffList: List<DiffContents>,
    baseStyle: TextStyle,
    fit: String?,
    innerMaxWidthPx: Int,
    textMeasurer: androidx.compose.ui.text.TextMeasurer,
): TextStyle {
    if (fit != SHRINK_TO_WIDTH || innerMaxWidthPx == Int.MAX_VALUE) return baseStyle
    fun measureMaxRow(style: TextStyle): Int {
        var widest = 0
        for (diff in diffList) {
            for (row in diff.rows) {
                var rowW = 0
                for (st in row) {
                    if (st == WarpTokenState.Empty) continue
                    val t = st.content()
                    if (t.isEmpty()) continue
                    rowW += textMeasurer.measure(t, style = style, softWrap = false, maxLines = 1).size.width
                }
                if (rowW > widest) widest = rowW
            }
        }
        return widest
    }
    val naturalMax = measureMaxRow(baseStyle)
    if (naturalMax <= innerMaxWidthPx || naturalMax <= 0) return baseStyle
    fun styleAt(scale: Float): TextStyle = baseStyle.copy(
        fontSize = if (baseStyle.fontSize.isSp) (baseStyle.fontSize.value * scale).coerceAtLeast(6f).sp else baseStyle.fontSize,
        lineHeight = if (baseStyle.lineHeight.isSp) (baseStyle.lineHeight.value * scale).coerceAtLeast(8f).sp else baseStyle.lineHeight,
    )
    var scale = (innerMaxWidthPx.toFloat() / naturalMax.toFloat()).coerceIn(MIN_FITTED_CODE_SCALE, 1f)
    // The width of each token rounds up to a whole pixel, so a row of many tokens can still be a few pixels too wide.
    repeat(MAX_FIT_CORRECTIONS) {
        if (scale <= MIN_FITTED_CODE_SCALE) return styleAt(scale)
        val drawn = measureMaxRow(styleAt(scale))
        if (drawn <= innerMaxWidthPx) return styleAt(scale)
        scale = (scale * minOf(innerMaxWidthPx.toFloat() / drawn, FIT_CORRECTION_STEP)).coerceAtLeast(MIN_FITTED_CODE_SCALE)
    }
    return styleAt(scale)
}

/** The fit that makes the text of code smaller until its longest line fits. */
internal const val SHRINK_TO_WIDTH = "shrinkToWidth"

/** Code with the `shrinkToWidth` fit never gets smaller than this part of its size. */
private const val MIN_FITTED_CODE_SCALE = 0.6f

/** Each correction of a size that is still too wide takes off at least 0.5%: a smaller one can round to the same pixels. */
private const val FIT_CORRECTION_STEP = 0.995f

/** How often a `shrinkToWidth` size that is still too wide is corrected. One or two times are enough for most code. */
private const val MAX_FIT_CORRECTIONS = 8

private fun collectStableKeys(diff: DiffContents): Set<String> {
    val keys = HashSet<String>()
    for (row in diff.rows) {
        for (st in row) {
            st.docWarpStableKey()?.let { keys += it }
        }
    }
    return keys
}

private fun collectKeyRowMap(diff: DiffContents): Map<String, Int> {
    val map = HashMap<String, Int>()
    diff.rows.forEachIndexed { rowIdx, row ->
        for (st in row) {
            st.docWarpStableKey()?.let { map.putIfAbsent(it, rowIdx) }
        }
    }
    return map
}

private fun collectKeyTokenMap(diff: DiffContents): Map<String, Token> {
    val map = HashMap<String, Token>()
    for (st in diff.rows.flatten()) {
        st.docWarpStableKey()?.let { map.putIfAbsent(it, st.docResolveColorToken()) }
    }
    return map
}

internal fun Token.docStyleIn(palette: DeckCodePalette): SpanStyle = palette.styleForWarpScope(scope)

/** The token that colours this one. A word that stays takes the colour it has in the code it goes to. */
internal fun WarpTokenState.docResolveColorToken(): Token = when (this) {
    is WarpTokenState.Match -> current
    is WarpTokenState.Insert -> token
    is WarpTokenState.Delete -> token
    WarpTokenState.Empty -> error("State.Empty does not hold a token")
}

private fun WarpTokenState.Match.docSharedKey(rowIdx: Int, colIdx: Int): String =
    if (previous.hasKey() && current.hasKey()) {
        current.key()
    } else {
        "DocWarpMatch($previousIdx->$currentIdx@$rowIdx:$colIdx)"
    }

private fun WarpTokenState.docWarpStableKey(): String? = when (this) {
    is WarpTokenState.Match -> if (current.hasKey()) current.key() else null
    is WarpTokenState.Insert -> if (token.hasKey()) token.key() else null
    is WarpTokenState.Delete -> if (token.hasKey()) token.key() else null
    WarpTokenState.Empty -> null
}
