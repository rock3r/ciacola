package dev.sebastiano.ciacola.timeline

import dev.sebastiano.ciacola.document.nodeTypeLabel
import dev.sebastiano.ciacola.ui.inspectorSelectionSubtitle
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.BuildRepeat
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.CurveEvaluator
import dev.sebastiano.ciacola.document.CurvePresetCatalog
import dev.sebastiano.ciacola.document.DeckDisplayNames
import dev.sebastiano.ciacola.document.DeckSpecimenRegistry
import dev.sebastiano.ciacola.document.MarkPayload
import dev.sebastiano.ciacola.document.MarkStyles
import dev.sebastiano.ciacola.document.NODE_NAME_MAX_CHARS
import dev.sebastiano.ciacola.document.NodeKind
import dev.sebastiano.ciacola.document.clampedRange
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TrackKind
import dev.sebastiano.ciacola.document.TransitionType
import java.util.Locale
import kotlinx.serialization.json.JsonObject
import kotlin.math.pow

/**
 * Plain, author-facing display names for timeline slides, beats, nodes, tracks and curves.
 *
 * Raw document IDs never appear in labels; they are reserved for tooltips. Delegates shared
 * slide/beat/curve formatting to [DeckDisplayNames] in `deck-core`.
 */
internal object TimelineDisplayNames {
    private const val EXCERPT_MAX_CHARS = 26
    private val WhitespaceRunRegex = Regex("\\s+")
    private val CamelBoundaryRegex = Regex("([a-z0-9])([A-Z])")
    private val DelimiterRunRegex = Regex("[-_.]+")
    private val MarkdownPunctuationRegex = Regex("\\*+|`+|~~|__")
    private val MarkdownHeadingPrefixRegex = Regex("(?m)^\\s*#+\\s*")

    /** `Base` for beat 0, `Build N` afterwards. */
    fun beatLabel(beatIndex: Int): String = DeckDisplayNames.beatDisplayName(beatIndex)

    /** The slide's name ([DeckDisplayNames.slideName]), falling back to `Slide N` (1-based). */
    fun slideTitle(slide: SlideSpec?, sceneIndex: Int, specimens: DeckSpecimenRegistry = DeckSpecimenRegistry.Empty): String =
        slide?.let { DeckDisplayNames.slideName(it, specimens) } ?: "Slide ${sceneIndex + 1}"

    /** `N · Name` (or just `Slide N` when the slide has no name to show). */
    fun slideSegmentLabel(slide: SlideSpec?, sceneIndex: Int, specimens: DeckSpecimenRegistry = DeckSpecimenRegistry.Empty): String {
        val name = slide?.let { DeckDisplayNames.slideName(it, specimens) }
        return if (name == null) "Slide ${sceneIndex + 1}" else "${sceneIndex + 1} · $name"
    }

    /** Drops raw markdown punctuation (`**`, `__`, backticks, leading `#`) so excerpts read as prose. */
    fun stripMarkdownPunctuation(text: String): String {
        var hasMarkdownChar = false
        for (i in 0 until text.length) {
            when (text[i]) {
                '*', '`', '~', '_', '#' -> {
                    hasMarkdownChar = true
                    break
                }
            }
        }
        if (!hasMarkdownChar) return text.trim()
        return text.replace(MarkdownPunctuationRegex, "").replace(MarkdownHeadingPrefixRegex, "").trim()
    }

    /** Trims and collapses whitespace, ellipsizing anything longer than [maxChars]. */
    fun excerpt(text: String, maxChars: Int = EXCERPT_MAX_CHARS): String {
        val collapsed = text.replace(WhitespaceRunRegex, " ").trim()
        if (collapsed.length <= maxChars) return collapsed
        val cut = collapsed.take(maxChars - 1)
        val wordBreak = cut.lastIndexOf(' ')
        val head = if (wordBreak > maxChars * 0.6) cut.substring(0, wordBreak) else cut
        return head.trimEnd() + "…"
    }

    /**
     * Readable node name: the author's name when it has one, else the whole text for text nodes
     * (up to [NODE_NAME_MAX_CHARS]; rows cut it by their width, #515), the specimen label for
     * specimens, and a humanized kind or id for everything else (`Rectangle`, `Image`, `Arrow`).
     */
    fun nodeName(node: NodeSpec?, nodeId: String, specimens: DeckSpecimenRegistry = DeckSpecimenRegistry.Empty): String {
        if (node == null) return humanizeId(nodeId)
        // The author's own name wins, as in the Design tab and Layers (#180).
        node.name?.trim()?.takeIf { it.isNotEmpty() }?.let { return excerpt(it, maxChars = NODE_NAME_MAX_CHARS) }
        node.text?.value?.plainText?.let(::stripMarkdownPunctuation)?.takeIf { it.isNotBlank() }
            ?.let { return excerpt(it, maxChars = NODE_NAME_MAX_CHARS) }
        if (node.code != null) return "Code · ${humanizeId(nodeId)}"
        node.specimen?.let { sp ->
            val decl = specimens.find(sp.ref)
            return decl?.label?.takeIf { it.isNotBlank() } ?: humanizeId(sp.ref.substringAfterLast('.'))
        }
        return when (node.kind) {
            NodeKind.Shape -> "Shape · ${humanizeId(nodeId)}"
            NodeKind.Image -> "Image · ${humanizeId(nodeId)}"
            NodeKind.Connector -> "Connector · ${humanizeId(nodeId)}"
            NodeKind.Particles -> "Particles · ${humanizeId(nodeId)}"
            NodeKind.Mark -> markName(node.mark!!, anchorText = null)
            NodeKind.Stack, NodeKind.Row, NodeKind.Column, NodeKind.Loupe ->
                "${DeckDisplayNames.nodeTypeLabel(node)} · ${humanizeId(nodeId)}"
            else -> humanizeId(nodeId)
        }
    }

    /**
     * A mark's row name, under the text it marks: `Highlight · “marked words”`. Without the
     * anchored text ([anchorText] `null`) it names the anchor instead.
     */
    fun markName(mark: MarkPayload, anchorText: String?): String {
        val style = when (MarkStyles.styleOf(mark)) {
            MarkStyles.UNDERLINE -> "Underline"
            MarkStyles.STRIKE -> "Strike"
            MarkStyles.BOX -> "Box"
            else -> "Highlight"
        }
        val marked = anchorText?.let { text -> mark.clampedRange(text.length)?.let { text.substring(it.first, it.last + 1) } }
            ?.let(::stripMarkdownPunctuation)?.takeIf { it.isNotBlank() }
        return if (marked != null) "$style · “${excerpt(marked, maxChars = 32)}”" else "$style · ${humanizeId(mark.anchor)}"
    }

    /** `s1:hero-title` -> `Hero title`; `reticulate-splin-bg-3` -> `Reticulate splin bg 3`. */
    fun humanizeId(id: String): String {
        val local = id.substringAfterLast(':').substringAfterLast('/')
        val spaced = local
            .replace(CamelBoundaryRegex, "$1 $2")
            .replace(DelimiterRunRegex, " ")
            .trim()
            .lowercase(Locale.US)
        if (spaced.isEmpty()) return id
        return spaced.replaceFirstChar { it.titlecase(Locale.US) }
    }

    /**
     * An effect's name for a build of that kind: [humanizeId], except `moveIn` as an exit, which moves the
     * element off stage without fading and is called "Move out" (#305).
     */
    fun effectName(effectId: String, exit: Boolean): String =
        if (exit && effectId == MOVE_IN) "Move out" else humanizeId(effectId)

    private const val MOVE_IN = "moveIn"

    /** The type of a build, as the track list shows it after the element: `Enter`, `Change`, `Exit`. */
    fun buildTypeName(build: Build?, kind: TrackKind): String = when (build) {
        is Build.Enter -> "Enter"
        is Build.Exit -> "Exit"
        is Build.Emphasis -> "Emphasis"
        is Build.Change -> "Change"
        is Build.Playback -> "Playback"
        is Build.Sim -> "Particles"
        null -> humanizeId(kind.name)
    }

    /**
     * The type of a cross-slide track: the transition's name (`Magic Move`) for an element that
     * moves and for the slide itself, `Exit` or `Enter` for an element that leaves or arrives.
     */
    fun transitionTrackTypeName(kind: TrackKind, type: TransitionType, isSlideTransition: Boolean): String = when {
        isSlideTransition -> transitionTypeName(type)
        kind == TrackKind.TransitionExit -> "Exit"
        kind == TrackKind.TransitionEnter -> "Enter"
        else -> transitionTypeName(type)
    }

    /** Short build effect name (`Enter · Fade move`). */
    fun buildKindLabel(build: Build?, kind: TrackKind): String = when (build) {
        is Build.Enter -> "Enter · ${humanizeId(build.effect)}"
        is Build.Exit -> "Exit · ${effectName(build.effect, exit = true)}"
        is Build.Emphasis -> "Emphasis · ${humanizeId(build.effect)}${repeatSuffix(build)}"
        is Build.Change -> changeLabel(build)
        is Build.Playback -> "Playback · ${humanizeId(build.action.name)}"
        is Build.Sim -> "Particles · ${humanizeId(build.action.name)}${build.target?.let { " · ${humanizeId(it)}" }.orEmpty()}"
        null -> humanizeId(kind.name)
    }

    /**
     * What a Change build changes, in reading order and without repeats: `Text` (new words),
     * `Text style`, `Position`, `Size`, `Code`, or the humanized name of any other property.
     */
    fun changedProperties(build: Build.Change): List<String> = build.set.entries.flatMap { (key, value) ->
        val fields = (value as? JsonObject)?.keys.orEmpty()
        when (key) {
            "text" -> listOfNotNull(
                "Text".takeIf { fields.isEmpty() || "value" in fields },
                "Text style".takeIf { fields.any { it != "value" } },
            )
            "frame" -> listOfNotNull(
                "Position".takeIf { fields.isEmpty() || "x" in fields || "y" in fields },
                "Size".takeIf { "w" in fields || "h" in fields },
            )
            "code" -> listOf("Code")
            else -> listOf(humanizeId(key))
        }
    }.distinct()

    /** `Change · Text`, `Change · Position, Size`, `Change · Text, Size +1`; `Change` when it sets nothing. */
    fun changeLabel(build: Build.Change): String {
        val changed = changedProperties(build)
        if (changed.isEmpty()) return "Change"
        val shown = changed.take(2).joinToString(", ")
        val more = if (changed.size > 2) " +${changed.size - 2}" else ""
        return "Change · $shown$more"
    }

    /**
     * ` · ×3` and ` · loop` marks for a repeated emphasis bar; empty for one pass. Auto-reverse is not
     * text: the lane and the Animate pane draw it as an icon (see [TimelineBlockBar.autoReverse]).
     */
    fun repeatSuffix(build: Build.Emphasis): String = when (val repeat = build.repeat) {
        BuildRepeat.Loop -> " · loop"
        is BuildRepeat.Count -> if (repeat.times > 1) " · ×${repeat.times}" else ""
        null -> ""
    }

    /** `Build 1 · A scene begins…` — beat number first so two builds of one node never collide. */
    fun buildTrackLabel(beatIndex: Int, node: NodeSpec?, nodeId: String, specimens: DeckSpecimenRegistry): String =
        "${beatLabel(beatIndex)} · ${nodeName(node, nodeId, specimens)}"

    /** `Build 2 · Kaleidoscope · Intensity` for specimen parameter tracks. */
    fun specimenTrackLabel(
        beatIndex: Int,
        node: NodeSpec?,
        nodeId: String,
        trackName: String,
        specimens: DeckSpecimenRegistry,
    ): String = "${beatLabel(beatIndex)} · ${nodeName(node, nodeId, specimens)} · ${humanizeId(trackName)}"

    /**
     * Cross-slide transition track: `→ Shared move · Title` for nodes, or `→ Slide 2 · Dissolve`
     * for the synthetic whole-slide transition track (never the raw `@transition:…` id).
     */
    fun transitionTrackLabel(
        kind: TrackKind,
        toSlide: SlideSpec?,
        toSceneIndex: Int,
        node: NodeSpec?,
        nodeId: String,
        transitionType: TransitionType?,
        specimens: DeckSpecimenRegistry,
    ): String {
        val target = slideTitle(toSlide, toSceneIndex, specimens)
        if (nodeId.startsWith("@transition") || kind == TrackKind.TransitionSlide) {
            val typeName = transitionType?.let { transitionTypeName(it) } ?: "Transition"
            return "→ $target · $typeName"
        }
        val phase = when (kind) {
            TrackKind.TransitionMove -> "Move"
            TrackKind.TransitionExit -> "Exit"
            TrackKind.TransitionEnter -> "Enter"
            else -> humanizeId(kind.name)
        }
        return "→ $target · $phase · ${nodeName(node, nodeId, specimens)}"
    }

    fun transitionTypeName(type: TransitionType): String = when (type) {
        TransitionType.MagicMove -> "Magic Move"
        else -> humanizeId(type.name)
    }

    // ── Curves ──────────────────────────────────────────────────────────────────────────────────

    /**
     * Human preset name for [curve], taken from [CurvePresetCatalog] so that labels and pickers
     * agree: `Standard`, `Ease in-out`, `Spring`, `Fade and move: leave`, and so on. A bezier that
     * matches a common easing takes that easing's name. Any other bezier, or an unknown preset id,
     * is `Custom`. Never the serialized control-point tuple.
     */
    fun curveName(curve: Curve?): String = when (curve) {
        null -> "Default"
        is Curve.Preset -> CurvePresetCatalog.nameFor(curve)
        is Curve.Bezier, is Curve.Spring -> DeckDisplayNames.curveDisplayName(curve)
    }

    /** Precise control-point description, reserved for tooltips. */
    fun curveDetail(curve: Curve?): String = when (curve) {
        null -> "Theme default curve"
        is Curve.Preset -> CurveEvaluator.PRESET_BEZIERS[curve.name]?.let { b ->
            "${curveName(curve)} · cubic-bezier(%.2f, %.2f, %.2f, %.2f)".format(Locale.US, b.x1, b.y1, b.x2, b.y2)
        } ?: curveName(curve)
        is Curve.Bezier -> "cubic-bezier(%.2f, %.2f, %.2f, %.2f)".format(Locale.US, curve.x1, curve.y1, curve.x2, curve.y2)
        is Curve.Spring -> "Spring · damping %.2f · stiffness %.0f".format(Locale.US, curve.damping, curve.stiffness)
    }
}


/** One unit for a whole ruler, picked from the tick step and the largest visible tick. */
enum class TimelineRulerUnit { Millis, Seconds, MinSec }

/**
 * Chooses ONE ruler unit from the major tick [stepMs] and the largest visible tick [maxVisibleMs]
 * so a ruler never mixes `1500ms` with `2.0s`:
 * - any visible tick at or past 60 s → `m:ss`;
 * - sub-second steps on a ruler that stays under 2 s → milliseconds;
 * - otherwise seconds.
 */
fun timelineRulerUnitFor(stepMs: Int, maxVisibleMs: Int): TimelineRulerUnit {
    val wholeSecondSteps = stepMs >= 1_000 && stepMs % 1_000 == 0
    return when {
        maxVisibleMs >= 60_000 -> TimelineRulerUnit.MinSec
        !wholeSecondSteps && maxVisibleMs < 2_000 -> TimelineRulerUnit.Millis
        else -> TimelineRulerUnit.Seconds
    }
}

/**
 * The one time format of the timeline, shared by the ruler and the playhead readout so they always
 * agree: [ms] in [unit] (`950ms`, `2.95s`, `7:10.650`) with [fractionDigits] digits after the
 * second. Seconds round to the digits shown; `m:ss` truncates, so a readout never shows the next
 * second early.
 */
fun formatTimelineTime(ms: Int, unit: TimelineRulerUnit, fractionDigits: Int): String {
    val safe = ms.coerceAtLeast(0)
    return when (unit) {
        TimelineRulerUnit.Millis -> "${safe}ms"
        TimelineRulerUnit.Seconds ->
            if (fractionDigits <= 0) "${safe / 1_000}s" else String.format(Locale.US, "%.${fractionDigits}fs", safe / 1_000.0)
        TimelineRulerUnit.MinSec -> {
            val totalSec = safe / 1_000
            val clock = String.format(Locale.US, "%d:%02d", totalSec / 60, totalSec % 60)
            if (fractionDigits <= 0) {
                clock
            } else {
                val digits = fractionDigits.coerceAtMost(3)
                val fraction = (safe % 1_000) / 10.0.pow(3 - digits).toInt()
                "$clock.${fraction.toString().padStart(digits, '0')}"
            }
        }
    }
}

/** The unit the playhead readout of a timeline [totalMs] long uses: the ruler's unit for the whole timeline. */
fun timelineReadoutUnit(totalMs: Int): TimelineRulerUnit = timelineRulerUnitFor(stepMs = 1, maxVisibleMs = totalMs)

/** The playhead readout's time: [ms] to the millisecond in [timelineReadoutUnit] (`2.950s`, `7:10.650`). */
fun formatTimelineReadoutTime(ms: Int, totalMs: Int): String =
    formatTimelineTime(ms, timelineReadoutUnit(totalMs), fractionDigits = 3)

/**
 * Single ruler formatter shared by the master timeline and the loop sub-composition. Pass the
 * ruler's largest visible tick as [maxVisibleMs] so every label on it uses the same unit
 * ([timelineRulerUnitFor]); seconds drop `.0` when every tick is on a whole second (`10s`), and
 * sub-second ticks show as many decimals as the step needs (`1:00.5`, `0:00.05`, `2.05s`), so
 * neighbouring ticks never share a label. Formats through [formatTimelineTime].
 */
fun formatTimelineRulerLabel(ms: Int, stepMs: Int, maxVisibleMs: Int = ms): String {
    val safe = ms.coerceAtLeast(0)
    val wholeSecondSteps = stepMs >= 1_000 && stepMs % 1_000 == 0
    val unit = timelineRulerUnitFor(stepMs, maxVisibleMs.coerceAtLeast(safe))
    // As many digits as the step needs, so neighbouring ticks never share a label (`0:00.05` at 50 ms).
    val digits = when {
        unit == TimelineRulerUnit.Millis || wholeSecondSteps -> 0
        stepMs % 100 == 0 -> 1
        stepMs % 10 == 0 -> 2
        else -> 3
    }
    return formatTimelineTime(safe, unit, digits)
}

/**
 * [nodeId]'s name as the stage shows it, the same as the Design tab's header: resolved at the
 * presented build when [slideId] is the presented slide, else at Base (#149).
 */
internal fun stageNodeName(controller: DocumentTimelineController, slideId: String, nodeId: String): String =
    TimelineDisplayNames.nodeName(stageNode(controller, slideId, nodeId), nodeId, controller.specimens)

/** The subtitle under [stageNodeName] in the header: the element's type, as in the Design tab. */
internal fun stageNodeSubtitle(controller: DocumentTimelineController, slideId: String, nodeId: String): String? {
    val node = stageNode(controller, slideId, nodeId) ?: return null
    return inspectorSelectionSubtitle(stageNodeName(controller, slideId, nodeId), nodeTypeLabel(node), selectedCount = 1)
}

private fun stageNode(controller: DocumentTimelineController, slideId: String, nodeId: String): NodeSpec? {
    val node = drawnSlide(controller.store.document, slideId)?.let { DocumentTimelineMutationSupport.findNodeIn(it, nodeId) } ?: return null
    val beat = if (slideId == controller.currentPresentedSlideId) controller.currentPresentedBeatIndex else 0
    return JsonMergePatch.resolveNodeAtBeat(node, beat)
}
