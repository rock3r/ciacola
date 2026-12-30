package dev.sebastiano.ciacola.inspector.element

import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.render.DocumentTextHeightMeasurer
import dev.sebastiano.ciacola.inspector.document.DocumentThemeResolver
import kotlin.math.ceil
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Grows a text node's frame height to the height its edited text lays out to at the frame's width,
 * so a new line or a wrap never renders outside the frame. Only grows, never shrinks; frames
 * without an explicit width and height (flow children) are left to their layout.
 *
 * An edit on the first build also changes the text of every later build that has no text of its own. Such
 * a build can have a size of its own, so it grows too, when its text needs more height than in [before],
 * the document without the edit. An edit for one later build leaves the frames of the other builds alone.
 *
 * Text that is turned or scaled keeps its first line where [placedAs] draws it: see [withTurnedTextInPlace].
 */
internal fun growFrameToFitText(
    doc: DeckDocument,
    slideId: String,
    nodeId: String,
    beat: Int,
    allBuilds: Boolean,
    measurer: DocumentTextHeightMeasurer?,
    before: DeckDocument = doc,
    placedAs: DeckDocument = before,
): DeckDocument {
    // The edit can have added the font that the text now uses.
    val fitting = measurer?.forDocument(doc) ?: return doc
    val slide = doc.slides.firstOrNull { it.id == slideId } ?: return doc
    val base = DocumentThemeResolver.findNode(slide.nodes, nodeId) ?: return doc
    val anchorBeats = JsonMergePatch.referencedNodeAnchorBeats(slide, nodeId)
    val firstBeat = if (allBuilds) 0 else beat
    fun growth(node: NodeSpec): JsonObject? =
        neededHeight(node, fitting)?.let { needed -> buildJsonObject { put("frame", buildJsonObject { put("h", needed) }) } }
    // Each build has its own size, so each one grows only when its text does not fit.
    val grown = if (allBuilds || beat > 0) {
        editBuilds(base, beat.takeUnless { allBuilds }, anchorBeats) { _, now -> growth(now) }
    } else {
        val unedited = nodeIn(before, slideId, nodeId) ?: base
        // One for each build that the edit below visits after the first, in the same order.
        val originals = base.changesAfter(0).map { stateOfSameChange(unedited, base, it) }.iterator()
        editEachBuild(base, anchorBeats) { _, now, isFirst ->
            if (isFirst || needsMoreHeight(originals.next(), now, fitting)) growth(now) else null
        }
    }
    val original = nodeIn(placedAs, slideId, nodeId) ?: base
    val placed = if (DocumentElementArrangeOps.isFlowChild(slide, nodeId)) {
        grown // Its row or column places it.
    } else {
        withTurnedTextInPlace(original, grown, firstBeat, anchorBeats, fitting)
    }
    return if (placed === base) doc else DocumentThemeResolver.updateNodeInSlide(doc, slideId, nodeId) { placed }
}

private fun nodeIn(doc: DeckDocument, slideId: String, nodeId: String): NodeSpec? =
    doc.slides.firstOrNull { it.id == slideId }?.let { DocumentThemeResolver.findNode(it.nodes, nodeId) }

/** The `text` fields that change how much room the text needs. */
private val TEXT_ROOM_FIELDS = setOf("size", "lineHeight", "tracking", "font", "weight", "italic", "style", "axes")

/**
 * Whether an edit that writes [patch] can make the text need a taller frame: its type, the padding of
 * its surface, or the width of its frame. A patch that also gives the height has chosen it.
 */
private fun changesTextRoom(patch: JsonObject): Boolean {
    val text = (patch["text"] as? JsonObject).orEmpty()
    val frame = (patch["frame"] as? JsonObject).orEmpty()
    val surface = text["surface"]
    val changesPadding = surface is JsonNull || "padding" in (surface as? JsonObject).orEmpty()
    return changesPadding || text.keys.any { it in TEXT_ROOM_FIELDS } || ("w" in frame && "h" !in frame)
}

/** Whether a stage resize is open. Its handles choose the height themselves, so the frame does not grow again. */
private val DocumentElementInspectorController.isStageResizing: Boolean
    get() = resizePreviewNodeId != null || groupResizeIds.isNotEmpty()

/**
 * [after], an edit that wrote [patch] to [nodeId] in [before], with the frame grown to fit its text.
 * An edit that left the node as it was leaves its frame alone too.
 */
internal fun DocumentElementInspectorController.growFrameAfterTextEdit(
    before: DeckDocument,
    after: DeckDocument,
    slideId: String,
    nodeId: String,
    beat: Int,
    allBuilds: Boolean,
    patch: JsonObject,
): DeckDocument {
    if (!changesTextRoom(patch) || isStageResizing) return after
    if (nodeIn(before, slideId, nodeId) == nodeIn(after, slideId, nodeId)) return after
    // An edit that also moves the element has chosen its place: only the growth must not move the text.
    val moves = (patch["frame"] as? JsonObject).orEmpty().keys.any { it == "x" || it == "y" }
    return growFrameToFitText(after, slideId, nodeId, beat, allBuilds, textHeightMeasurer, before, placedAs = if (moves) after else before)
}

/** The height [node] must grow to for its text to fit, or `null` when it fits or keeps its frame. */
private fun neededHeight(node: NodeSpec, measurer: DocumentTextHeightMeasurer): Double? {
    val text = node.text ?: return null
    // A text box hugs its text and stores no height; a text area that shrinks to fit keeps its frame.
    if (text.isTextBox || text.shrinksToFit) return null
    val width = node.frame?.w ?: return null
    val height = node.frame?.h ?: return null
    return (ceil(measurer.heightAt(text, width) * 2.0) / 2.0).takeIf { it > height }
}

/** Whether the text of [now] is taller than the text of [was], the same build without the edit. */
private fun needsMoreHeight(was: NodeSpec, now: NodeSpec, measurer: DocumentTextHeightMeasurer): Boolean {
    val text = now.text ?: return false
    val width = now.frame?.w ?: return false
    val oldText = was.text ?: return true
    val oldWidth = was.frame?.w ?: return true
    if (text == oldText && width == oldWidth) return false
    return measurer.heightAt(text, width) > measurer.heightAt(oldText, oldWidth)
}
