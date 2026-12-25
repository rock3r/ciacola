package dev.sebastiano.ciacola.timeline

import androidx.compose.runtime.Immutable
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckSpecimenRegistry
import dev.sebastiano.ciacola.document.DeckStructureEdits
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.SpecimenTrackOverride
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.ZoomNavigation

/**
 * Motion the stage plays over itself without changing anything: the effect or transition a
 * picker hovers (in a loop), or the one just chosen (once, [once]). Studio draws it over the stage
 * from a copy of the document, so it never edits the document, adds an undo step or moves the
 * playhead. Clearing [DocumentTimelineController.stagePreview] shows the stage exactly as it was.
 */
@Immutable
sealed interface StagePreview {
    /** `true` to play once and clear itself (play-on-choose); `false` to loop while hovered. */
    val once: Boolean

    /** How long to sweep the motion when the renderer cannot measure it. */
    val sweepMs: Int

    /** Whether the stage shows this preview while [slideId] is the presented slide. */
    fun showsOn(slideId: String?): Boolean
}

/**
 * [build] in place of build [buildIndex] of node [nodeId] on slide [slideId], or added to the node
 * when [buildIndex] is `null` (the Add Animation browser). Only [build] moves: the rest of the slide
 * stays as it rests on Build Step [restStep] (the build's own step when `null`).
 */
@Immutable
data class StageEffectPreview(
    val slideId: String,
    val nodeId: String,
    val buildIndex: Int?,
    val build: Build,
    override val sweepMs: Int,
    override val once: Boolean = false,
    val restStep: Int? = null,
) : StagePreview {
    override fun showsOn(slideId: String?): Boolean = slideId == this.slideId
}

/** [transition] between slides [fromSlideId] and [toSlideId] (stored on [fromSlideId]). */
@Immutable
data class StageTransitionPreview(
    val fromSlideId: String,
    val toSlideId: String,
    val transition: TransitionSpec,
    override val sweepMs: Int,
    override val once: Boolean = false,
) : StagePreview {
    override fun showsOn(slideId: String?): Boolean = slideId == fromSlideId || slideId == toSlideId
}

/** A Build Step of a slide in a preview document: [scene] is the slide's index, [frame] its step. */
@Immutable
data class PreviewPoint(val scene: Int, val frame: Int)

/** A small copy of the deck that plays a [StagePreview] from [from] to [to]. */
@Immutable
data class StagePreviewScene(val document: DeckDocument, val from: PreviewPoint, val to: PreviewPoint)

/** Builds the documents [StagePreview]s play. */
object StagePreviewDocuments {
    /**
     * The scene of [preview]. An effect preview without a rest step of its own rests on
     * [presentedStep], the step the stage shows, when given. [specimens] declares the specimen
     * tracks of the slide.
     */
    fun scene(
        document: DeckDocument,
        preview: StagePreview,
        presentedStep: Int? = null,
        specimens: DeckSpecimenRegistry = DeckSpecimenRegistry.Empty,
    ): StagePreviewScene? = when (preview) {
        is StageEffectPreview -> effectScene(document, preview, presentedStep, specimens)
        is StageTransitionPreview -> transitionScene(document, preview)
    }

    /**
     * The deck with only the slide of [preview] playing and only the previewed build moving, or
     * `null` when the slide or node is gone. The build gets a Build Step of its own right after the
     * step the stage rests on, and the preview plays from that rest into the new step: every other
     * element stays exactly as it rests, and nothing else on the slide builds again.
     *
     * The previewed node keeps its own build order around the build: the builds that play before it
     * have played at the rest step, and the builds that play after it wait until after the new step.
     * So the build plays from the state it starts from in the deck, even when the stage rests after a
     * later build on the same node.
     *
     * The rest step is [StageEffectPreview.restStep], else [presentedStep], else the build's own step.
     *
     * The rest of the slide holds still in two more cases:
     * - A `perBeat` chart that the slide's last step flushed stays whole when the stage rests there.
     *   A chart that is still delivering its pieces at an earlier rest step delivers its next piece
     *   on the new step, because a document cannot pause that delivery.
     * - A specimen track that defaults to a later step, as declared in [specimens], waits with the
     *   builds there.
     */
    fun effectScene(
        document: DeckDocument,
        preview: StageEffectPreview,
        presentedStep: Int? = null,
        specimens: DeckSpecimenRegistry = DeckSpecimenRegistry.Empty,
    ): StagePreviewScene? {
        DocumentTimelineMutationSupport.findNodeOnSlide(document, preview.slideId, preview.nodeId) ?: return null
        val rest = (preview.restStep ?: presentedStep ?: preview.build.beat).coerceAtLeast(0)
        val step = rest + 1
        val flushed = rest == document.slides.first { it.id == preview.slideId }.beats.lastIndex
        val settled = mapSlideNodes(document, preview.slideId) { node -> pinSpecimenTracks(holdFlushedChart(node, flushed), specimens) }
        val original = checkNotNull(DocumentTimelineMutationSupport.findNodeOnSlide(settled, preview.slideId, preview.nodeId))
        val builds = isolatedBuilds(original.builds, preview.buildIndex, preview.build, rest)
        // A new build may sit on a step the slide does not have yet (Add Animation adds it), and the
        // builds that wait for the preview may need the step after it.
        val needed = (builds.maxOfOrNull { it.beat } ?: step).coerceAtLeast(step)
        var doc = settled.copy(
            slides = settled.slides.map { slide ->
                val missing = (needed - slide.beats.size).coerceAtLeast(0)
                if (slide.id != preview.slideId || missing == 0) slide else slide.copy(beats = slide.beats + List(missing) { BeatSpec() })
            },
        )
        doc = DeckStructureEdits.insertBeat(doc, preview.slideId, step, specimens)
        // The new step times the build like its own step does: a duration, curve or stagger the build
        // inherits from its step's phases still applies in the preview.
        val own = document.slides.first { it.id == preview.slideId }.beats.getOrNull(preview.build.beat)
        if (own != null) {
            doc = doc.copy(
                slides = doc.slides.map { slide ->
                    if (slide.id != preview.slideId) {
                        slide
                    } else {
                        slide.copy(beats = slide.beats.toMutableList().also { it[step] = BeatSpec(phases = own.phases, stagger = own.stagger) })
                    }
                },
            )
        }
        doc = DocumentTimelineMutationSupport.updateNodeOnSlide(doc, preview.slideId, preview.nodeId) { node ->
            node.copy(builds = builds)
        }
        val only = doc.slides.first { it.id == preview.slideId }
        return StagePreviewScene(playing(doc, listOf(only)), PreviewPoint(0, rest), PreviewPoint(0, step))
    }

    /**
     * [node] with its `perBeat` entrances arriving whole when [flushed]. On the slide's last step
     * each one has delivered all its pieces, the rest of them in one flush. A step added after it
     * would undo that flush and step the chart on again.
     */
    private fun holdFlushedChart(node: NodeSpec, flushed: Boolean): NodeSpec {
        if (!flushed || node.builds.none { it is Build.Enter && it.perBeat }) return node
        return node.copy(builds = node.builds.map { if (it is Build.Enter && it.perBeat) it.copy(perBeat = false) else it })
    }

    /**
     * [node] with the step of each of its specimen's tracks written out, so inserting a step moves
     * the tracks that default to a later step along with the builds there.
     */
    private fun pinSpecimenTracks(node: NodeSpec, specimens: DeckSpecimenRegistry): NodeSpec {
        val specimen = node.specimen ?: return node
        val declared = specimens.find(specimen.ref)?.tracks ?: return node
        val tracks = specimen.tracks.toMutableMap()
        for (track in declared) {
            val own = tracks[track.name] ?: SpecimenTrackOverride()
            if (own.beat == null) tracks[track.name] = own.copy(beat = track.beat)
        }
        return if (tracks == specimen.tracks) node else node.copy(specimen = specimen.copy(tracks = tracks))
    }

    /** [document] with [transform] applied to every node of slide [slideId], nested ones included. */
    private fun mapSlideNodes(document: DeckDocument, slideId: String, transform: (NodeSpec) -> NodeSpec): DeckDocument {
        fun map(node: NodeSpec): NodeSpec {
            val mapped = transform(node)
            return if (mapped.children.isEmpty()) mapped else mapped.withChildren(mapped.children.map(::map))
        }
        return document.copy(slides = document.slides.map { if (it.id == slideId) it.copy(nodes = it.nodes.map(::map)) else it })
    }

    /**
     * The builds of the previewed node, with [build] alone on step `rest + 1` in place of build
     * [buildIndex] (or added after the others when `null`). The steps are numbered as they are after
     * the new step is inserted. The builds that play before [build] in the deck move to [rest] at the
     * latest, and the builds that play after it move to `rest + 2` at the earliest. Each group keeps
     * its play order (step, then list order), so the node resolves to the same state.
     */
    private fun isolatedBuilds(builds: List<Build>, buildIndex: Int?, build: Build, rest: Int): List<Build> {
        val step = rest + 1
        val target = buildIndex?.takeIf { it in builds.indices }
        val others = builds.withIndex().filter { it.index != target }
        // Play order: by step, then by list order. A new build plays after the builds on its step.
        fun playsBefore(other: IndexedValue<Build>): Boolean = when {
            other.value.beat != build.beat -> other.value.beat < build.beat
            target == null -> true
            else -> other.index < target
        }
        val (before, after) = others.partition(::playsBefore)
        fun inPlayOrder(group: List<IndexedValue<Build>>) =
            group.sortedWith(compareBy({ it.value.beat }, { it.index })).map { it.value }
        val settled = inPlayOrder(before).map { it.onStep(minOf(it.beat, rest)) }
        val waiting = inPlayOrder(after).map { it.onStep(maxOf(if (it.beat >= step) it.beat + 1 else it.beat, step + 1)) }
        return settled + build.onStep(step, chained = false) + waiting
    }

    /**
     * This build on Build Step [step]. It stays chained after another build only when [chained] is
     * `true` and its step does not change, so it never waits for a build on a different step.
     */
    private fun Build.onStep(step: Int, chained: Boolean = true): Build {
        val keep = chained && step == beat
        return when (this) {
            is Build.Enter -> copy(beat = step, after = after.takeIf { keep })
            is Build.Exit -> copy(beat = step, after = after.takeIf { keep })
            is Build.Emphasis -> copy(beat = step, after = after.takeIf { keep })
            is Build.Change -> copy(beat = step, after = after.takeIf { keep })
            is Build.Playback -> copy(beat = step)
            is Build.Sim -> copy(beat = step)
        }
    }

    /**
     * The deck with only the two slides of [preview] playing, the first carrying the previewed
     * transition, from the first slide's last Build Step to the second slide's first. `null` when a
     * slide is gone. The last Build Step is the last one the stage shows: a return slide has one,
     * whatever its `beats` list, and a start on a step that does not play would preview nothing.
     */
    fun transitionScene(document: DeckDocument, preview: StageTransitionPreview): StagePreviewScene? {
        val from = document.slides.firstOrNull { it.id == preview.fromSlideId } ?: return null
        val to = document.slides.firstOrNull { it.id == preview.toSlideId } ?: return null
        val lastStep = ZoomNavigation.resolveReprise(from, document.slides.associateBy { it.id }).beats.lastIndex.coerceAtLeast(0)
        return StagePreviewScene(
            playing(document, listOf(from.copy(transition = preview.transition), to)),
            PreviewPoint(0, lastStep),
            PreviewPoint(1, 0),
        )
    }

    /**
     * [document] with only [played] playing, in that order. Every other slide stays in the deck as
     * a skipped slide, so what the played slides reference by id still resolves: a zoom thumbnail
     * draws its target, a reprise inherits its hub, and a zoom transition finds its via node.
     * Scene indices count the played slides only, because the animatic leaves skipped slides out.
     */
    private fun playing(document: DeckDocument, played: List<SlideSpec>): DeckDocument {
        val ids = played.mapTo(HashSet()) { it.id }
        val rest = document.slides.filterNot { it.id in ids }.map { it.copy(skipped = true) }
        return document.copy(slides = rest + played.map { it.copy(skipped = false) })
    }
}

/**
 * Plays build [buildIndex] of node [nodeId] on stage once, as the document now has it: the
 * play-on-choose after a picker applied its edit. Does nothing when the build is gone.
 */
internal fun DocumentTimelineController.playChosenBuild(slideId: String, nodeId: String, buildIndex: Int) {
    chosenBuildPreview(slideId, nodeId, buildIndex)?.let { stagePreview = it }
}

/** As [playChosenBuild], for the transition now stored on [fromSlideId]. */
internal fun DocumentTimelineController.playChosenTransition(fromSlideId: String, toSlideId: String) {
    chosenTransitionPreview(fromSlideId, toSlideId)?.let { stagePreview = it }
}

/** The play-once preview of build [buildIndex] of node [nodeId], as the document now has it; `null` when it is gone. */
internal fun DocumentTimelineController.chosenBuildPreview(slideId: String, nodeId: String, buildIndex: Int): StageEffectPreview? {
    val node = DocumentTimelineMutationSupport.findNodeOnSlide(store.document, slideId, nodeId) ?: return null
    val build = node.builds.getOrNull(buildIndex) ?: return null
    // The slide rests where the stage shows it; on another slide, as on the build's own step.
    val restStep = currentPresentedBeatIndex.takeIf { currentPresentedSlideId == slideId }
    return StageEffectPreview(slideId, nodeId, buildIndex, build, stageSweepMs(build), once = true, restStep = restStep)
}

/** The play-once preview of the transition now stored on [fromSlideId]; `null` when the slide is gone. */
internal fun DocumentTimelineController.chosenTransitionPreview(fromSlideId: String, toSlideId: String): StageTransitionPreview? {
    if (store.document.slides.none { it.id == fromSlideId }) return null
    val transition = effectiveTransitionSpec(fromSlideId)
    return StageTransitionPreview(fromSlideId, toSlideId, transition, stageSweepMs(transition), once = true)
}

/**
 * How long the stage sweeps [build] when the renderer cannot measure its step: its delay and
 * duration, kept long enough to see and short enough to repeat often.
 */
internal fun stageSweepMs(build: Build): Int =
    ((build.delayMs ?: 0) + (build.durationMs ?: DEFAULT_STAGE_SWEEP_MS)).coerceIn(MIN_STAGE_SWEEP_MS, MAX_STAGE_SWEEP_MS)

/** As [stageSweepMs], for a transition. */
internal fun stageSweepMs(transition: TransitionSpec): Int =
    ((transition.delayMs ?: 0) + (transition.durationMs ?: DEFAULT_STAGE_SWEEP_MS)).coerceIn(MIN_STAGE_SWEEP_MS, MAX_STAGE_SWEEP_MS)

private const val DEFAULT_STAGE_SWEEP_MS = 500
private const val MIN_STAGE_SWEEP_MS = 400
private const val MAX_STAGE_SWEEP_MS = 3000

/** This container node with [children] in place of its own. */
private fun NodeSpec.withChildren(children: List<NodeSpec>): NodeSpec {
    stack?.let { return copy(stack = it.copy(children = children)) }
    row?.let { return copy(row = it.copy(children = children)) }
    column?.let { return copy(column = it.copy(children = children)) }
    loupe?.let { return copy(loupe = it.copy(children = children)) }
    return this
}
