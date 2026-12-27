package dev.sebastiano.ciacola.document.render

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import dev.bnorm.storyboard.text.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Composer
import androidx.compose.runtime.currentComposer
import androidx.compose.runtime.internal.ComposableLambda
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.RememberObserver
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import dev.bnorm.storyboard.easel.LocalExportEmittedFrameIndex
import dev.bnorm.storyboard.easel.LocalExportFps
import dev.sebastiano.ciacola.document.DeckClock
import dev.sebastiano.ciacola.document.DocumentSpecimenScope
import dev.sebastiano.ciacola.document.RenderPurpose
import dev.sebastiano.ciacola.document.SpecimenCodeReloads
import dev.sebastiano.ciacola.document.SpecimenDeclaration
import dev.sebastiano.ciacola.document.SpecimenFailures
import dev.sebastiano.ciacola.document.SpecimenPayload
import dev.sebastiano.ciacola.document.SpecimenResolution
import dev.sebastiano.ciacola.document.SpecimenScope
import dev.sebastiano.ciacola.document.TrackHandle
import dev.sebastiano.ciacola.theme.DeckTheme
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.serialization.json.JsonElement

/**
 * Identifies a specimen instance on a specific slide for contiguous `magicMove`-chain
 * `movableContentOf` ownership across transitions.
 */
@Immutable
internal data class MovableSpecimenKey(
    val slideId: String,
    val nodeId: String,
    val ref: String,
)

/**
 * Mount-local pool of `movableContentOf` slots remembered inside [DocumentStageHostDecorator]
 * (inside `Easel`'s `key(scrubEpoch)`).
 *
 * Keeping the pool mount-local (rather than on [RenderSession]) ensures:
 * 1. Live `magicMove` travel across `SceneA <-> Overlay <-> SceneB` shares ONE live slot (`mounts == 1`,
 *    `remember` preserved).
 * 2. Cold seeks (`rebuildScene = true` -> `scrubEpoch++`) recreate the pool from scratch so `remember`
 *    genuinely resets while [RenderSession.retained] survives.
 * 3. Concurrent animated mounts sharing a [RenderSession] never dual-invoke the same movable slot.
 */
@Stable
internal class MovableSpecimenSlotPool {
    private val slots = mutableMapOf<String, @Composable (@Composable () -> Unit) -> Unit>()
    private val lastKnownSizes = mutableMapOf<Pair<String, String>, IntSize>()

    fun slot(slotKey: String): @Composable (@Composable () -> Unit) -> Unit =
        slots.getOrPut(slotKey) {
            movableContentOf { content: @Composable () -> Unit ->
                content()
            }
        }

    fun recordSize(slideId: String, nodeId: String, widthPx: Int, heightPx: Int) {
        if (widthPx > 0 && heightPx > 0) {
            lastKnownSizes[slideId to nodeId] = IntSize(widthPx, heightPx)
        }
    }

    fun lastKnownSize(slideId: String, nodeId: String): IntSize? =
        lastKnownSizes[slideId to nodeId]
}

internal val LocalMovableSpecimenSlotPool =
    compositionLocalOf<MovableSpecimenSlotPool?> { null }

/**
 * The deck's font resolver handle while specimen content composes, or `null` when the document
 * declares no fonts. Desktop text helpers such as `VariableAxisText` read it to reach the deck's
 * bundled faces.
 */
val LocalSpecimenFontResolverHandle =
    compositionLocalOf<Any?> { null }

@Composable
internal fun DocumentSpecimenPayloadView(
    nodeId: String,
    interactive: String?,
    payload: SpecimenPayload,
    fromParams: Map<String, JsonElement>,
    toParams: Map<String, JsonElement>?,
    paramProgress: Float,
    trackProgress: (TrackHandle) -> Float,
    ctx: DocumentNodeRenderContext,
    modifier: Modifier,
    isTravelling: Boolean = false,
    clockProvider: (() -> DeckClock)? = null,
    evalParamProvider: (() -> Triple<Map<String, JsonElement>, Map<String, JsonElement>?, Float>)? = null,
    trackProgressProvider: (() -> (TrackHandle) -> Float)? = null,
) {
    // Reading the generation subscribes this view to code reloads, so it recomposes (before the
    // specimen content inside it) and swaps a declaration from older code for the rebuilt one.
    val entry = when (
        val resolution = SpecimenCodeReloads.resolve(ctx.config.specimens, payload.ref, SpecimenCodeReloads.generation)
    ) {
        is SpecimenResolution.Ready -> resolution.declaration
        SpecimenResolution.Missing -> {
            MissingSpecimenPlaceholder(
                ref = payload.ref,
                theme = ctx.theme,
                modifier = modifier,
            )
            return
        }
        is SpecimenResolution.Stale -> {
            SpecimenNoticeCard(
                title = "Reloading specimen",
                detail = resolution.id,
                accent = ctx.theme.colors.warning,
                theme = ctx.theme,
                modifier = modifier,
            )
            return
        }
    }

    val chainSlotKey = ctx.movableSpecimenSlotKeys[MovableSpecimenKey(ctx.slide.id, nodeId, payload.ref)]
    val retainedNamespace = if (chainSlotKey != null) {
        "specimen:$chainSlotKey"
    } else {
        "specimen:${ctx.slide.id}/$nodeId/${payload.ref}"
    }

    // Only loops need the clock. The export takes a specimen that reads it for one that moves.
    val needsExportClock = ctx.session.purpose == RenderPurpose.Video && entry.loops.isNotEmpty()
    val emitted = if (needsExportClock) LocalExportEmittedFrameIndex.current else null
    val fps = if (ctx.session.purpose == RenderPurpose.Video) LocalExportFps.current else null
    val specimenScope = DocumentSpecimenScope(
        slideId = ctx.slide.id,
        nodeId = nodeId,
        specimenRef = payload.ref,
        session = ctx.session,
        clock = ctx.structuralClock,
        beatsCount = ctx.slide.beats.size.coerceAtLeast(1),
        fromParams = fromParams,
        toParams = toParams,
        paramProgress = paramProgress,
        trackProgressProvider = if (trackProgressProvider != null) {
            { handle -> trackProgressProvider().invoke(handle) }
        } else {
            trackProgress
        },
        emittedFrameIndex = emitted,
        exportFps = fps,
        theme = ctx.theme,
        palette = ctx.slidePalette,
        effectiveBackground = ctx.effectiveSolidBg,
        fontScale = ctx.config.fontScale,
        reducedMotion = ctx.reducedMotion,
        resolveColorToken = { token -> ctx.colorResolver.resolveOrNull(token) },
        retainedNamespace = retainedNamespace,
        clockProvider = clockProvider ?: ctx.clockProvider,
        evalParamProvider = evalParamProvider,
    )

    val slotPool = LocalMovableSpecimenSlotPool.current
    if (ctx.isGhostSubtree) {
        // Ghost specimen in SceneA/SceneB during Cross(A, B): never invoke movableContentOf slot
        // or specimen content (Overlay owns the single live instance), preserving layout size.
        val lastKnown = slotPool?.lastKnownSize(ctx.slide.id, nodeId)
        val ghostMod = if (lastKnown != null) {
            val density = LocalDensity.current
            modifier.defaultMinSize(
                minWidth = lastKnown.width.toDouble().toStageDp(density),
                minHeight = lastKnown.height.toDouble().toStageDp(density),
            )
        } else {
            modifier
        }
        Box(modifier = ghostMod)
        return
    }

    val failure = if (SpecimenCodeReloads.isHotReloadSession) SpecimenFailures.failureFor(entry) else null
    if (failure != null) {
        SpecimenNoticeCard(
            title = "Specimen failed: ${failure.exceptionType}",
            detail = failure.specimenId,
            accent = ctx.theme.colors.danger,
            theme = ctx.theme,
            modifier = modifier,
        )
        return
    }

    if (entry.loops.isNotEmpty() && ctx.session.purpose != RenderPurpose.Still) {
        val mountedIds = remember(payload.ref, ctx.slide.id, nodeId, entry.loops) {
            entry.loops.map { it.loopId(payload.ref, ctx.slide.id, nodeId) }
        }
        val stillSegment = if (ctx.isAnimatedMount) null else ctx.structuralClock.segment
        remember(ctx.session, mountedIds, stillSegment) {
            mountedIds.forEach { ctx.session.onLoopMounted(it, stillSegment) }
            object : RememberObserver {
                override fun onRemembered() = Unit
                override fun onForgotten() {
                    mountedIds.forEach { ctx.session.onLoopUnmounted(it) }
                }
                override fun onAbandoned() {
                    mountedIds.forEach { ctx.session.onLoopUnmounted(it) }
                }
            }
        }
    }

    val keyboardController = ctx.config.keyboardController ?: LocalDocumentKeyboardController.current
    val focusRequester = remember(nodeId) { FocusRequester() }
    val interactiveMod = modifier.documentInteractiveKeyboardNode(
        slideId = ctx.slide.id,
        nodeId = nodeId,
        interactive = interactive,
        controller = keyboardController,
        focusRequester = focusRequester,
        onSelectNode = ctx.config.onNodeClick,
        onDoubleClickNode = ctx.config.onNodeDoubleClick,
    )

    val recordSizeMod = if (slotPool != null && !isTravelling) {
        interactiveMod.onSizeChanged { sz ->
            slotPool.recordSize(ctx.slide.id, nodeId, sz.width, sz.height)
        }
    } else {
        interactiveMod
    }
    val useMovable = ctx.isAnimatedMount && !ctx.reducedMotion && chainSlotKey != null && slotPool != null
    Box(modifier = recordSizeMod) {
        CompositionLocalProvider(LocalSpecimenFontResolverHandle provides ctx.fontResolverHandle) {
            if (useMovable) {
                val slot = slotPool.slot(chainSlotKey)
                slot {
                    SpecimenContent(entry, specimenScope)
                }
            } else {
                SpecimenContent(entry, specimenScope)
            }
        }
    }
}

/**
 * Composes [entry]'s content. In a hot-reload run it also reports a throwing specimen to
 * [SpecimenFailures] and then rethrows, so Compose handles the error exactly as before.
 *
 * The content is invoked through its compiled `(scope, composer, changed)` form, the same call the
 * compiler emits for `entry.content(scope)`. The catch block never swallows the error, so no group
 * is left open in the slot table: Compose still aborts the whole recomposition and keeps the last
 * applied tree.
 */
@Composable
private fun SpecimenContent(entry: SpecimenDeclaration, scope: SpecimenScope) {
    if (!SpecimenCodeReloads.isHotReloadSession) {
        entry.content(scope)
        return
    }
    // The content lambda can also recompose on its own, without this wrapper. Track what is on
    // screen so a failure there can still be matched to its specimen (see SpecimenFailures.attribute).
    DisposableEffect(entry) {
        SpecimenFailures.onMounted(entry)
        onDispose { SpecimenFailures.onUnmounted(entry) }
    }
    val composer = currentComposer
    val compiled: Any = entry.content
    try {
        if (compiled is ComposableLambda) {
            // Kotlin's function-type cast rejects ComposableLambdaImpl (its arity check), so call the
            // compiler's own interface directly.
            compiled.invoke(scope, composer, 0)
        } else {
            @Suppress("UNCHECKED_CAST")
            (compiled as (SpecimenScope, Composer, Int) -> Unit)(scope, composer, 0)
        }
    } catch (error: Throwable) {
        if (error !is CancellationException) SpecimenFailures.report(entry, error)
        throw error
    }
}

/** Small stage card shown in place of a specimen that is reloading or that failed. */
@Composable
private fun SpecimenNoticeCard(
    title: String,
    detail: String,
    accent: Color,
    theme: DeckTheme,
    modifier: Modifier,
) {
    Box(
        modifier = modifier
            .background(theme.colors.surface, RoundedCornerShape(10.dp))
            .border(1.5.dp, accent, RoundedCornerShape(10.dp))
            .padding(12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(text = title, style = theme.typography.caption, color = accent)
            Text(text = detail, style = theme.typography.caption, color = theme.colors.muted)
        }
    }
}

@Composable
private fun MissingSpecimenPlaceholder(
    ref: String,
    theme: DeckTheme,
    modifier: Modifier,
) {
    val label = if (ref.startsWith("todo.video")) {
        "Video placeholder ($ref)"
    } else {
        "Missing specimen: $ref"
    }
    Box(
        modifier = modifier
            .background(theme.colors.surface, RoundedCornerShape(10.dp))
            .border(1.5.dp, theme.colors.warning, RoundedCornerShape(10.dp))
            .padding(12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = theme.typography.caption,
            color = theme.colors.warning,
        )
    }
}
