package dev.sebastiano.ciacola.document

import androidx.compose.animation.core.Transition
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import dev.bnorm.storyboard.Frame
import dev.bnorm.storyboard.Storyboard
import dev.bnorm.storyboard.easel.Animatic
import dev.bnorm.storyboard.easel.LocalExportEmittedFrameIndex
import dev.bnorm.storyboard.easel.LocalExportFps
import dev.bnorm.storyboard.easel.LocalStoryboardTransition
import dev.sebastiano.ciacola.inspector.stageInteractive
import dev.sebastiano.ciacola.sim.PlayheadSlideTiming
import dev.sebastiano.ciacola.theme.DeckTheme
import dev.sebastiano.ciacola.theme.SlidePalette
import kotlin.math.PI
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.serialization.json.JsonElement

/**
 * Per-mount render session owning:
 * - explicit [purpose] (`Present`, `Still`, or `Video` — never inferred from `SceneMode`);
 * - the document source (live [DeckDocumentStore.document] for `Present`; an immutable frozen
 *   snapshot taken at session creation for `Still` and `Video`);
 * - an isolated [retained] store empty at creation that survives cold seeks (`scrubEpoch++`) within
 *   this mount and never leaks across sessions;
 * - an isolated `movableContentOf` slot cache for cross-slide specimen handoffs;
 * - the single loop-time producer; and
 * - mount-local root transition binding so `Storyboard.sceneZIndex`, scene renderers, and the
 *   decorator all read the exact same [DeckClock] before sibling z-index ordering runs.
 */
@Stable
class RenderSession private constructor(
    val purpose: RenderPurpose,
    private val documentProvider: () -> DeckDocument,
    private val freeClockMillis: () -> Long,
    private val masterPlayheadMillis: () -> Long?,
    private val subCompositionScrubMillis: (loopId: String) -> Long?,
    private val loopActivationOriginMillis: (loopId: String, rawMs: Long) -> Long?,
    private val playheadResting: () -> Boolean = { false },
    private val playheadSlideTimingProvider: (slideId: String) -> PlayheadSlideTiming? = { null },
    private val capturesTimelineMoments: Boolean = false,
    private val heldRestOriginMillis: () -> Long? = { null },
) {
    /**
     * True while the Timeline (or Studio) drives this session's time instead of the free-running
     * show clock, so time-based renderers should show the deterministic frame for the playhead.
     */
    val isPlayheadControlled: Boolean
        get() = masterPlayheadMillis() != null

    /**
     * True while the playhead drives this session and moves: Timeline scrubbing, a gesture, or
     * Timeline playback. Simulations then show the deterministic frame for the playhead. While a
     * controlled playhead rests (Studio Edit with nothing moving), they run live as in show mode.
     * Also true for a capture of single Timeline moments, which has no running clock.
     */
    val isPlayheadSeeking: Boolean
        get() = capturesTimelineMoments || (isPlayheadControlled && !playheadResting())

    /**
     * Where the controlled playhead is on [slideId] and when that slide's beats start on the
     * Timeline, or `null` when the playhead does not drive this session or the slide's timing is
     * unknown.
     */
    fun playheadSlideTiming(slideId: String): PlayheadSlideTiming? =
        if (isPlayheadControlled || capturesTimelineMoments) playheadSlideTimingProvider(slideId) else null

    /**
     * Current document rendered by this session (live for [RenderPurpose.Present], frozen
     * otherwise), with reprise slides filled in from their hubs (see [ZoomNavigation]).
     */
    val document: DeckDocument
        get() {
            val raw = documentProvider()
            if (raw !== lastRawDocument) {
                lastRawDocument = raw
                lastRenderedDocument = ZoomNavigation.resolveReprises(raw)
            }
            return lastRenderedDocument ?: raw
        }

    private var lastRawDocument: DeckDocument? = null
    private var lastRenderedDocument: DeckDocument? = null

    /**
     * The slides of [document] that are not skipped, filtered once per document instead of once
     * per call (clocks and scene stacking read this in every frame).
     */
    val nonSkippedSlides: List<SlideSpec>
        get() = nonSkippedSlidesOf(document)

    /** Same as [nonSkippedSlides], for a [doc] that the caller already read from [document]. */
    fun nonSkippedSlidesOf(doc: DeckDocument): List<SlideSpec> {
        // One field holds the document and its list, so a reader never pairs a list with the
        // wrong document.
        val cached = lastNonSkipped
        if (cached != null && cached.first === doc) return cached.second
        return doc.slides.filterNot { it.skipped }.also { lastNonSkipped = doc to it }
    }

    private var lastNonSkipped: Pair<DeckDocument, List<SlideSpec>>? = null

    private val retainedStore = mutableMapOf<String, Any>()
    private val movableSlots = mutableMapOf<String, @Composable (@Composable () -> Unit) -> Unit>()
    private val mountedLoopCounts = HashMap<String, Int>()
    private val mountedLoopOrigins = HashMap<String, Long>()
    private val mountedLoopOriginSlides = HashMap<String, String>()
    private val mountedLoopOriginStarts = HashMap<String, LoopStartSpec?>()

    /** Where the slide that shows each loop rests, for loops on a still mount. See [loopSegment]. */
    private val stillLoopSegments = HashMap<String, DocSegment>()
    private var lastPresentClockDomain: PresentClockDomain? = null

    /**
     * Each mounted loop's last time since its activation origin, before its start delay is taken off.
     * It is negative or below the delay while the delay still runs, so a switch to the free clock
     * carries on both the progress and any delay that is left.
     */
    private val lastLoopActivationAge = HashMap<String, Long>()

    private enum class PresentClockDomain {
        MasterPlayhead,
        FreeClock,
    }

    @Volatile
    private var boundRootTransition: Transition<out Animatic.State<*>>? = null

    /**
     * Binds this session to the current mount's root [Animatic] transition inside
     * `Storyboard.decorator` BEFORE `scenesContent()` invokes `DeterministicStateHost` and
     * `sceneZIndex`. Passing `null` (e.g. inside `ScenePreview`) clears the binding.
     */
    fun bindRootTransition(transition: Transition<out Animatic.State<*>>?) {
        boundRootTransition = transition
    }

    /**
     * Unbinds [expected] when a mount leaves composition, leaving any newer mount's binding
     * untouched.
     */
    fun unbindRootTransition(expected: Transition<out Animatic.State<*>>) {
        if (boundRootTransition === expected) {
            boundRootTransition = null
        }
    }

    /**
     * Composable helper called at the top of a document `Storyboard.decorator` to bind this
     * session to [LocalStoryboardTransition] before `scenesContent()` runs and cleanly unbind on
     * disposal.
     */
    @Composable
    fun BindMountTransition() {
        val rootTransition = LocalStoryboardTransition.current ?: return
        remember(this, rootTransition) {
            bindRootTransition(rootTransition)
            rootTransition
        }
        DisposableEffect(this, rootTransition) {
            bindRootTransition(rootTransition)
            onDispose {
                unbindRootTransition(rootTransition)
            }
        }
    }

    /**
     * Computes this mount's current [DeckClock] from the bound root transition (or falls back to
     * [fallbackSlide]/[fallbackFrame] on a still mount).
     */
    fun currentClock(
        fallbackSlide: SlideSpec? = null,
        fallbackFrame: Frame<Int> = Frame.Value(0),
    ): DeckClock {
        val nonSkipped = nonSkippedSlides
        val root = boundRootTransition?.rootSegment()
        if (root != null) {
            return DeckClock.fromRootSegment(root, nonSkipped)
        }
        val slide = fallbackSlide ?: nonSkipped.firstOrNull()
        return if (slide != null) {
            DeckClock.fromStillFrame(slide, fallbackFrame)
        } else {
            DeckClock(DocSegment.Rest("", 0), 0f, 0f)
        }
    }

    /**
     * Computes this mount's structural [DeckClock] from the bound root transition without reading
     * per-frame `playTimeNanos` (or falls back to [fallbackSlide]/[fallbackFrame] on a still mount).
     */
    private fun currentStructuralClock(
        fallbackSlide: SlideSpec? = null,
        fallbackFrame: Frame<Int> = Frame.Value(0),
    ): DeckClock {
        val nonSkipped = nonSkippedSlides
        val root = boundRootTransition?.rootSegmentStructure()
        if (root != null) {
            return DeckClock.fromRootSegment(root, nonSkipped)
        }
        val slide = fallbackSlide ?: nonSkipped.firstOrNull()
        return if (slide != null) {
            DeckClock.fromStillFrame(slide, fallbackFrame)
        } else {
            DeckClock(DocSegment.Rest("", 0), 0f, 0f)
        }
    }

    /**
     * Non-composable `sceneZIndex` callback suitable for `Storyboard.build(sceneZIndex = ...)` or
     * `Easel(..., sceneZIndex = ...)`. Reads this session's mount-local bound root transition on
     * demand and honors theme default transitions plus [reducedMotion] collapse so sibling
     * stacking matches the host decorator's compositor rules.
     */
    fun sceneZIndexFor(
        index: Storyboard.Index,
        themeName: String? = null,
        reducedMotion: Boolean = false,
    ): Float {
        val doc = document
        val nonSkipped = nonSkippedSlidesOf(doc)
        val slide = nonSkipped.getOrNull(index.sceneIndex) ?: return index.sceneIndex.toFloat()
        val clock = currentStructuralClock(fallbackSlide = slide, fallbackFrame = Frame.Value(index.frameIndex.coerceAtLeast(0)))
        val effectiveThemeName = themeName ?: doc.defaultTheme
        val themeTransition = (effectiveThemeName?.let { doc.themes[it] } ?: doc.themes.values.firstOrNull())
            ?.motion?.transition
        return CrossSlideGeometry.sceneZIndex(
            slideIndex = index.sceneIndex,
            slideId = slide.id,
            clock = clock,
        ) { slideId ->
            val s = nonSkipped.firstOrNull { it.id == slideId }
            val eff = s?.transition ?: themeTransition
            if (reducedMotion && eff != null && eff.type != TransitionType.None && eff.type != TransitionType.FadeThroughColor) {
                TransitionSpec(type = TransitionType.Dissolve)
            } else {
                eff
            }
        }
    }

    /**
     * Returns the per-beat hold duration callback for `StoryboardVideoExporter`.
     * Uses the beat's `autoAdvanceMs` when present, else [defaultHoldMs].
     */
    fun holdDurationForState(
        index: Storyboard.Index,
        defaultHoldMs: Long = 400L,
    ): Duration {
        val nonSkipped = nonSkippedSlides
        val slide = nonSkipped.getOrNull(index.sceneIndex)
        val beatMs = slide?.beats?.getOrNull(index.frameIndex)?.autoAdvanceMs?.toLong()
        return (beatMs ?: defaultHoldMs).coerceAtLeast(0L).milliseconds
    }

    /**
     * Returns or lazily initializes a session-scoped retained value keyed by [key].
     */
    @Suppress("UNCHECKED_CAST")
    fun <T : Any> getOrPutRetained(key: String, init: () -> T): T {
        val existing = retainedStore[key]
        if (existing != null) return existing as T
        val created = init()
        retainedStore[key] = created
        return created
    }

    /** Returns `true` if [key] is currently populated in this session's isolated `retained` store. */
    fun hasRetained(key: String): Boolean = key in retainedStore

    /** Returns the retained value for [key] without creating it, or `null`. */
    @Suppress("UNCHECKED_CAST")
    fun <T : Any> retainedOrNull(key: String): T? = retainedStore[key] as T?

    /**
     * Session whose animated-image playheads this session's still mounts show instead of their
     * poster frame (the presenter's `Current` preview mirrors the stage). Set once at creation.
     */
    var clipMirrorSource: RenderSession? = null

    /**
     * Whether looping emphasis builds keep playing while a beat is held. Presenter previews turn it
     * off so they show the settled frame. Set once at creation.
     */
    var playsHeldLoops: Boolean = true

    private var heldRest: DocSegment.Rest? = null
    private var heldRestOriginMs: Long = 0L

    /** Whether [beat] of [slideId] is the last beat that was held live and is still counted. */
    fun holdsRest(slideId: String, beat: Int): Boolean = heldRest?.let { it.slideId == slideId && it.beat == beat } == true

    /** Ends the count of the held rest, unless [segment] rests on its slide or is the transition that leaves it. */
    fun releaseHeldRest(segment: DocSegment) {
        val slideId = when (segment) {
            is DocSegment.Rest -> segment.slideId
            is DocSegment.Cross -> segment.fromSlideId
            else -> null
        }
        if (heldRest?.slideId != slideId) heldRest = null
    }

    /**
     * Milliseconds the rest [segment] has been held live, measured from the first frame that saw
     * it, so looping emphasis builds keep playing. The transition that leaves the held slide goes on
     * with the same count, so its loops do not jump. `null` in any other segment, on stills,
     * during Timeline scrubbing, with [ambientLoopsPaused], or when [playsHeldLoops] is off.
     * Video export counts from emitted frames, so every export plays the same frames. A session made with
     * its own origin for held rests ([forVideo]) counts from there, whatever it showed before.
     */
    fun heldRestMillis(
        segment: DocSegment,
        emittedFrameIndex: Long? = null,
        exportFps: Int? = null,
        ambientLoopsPaused: Boolean = false,
    ): Long? {
        releaseHeldRest(segment)
        val rest = segment as? DocSegment.Rest ?: heldRest ?: return null
        val leaves = segment !is DocSegment.Rest
        // Captures of single Timeline moments show a transition as Timeline scrubbing does.
        if (!playsHeldLoops || (leaves && capturesTimelineMoments)) return null
        val raw = when (purpose) {
            RenderPurpose.Still -> return null
            RenderPurpose.Video -> {
                if (emittedFrameIndex == null || exportFps == null || exportFps <= 0) return null
                (emittedFrameIndex * 1000L) / exportFps.toLong()
            }
            RenderPurpose.Present -> {
                if (leaves && isPlayheadControlled) heldRest = null
                if (ambientLoopsPaused || isPlayheadControlled) return null
                freeClockMillis()
            }
        }
        if (leaves) return (raw - heldRestOriginMs).takeIf { it >= 0L }
        val givenOriginMs = heldRestOriginMillis()
        if (givenOriginMs != null || heldRest != rest || raw < heldRestOriginMs) {
            heldRest = rest
            heldRestOriginMs = givenOriginMs ?: raw
        }
        return (raw - heldRestOriginMs).coerceAtLeast(0L)
    }

    /**
     * Returns a stable `movableContentOf` wrapper keyed by [slotKey] (typically
     * `"$nodeId:$specimenRef"`) for exclusive single-owner cross-slide handoffs.
     */
    fun movableSlot(slotKey: String): @Composable (@Composable () -> Unit) -> Unit =
        movableSlots.getOrPut(slotKey) {
            movableContentOf { body: @Composable () -> Unit -> body() }
        }

    /** Effective loop period in ms, honouring `document.loopPeriodsMs[loopId]` overrides. */
    fun effectiveLoopPeriodMs(loopId: String, declaredPeriodMs: Long): Long {
        val override = document.loopPeriodsMs[loopId]
        return (override ?: declaredPeriodMs).coerceAtLeast(1L)
    }

    /** Effective trailing pause in ms, honouring `document.loopConfigs[loopId].pauseMs` overrides. */
    fun effectiveLoopPauseMs(
        loopId: String,
        declaredPauseMs: Long,
        effectivePeriodMs: Long,
    ): Long {
        val raw = document.loopConfigs[loopId]?.pauseMs ?: declaredPauseMs
        return raw.coerceIn(0L, (effectivePeriodMs - 1L).coerceAtLeast(0L))
    }

    /** Effective loop repetition count (`null` = infinite), honouring `document.loopConfigs[loopId].iterations`. */
    fun effectiveLoopIterations(loopId: String, declaredIterations: Int?): Int? =
        LoopConfigSpec.resolveIterations(document.loopConfigs[loopId], declaredIterations)

    /**
     * Records a live specimen mount declaring [loopId] (ref-counted across cross-slide transitions).
     *
     * A still mount, such as a Presenter preview, has no root transition that tells which slide and
     * step it shows. It passes them as [stillSegment], so the loop's start is checked against them.
     */
    fun onLoopMounted(loopId: String, stillSegment: DocSegment? = null) {
        if (stillSegment != null) stillLoopSegments[loopId] = stillSegment
        mountedLoopCounts[loopId] = (mountedLoopCounts[loopId] ?: 0) + 1
    }

    /** Releases a live specimen mount declaring [loopId], resetting its activation origin once unmounted everywhere. */
    fun onLoopUnmounted(loopId: String) {
        val next = (mountedLoopCounts[loopId] ?: 0) - 1
        if (next <= 0) {
            mountedLoopCounts.remove(loopId)
            stillLoopSegments.remove(loopId)
            forgetLoopOrigin(loopId)
        } else {
            mountedLoopCounts[loopId] = next
        }
    }

    /** Returns `true` while at least one live specimen declaring [loopId] is currently mounted. */
    fun isLoopMounted(loopId: String): Boolean = (mountedLoopCounts[loopId] ?: 0) > 0

    /** Returns `true` while any live specimen with a declared loop is currently mounted. */
    fun hasAnyMountedLoops(): Boolean = mountedLoopCounts.isNotEmpty()

    private fun currentPresentRawMillis(): Long {
        val masterMs = masterPlayheadMillis()
        val domain = if (masterMs != null) PresentClockDomain.MasterPlayhead else PresentClockDomain.FreeClock
        val rawMs = masterMs ?: freeClockMillis()
        if (lastPresentClockDomain != null && lastPresentClockDomain != domain) {
            // Timestamps do not carry across clock domains, so the origins are dropped. On a switch
            // to the free clock (a scrub released, playback stopped), each mounted loop is re-based
            // so it carries on from the progress it had instead of jumping back to its start.
            val carried = if (domain == PresentClockDomain.FreeClock) HashMap(lastLoopActivationAge) else emptyMap()
            mountedLoopOrigins.clear()
            mountedLoopOriginSlides.clear()
            mountedLoopOriginStarts.clear()
            lastLoopActivationAge.clear()
            for ((loopId, age) in carried) {
                if ((mountedLoopCounts[loopId] ?: 0) <= 0) continue
                val start = document.loopConfigs[loopId]?.start?.takeUnless { it.isDefault }
                mountedLoopOrigins[loopId] = rawMs - age
                // Not always the slide on stage: a loop carried over from an earlier slide began there,
                // so its start must not stop it here.
                mountedLoopOriginSlides[loopId] = document.loopRunStartSlideId(loopSegment(loopId).loopStartSlideId(), loopId)
                mountedLoopOriginStarts[loopId] = start
            }
        }
        lastPresentClockDomain = domain
        return rawMs
    }

    /** The segment that decides whether [loopId] has started: the root transition's, or the still mount's own. */
    private fun loopSegment(loopId: String): DocSegment {
        val still = if (boundRootTransition == null) stillLoopSegments[loopId] else null
        return still ?: currentStructuralClock().segment
    }

    private fun forgetLoopOrigin(loopId: String) {
        lastLoopActivationAge.remove(loopId)
        mountedLoopOrigins.remove(loopId)
        mountedLoopOriginSlides.remove(loopId)
        mountedLoopOriginStarts.remove(loopId)
    }

    private fun elapsedLoopSinceActivation(loopId: String, rawMs: Long): Long {
        val explicitOrigin = loopActivationOriginMillis(loopId, rawMs)
        if (explicitOrigin != null) {
            if ((mountedLoopCounts[loopId] ?: 0) > 0) {
                // The explicit origin already includes the start delay, so add it back for the age.
                val delay = document.loopConfigs[loopId]?.start?.takeUnless { it.isDefault }?.effectiveDelayMs ?: 0L
                lastLoopActivationAge[loopId] = rawMs - explicitOrigin + delay
            }
            return (rawMs - explicitOrigin).coerceAtLeast(0L)
        }
        if ((mountedLoopCounts[loopId] ?: 0) > 0) {
            val start = document.loopConfigs[loopId]?.start?.takeUnless { it.isDefault }
            if (loopId in mountedLoopOrigins && mountedLoopOriginStarts[loopId] != start) {
                // The start was edited while the loop runs: drop its activation so the new start applies.
                forgetLoopOrigin(loopId)
            }
            var startSlideId: String? = null
            if (start != null) {
                val segment = loopSegment(loopId)
                startSlideId = segment.loopStartSlideId()
                // A loop carried over from an earlier slide keeps running; a loop that starts on this
                // slide holds its first frame (and drops its origin, for a step back) until its start.
                val startsHere = mountedLoopOrigins[loopId] == null || mountedLoopOriginSlides[loopId] == startSlideId
                if (startsHere && !start.isReached(segment, document.slides)) {
                    forgetLoopOrigin(loopId)
                    return 0L
                }
            }
            val existing = mountedLoopOrigins[loopId]
            val origin = if (existing == null || rawMs < existing) {
                mountedLoopOrigins[loopId] = rawMs
                // Record where and under which start the loop began, for every loop, so a later
                // start edit or a step back on the same slide can tell it from a carried-over loop.
                mountedLoopOriginSlides[loopId] = startSlideId ?: loopSegment(loopId).loopStartSlideId()
                mountedLoopOriginStarts[loopId] = start
                rawMs
            } else {
                existing
            }
            lastLoopActivationAge[loopId] = rawMs - origin
            return (rawMs - origin - (start?.effectiveDelayMs ?: 0L)).coerceAtLeast(0L)
        }
        return rawMs
    }

    /**
     * How far through its cycle a still shows [loopId]: a quarter, which is a typical moment of a
     * running loop. A loop that has not reached its own start at [segment] shows its first frame, as on
     * the stage. A loop that already ran on the slide before does not wait. The start delay does not
     * count, because a still has no clock. Without a [segment] the start is unknown and does not count.
     */
    private fun stillLoopFraction(loopId: String, segment: DocSegment?): Double {
        val start = document.loopConfigs[loopId]?.start
        val waits = start != null && segment != null &&
            !start.isReached(segment, document.slides) &&
            !document.carriesLoopInto(segment.loopStartSlideId(), loopId)
        return if (waits) 0.0 else 0.25
    }

    /**
     * Normalized active loop progress in `[0.0, 1.0]`: sweeps cleanly from `0.0` to `1.0` across
     * the active band `[0, period - pause)` and holds at `1.0` across any trailing pause band or
     * settled finite repetition end (`0.0` during Video measurement passes). [RenderPurpose.Still]
     * has no clock: it gives `0.25`, or `0.0` when the loop still waits for its start at
     * [stillSegment] (see [stillLoopFraction]).
     *
     * [stillSegment] is where the slide that shows the loop rests. One Still session can draw several
     * slides and steps, so each caller passes its own. Other purposes ignore it.
     */
    fun loopActiveFraction(
        loopId: String,
        declaredPeriodMs: Long,
        emittedFrameIndex: Long? = null,
        exportFps: Int? = null,
        declaredPauseMs: Long = 0L,
        declaredIterations: Int? = null,
        stillSegment: DocSegment? = null,
    ): Double {
        val period = effectiveLoopPeriodMs(loopId, declaredPeriodMs)
        val pause = effectiveLoopPauseMs(loopId, declaredPauseMs, period)
        val activeMs = (period - pause).coerceAtLeast(1L)
        val iterations = effectiveLoopIterations(loopId, declaredIterations)

        fun fractionForCycleMs(msInCycle: Long): Double =
            if (pause > 0L && msInCycle >= activeMs) 1.0 else (msInCycle.toDouble() / activeMs.toDouble()).coerceIn(0.0, 1.0)

        fun resolveFraction(rawMs: Long): Double {
            val elapsedMs = elapsedLoopSinceActivation(loopId, rawMs)
            if (iterations != null && iterations > 0 && elapsedMs >= 0L) {
                val maxTotalMs = period * iterations.toLong()
                if (elapsedMs >= maxTotalMs) return 1.0
            }
            return fractionForCycleMs(positiveMod(elapsedMs, period))
        }

        return when (purpose) {
            RenderPurpose.Still -> stillLoopFraction(loopId, stillSegment)
            RenderPurpose.Video -> {
                if (emittedFrameIndex == null || exportFps == null || exportFps <= 0) {
                    0.0
                } else {
                    resolveFraction((emittedFrameIndex * 1000L) / exportFps.toLong())
                }
            }

            RenderPurpose.Present -> {
                val subScrub = subCompositionScrubMillis(loopId)
                if (subScrub != null) {
                    val clamped = subScrub.coerceIn(0L, period)
                    if (clamped >= activeMs) 1.0 else (clamped.toDouble() / activeMs.toDouble()).coerceIn(0.0, 1.0)
                } else {
                    resolveFraction(currentPresentRawMillis())
                }
            }
        }
    }

    /**
     * Single loop-time producer in `[0, effectivePeriod - 1]`.
     *
     * - When `pause == 0`: exact cycle milliseconds modulo effective period (clamped to `period - 1`
     *   after finite [declaredIterations] cycles counted from activation origin; `period / 4` in
     *   [RenderPurpose.Still], or `0L` when the loop still waits for its start at [stillSegment];
     *   `0L` during Video measurement passes).
     * - When `pause > 0`: normalizes the active band `[0, period - pause)` linearly across
     *   `[0, period - 1]` and holds at `period - 1` across the trailing pause band so raw-millisecond
     *   consumers complete a full cycle before pausing with no wrap discontinuity.
     */
    fun loopMillis(
        loopId: String,
        declaredPeriodMs: Long,
        emittedFrameIndex: Long? = null,
        exportFps: Int? = null,
        declaredPauseMs: Long = 0L,
        declaredIterations: Int? = null,
        stillSegment: DocSegment? = null,
    ): Long {
        val period = effectiveLoopPeriodMs(loopId, declaredPeriodMs)
        val pause = effectiveLoopPauseMs(loopId, declaredPauseMs, period)
        if (pause > 0L) {
            val frac = loopActiveFraction(
                loopId = loopId,
                declaredPeriodMs = declaredPeriodMs,
                emittedFrameIndex = emittedFrameIndex,
                exportFps = exportFps,
                declaredPauseMs = declaredPauseMs,
                declaredIterations = declaredIterations,
                stillSegment = stillSegment,
            )
            val maxMs = (period - 1L).coerceAtLeast(0L)
            return if (frac >= 1.0) maxMs else (frac * period.toDouble()).toLong().coerceIn(0L, maxMs)
        }

        val iterations = effectiveLoopIterations(loopId, declaredIterations)

        fun resolveUnpausedMs(rawMs: Long): Long {
            val elapsedMs = elapsedLoopSinceActivation(loopId, rawMs)
            if (iterations != null && iterations > 0 && elapsedMs >= 0L) {
                val maxTotalMs = period * iterations.toLong()
                if (elapsedMs >= maxTotalMs) return (period - 1L).coerceAtLeast(0L)
            }
            return positiveMod(elapsedMs, period)
        }

        return when (purpose) {
            RenderPurpose.Still -> (stillLoopFraction(loopId, stillSegment) * period).toLong()
            RenderPurpose.Video -> {
                if (emittedFrameIndex == null || exportFps == null || exportFps <= 0) {
                    0L
                } else {
                    resolveUnpausedMs((emittedFrameIndex * 1000L) / exportFps.toLong())
                }
            }

            RenderPurpose.Present -> {
                val subScrub = subCompositionScrubMillis(loopId)
                if (subScrub != null) {
                    subScrub.coerceIn(0L, period)
                } else {
                    resolveUnpausedMs(currentPresentRawMillis())
                }
            }
        }
    }

    /** Loop phase in radians (`[0f, 2π]`), advancing across the active phase and holding flat during any pause. */
    fun loopPhaseRadians(
        loopId: String,
        declaredPeriodMs: Long,
        emittedFrameIndex: Long? = null,
        exportFps: Int? = null,
        declaredPauseMs: Long = 0L,
        declaredIterations: Int? = null,
        stillSegment: DocSegment? = null,
    ): Float {
        val frac = loopActiveFraction(
            loopId = loopId,
            declaredPeriodMs = declaredPeriodMs,
            emittedFrameIndex = emittedFrameIndex,
            exportFps = exportFps,
            declaredPauseMs = declaredPauseMs,
            declaredIterations = declaredIterations,
            stillSegment = stillSegment,
        )
        return (frac * 2.0 * PI).toFloat()
    }

    /**
     * Composable variant of [loopMillis] that reads [LocalExportEmittedFrameIndex] and
     * [LocalExportFps] automatically for [RenderPurpose.Video] mounts. It does not know which step a
     * still shows, so a [RenderPurpose.Still] session does not apply the loop's start here.
     */
    @Composable
    fun currentLoopMillis(loopId: String, declaredPeriodMs: Long): Long {
        val emitted = if (purpose == RenderPurpose.Video) LocalExportEmittedFrameIndex.current else null
        val fps = if (purpose == RenderPurpose.Video) LocalExportFps.current else null
        return loopMillis(loopId, declaredPeriodMs, emitted, fps)
    }

    companion object {
        /**
         * Creates a live presentation session backed by [store]. [subCompositionScrubMillis] is the
         * time that an open loop timeline shows for its own loop, and `null` for every other loop.
         */
        fun forPresent(
            store: DeckDocumentStore,
            freeClockMillis: () -> Long = { 0L },
            masterPlayheadMillis: () -> Long? = { null },
            subCompositionScrubMillis: (loopId: String) -> Long? = { null },
            loopActivationOriginMillis: (loopId: String, rawMs: Long) -> Long? = { _, _ -> null },
            playheadResting: () -> Boolean = { false },
            playheadSlideTiming: (slideId: String) -> PlayheadSlideTiming? = { null },
        ): RenderSession = RenderSession(
            purpose = RenderPurpose.Present,
            documentProvider = { store.document },
            freeClockMillis = freeClockMillis,
            masterPlayheadMillis = masterPlayheadMillis,
            subCompositionScrubMillis = subCompositionScrubMillis,
            loopActivationOriginMillis = loopActivationOriginMillis,
            playheadResting = playheadResting,
            playheadSlideTimingProvider = playheadSlideTiming,
        )

        /** Creates a live presentation session backed by an arbitrary [documentProvider]. */
        fun forPresent(
            documentProvider: () -> DeckDocument,
            freeClockMillis: () -> Long = { 0L },
            masterPlayheadMillis: () -> Long? = { null },
            subCompositionScrubMillis: (loopId: String) -> Long? = { null },
            loopActivationOriginMillis: (loopId: String, rawMs: Long) -> Long? = { _, _ -> null },
            playheadResting: () -> Boolean = { false },
            playheadSlideTiming: (slideId: String) -> PlayheadSlideTiming? = { null },
        ): RenderSession = RenderSession(
            purpose = RenderPurpose.Present,
            documentProvider = documentProvider,
            freeClockMillis = freeClockMillis,
            masterPlayheadMillis = masterPlayheadMillis,
            subCompositionScrubMillis = subCompositionScrubMillis,
            loopActivationOriginMillis = loopActivationOriginMillis,
            playheadResting = playheadResting,
            playheadSlideTimingProvider = playheadSlideTiming,
        )

        /** Creates an isolated still-frame session (Overview, lint, PDF) with a frozen document snapshot. */
        fun forStill(documentSnapshot: DeckDocument): RenderSession = RenderSession(
            purpose = RenderPurpose.Still,
            documentProvider = { documentSnapshot },
            freeClockMillis = { 0L },
            masterPlayheadMillis = { null },
            subCompositionScrubMillis = { null },
            loopActivationOriginMillis = { _, _ -> null },
        )

        /**
         * Creates an isolated video-export session with a frozen document snapshot.
         *
         * [loopActivationOriginMillis] can give each loop its own start on the export clock, so a
         * loop keeps its phase when its scene is rebuilt. By default a loop starts counting when
         * it is first mounted.
         *
         * [playheadSlideTiming] is for captures that show chosen Timeline moments instead of playing
         * the deck: simulations then show the frame for that moment, as Timeline scrubbing does.
         *
         * [heldRestOriginMillis] can give the time on the export clock when the rest on stage began. The
         * looping builds of a rest then do not depend on the moments captured before. By default a rest
         * starts counting when it is first shown.
         */
        fun forVideo(
            documentSnapshot: DeckDocument,
            loopActivationOriginMillis: (loopId: String, rawMs: Long) -> Long? = { _, _ -> null },
            playheadSlideTiming: ((slideId: String) -> PlayheadSlideTiming?)? = null,
            heldRestOriginMillis: () -> Long? = { null },
        ): RenderSession = RenderSession(
            purpose = RenderPurpose.Video,
            documentProvider = { documentSnapshot },
            freeClockMillis = { 0L },
            masterPlayheadMillis = { null },
            subCompositionScrubMillis = { null },
            loopActivationOriginMillis = loopActivationOriginMillis,
            playheadSlideTimingProvider = playheadSlideTiming ?: { _ -> null },
            capturesTimelineMoments = playheadSlideTiming != null,
            heldRestOriginMillis = heldRestOriginMillis,
        )
    }
}

val LocalRenderSession = compositionLocalOf<RenderSession?> { null }

/**
 * Surface background tracked through [SpecimenScope.ProvideSurfaceBackground].
 * `null` means the background is not provably a solid color (e.g. gradient, image, shader).
 */
val LocalSpecimenSurfaceBackground = compositionLocalOf<Color?> { null }

/**
 * Concrete [SpecimenScope] implementation wired to a single [RenderSession], [DeckClock], and
 * [SegmentPlan].
 *
 * Exposes NO root-attached `Transition`, guaranteeing specimens cannot stretch a root segment.
 */
@Stable
class DocumentSpecimenScope(
    override val slideId: String,
    override val nodeId: String,
    private val specimenRef: String,
    private val session: RenderSession,
    private val clock: DeckClock,
    override val beatsCount: Int,
    private val fromParams: Map<String, JsonElement>,
    private val toParams: Map<String, JsonElement>?,
    private val paramProgress: Float,
    private val trackProgressProvider: (TrackHandle) -> Float,
    private val emittedFrameIndex: Long? = null,
    private val exportFps: Int? = null,
    override val theme: DeckTheme,
    override val palette: SlidePalette? = null,
    override val effectiveBackground: Color? = null,
    override val fontScale: Float = 1f,
    override val reducedMotion: Boolean = false,
    private val resolveColorToken: (String) -> Color? = { null },
    private val retainedNamespace: String = "specimen:$slideId/$nodeId/$specimenRef",
    private val clockProvider: (() -> DeckClock)? = null,
    private val evalParamProvider: (() -> Triple<Map<String, JsonElement>, Map<String, JsonElement>?, Float>)? = null,
) : SpecimenScope {

    private fun currentClock(): DeckClock = clockProvider?.invoke() ?: clock

    /** Where this specimen's own slide is, for its loops in a still, else `null`. A slide that leaves is on its last beat. */
    private val stillSegment: DocSegment?
        get() {
            if (session.purpose != RenderPurpose.Still) return null
            val segment = clock.segment
            val leaves = segment is DocSegment.Cross && segment.fromSlideId == slideId
            return if (leaves) DocSegment.Rest(slideId, (beatsCount - 1).coerceAtLeast(0)) else segment
        }

    override val purpose: RenderPurpose
        get() = session.purpose

    override val fromBeat: Int
        get() = when (val seg = currentClock().segment) {
            is DocSegment.Rest -> seg.beat
            is DocSegment.AtStart -> 0
            is DocSegment.Entrance -> 0
            is DocSegment.Beat -> seg.fromBeat
            is DocSegment.Cross -> if (seg.fromSlideId == slideId) (beatsCount - 1).coerceAtLeast(0) else 0
        }

    override val toBeat: Int
        get() = when (val seg = currentClock().segment) {
            is DocSegment.Rest -> seg.beat
            is DocSegment.AtStart -> 0
            is DocSegment.Entrance -> 0
            is DocSegment.Beat -> (seg.fromBeat + 1).coerceAtMost((beatsCount - 1).coerceAtLeast(0))
            is DocSegment.Cross -> if (seg.fromSlideId == slideId) (beatsCount - 1).coerceAtLeast(0) else 0
        }

    override val segmentFraction: Float
        get() = currentClock().progress()

    /** Presented beat: switches at the segment midpoint (`segmentFraction >= 0.5f`). */
    override val beat: Int
        get() = if (currentClock().isResting || segmentFraction >= 0.5f) toBeat else fromBeat

    override operator fun <T> ParamHandle<T>.invoke(): T {
        val (curFrom, curTo, curProgress) = evalParamProvider?.invoke() ?: Triple(fromParams, toParams, paramProgress)
        val fromVal = ParamResolver.resolve(spec, curFrom[spec.name], resolveColorToken).value
        if (curTo == null || clock.isResting) {
            return fromVal
        }
        val toVal = ParamResolver.resolve(spec, curTo[spec.name], resolveColorToken).value
        return ParamResolver.interpolate(spec, fromVal, toVal, curProgress)
    }

    override operator fun TrackHandle.invoke(): Float = trackProgressProvider(this)

    override operator fun LoopHandle.invoke(): Long {
        val id = loopId(specimenRef = specimenRef, slideId = slideId, nodeId = nodeId)
        return session.loopMillis(
            loopId = id,
            declaredPeriodMs = periodMs,
            emittedFrameIndex = emittedFrameIndex,
            exportFps = exportFps,
            declaredPauseMs = pauseMs,
            declaredIterations = iterations,
            stillSegment = stillSegment,
        )
    }

    override fun LoopHandle.phaseRadians(): Float {
        val id = loopId(specimenRef = specimenRef, slideId = slideId, nodeId = nodeId)
        return session.loopPhaseRadians(
            loopId = id,
            declaredPeriodMs = periodMs,
            emittedFrameIndex = emittedFrameIndex,
            exportFps = exportFps,
            declaredPauseMs = pauseMs,
            declaredIterations = iterations,
            stillSegment = stillSegment,
        )
    }

    override fun LoopHandle.effectivePeriodMs(): Long {
        val id = loopId(specimenRef = specimenRef, slideId = slideId, nodeId = nodeId)
        return session.effectiveLoopPeriodMs(id, periodMs)
    }

    override fun LoopHandle.effectivePauseMs(): Long {
        val id = loopId(specimenRef = specimenRef, slideId = slideId, nodeId = nodeId)
        return session.effectiveLoopPauseMs(id, pauseMs, session.effectiveLoopPeriodMs(id, periodMs))
    }

    override fun LoopHandle.effectiveIterations(): Int? {
        val id = loopId(specimenRef = specimenRef, slideId = slideId, nodeId = nodeId)
        return session.effectiveLoopIterations(id, iterations)
    }

    override fun LoopHandle.activeProgress(): Float {
        val id = loopId(specimenRef = specimenRef, slideId = slideId, nodeId = nodeId)
        return session.loopActiveFraction(
            loopId = id,
            declaredPeriodMs = periodMs,
            emittedFrameIndex = emittedFrameIndex,
            exportFps = exportFps,
            declaredPauseMs = pauseMs,
            declaredIterations = iterations,
            stillSegment = stillSegment,
        ).toFloat()
    }

    @Composable
    override fun ProvideSurfaceBackground(color: Color, content: @Composable () -> Unit) {
        CompositionLocalProvider(LocalSpecimenSurfaceBackground provides color, content = content)
    }

    override fun Modifier.stageHitRegion(): Modifier =
        stageInteractive(id = "$slideId/$nodeId", label = "$specimenRef ($nodeId)")

    @Composable
    override fun <T : Any> retained(key: String, init: () -> T): T =
        session.getOrPutRetained("$retainedNamespace/$key", init)
}

private fun positiveMod(value: Long, modulus: Long): Long {
    val rem = value % modulus
    return if (rem < 0L) rem + modulus else rem
}
