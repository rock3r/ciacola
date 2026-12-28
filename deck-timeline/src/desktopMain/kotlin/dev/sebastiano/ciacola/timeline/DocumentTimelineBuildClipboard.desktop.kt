package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.core.fonts.FontAxisCatalog
import dev.sebastiano.ciacola.document.AxisEffects
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.BuildEffectRegistry
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckStructureEdits
import dev.sebastiano.ciacola.document.DeliveryBy
import dev.sebastiano.ciacola.document.EditedBuildLinks
import dev.sebastiano.ciacola.document.LoupeBuilds
import dev.sebastiano.ciacola.document.LoupeGlass
import dev.sebastiano.ciacola.document.ManualStart
import dev.sebastiano.ciacola.document.ManualStarts
import dev.sebastiano.ciacola.document.MotionChannelNames
import dev.sebastiano.ciacola.document.NodeKind
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.PieceDelivery
import dev.sebastiano.ciacola.document.ReplacedBuildWaits
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import dev.sebastiano.ciacola.ui.shortcut.StudioKeymap
import java.util.IdentityHashMap
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.Text

/**
 * Effect builds copied from [sourceNodeId] on [sourceSlideId], ready to paste onto other nodes. [starts]
 * are the delays of the ones that the author moved by hand.
 */
@Immutable
data class CopiedBuilds(
    val sourceSlideId: String,
    val sourceNodeId: String,
    val builds: List<Build>,
    val starts: Map<CopiedStart, Int> = emptyMap(),
)

/**
 * Where a hand-set start applies: the index of its build in [CopiedBuilds.builds], and how many build
 * steps after that build's own one. Only a chart or table that builds in over several steps has a later one.
 */
@Immutable
data class CopiedStart(val build: Int, val stepsLater: Int)

/** What a paste did: how many builds landed, and why the others were left out. */
@Immutable
data class BuildPasteResult(val pasted: Int, val skipped: List<String>)

/**
 * Animation Painter for Studio: copies a node's enter, exit and emphasis builds (effect, args,
 * channels, delivery, stagger, timing, repeat) and pastes them onto another node, keeping their
 * beats. Pasting replaces the target's own enter, exit and emphasis builds and keeps its `change`,
 * `playback` and `sim` builds, which describe that node's own content.
 *
 * Pasted builds lose their `id` and `after` (they named the source's builds), keep their beat
 * (clamped to the target slide's beats), drop manual stagger offsets (they named the source's
 * pieces), fall back to `by: whole` when the target cannot split into that unit, and are left out
 * when their effect does not play on the target (for example `keyboard` on a shape, `wipe` on a loupe,
 * `weightPulse` on a text whose font has no weight axis). Exits
 * and emphasis may land on the first beat: the slide's entrance plays them like any later step.
 * Changes are never copied, so none can land on the first beat, where a change is the resting look.
 *
 * A start that the author gave a copied build by hand comes along, also to the beat a build is clamped
 * to, while that build plays first there. The target's own hand-set starts stay only on the builds that
 * stay and that they moved before.
 *
 * On a step where a pasted build plays, the other elements that waited for the target's old builds wait
 * for the pasted ones, and the first pasted build waits for what the target's old first build there
 * waited for ([ReplacedBuildWaits]). A pasted build with a hand-set start keeps that start instead of the
 * wait: a build that waits ignores its hand-set start.
 */
internal object DocumentTimelineBuildClipboard {

    /** The copyable builds of [node], with its hand-set [starts] by beat ([ManualStarts.of]). */
    fun copy(slideId: String, node: NodeSpec, starts: Map<Int, ManualStart> = emptyMap()): CopiedBuilds? {
        val copiedIndices = node.builds.indices.filter { isEffect(node.builds[it]) }
        if (copiedIndices.isEmpty()) return null
        val copiedStarts = starts.entries.mapNotNull { (beat, start) ->
            val build = node.builds[start.buildIndex]
            // A pasted build waits for nothing, so a start that the planner ignored would start to count.
            if (!isEffect(build) || !start.counts) return@mapNotNull null
            CopiedStart(copiedIndices.indexOf(start.buildIndex), beat - build.beat) to start.delayMs
        }
        return CopiedBuilds(slideId, node.id, copiedIndices.map { node.builds[it] }, copiedStarts.toMap())
    }

    /**
     * Pastes [copied] onto the node. [catalog] tells which axes the fonts of the target have, and
     * [themeName] is the theme that the deck is shown in, which can set those fonts.
     */
    fun paste(
        doc: DeckDocument,
        slideId: String,
        nodeId: String,
        copied: CopiedBuilds,
        effects: BuildEffectRegistry = BuildEffectRegistry.Standard,
        themeName: String? = null,
        catalog: FontAxisCatalog = FontAxisCatalog.Empty,
    ): Pair<DeckDocument, BuildPasteResult> {
        val slide = doc.slides.firstOrNull { it.id == slideId } ?: return doc to BuildPasteResult(0, emptyList())
        val lastBeat = slide.beats.lastIndex.coerceAtLeast(0)
        val target = DocumentTimelineMutationSupport.findNodeOnSlide(doc, slideId, nodeId) ?: return doc to BuildPasteResult(0, emptyList())
        val skipped = ArrayList<String>()
        // The index in the copy of each adapted build. Each one is a new object, so equal builds stay apart.
        val copiedIndexOf = IdentityHashMap<Build, Int>()
        val playable = copied.builds.mapIndexedNotNull { index, build ->
            val effectId = when (build) {
                is Build.Enter -> build.effect
                is Build.Exit -> build.effect
                is Build.Emphasis -> build.effect
                else -> return@mapIndexedNotNull null
            }
            val decl = effects.find(effectId)
            val kind = target.kind
            if (decl != null && kind != null && kind !in decl.supportedNodeKinds) {
                skipped += "'$effectId' does not play on ${kind.name.lowercase()} nodes"
                return@mapIndexedNotNull null
            }
            val pasted = adapt(build, lastBeat)
            // The lens of a loupe plays only a few effects, and `emerge` and `melt` only as glass on that step.
            if (kind == NodeKind.Loupe && !LoupeBuilds.plays(effectId, LoupeBuilds.isGlassDuring(target, pasted.beat))) {
                skipped += "'$effectId' " + if (effectId in LoupeGlass.GLASS_EFFECTS) "plays only on glass loupes" else "does not play on loupe nodes"
                return@mapIndexedNotNull null
            }
            pasted.also { copiedIndexOf[it] = index }
        }
        val adapted = withoutStillAxisEffects(target, playable, skipped) { node, build ->
            axisReason(doc, themeName, node, build, effects, catalog)
        }
        if (adapted.isEmpty()) return doc to BuildPasteResult(0, skipped)
        // Remove the target's own effect builds the way deleting them does, so builds that waited
        // on them (`after: "box#in"`, here or on other nodes) are re-pointed instead of dangling.
        val original = target.builds
        val ownStarts = ManualStarts.of(doc, slideId, target)
        var next = doc
        for (i in original.indices.reversed()) {
            if (isEffect(original[i])) next = DeckStructureEdits.deleteBuild(next, slideId, nodeId, i)
        }
        var sequence = emptyList<Build>()
        next = DocumentTimelineMutationSupport.updateNodeOnSlide(next, slideId, nodeId) { node ->
            sequence = mergeIntoSequence(original, node.builds, adapted)
            val merged = node.copy(builds = sequence)
            // Every effect build is a pasted one now. Each plays on the element as the changes before it left it.
            merged.copy(builds = merged.builds.mapIndexed { i, build -> withPlayableUnit(build, EffectAvailability.nodeForPicker(merged, i), effects) })
        }
        next = ReplacedBuildWaits.keep(
            before = doc,
            after = next,
            slideId = slideId,
            nodeId = nodeId,
            isReplaced = { isEffect(original[it]) },
            isNew = { sequence[it] in copiedIndexOf },
            hasOwnStart = { index -> copied.starts.keys.any { it.build == copiedIndexOf[sequence[index]] } },
        )
        // The target's kept builds, in the order they have in both lists.
        val keptIndices = original.indices.filterNot { isEffect(original[it]) }
        // A change of the target stays. What waited for it as the last build on its step still does.
        next = EditedBuildLinks.follow(doc, next, slideId, nodeId) { index ->
            if (sequence[index] in copiedIndexOf) null else keptIndices[sequence.take(index).count { it !in copiedIndexOf }]
        }
        next = ManualStarts.replace(next, slideId, nodeId) { beat, index ->
            val build = sequence[index]
            val copiedIndex = copiedIndexOf[build]
            if (copiedIndex != null) {
                copied.starts[CopiedStart(copiedIndex, beat - build.beat)]
            } else {
                val originalIndex = keptIndices[sequence.take(index).count { it !in copiedIndexOf }]
                ownStarts[beat]?.takeIf { it.buildIndex == originalIndex }?.delayMs
            }
        }
        return next to BuildPasteResult(adapted.size, skipped)
    }

    /**
     * [pasted] without the builds that have a [reason] to be left out, which goes into [skipped]. [reason]
     * gets the element as it stands when the build plays: a Change of the target before it can set another font.
     */
    private fun withoutStillAxisEffects(
        target: NodeSpec,
        pasted: List<Build>,
        skipped: MutableList<String>,
        reason: (NodeSpec, Build) -> String?,
    ): List<Build> {
        val retained = target.builds.filterNot(::isEffect)
        var left = pasted
        while (true) {
            val merged = target.copy(builds = mergeIntoSequence(target.builds, retained, left))
            var still: Build? = null
            for ((index, build) in merged.builds.withIndex()) {
                if (!isEffect(build)) continue
                skipped += reason(EffectAvailability.nodeForPicker(merged, index), build) ?: continue
                still = build
                break
            }
            if (still == null) return left
            // The builds after it can move up, to before a Change of the font, so they are checked again.
            left = left.filterNot { it === still }
        }
    }

    /**
     * Why the font axis effect of [build] shows nothing on [node], or `null` when it plays or can play: the
     * rule of the effect picker ([EffectAvailability.unavailableReason]), but one face that can
     * have the axis keeps the effect. An enter or an exit always shows or hides the element, so only an emphasis can show nothing.
     */
    private fun axisReason(
        doc: DeckDocument,
        themeName: String?,
        node: NodeSpec,
        build: Build,
        effects: BuildEffectRegistry,
        catalog: FontAxisCatalog,
    ): String? {
        if (build !is Build.Emphasis || build.effect !in AxisEffects.AXIS_ONLY_IDS) return null
        // The author can add a channel to the effect, such as a rotation. The text then moves with any font.
        val ownAxis = MotionChannelNames.axis(AxisEffects.requiredAxis(build.effect, build.args).orEmpty())
        if (build.channels.keys.any { it != ownAxis }) return null
        val decl = effects.find(build.effect) ?: return null
        return EffectAvailability.unavailableReason(doc, themeName, node, decl, catalog, build.args, lenient = true)
            ?.let { "'${build.effect}' is $it" }
    }

    private fun isEffect(b: Build) = b is Build.Enter || b is Build.Exit || b is Build.Emphasis

    /**
     * [retained] (the target's other builds, in their [original] order) with [pasted] slotted in,
     * never reordering either. Builds on one node and beat play in list order, so pasted builds take
     * the places the target's effect builds held on their beat (extra ones follow the last of them).
     * On a beat where the target had no effect build, that beat's pasted builds go in as one block,
     * in copy order: before the beat's other builds when the block starts with an enter (the node
     * appears before they change it), after them otherwise. On a beat with no builds at all, pasted
     * builds go at the end.
     */
    private fun mergeIntoSequence(original: List<Build>, retained: List<Build>, pasted: List<Build>): List<Build> {
        val pending = LinkedHashMap<Int, ArrayDeque<Build>>()
        for (b in pasted) pending.getOrPut(b.beat) { ArrayDeque() } += b
        val lastSlot = HashMap<Int, Int>()
        val firstKept = HashMap<Int, Int>()
        val lastKept = HashMap<Int, Int>()
        for ((i, b) in original.withIndex()) {
            if (isEffect(b)) {
                lastSlot[b.beat] = i
            } else {
                firstKept.putIfAbsent(b.beat, i)
                lastKept[b.beat] = i
            }
        }
        val out = ArrayList<Build>(retained.size + pasted.size)
        val kept = retained.iterator()
        fun emit(beat: Int) {
            val queue = pending.remove(beat) ?: return
            out += queue
        }
        for ((i, b) in original.withIndex()) {
            val beat = b.beat
            if (isEffect(b)) {
                if (i == lastSlot[beat]) emit(beat) else pending[beat]?.removeFirstOrNull()?.let { out += it }
            } else {
                val noSlot = beat !in lastSlot
                if (noSlot && i == firstKept[beat] && pending[beat]?.firstOrNull() is Build.Enter) emit(beat)
                out += kept.next()
                if (noSlot && i == lastKept[beat]) emit(beat)
            }
        }
        for (queue in pending.values) out += queue
        return out
    }

    /** [build], or the same build with `by: whole` when its effect cannot split [target] into its unit. */
    private fun withPlayableUnit(build: Build, target: NodeSpec, effects: BuildEffectRegistry): Build {
        val by = BuildEffectEdits.byOf(build)
        if (by == DeliveryBy.Whole) return build
        val decl = DocumentTimelineAxisEdits.effectOf(build)?.let(effects::find)
        return if (PieceDelivery.deliversPieces(decl, by, target)) build else BuildEffectEdits.withBy(build, DeliveryBy.Whole)
    }

    private fun adapt(build: Build, lastBeat: Int): Build {
        val beat = { b: Int -> b.coerceIn(0, lastBeat) }
        return when (build) {
            is Build.Enter -> build.copy(id = null, after = null, beat = beat(build.beat), stagger = build.stagger?.copy(manual = emptyMap()))
            is Build.Exit -> build.copy(id = null, after = null, beat = beat(build.beat), stagger = build.stagger?.copy(manual = emptyMap()))
            is Build.Emphasis -> build.copy(id = null, after = null, beat = beat(build.beat), stagger = build.stagger?.copy(manual = emptyMap()))
            else -> build
        }
    }
}

/** The node the Animate inspector shows: the selected track's node, else the stage-selected one. */
internal fun DocumentTimelineController.inspectedNode(): Pair<String, String>? {
    val ref = selectedTrackRef()
    if (ref is DocumentTimelineTrackRef.SlideBuildTrack) return ref.slideId to ref.nodeId
    val slideId = currentPresentedSlideId ?: return null
    val nodeId = highlightedNodeId ?: return null
    return slideId to nodeId
}

/** What a copy of the inspected node's builds holds now; `null` when it has none. */
private fun DocumentTimelineController.copyOfInspectedNode(): CopiedBuilds? {
    val (slideId, nodeId) = inspectedNode() ?: return null
    val node = DocumentTimelineMutationSupport.findNodeOnSlide(store.document, slideId, nodeId) ?: return null
    return DocumentTimelineBuildClipboard.copy(slideId, node, ManualStarts.of(store.document, slideId, node))
}

/** Copies the inspected node's builds. When it has none, the clipboard row says so, and the result is `false`. */
internal fun DocumentTimelineController.copyBuildsOfInspectedNode(): Boolean {
    val copy = copyOfInspectedNode()
    if (copy == null) {
        val facts = buildClipboardFacts(this)
        buildClipboardReport = BuildClipboardReport(listOfNotNull("Nothing to copy.", facts.holding).joinToString(" "), facts)
        return false
    }
    copiedBuilds = copy
    return true
}

/**
 * Pastes the copied builds onto the inspected node as one undoable edit. `null` when there is
 * nothing to paste or no valid target, also when the inspected node still has exactly what was copied
 * from it; otherwise the result, including why builds were left out
 * when none could be pasted. The clipboard row reports that result, for the button and for the keys.
 */
internal fun DocumentTimelineController.pasteBuildsOntoInspectedNode(): BuildPasteResult? {
    val copied = copiedBuilds ?: return null
    val (slideId, nodeId) = inspectedNode() ?: return null
    if (store.isReadOnly || copied == copyOfInspectedNode()) return null
    onBeforeBuildStepEdit?.invoke()
    var result: BuildPasteResult? = null
    applyDocumentMutation("Paste animations", useActiveGesture = false) { doc ->
        val (next, r) = DocumentTimelineBuildClipboard.paste(
            doc, slideId, nodeId, copied, themeName = activeThemeName, catalog = fontAxisCatalog,
        )
        result = r
        next
    }
    return result?.also { buildClipboardReport = BuildClipboardReport(it.reportText(), buildClipboardFacts(this)) }
}

private fun BuildPasteResult.reportText(): String = when {
    pasted == 0 && skipped.isNotEmpty() -> "Nothing pasted: ${skipped.joinToString("; ")}."
    pasted == 0 -> "Nothing pasted."
    skipped.isEmpty() -> "Pasted ${animationsLabel(pasted)}."
    else -> "Pasted $pasted; left out ${skipped.size}: ${skipped.joinToString("; ")}."
}

/**
 * "Copy builds" / "Paste builds" row of the Animate inspector (Cmd/Ctrl+Shift+C and +V), with a
 * one-line report of the last paste.
 */
@Composable
internal fun BuildClipboardRow(controller: DocumentTimelineController) {
    // One derived read: a bar drag changes neither answer, so it recomposes nothing here.
    val facts by remember(controller) { derivedStateOf { buildClipboardFacts(controller) } }
    val (hasCopyableBuilds, canPaste, holding) = facts
    fun showReport(text: String) {
        controller.buildClipboardReport = BuildClipboardReport(text, buildClipboardFacts(controller))
    }
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CompactTextButton(
            label = "Copy Animations",
            onClick = {
                if (controller.copyBuildsOfInspectedNode()) showReport("Copied ${animationsLabel(controller.copiedBuilds?.builds.orEmpty().size)}.")
            },
            tag = "ciacola-builds-copy",
            enabled = hasCopyableBuilds,
        )
        CompactTextButton(
            label = "Paste Animations",
            onClick = { controller.pasteBuildsOntoInspectedNode() },
            tag = "ciacola-builds-paste",
            enabled = canPaste,
        )
    }
    // A report stands only for what it was about: the keys copy without a report.
    val caption = controller.buildClipboardReport?.takeIf { it.facts == facts }?.text ?: holding
    if (caption != null) {
        Text(caption, style = studioCaptionStyle(), color = JewelTheme.globalColors.text.normal.copy(alpha = 0.78f))
    }
}

/** What the last Copy or Paste did, with the [facts] it left behind. */
@Immutable
internal data class BuildClipboardReport(val text: String, val facts: BuildClipboardFacts)

/** What the clipboard row shows: whether Copy and Paste are enabled, and what it holds. */
@Immutable
internal data class BuildClipboardFacts(
    val canCopy: Boolean,
    val canPaste: Boolean,
    val holding: String?,
    val copied: CopiedBuilds?,
    val inspected: Pair<String, String>?,
)

private fun buildClipboardFacts(controller: DocumentTimelineController): BuildClipboardFacts {
    val copied = controller.copiedBuilds
    val inspected = controller.inspectedNode()
    val copyNow = controller.copyOfInspectedNode()
    val canPaste = copied != null && inspected != null && !controller.store.isReadOnly && copied != copyNow
    val holding = copied?.let {
        "Holding ${animationsLabel(it.builds.size)} from ${stageNodeName(controller, it.sourceSlideId, it.sourceNodeId)} " +
            "(${StudioKeymap.Default.shortcutText(StudioActions.TimelinePasteBuilds)} pastes, replacing enter, exit and emphasis animations)."
    }
    return BuildClipboardFacts(copyNow != null, canPaste, holding, copied, inspected)
}
