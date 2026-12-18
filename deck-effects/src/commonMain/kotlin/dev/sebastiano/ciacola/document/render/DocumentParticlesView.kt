package dev.sebastiano.ciacola.document.render

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalFontFamilyResolver
import dev.bnorm.storyboard.easel.LocalExportEmittedFrameIndex
import dev.bnorm.storyboard.easel.LocalExportFps
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.CurveEvaluator
import dev.sebastiano.ciacola.document.MotionChannelMath
import dev.sebastiano.ciacola.document.MotionChannelSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ParticleBlendModes
import dev.sebastiano.ciacola.document.ParticleFieldSpec
import dev.sebastiano.ciacola.document.ParticleLook
import dev.sebastiano.ciacola.document.ParticleLookKinds
import dev.sebastiano.ciacola.document.ParticlesPayload
import dev.sebastiano.ciacola.document.ParticlesSimMapping
import dev.sebastiano.ciacola.document.PhysicsBodySpec
import dev.sebastiano.ciacola.document.RenderPurpose
import dev.sebastiano.ciacola.document.RenderSession
import dev.sebastiano.ciacola.document.SegmentPlan
import dev.sebastiano.ciacola.document.SegmentPlanner
import dev.sebastiano.ciacola.document.SimulationSegments
import dev.sebastiano.ciacola.sim.BeatSimEvent
import dev.sebastiano.ciacola.sim.ParticleSimulation
import dev.sebastiano.ciacola.sim.SimAppearance
import dev.sebastiano.ciacola.sim.SimClock
import dev.sebastiano.ciacola.sim.SimClockMode
import dev.sebastiano.ciacola.sim.SimSegment
import dev.sebastiano.ciacola.sim.SimScript
import dev.sebastiano.ciacola.sim.SimState
import dev.sebastiano.ciacola.theme.LocalAmbientLoopsPaused
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlin.time.TimeSource

/**
 * Simulation and beat clock of one particles node, retained per render session so stepping
 * through beats replays the same simulation. Recreated (keeping the clock's recorded beat timings)
 * when the payload, frame or colours change.
 */
internal class ParticleRuntime(
    val configKey: Any,
    val simulation: ParticleSimulation,
    val clock: SimClock,
    val events: List<BeatSimEvent>,
    val preRollMs: Double,
    /** The payload's `beatMs` and `stillMs`, which [clock] was built with. */
    val clockTimings: Pair<Int?, Int?>,
    /** How the `physics` block's bodies are drawn, or `null` without one. */
    val physics: PhysicsVisuals?,
    /** When the node appears on its slide: the simulation clock starts then. */
    val appearance: SimAppearance,
    /**
     * Identifies everything [simulation]'s config was built from, so its pre-roll can be shared
     * with other render sessions (see [requestParticlePreRoll]); `null` to never share it.
     */
    val preRollKey: Any? = null,
    /** The node id, for diagnostics only (see [noteParticlePreRoll]). */
    val systemId: String = "",
) {
    private var preRollTask: ParticlePreRollTask? = null

    /** `true` once this runtime started background work for its pre-roll. */
    private var startedBackground = false

    /** Live frames drawn without particles while the pre-roll ran, and when the first one was. */
    private var framesSkipped = 0
    private var firstSkip: TimeSource.Monotonic.ValueTimeMark? = null

    /**
     * The simulation state at slide time [slideMs], [clock] having just been updated to it.
     *
     * The first state shown needs the whole pre-roll, which can take over 100 ms. With
     * [deferPreRoll] (live playback, which draws again on the next frame) that work runs on a
     * background thread: this returns `null`, so nothing is drawn, until it is done. The clock keeps
     * running meanwhile, so the system then shows the state at the current time, as if it had run at
     * 1x all along. Without [deferPreRoll] (stills, export, scrubbing) the state is always computed,
     * using a finished background pre-roll when there is one.
     */
    fun stateAtSlideMs(slideMs: Double, deferPreRoll: Boolean = false): SimState? {
        updateSchedule()
        val ready = simulation.isPreRollReady || usePreRoll(start = deferPreRoll, wait = deferPreRoll)
        if (!ready && deferPreRoll) {
            if (framesSkipped++ == 0) firstSkip = TimeSource.Monotonic.markNow()
            return null
        }
        val state = simulation.stateAtMs(appearance.localMs(clock, slideMs))
        if (!ready) {
            notePreRollReady(ParticlePreRollSource.UiThread)
            // Simulated here: keep it for the next session that shows this system live.
            if (preRollKey != null) simulation.preRoll()?.let { keepParticlePreRoll(preRollKey, it) }
        }
        return state
    }

    /** Starts the background pre-roll now, ahead of the first frame, when there is one to compute. */
    fun startPreRoll() {
        if (simulation.isPreRollReady) return
        updateSchedule()
        usePreRoll(start = true, wait = false)
    }

    private fun updateSchedule() {
        simulation.schedule = SimScript.schedule(events, clock, preRollMs, appearance.originMs(clock))
    }

    /** The task the first frame has waited for already; later frames do not wait again. */
    private var waitedFor: ParticlePreRollTask? = null

    /**
     * Hands a finished background pre-roll to [simulation]. With [start], starts the work if none
     * matches the current schedule. With [wait], the first frame that finds the work running waits
     * up to [PRE_ROLL_WAIT_MS] for it, so a short pre-roll still shows on that frame. Returns `true`
     * when [simulation] may be stepped now: the pre-roll is ready, or the background work failed
     * and the pre-roll must be simulated here.
     */
    private fun usePreRoll(start: Boolean, wait: Boolean): Boolean {
        val sim = simulation
        val schedule = sim.schedule
        val task = preRollTask?.takeIf { it.schedule.agreesBefore(schedule, sim.preRollTick) }
            ?: findParticlePreRoll(preRollKey, schedule, sim.preRollTick)
            ?: if (start) {
                startedBackground = true
                requestParticlePreRoll(preRollKey, sim.config, schedule, sim.preRollTick)
            } else {
                return false
            }
        preRollTask = task
        if (!task.isDone) {
            if (!wait || waitedFor === task) return false
            waitedFor = task
            if (!task.await(PRE_ROLL_WAIT_MS)) return false
        }
        val result = task.result ?: return true
        // A matching schedule makes the adoption succeed; if it still fails, simulate here.
        if (sim.adoptPreRoll(result)) {
            notePreRollReady(if (startedBackground) ParticlePreRollSource.Background else ParticlePreRollSource.Cache)
        }
        return true
    }

    private fun notePreRollReady(source: ParticlePreRollSource) {
        noteParticlePreRoll(systemId, source)
        if (framesSkipped > 0) {
            noteParticlePreRollFramesSkipped(systemId, framesSkipped, firstSkip?.elapsedNow()?.inWholeMilliseconds ?: 0L)
            framesSkipped = 0
        }
    }

    private companion object {
        /**
         * How long the frame that starts a background pre-roll waits for it. Short pre-rolls (a few
         * thousand particle steps) finish within this and show at once; long ones skip a few frames
         * instead of holding one frame for their whole duration.
         */
        const val PRE_ROLL_WAIT_MS = 4L
    }
}

/** Particle look resolved once per payload: colours, and over-life lookup tables. */
internal class ResolvedParticleLook(
    val look: ParticleLook,
    /** ARGB colour over life (LUT_SIZE entries), or `null` to keep each particle's colour. */
    val colorLut: IntArray?,
    /** Opacity multiplier over life, or `null` for 1. */
    val opacityLut: FloatArray?,
    /** Scale multiplier over life, or `null` for 1. */
    val scaleLut: FloatArray?,
    /** Extra rotation in degrees over life, or `null` for 0. */
    val rotationLut: FloatArray?,
    val additive: Boolean,
) {
    companion object {
        const val LUT_SIZE: Int = 256

        fun lutIndex(progress: Float): Int = (progress * (LUT_SIZE - 1) + 0.5f).toInt().coerceIn(0, LUT_SIZE - 1)
    }
}

/** Platform drawing state (sprite atlas, vertex buffers) reused across frames. */
internal expect class ParticleDrawCache() {
    fun dispose()
}

/**
 * Draws [state]'s particles in one batch. [scale] maps slide units to pixels; [fontResolverHandle]
 * resolves a glyph look's deck font.
 */
internal expect fun DrawScope.drawParticleBatch(
    state: SimState,
    look: ResolvedParticleLook,
    scale: Float,
    cache: ParticleDrawCache,
    fontResolverHandle: Any?,
)

/** Builds the sprite atlas that [look] draws with, unless it is built already. Safe off the UI thread. */
internal expect fun prewarmParticleAtlas(look: ParticleLook, fontResolverHandle: Any?)

/** The distinct glyph looks of every `particles` node in [doc], in slide order. */
internal fun particleGlyphLooks(doc: DeckDocument): List<ParticleLook> {
    val looks = LinkedHashSet<ParticleLook>()
    fun visit(node: NodeSpec) {
        node.particles?.look?.takeIf { it.kind == ParticleLookKinds.GLYPH }?.let(looks::add)
        node.children.forEach(::visit)
    }
    doc.slides.filterNot { it.skipped }.forEach { slide -> slide.nodes.forEach(::visit) }
    return looks.toList()
}

/**
 * Builds the glyph atlases of every particles node in [doc] on a background thread. A glyph atlas
 * shapes each glyph with font fallback, which costs tens of milliseconds per glyph. Without this,
 * the first frame that shows a particles node pays that cost: a look with glyphs from many scripts
 * held one frame for about 0.8 s when the presentation warm-up was off.
 */
@Composable
internal fun PrewarmParticleAtlasesEffect(doc: DeckDocument, fontResolverHandle: Any?) {
    val looks = remember(doc.slides) { particleGlyphLooks(doc) }
    LaunchedEffect(looks, fontResolverHandle) {
        if (looks.isEmpty()) return@LaunchedEffect
        withContext(Dispatchers.Default) {
            for (look in looks) {
                ensureActive()
                prewarmParticleAtlas(look, fontResolverHandle)
            }
        }
    }
}

/**
 * Target points (node units) inside the letters of a `goal` field's text node, or `null` when the
 * target cannot be resolved. [fontFamilyResolver] is the composition's `FontFamily.Resolver`.
 */
internal expect fun particleTextTargets(
    field: ParticleFieldSpec,
    particlesNode: NodeSpec,
    ctx: DocumentNodeRenderContext,
    fontFamilyResolver: Any?,
): FloatArray?

/**
 * Opacity a Magic Move overlay fades a `particles` node by, or `null` outside one. The overlay
 * keeps its own layer opaque and the system draws this opacity itself, in a layer without bounds:
 * a translucent layer draws offscreen at the size of the node frame and would cut off particles
 * that fly outside it.
 */
internal val LocalParticlesLayerAlpha = staticCompositionLocalOf<(() -> Float)?> { null }

/** Bounds of the layer a faded particles system draws in: far larger than any stage. */
private val UnboundedLayer = Rect(-1e6f, -1e6f, 1e6f, 1e6f)

/**
 * True when [node] is a `particles` node or a container that holds one at any depth. A fade on such
 * a node must not use a translucent graphics layer: that layer draws offscreen at the size of the
 * node frame and cuts off particles that fly outside it. See [unboundedFade].
 */
internal fun containsParticles(node: NodeSpec): Boolean =
    node.particles != null || node.children.any(::containsParticles)

/**
 * Fades the content by [alpha] in a layer without bounds, so content drawn outside the node frame
 * (particles) stays visible. Use it with the node's own graphics layer alpha kept at 1. Inside the
 * frame the result is the same as a graphics layer alpha: both draw the content into one layer and
 * blend it once, so overlapping children still fade as a group. Does nothing when [enabled] is false.
 */
internal fun Modifier.unboundedFade(enabled: Boolean, alpha: () -> Float): Modifier {
    if (!enabled) return this
    val paint = Paint()
    return drawWithContent {
        val a = alpha().coerceIn(0f, 1f)
        when {
            a <= 0f -> Unit
            a >= 1f -> drawContent()
            else -> {
                paint.alpha = a
                drawContext.canvas.saveLayer(UnboundedLayer, paint)
                drawContent()
                drawContext.canvas.restore()
            }
        }
    }
}

/** Retained-store key of a particles node's runtime. */
internal fun particleRuntimeKey(slideId: String, nodeId: String): String = "particles:$slideId/$nodeId"

/**
 * Renders a `particles` node. Simulation time follows [SimClock] in the mode
 * [particlesClockMode] picks (export uses the emitted frame clock). The presenter's mirror of the
 * stage shows the stage's own simulation.
 */
@Composable
internal fun DocumentParticlesPayloadView(
    rawNode: NodeSpec,
    resolvedNode: NodeSpec,
    payload: ParticlesPayload,
    ctx: DocumentNodeRenderContext,
    modifier: Modifier,
) {
    val w = rawNode.frame?.w
    val h = rawNode.frame?.h
    // A build that resizes the frame changes the layout size, not node units: particle sizes, speeds
    // and coordinates stay in slide units, measured against the resolved width.
    val unitW = (resolvedNode.frame?.w ?: w)?.toFloat()?.coerceAtLeast(1f)
    if (w != null && h != null) {
        val frameW = w.toFloat().coerceAtLeast(1f)
        ParticlesCanvas(rawNode, payload, ctx, modifier, frameW, h.toFloat().coerceAtLeast(1f), unitW ?: frameW)
        return
    }
    // Without an explicit frame size the system fills its parent (usually the whole stage), and its
    // node units are the parent's: layout pixels are slide units on the stage.
    BoxWithConstraints(modifier.fillMaxSize()) {
        val frameW = w?.toFloat() ?: if (constraints.hasBoundedWidth) constraints.maxWidth.toFloat() else ctx.stageSize.width
        val frameH = h?.toFloat() ?: if (constraints.hasBoundedHeight) constraints.maxHeight.toFloat() else ctx.stageSize.height
        val simW = frameW.coerceAtLeast(1f)
        ParticlesCanvas(rawNode, payload, ctx, Modifier.fillMaxSize(), simW, frameH.coerceAtLeast(1f), unitW ?: simW)
    }
}

@Composable
private fun ParticlesCanvas(
    rawNode: NodeSpec,
    payload: ParticlesPayload,
    ctx: DocumentNodeRenderContext,
    modifier: Modifier,
    frameW: Float,
    frameH: Float,
    unitW: Float,
) {
    val session = ctx.session
    val slide = ctx.slide
    val colorResolver = ctx.colorResolver
    val defaultColor = colorResolver.resolve("accent", Color.White).toArgb()
    val retainKey = particleRuntimeKey(slide.id, rawNode.id)
    // Goal fields and text and node bodies follow their nodes, so an edit to one, or a move of one or
    // of this system (or of a container of either), rebuilds the simulation.
    val goalTexts = (payload.fields.mapNotNull { it.target } + payload.physics?.bodies.orEmpty().mapNotNull { it.text ?: it.node })
        .mapNotNull { id -> findSlideNode(slide.nodes, id) }
    val goalOrigins = if (goalTexts.isEmpty()) {
        emptyList()
    } else {
        (goalTexts.map { it.id } + rawNode.id).map { slideOrigin(slide.nodes, it) }
    }
    // The simulation clock starts when the node (or a container of it) enters, at the start the
    // segment plan gives that entrance (the same start the motion evaluator draws).
    val renderCache = LocalDocumentRenderCache.current
    val planForBeat: (Int) -> SegmentPlan = { beat ->
        renderCache?.segmentPlan(slide.id, beat) ?: SegmentPlanner.planSegment(
            document = ctx.document,
            slideId = slide.id,
            beat = beat,
            reducedMotion = ctx.reducedMotion,
            specimens = ctx.config.specimens,
            themeName = ctx.config.themeName ?: ctx.document.defaultTheme,
        )
    }
    val appearance = remember(ctx.document, slide, rawNode.id, renderCache, ctx.reducedMotion) {
        ParticlesSimMapping.appearance(slide.nodes, rawNode.id, planForBeat)
    }
    val configKey = listOf(payload, frameW, frameH, colorResolver, goalTexts, goalOrigins, appearance)
    // The presenter's Current preview is not an animated mount, but it still shows the stage's simulation.
    val mirrorSource = session.clipMirrorSource?.takeIf { session.purpose == RenderPurpose.Present && !ctx.isGhostSubtree }
    val fontFamilyResolver = LocalFontFamilyResolver.current
    val runtime = remember(session, retainKey, configKey, rawNode.builds) {
        val textTargets = { field: ParticleFieldSpec -> particleTextTargets(field, rawNode, ctx, fontFamilyResolver) }
        val textPieces = { spec: PhysicsBodySpec -> physicsTextPieces(spec, rawNode, ctx, fontFamilyResolver) }
        obtainRuntime(session, retainKey, configKey, payload, rawNode, slide.nodes, frameW, frameH, colorResolver, defaultColor, textTargets, textPieces, appearance)
    }
    val look = remember(payload.look, colorResolver) { resolveLook(payload.look, colorResolver) }
    val cache = remember { ParticleDrawCache() }
    DisposableEffect(cache) { onDispose { cache.dispose() } }

    val mode = particlesClockMode(
        purpose = session.purpose,
        reducedMotion = ctx.reducedMotion,
        animatedMount = ctx.isAnimatedMount && !ctx.isGhostSubtree,
        playheadSeeking = session.isPlayheadSeeking,
        ambientLoopsPaused = LocalAmbientLoopsPaused.current,
    )
    // Frame time: export frames in video, the frame clock in show mode.
    val exportFrame = if (session.purpose == RenderPurpose.Video) LocalExportEmittedFrameIndex.current else null
    val exportFps = if (session.purpose == RenderPurpose.Video) LocalExportFps.current else null
    val frameNanos = remember { mutableLongStateOf(0L) }
    // A mirror redraws every frame too, to follow the stage while it rests on a beat.
    val ticking = exportFrame == null && (mode == SimClockMode.Live || mirrorSource != null)
    // Live playback draws every frame, so it can wait for a background pre-roll (see
    // ParticleRuntime.stateAtSlideMs); every other mode needs the exact state on its first frame.
    val deferPreRoll = exportFrame == null && mode == SimClockMode.Live && mirrorSource == null
    if (deferPreRoll) SideEffect { runtime.startPreRoll() }
    if (ticking) {
        LaunchedEffect(runtime) {
            // Time while ticking was off (paused loops, a mirror) never counts as elapsed: the
            // first fresh frame becomes the new anchor.
            frameNanos.longValue = 0L
            while (true) withFrameNanos { frameNanos.longValue = it }
        }
    }
    val clockProvider = ctx.clockProvider
    // A reprise simulates as its hub rests on the last beat, including while it arrives.
    val settledBeat = slide.settledFromBeat
    val lastBeat = settledBeat ?: slide.beats.lastIndex.coerceAtLeast(0)
    val canvasModifier = if (payload.clip) modifier.clipToBounds() else modifier
    val layerAlphaProvider = LocalParticlesLayerAlpha.current
    val layerPaint = remember { Paint() }
    Canvas(canvasModifier) {
        // Read the frame clock up front so a mirror redraws as the stage advances.
        val frameTick = frameNanos.longValue
        val source = mirrorSource?.particleRuntimeOrNull(retainKey)
        val shown = if (source != null) {
            // The stage's own frame computes (or waits for) the pre-roll; the mirror never does.
            if (!source.simulation.isPreRollReady) return@Canvas
            source to source.simulation.stateAtMs(source.appearance.localMs(source.clock, source.clock.simMs))
        } else {
            val clock = clockProvider()
            val segment = SimulationSegments.of(clock, slide.id, lastBeat)
                ?.let { if (settledBeat != null && it !is SimSegment.Leaving) SimSegment.Rest(settledBeat) else it }
                ?: return@Canvas
            val nowMs = when {
                exportFrame != null && exportFps != null && exportFps > 0 -> exportFrame * 1000.0 / exportFps
                frameTick == 0L -> null
                else -> frameTick / 1_000_000.0
            }
            // Read in the draw scope, so scrubbing within a beat's hold redraws. While the playhead
            // rests (Live), the timing only seeds the clock after a seek. A reprise's own Timeline
            // time runs on from its hub's settled state.
            val timing = (if (mode == SimClockMode.Playhead || mode == SimClockMode.Live) session.playheadSlideTiming(slide.id) else null)
                ?.let { if (settledBeat != null) runtime.clock.settledPlayheadTiming(it, settledBeat) else it }
            val simMs = runtime.clock.update(segment, clock.t, clock.effMs, nowMs, mode, timing)
            runtime to (runtime.stateAtSlideMs(simMs, deferPreRoll) ?: return@Canvas)
        }
        val (owner, state) = shown
        val layerAlpha = layerAlphaProvider?.invoke()?.coerceIn(0f, 1f) ?: 1f
        if (layerAlpha <= 0f) return@Canvas
        val faded = layerAlpha < 1f
        if (faded) {
            layerPaint.alpha = layerAlpha
            // `clip` still holds: clipToBounds clips this layer too.
            drawContext.canvas.saveLayer(UnboundedLayer, layerPaint)
        }
        val scale = size.width / unitW
        val bodies = state.bodies
        val physics = owner.physics
        // Bodies first, so particles fly in front of the letters they bounce off.
        if (bodies != null && physics != null) drawPhysicsBodies(bodies, physics, scale)
        drawParticleBatch(state, look, scale, cache, ctx.fontResolverHandle)
        if (faded) drawContext.canvas.restore()
    }
}

/**
 * How a particles system's clock runs:
 * - canonical (the beat's `stillMs`) in stills, PDF, under reduced motion and outside an animated
 *   mount;
 * - at the playhead's time while the Timeline playhead moves (scrubbing, a gesture, playback);
 * - paused with ambient loops paused;
 * - otherwise live, in show mode and in Studio while the playhead rests.
 */
internal fun particlesClockMode(
    purpose: RenderPurpose,
    reducedMotion: Boolean,
    animatedMount: Boolean,
    playheadSeeking: Boolean,
    ambientLoopsPaused: Boolean,
): SimClockMode = when {
    reducedMotion -> SimClockMode.Canonical
    purpose == RenderPurpose.Still -> SimClockMode.Canonical
    !animatedMount -> SimClockMode.Canonical
    purpose == RenderPurpose.Present && playheadSeeking -> SimClockMode.Playhead
    purpose == RenderPurpose.Present && ambientLoopsPaused -> SimClockMode.Paused
    else -> SimClockMode.Live
}

private fun obtainRuntime(
    session: RenderSession,
    retainKey: String,
    configKey: Any,
    payload: ParticlesPayload,
    rawNode: NodeSpec,
    slideNodes: List<NodeSpec>,
    frameW: Float,
    frameH: Float,
    colorResolver: DocumentColorResolver,
    defaultColor: Int,
    textTargets: (ParticleFieldSpec) -> FloatArray?,
    textPieces: (PhysicsBodySpec) -> PhysicsTextPieces?,
    appearance: SimAppearance,
): ParticleRuntime {
    val existing = session.retainedOrNull<ParticleRuntimeHolder>(retainKey)
    val current = existing?.runtime
    if (current != null && current.configKey == configKey && existing.builds == rawNode.builds) return current
    val physics = resolvePhysics(payload, rawNode, slideNodes, frameW, frameH, colorResolver, textPieces)
    val events = ParticlesSimMapping.beatEvents(payload, rawNode.builds, physics?.mapping)
    // The config is a pure function of these arguments, so recording what the lookups returned gives
    // a key that matches exactly the configs that simulate the same (see ParticleRuntime.preRollKey).
    val resolvedColors = ArrayList<Pair<String, Int?>>()
    val resolvedTargets = ArrayList<List<Float>?>()
    val config = ParticlesSimMapping.config(
        payload = payload,
        frameW = frameW,
        frameH = frameH,
        colorOf = { token -> colorResolver.resolveOrNull(token)?.toArgb().also { resolvedColors += token to it } },
        defaultColor = defaultColor,
        textTargets = { field -> textTargets(field).also { resolvedTargets += it?.toList() } },
        physics = physics?.mapping,
    )
    // Physics bodies come from measured text too; they are not recorded, so such systems keep
    // their pre-roll to themselves.
    val preRollKey = if (physics == null && config.preRollMs > 0.0) {
        listOf(payload, frameW, frameH, defaultColor, resolvedColors, resolvedTargets)
    } else {
        null
    }
    // Keep the recorded beat timings across unrelated edits so a live slide does not jump back to
    // canonical; new beat or still timings need a new clock.
    val timings = payload.beatMs to payload.stillMs
    val clock = current?.takeIf { it.clockTimings == timings }?.clock ?: ParticlesSimMapping.clock(payload)
    val runtime = ParticleRuntime(configKey, ParticleSimulation(config), clock, events, config.preRollMs, timings, physics, appearance, preRollKey, rawNode.id)
    val holder = session.getOrPutRetained(retainKey) { ParticleRuntimeHolder() }
    holder.runtime = runtime
    holder.builds = rawNode.builds
    return runtime
}

/** Mutable slot in the session's retained store; the mirror reads [runtime] through it. */
internal class ParticleRuntimeHolder {
    var runtime: ParticleRuntime? = null
    var builds: List<Build> = emptyList()
}

private fun RenderSession.particleRuntimeOrNull(key: String): ParticleRuntime? =
    retainedOrNull<ParticleRuntimeHolder>(key)?.runtime

private fun resolveLook(look: ParticleLook, colorResolver: DocumentColorResolver): ResolvedParticleLook {
    val size = ResolvedParticleLook.LUT_SIZE
    fun lut(spec: MotionChannelSpec?, rest: Double): FloatArray? = spec?.let {
        FloatArray(size) { i ->
            MotionChannelMath.evaluate(it, i / (size - 1f), pieceIndex = 0, restValue = rest, curveEvaluator = CurveEvaluator::evaluateFraction)
                .toFloat()
        }
    }
    val colorLut = look.color?.takeIf { it.isNotEmpty() }?.let { stops ->
        val sorted = stops.sortedBy { it.at }.map { it.at.toFloat() to colorResolver.resolve(it.color, Color.White) }
        IntArray(size) { i -> lerpStops(sorted, i / (size - 1f)).toArgb() }
    }
    return ResolvedParticleLook(
        look = look,
        colorLut = colorLut,
        opacityLut = lut(look.opacity, 1.0),
        scaleLut = lut(look.scale, 1.0),
        rotationLut = lut(look.rotation, 0.0),
        additive = look.blend == ParticleBlendModes.ADD,
    )
}

/**
 * The slide position of [id]'s frame origin: its own frame x/y plus those (and the padding) of its containers, or
 * `null` when the node is not on the slide. Stack layout is not followed, so a child a stack places
 * counts only its containers' explicit positions.
 */
internal fun slideOrigin(nodes: List<NodeSpec>, id: String, originX: Double = 0.0, originY: Double = 0.0): Pair<Double, Double>? {
    for (node in nodes) {
        val x = originX + (node.frame?.x ?: 0.0)
        val y = originY + (node.frame?.y ?: 0.0)
        if (node.id == id) return x to y
        // Children sit inside the container's padding (and its surface's).
        val container = node.stack ?: node.row ?: node.column
        val pad = combinePadding(container?.padding, container?.surface?.padding)
        slideOrigin(node.children, id, x + pad.left, y + pad.top)?.let { return it }
    }
    return null
}

internal fun findSlideNode(nodes: List<NodeSpec>, id: String): NodeSpec? {
    for (node in nodes) {
        if (node.id == id) return node
        findSlideNode(node.children, id)?.let { return it }
    }
    return null
}

private fun lerpStops(stops: List<Pair<Float, Color>>, t: Float): Color {
    if (t <= stops.first().first) return stops.first().second
    for (i in 1 until stops.size) {
        val (at, color) = stops[i]
        if (t <= at) {
            val (prevAt, prev) = stops[i - 1]
            val f = if (at <= prevAt) 1f else (t - prevAt) / (at - prevAt)
            return androidx.compose.ui.graphics.lerp(prev, color, f)
        }
    }
    return stops.last().second
}
