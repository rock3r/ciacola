package dev.sebastiano.ciacola.inspector.element

import androidx.compose.ui.geometry.Offset
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckStructureEdits
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.InsertElementKind
import dev.sebastiano.ciacola.document.explicitPosition

/** What Studio does with the files and pictures that other apps put on the clipboard. */
interface StageMediaHost {
    /** Elements were copied or cut in Studio, so Paste uses them until something else is copied. */
    fun onElementsCopied()

    /**
     * Whether files or a picture were copied after the last elements. Looks at the kinds of data on the
     * clipboard only: call it when a menu opens or for a paste, not on every recomposition.
     */
    fun isMediaCopiedLast(): Boolean

    /**
     * Starts to add the copied media to the active slide, at [targetStagePoint] or in the middle. Returns
     * `false` when the slide takes none now.
     */
    fun pasteMedia(targetStagePoint: Offset?): Boolean
}

/**
 * Whether the active slide is a return slide, which draws the elements of its hub and takes none of its own.
 * The stage then says that nothing was pasted.
 */
fun DocumentElementInspectorController.refusePasteOnReturnSlide(): Boolean {
    val slide = activeSlide() ?: return false
    if (DocumentElementAuthoringOps.takesElements(slide)) return false
    pasteNotice = PasteNotice(HUB_PASTE_NOTICE, slide.id, selectedNodeIds, store.revision)
    return true
}

/** An image file of the deck, and the width of its picture divided by the height when that is known. */
data class NewImage(val src: String, val aspect: Double? = null)

/**
 * Adds an image element for each of [images] to [slideId], in one undo step, and selects them when that slide is
 * active. The first one is centered on [targetStagePoint], or goes where a new element goes without a point.
 * Each other one goes a step right and down from the one before, and starts again from the other side at the
 * edge of the slide. Returns the ids of the new elements: none when the deck takes no edit now.
 */
fun insertImages(
    controller: DocumentElementInspectorController,
    images: List<NewImage>,
    slideId: String,
    targetStagePoint: Offset?,
): List<String> {
    if (images.isEmpty() || controller.store.isReadOnly) return emptyList()
    val slide = controller.store.document.slides.firstOrNull { it.id == slideId } ?: return emptyList()
    if (!DocumentElementAuthoringOps.takesElements(slide)) return emptyList()
    DocumentElementAuthoringOps.saveTypedValues(controller)
    val reservedIds = DocumentElementAuthoringOps.reservedIds(controller, slideId)
    var createdIds: List<String> = emptyList()
    val label = if (images.size == 1) "Insert image" else "Insert ${images.size} images"
    val ok = controller.applyMutation(label, useActiveGesture = false) { document ->
        val ids = mutableListOf<String>()
        fun insert(into: DeckDocument, image: NewImage, x: Double?, y: Double?): DeckDocument {
            val (updated, id) = DeckStructureEdits.insertNode(into, slideId, InsertElementKind.Image, x, y, image.src, reservedIds, image.aspect)
            ids += id
            return updated
        }
        val withFirst = insert(document, images.first(), targetStagePoint?.x?.toDouble(), targetStagePoint?.y?.toDouble())
        val frame = withFirst.slides.first { it.id == slideId }.nodes.first { it.id == ids.first() }.frame
        val center = centerOf(frame)
        val stage = document.stage
        val withAll = images.drop(1).foldIndexed(withFirst) { index, into, image ->
            val shift = (index + 1) * IMAGE_SHIFT
            insert(into, image, (center.first + shift).mod(stage.width.toDouble()), (center.second + shift).mod(stage.height.toDouble()))
        }
        createdIds = ids
        withAll
    }
    if (!ok) return emptyList()
    if (controller.activeSlide()?.id == slideId) controller.selectNodes(createdIds.toSet(), primaryId = createdIds.first())
    return createdIds
}

private fun centerOf(frame: FrameSpec?): Pair<Double, Double> {
    val position = frame.explicitPosition
    return (position?.x ?: 0.0) + (frame?.w ?: 0.0) / 2 to (position?.y ?: 0.0) + (frame?.h ?: 0.0) / 2
}

/** How far each of several new images goes from the one before, in stage units: as far as a pasted copy. */
private const val IMAGE_SHIFT = 24.0
