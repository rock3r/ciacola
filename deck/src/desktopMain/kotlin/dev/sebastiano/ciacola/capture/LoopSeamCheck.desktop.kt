package dev.sebastiano.ciacola.capture

import dev.bnorm.storyboard.Storyboard
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.BuildRepeat
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TrackKind
import dev.sebastiano.ciacola.document.render.StagePickFrame
import dev.sebastiano.ciacola.timeline.DocumentTimelineSnapshot
import dev.sebastiano.ciacola.timeline.DocumentTimelineTrackRef
import java.nio.file.Files
import java.nio.file.Path
import java.util.Locale
import kotlin.math.roundToLong
import kotlinx.serialization.Serializable

/** Asks for a check of the endless loops of [slide], or of the whole deck. See [LoopSeamCheck]. */
@Serializable
data class LoopSeamTarget(val slide: String? = null)

@Serializable
data class LoopSeamReport(
    /** How many loops were compared. A specimen loop counts once for each slide that shows it. */
    val checked: Int,
    /** The loops whose last frame does not lead into their first one. */
    val jumps: List<LoopSeamJump>,
)

@Serializable
data class LoopSeamJump(
    /** 1-based number among non-skipped slides. */
    val slideNumber: Int,
    val slideId: String,
    /** 0-based beat that shows the jump. */
    val beat: Int,
    /** `build` for an emphasis with `"repeat": "loop"`, `specimen` for the loop of a specimen. */
    val kind: String,
    /** Ids of the elements that play the loop. */
    val elements: List<String>,
    /** The effect of a build. */
    val effect: String? = null,
    /** The key of a specimen's loop, as in `loopPeriodsMs`. */
    val loopId: String? = null,
    val periodMs: Long,
    /** The box around everything that jumps, in stage units. */
    val place: StagePickFrame,
    /** How much of the picture jumps, in percent. */
    val changedPercent: Double,
    /** The strongest colour change, in percent of black to white. */
    val strengthPercent: Double,
    /** Absolute paths of the last frame of the loop and of the first frame of its next round. */
    val endFrame: String,
    val startFrame: String,
)

/** The pieces of a looping build that are checked. The first piece of a chart is its axes, so one is not enough. */
private const val MAX_PIECES = 2

/** The frames around a seam must fit well inside a round. */
private const val MIN_PERIOD_MS = 10L

/** An origin that is never reached, so a loop stays on its first frame. */
private const val NEVER_MS = Long.MAX_VALUE / 2

/**
 * Compares the last frame of each endless loop with the first frame of its next round.
 *
 * It checks emphasis builds with `"repeat": "loop"`, and specimen loops without a number of rounds.
 * It leaves out what cannot jump or is meant to start over: a build with `autoReverse` plays back to
 * where it began, and a build or a loop that plays a set number of times restarts on purpose.
 *
 * Each loop plays alone, with every other loop on its first frame or at rest, because loops with the same
 * period restart at the same moment.
 */
internal class LoopSeamCheck(
    private val document: DeckDocument,
    private val slides: List<SlideSpec>,
    private val planned: DocumentTimelineSnapshot,
    private val timeline: CaptureTimeline,
    private val planner: CapturePlanner,
    private val width: Int,
    private val height: Int,
    /** Builds the stage for a document. The last argument gives the start of a loop on the deck clock. */
    private val storyboard: (DeckDocument, StageFrame, (loopId: String, PlannedFrame) -> Long?) -> Storyboard,
) {
    /** A moment on the deck clock where a round ends and the next one starts, with [beat] held. */
    private class Seam(val beat: Int, val clockMs: Long)

    private class EndlessLoop(
        val sceneIndex: Int,
        val elements: List<String>,
        val periodMs: Long,
        val seams: List<Seam>,
        val loopId: String? = null,
        val effect: String? = null,
        val buildIndex: Int? = null,
    )

    private class Jump(val beat: Int, val end: ByteArray, val start: ByteArray, val difference: SeamDifference)

    fun run(target: LoopSeamTarget, outDir: Path): LoopSeamReport {
        val only = target.slide?.let(planner::sceneIndexOf)
        val loops = (buildLoops() + specimenLoops())
            .filter { (only == null || it.sceneIndex == only) && it.periodMs >= MIN_PERIOD_MS && it.seams.isNotEmpty() }
            .sortedBy { it.sceneIndex }
        val jumps = ArrayList<LoopSeamJump>()
        for (loop in loops) {
            val stage = StageFrame()
            val board = storyboard(isolated(loop), stage) { loopId, frame ->
                if (loopId == loop.loopId) timeline.loopOriginMs(loopId, frame) else NEVER_MS
            }
            CaptureRenderer(board, width, height).use { renderer ->
                val jump = loop.seams.firstNotNullOfOrNull { jumpAt(renderer, stage, loop, it) } ?: return@use
                jumps += report(loop, jump, jumps.size + 1, renderer, outDir)
            }
        }
        return LoopSeamReport(checked = loops.size, jumps = jumps)
    }

    private fun jumpAt(renderer: CaptureRenderer, stage: StageFrame, loop: EndlessLoop, seam: Seam): Jump? {
        val heldMs = timeline.timeMsFor(loop.sceneIndex, seam.beat)
        // The exact moment of the seam can round to either side, so the next round is taken 1 ms into it.
        val (beforeEnd, end, start) = listOf(-2, -1, 1).map { offsetMs ->
            val frame = planner.frameAt(heldMs, loopOverride = seam.clockMs + offsetMs - timeline.slideStartMs(loop.sceneIndex))
            stage.frame = frame
            renderer.captureRgba(frame)
        }
        return seamDifference(beforeEnd, end, start, width, height)?.let { Jump(seam.beat, end, start, it) }
    }

    private fun buildLoops(): List<EndlessLoop> = slides.flatMapIndexed { sceneIndex, slide ->
        // A return slide shows the nodes of its hub without their builds.
        if (slide.reprise != null) return@flatMapIndexed emptyList<EndlessLoop>()
        slide.nodes.flatMap(::withDescendants).flatMap { node ->
            node.builds.mapIndexedNotNull { index, build ->
                if (build !is Build.Emphasis || build.repeat != BuildRepeat.Loop || build.autoReverse) return@mapIndexedNotNull null
                val plan = planned.slideBeatPlans[slide.id]?.getOrNull(build.beat) ?: return@mapIndexedNotNull null
                val track = plan.tracks.firstOrNull { it.nodeId == node.id && it.kind == TrackKind.Emphasis && it.buildIndex == index }
                val periodMs = track?.repeat?.passMs?.toLong() ?: return@mapIndexedNotNull null
                val heldMs = timeline.timeMsFor(sceneIndex, build.beat).toLong()
                val pieceStarts = track.pieces?.slots?.map { it.startMs }?.distinct()?.sorted()?.take(MAX_PIECES) ?: listOf(0)
                EndlessLoop(
                    sceneIndex = sceneIndex,
                    elements = listOf(node.id),
                    periodMs = periodMs,
                    // The hold begins when the step that plays the build has ended.
                    seams = pieceStarts.map { Seam(build.beat, seamAfter(heldMs, heldMs - plan.segmentMs + track.startMs + it, periodMs)) },
                    effect = build.effect,
                    buildIndex = index,
                )
            }
        }
    }

    private fun specimenLoops(): List<EndlessLoop> =
        planned.trackRefsByTrackId.values.filterIsInstance<DocumentTimelineTrackRef.LoopTrackBar>()
            .filter { it.effectiveIterations == null }
            .flatMap { ref -> ref.sceneIndices.sorted().map { specimenLoop(ref, it) } }

    private fun specimenLoop(ref: DocumentTimelineTrackRef.LoopTrackBar, sceneIndex: Int): EndlessLoop {
        val slide = slides[sceneIndex]
        val seams = (planned.slideBeatPlans[slide.id]?.indices ?: IntRange.EMPTY).mapNotNull { beat ->
            val heldMs = timeline.timeMsFor(sceneIndex, beat).toLong()
            val originMs = timeline.loopOriginMs(ref.loopId, heldMs) ?: return@mapNotNull null
            // On a beat before its start, the loop waits on its first frame.
            if (originMs - (ref.start?.effectiveDelayMs ?: 0L) > heldMs) return@mapNotNull null
            Seam(beat, seamAfter(heldMs, originMs, ref.effectivePeriodMs))
        }
        val users = slide.nodes.flatMap(::withDescendants).filter { it.specimen?.ref == ref.specimenRef }.map { it.id }
        return EndlessLoop(
            sceneIndex = sceneIndex,
            elements = if (ref.perNode || users.isEmpty()) listOf(ref.nodeId) else users,
            periodMs = ref.effectivePeriodMs,
            seams = seams,
            loopId = ref.loopId,
        )
    }

    /** The first seam of a loop that started at [startMs] with room for two frames before it since [heldMs]. */
    private fun seamAfter(heldMs: Long, startMs: Long, periodMs: Long): Long {
        val period = periodMs.coerceAtLeast(1L)
        val rounds = (heldMs + 2 - startMs + period - 1).floorDiv(period).coerceAtLeast(1L)
        return startMs + rounds * period
    }

    /**
     * The deck with every looping build but the one of [loop] played once. That keeps the length of every beat.
     * The loop itself plays without its `fps`. A step can start 1 ms early, so the last frame of a loop with steps
     * would already show the next round, and a jump would stay hidden.
     */
    private fun isolated(loop: EndlessLoop): DeckDocument = document.copy(
        slides = document.slides.map { slide ->
            val keep = loop.takeIf { it.buildIndex != null && slides[it.sceneIndex].id == slide.id }
            slide.copy(nodes = slide.nodes.map { withoutLoops(it, keep) })
        },
    )

    private fun withoutLoops(node: NodeSpec, keep: EndlessLoop?): NodeSpec {
        val builds = node.builds.mapIndexed { index, build ->
            val kept = keep != null && index == keep.buildIndex && node.id == keep.elements.single()
            when {
                build !is Build.Emphasis || build.repeat != BuildRepeat.Loop -> build
                kept -> build.copy(fps = null)
                else -> build.copy(repeat = null)
            }
        }
        val children = node.children.map { withoutLoops(it, keep) }
        return node.copy(
            builds = builds,
            stack = node.stack?.copy(children = children),
            row = node.row?.copy(children = children),
            column = node.column?.copy(children = children),
            loupe = node.loupe?.copy(children = children),
        )
    }

    private fun withDescendants(node: NodeSpec): List<NodeSpec> = listOf(node) + node.children.flatMap(::withDescendants)

    private fun report(loop: EndlessLoop, jump: Jump, number: Int, renderer: CaptureRenderer, outDir: Path): LoopSeamJump {
        val slide = slides[loop.sceneIndex]
        fun write(part: String, rgba: ByteArray): String {
            val name = String.format(Locale.US, "loop-%02d-%s-b%d-%s.png", number, planner.safe(slide.id), jump.beat, part)
            return outDir.resolve(name).also { Files.write(it, renderer.encodePng(rgba)) }.toString()
        }
        return LoopSeamJump(
            slideNumber = loop.sceneIndex + 1,
            slideId = slide.id,
            beat = jump.beat,
            kind = if (loop.loopId != null) "specimen" else "build",
            elements = loop.elements,
            effect = loop.effect,
            loopId = loop.loopId,
            periodMs = loop.periodMs,
            place = stagePlace(jump.difference),
            changedPercent = rounded(jump.difference.changed * 100),
            strengthPercent = rounded(jump.difference.strength * 100),
            endFrame = write("end", jump.end),
            startFrame = write("start", jump.start),
        )
    }

    /** The box in stage units. A picture with other proportions than the stage shows it whole and centred. */
    private fun stagePlace(difference: SeamDifference): StagePickFrame {
        val stage = document.stage
        val scale = minOf(width.toDouble() / stage.width, height.toDouble() / stage.height)
        fun toStage(pixel: Int, picture: Int, size: Int): Double =
            ((pixel - (picture - size * scale) / 2) / scale).coerceIn(0.0, size.toDouble())
        val x = rounded(toStage(difference.left, width, stage.width))
        val y = rounded(toStage(difference.top, height, stage.height))
        return StagePickFrame(
            x = x,
            y = y,
            w = rounded(toStage(difference.right, width, stage.width) - x),
            h = rounded(toStage(difference.bottom, height, stage.height) - y),
        )
    }

    private fun rounded(value: Double): Double = (value * 10).roundToLong() / 10.0
}
