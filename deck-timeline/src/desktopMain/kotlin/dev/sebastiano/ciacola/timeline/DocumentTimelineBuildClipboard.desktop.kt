package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.BuildEffectRegistry
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeliveryBy
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.PieceDelivery
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.Text

/** Effect builds copied from [sourceNodeId] on [sourceSlideId], ready to paste onto other nodes. */
@Immutable
data class CopiedBuilds(val sourceSlideId: String, val sourceNodeId: String, val builds: List<Build>)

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
 * when their effect does not support the target's kind (for example `keyboard` on a shape).
 */
internal object DocumentTimelineBuildClipboard {

    /** The copyable builds of [node]. */
    fun copy(slideId: String, node: NodeSpec): CopiedBuilds? {
        val effectBuilds = node.builds.filter { it is Build.Enter || it is Build.Exit || it is Build.Emphasis }
        if (effectBuilds.isEmpty()) return null
        return CopiedBuilds(slideId, node.id, effectBuilds)
    }

    fun paste(
        doc: DeckDocument,
        slideId: String,
        nodeId: String,
        copied: CopiedBuilds,
        effects: BuildEffectRegistry = BuildEffectRegistry.Standard,
    ): Pair<DeckDocument, BuildPasteResult> {
        val slide = doc.slides.firstOrNull { it.id == slideId } ?: return doc to BuildPasteResult(0, emptyList())
        val lastBeat = slide.beats.lastIndex.coerceAtLeast(0)
        val target = DocumentTimelineMutationSupport.findNodeOnSlide(doc, slideId, nodeId) ?: return doc to BuildPasteResult(0, emptyList())
        val skipped = ArrayList<String>()
        val adapted = copied.builds.mapNotNull { build ->
            val effectId = when (build) {
                is Build.Enter -> build.effect
                is Build.Exit -> build.effect
                is Build.Emphasis -> build.effect
                else -> return@mapNotNull null
            }
            val decl = effects.find(effectId)
            val kind = target.kind
            if (decl != null && kind != null && kind !in decl.supportedNodeKinds) {
                skipped += "'$effectId' does not play on ${kind.name.lowercase()} nodes"
                return@mapNotNull null
            }
            adapt(build, target, decl, lastBeat)
        }
        if (adapted.isEmpty()) return doc to BuildPasteResult(0, skipped)
        val next = DocumentTimelineMutationSupport.updateNodeOnSlide(doc, slideId, nodeId) { node ->
            node.copy(builds = node.builds.filterNot { it is Build.Enter || it is Build.Exit || it is Build.Emphasis } + adapted)
        }
        return next to BuildPasteResult(adapted.size, skipped)
    }

    private fun adapt(build: Build, target: NodeSpec, decl: dev.sebastiano.ciacola.document.BuildEffectDeclaration?, lastBeat: Int): Build {
        fun by(requested: DeliveryBy): DeliveryBy =
            if (requested == DeliveryBy.Whole || PieceDelivery.deliversPieces(decl, requested, target)) requested else DeliveryBy.Whole
        val beat = { b: Int -> b.coerceIn(0, lastBeat) }
        return when (build) {
            is Build.Enter -> build.copy(id = null, after = null, beat = beat(build.beat), by = by(build.by), stagger = build.stagger?.copy(manual = emptyMap()))
            is Build.Exit -> build.copy(id = null, after = null, beat = beat(build.beat), by = by(build.by), stagger = build.stagger?.copy(manual = emptyMap()))
            is Build.Emphasis -> build.copy(id = null, after = null, beat = beat(build.beat), by = by(build.by), stagger = build.stagger?.copy(manual = emptyMap()))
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

/** Copies the inspected node's builds; `false` when it has none. */
internal fun DocumentTimelineController.copyBuildsOfInspectedNode(): Boolean {
    val (slideId, nodeId) = inspectedNode() ?: return false
    val node = DocumentTimelineMutationSupport.findNodeOnSlide(store.document, slideId, nodeId) ?: return false
    copiedBuilds = DocumentTimelineBuildClipboard.copy(slideId, node) ?: return false
    return true
}

/** Pastes the copied builds onto the inspected node as one undoable edit; `null` when nothing pasted. */
internal fun DocumentTimelineController.pasteBuildsOntoInspectedNode(): BuildPasteResult? {
    val copied = copiedBuilds ?: return null
    val (slideId, nodeId) = inspectedNode() ?: return null
    if (store.isReadOnly || (slideId == copied.sourceSlideId && nodeId == copied.sourceNodeId)) return null
    var result: BuildPasteResult? = null
    applyDocumentMutation("Paste builds", useActiveGesture = false) { doc ->
        val (next, r) = DocumentTimelineBuildClipboard.paste(doc, slideId, nodeId, copied)
        result = r
        next
    }
    return result?.takeIf { it.pasted > 0 }
}

/**
 * "Copy builds" / "Paste builds" row of the Animate inspector (Cmd/Ctrl+Shift+C and +V), with a
 * one-line report of the last paste.
 */
@Composable
internal fun BuildClipboardRow(controller: DocumentTimelineController) {
    var report by remember { mutableStateOf<String?>(null) }
    val copied = controller.copiedBuilds
    val inspected = controller.inspectedNode()
    val canPaste = copied != null && inspected != null && !controller.store.isReadOnly &&
        inspected != (copied.sourceSlideId to copied.sourceNodeId)
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CompactTextButton(
            label = "Copy builds",
            onClick = { report = if (controller.copyBuildsOfInspectedNode()) "Copied ${controller.copiedBuilds?.builds?.size} builds." else "Nothing to copy." },
            tag = "ciacola-builds-copy",
        )
        CompactTextButton(
            label = "Paste builds",
            onClick = {
                val result = controller.pasteBuildsOntoInspectedNode()
                report = when {
                    result == null -> "Nothing pasted."
                    result.skipped.isEmpty() -> "Pasted ${result.pasted} builds."
                    else -> "Pasted ${result.pasted}; left out ${result.skipped.size}: ${result.skipped.joinToString("; ")}."
                }
            },
            tag = "ciacola-builds-paste",
            enabled = canPaste,
        )
    }
    val caption = report ?: copied?.let { "Holding ${it.builds.size} builds from ${TimelineDisplayNames.humanizeId(it.sourceNodeId)} (Ctrl/Cmd+Shift+V pastes, replacing enter, exit and emphasis builds)." }
    if (caption != null) {
        Text(caption, style = studioCaptionStyle(), color = JewelTheme.globalColors.text.normal.copy(alpha = 0.78f))
    }
}
