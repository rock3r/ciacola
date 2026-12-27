package dev.sebastiano.ciacola.document

import kotlin.math.floor

/**
 * Stepped motion: a build with `fps` holds each drawn moment for 1/fps of a second, like stop motion.
 *
 * Only the time is stepped, before any curve. So the picture is a function of the time alone, and
 * scrubbing, backward play and export show the same picture for the same time.
 */
object BuildSteps {
    const val MIN_FPS: Int = 1

    /** The stage draws 60 frames a second, so more steps than that cannot show. */
    const val MAX_FPS: Int = 60

    /**
     * A step starts up to this much early. An export counts a held loop in whole milliseconds, so the
     * frame on a step boundary can be up to 1 ms short of it, and would show the step before.
     */
    private const val BOUNDARY_TOLERANCE_MS = 1.0

    /**
     * The time to draw at [elapsedMs] after the start of a build that lasts [spanMs]: the start of the
     * step that this moment is in. The end is always on time, so the last step can be a short one.
     * Times outside the build stay as they are, and so do all times when [fps] is `null` or not valid.
     */
    fun hold(elapsedMs: Float, spanMs: Int, fps: Int?): Float {
        if (fps == null || fps !in MIN_FPS..MAX_FPS) return elapsedMs
        if (elapsedMs <= 0f || elapsedMs >= spanMs) return elapsedMs
        // Double precision: an hour into a loop, a float is too coarse to count steps.
        val step = floor((elapsedMs.toDouble() + BOUNDARY_TOLERANCE_MS) * fps / 1000.0)
        return (step * 1000.0 / fps).toFloat().coerceAtMost(spanMs.toFloat())
    }
}

/**
 * The segment time that this track draws at segment time [tMs]. All pieces of a build use this one
 * grid, which starts with the build: a stop-motion camera takes one picture of everything.
 */
fun TrackPlan.drawnTimeAt(tMs: Float): Float {
    if (fps == null) return tMs
    // The plan counts one iteration of a loop, but the loop plays on after that.
    val spanMs = if (repeat?.loops == true) Int.MAX_VALUE else durationMs
    return startMs + BuildSteps.hold(tMs - startMs, spanMs, fps)
}

/** This plan with every build smooth; the same plan when no build has steps. */
fun SegmentPlan.withoutSteps(): SegmentPlan =
    if (tracks.none { it.fps != null }) this else copy(tracks = tracks.map { if (it.fps == null) it else it.copy(fps = null) })

/** Checks `fps` of builds. */
internal object BuildStepsValidation {
    fun validate(node: NodeSpec, build: Build, address: String, issues: MutableList<DocumentIssue>) {
        val fps = build.fps ?: return
        val at = "$address/fps"
        if (fps !in BuildSteps.MIN_FPS..BuildSteps.MAX_FPS) {
            issues += DocumentIssue(
                IssueSeverity.LintError,
                "BUILD_FPS_INVALID",
                at,
                "'fps' must be a whole number from ${BuildSteps.MIN_FPS} to ${BuildSteps.MAX_FPS} (got $fps). The build plays smoothly.",
            )
            return
        }
        if (node.kind == NodeKind.Code && build is Build.Change && SegmentPlanner.isCodeWarpChange(build.set)) {
            issues += DocumentIssue(
                IssueSeverity.LintWarning,
                "BUILD_FPS_NO_EFFECT",
                at,
                "A change of the code itself always plays smoothly. Remove 'fps'.",
            )
            return
        }
        val lengthMs = knownLengthMs(build) ?: return
        if (lengthMs * fps <= 1000) {
            issues += DocumentIssue(
                IssueSeverity.LintWarning,
                "BUILD_FPS_TOO_LOW",
                at,
                "At $fps frames per second, one step is as long as this build ($lengthMs ms) or longer. " +
                    "It shows only its start and its end.",
            )
        }
    }

    /** How long [build] plays, when the build itself says it. A spring, a stagger or a default sets it elsewhere. */
    private fun knownLengthMs(build: Build): Long? {
        val durationMs = build.durationMs?.takeIf { it > 0 } ?: return null
        if (build.curve is Curve.Spring) return null
        return when (build) {
            is Build.Enter -> durationMs.toLong().takeIf { build.by == DeliveryBy.Whole }
            is Build.Exit -> durationMs.toLong().takeIf { build.by == DeliveryBy.Whole }
            is Build.Emphasis ->
                (durationMs.toLong() * BuildRepeatTiming.plannedPasses(build.repeat, build.autoReverse))
                    .takeIf { build.by == DeliveryBy.Whole && build.repeat != BuildRepeat.Loop }
            is Build.Change -> durationMs.toLong()
            is Build.Playback, is Build.Sim -> null
        }
    }
}
