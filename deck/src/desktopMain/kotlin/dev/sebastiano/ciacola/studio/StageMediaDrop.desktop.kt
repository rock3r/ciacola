@file:OptIn(ExperimentalComposeUiApi::class)

package dev.sebastiano.ciacola.studio

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draganddrop.DragAndDropEvent
import androidx.compose.ui.draganddrop.DragAndDropTarget
import androidx.compose.ui.draganddrop.DragAndDropTargetModifierNode
import androidx.compose.ui.draganddrop.awtTransferable
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.node.DelegatingNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.currentValueOf
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.node.requireLayoutCoordinates
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.ui.LocalHostWindowDensity
import java.awt.Component
import java.awt.datatransfer.Transferable
import java.awt.dnd.DnDConstants
import java.awt.dnd.DropTargetDragEvent
import java.awt.dnd.DropTargetDropEvent
import javax.swing.SwingUtilities
import org.jetbrains.jewel.foundation.LocalGlobalColors

/**
 * Takes files and pictures that are dragged from other apps onto the slide, and outlines the slide while such a
 * drag is over it. For a layout that covers the slide with one pixel per stage unit, as the stage overlay does.
 * After a drop, [bringToFront] gets the component that took it.
 */
internal fun Modifier.stageMediaDrop(
    media: StudioMediaImport,
    bringToFront: (Component) -> Unit = ::bringWindowToFront,
): Modifier = this then StageMediaDropElement(media, bringToFront)

/**
 * Without this, the app that the drag came from keeps the keyboard. Undo then goes to that app, and
 * Explorer, for example, undoes its last change of a file.
 */
private fun bringWindowToFront(component: Component) {
    // Once the drop is complete: until then, the other app waits for an answer.
    SwingUtilities.invokeLater { SwingUtilities.getWindowAncestor(component)?.toFront() }
}

private data class StageMediaDropElement(
    private val media: StudioMediaImport,
    private val bringToFront: (Component) -> Unit,
) : ModifierNodeElement<StageMediaDropNode>() {
    override fun create(): StageMediaDropNode = StageMediaDropNode(media, bringToFront)

    override fun update(node: StageMediaDropNode) {
        node.media = media
        node.bringToFront = bringToFront
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "stageMediaDrop"
    }
}

private class StageMediaDropNode(var media: StudioMediaImport, var bringToFront: (Component) -> Unit) :
    DelegatingNode(), DrawModifierNode, CompositionLocalConsumerModifierNode {

    private var isHighlighted = false
        set(value) {
            if (field == value) return
            field = value
            if (isAttached) invalidateDraw()
        }

    private val target = object : DragAndDropTarget {
        override fun onEntered(event: DragAndDropEvent) {
            isHighlighted = media.showsDropHighlight
        }

        override fun onExited(event: DragAndDropEvent) {
            isHighlighted = false
        }

        override fun onEnded(event: DragAndDropEvent) {
            isHighlighted = false
        }

        override fun onDrop(event: DragAndDropEvent): Boolean {
            isHighlighted = false
            val drop = event.nativeEvent as? DropTargetDropEvent ?: return false
            // The deck gets a copy. After a move, the other app can delete the file before the import has read it.
            if (!offersCopy(drop.sourceActions)) return false
            drop.acceptDrop(DnDConstants.ACTION_COPY)
            bringToFront(drop.dropTargetContext.component)
            // The data can be read only until this returns.
            val dropped = readStageMedia(drop.transferable)
                ?: StageMedia(isUnreadableWebPicture = isWebPicture(drop.transferable))
            return media.dropMedia(dropped, requireLayoutCoordinates().stagePointOf(drop))
        }
    }

    init {
        delegate(
            DragAndDropTargetModifierNode(
                shouldStartDragAndDrop = { event ->
                    val flavors = event.transferableOrNull()?.transferDataFlavors?.toList().orEmpty()
                    val sourceActions = (event.nativeEvent as? DropTargetDragEvent)?.sourceActions
                    media.canTakeMedia && hasStageMedia(flavors) && (sourceActions == null || offersCopy(sourceActions))
                },
                target = target,
            ),
        )
    }

    override fun onDetach() {
        isHighlighted = false
    }

    override fun ContentDrawScope.draw() {
        drawContent()
        if (!isHighlighted) return
        // The slide is drawn scaled. The outline keeps its width in the window.
        val windowDensity = currentValueOf(LocalHostWindowDensity)?.density ?: density
        val stroke = OUTLINE_WIDTH.value * windowDensity / windowPixelsPerUnit(requireLayoutCoordinates())
        drawRect(
            color = currentValueOf(LocalGlobalColors).outlines.focused,
            topLeft = Offset(stroke / 2, stroke / 2),
            size = Size(size.width - stroke, size.height - stroke),
            style = Stroke(stroke),
        )
    }
}

/** Whether the app that the drag comes from lets the slide take a copy, and not only move or link the media. */
internal fun offersCopy(sourceActions: Int): Boolean = (sourceActions and DnDConstants.ACTION_COPY) != 0

private fun DragAndDropEvent.transferableOrNull(): Transferable? = runCatching { awtTransferable }.getOrNull()

/** Where [drop] is in these coordinates. AWT gives the place in the window's own units, not in pixels. */
private fun LayoutCoordinates.stagePointOf(drop: DropTargetDropEvent): Offset {
    val pixelsPerPoint = drop.dropTargetContext.component.graphicsConfiguration?.defaultTransform?.scaleX?.toFloat() ?: 1f
    val inRoot = Offset(drop.location.x * pixelsPerPoint, drop.location.y * pixelsPerPoint)
    return localPositionOf(findRootCoordinates(), inRoot)
}

private fun windowPixelsPerUnit(coordinates: LayoutCoordinates): Float {
    val width = coordinates.size.width
    if (width <= 0) return 1f
    val drawn = (coordinates.localToWindow(Offset(width.toFloat(), 0f)) - coordinates.localToWindow(Offset.Zero)).getDistance()
    return (drawn / width).takeIf { it > 0f } ?: 1f
}

private val OUTLINE_WIDTH = 2.dp
