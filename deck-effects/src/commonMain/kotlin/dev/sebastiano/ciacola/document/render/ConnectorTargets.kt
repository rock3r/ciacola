package dev.sebastiano.ciacola.document.render

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.unit.LayoutDirection
import dev.sebastiano.ciacola.document.ConnectorPayload
import dev.sebastiano.ciacola.effects.ConnectorAnchor
import dev.sebastiano.ciacola.effects.ConnectorEndpoints
import dev.sebastiano.ciacola.effects.StageAnchorRegistry
import dev.sebastiano.ciacola.effects.connectorAnchorOf
import dev.sebastiano.ciacola.effects.resolveConnectorEndpoints
import dev.sebastiano.ciacola.effects.resolveStageBounds
import dev.sebastiano.ciacola.inspector.StageDragPreview
import dev.sebastiano.ciacola.inspector.StageInspectionRegistry
import dev.sebastiano.ciacola.inspector.StageRootCoordinatesHolder

/** Finds the ends of a deck connector on the elements it joins, where the stage draws them now. */
internal class ConnectorTargets(
    private val anchors: StageAnchorRegistry?,
    private val overlayAnchors: StageAnchorRegistry?,
    private val inspection: StageInspectionRegistry?,
    private val rootHolder: StageRootCoordinatesHolder?,
    private val dragPreview: StageDragPreview?,
) {
    /** The ends of a line on the sides it has before and after a movement, and the [share] of the way between them. */
    class MovingEnds(val before: ConnectorEndpoints, val after: ConnectorEndpoints, val share: Float)

    /**
     * The ends of [payload] in the space of [canvas], or `null` when one of its elements is not on
     * stage. Subscribes the calling draw to every move of both elements.
     */
    fun endpointsOf(payload: ConnectorPayload, canvas: LayoutCoordinates?, layoutDirection: LayoutDirection): ConnectorEndpoints? {
        val (fromRect, toRect) = rectsOf(payload, canvas) ?: return null
        return endpoints(payload, fromRect, toRect, layoutDirection, toRect.center - fromRect.center)
    }

    /** Like [endpointsOf], while the elements move between the places that [rest] is from. */
    fun movingEndsOf(
        payload: ConnectorPayload,
        rest: ConnectorRestDirections,
        canvas: LayoutCoordinates?,
        layoutDirection: LayoutDirection,
    ): MovingEnds? {
        val (fromRect, toRect) = rectsOf(payload, canvas) ?: return null
        return MovingEnds(
            before = endpoints(payload, fromRect, toRect, layoutDirection, rest.before),
            after = endpoints(payload, fromRect, toRect, layoutDirection, rest.after),
            share = rest.shareAt(toRect.center - fromRect.center),
        )
    }

    private fun rectsOf(payload: ConnectorPayload, canvas: LayoutCoordinates?): Pair<Rect, Rect>? {
        subscribeTo(payload.from)
        subscribeTo(payload.to)
        val fromRect = boundsOf(payload.from, canvas) ?: return null
        val toRect = boundsOf(payload.to, canvas) ?: return null
        return fromRect to toRect
    }

    private fun endpoints(
        payload: ConnectorPayload,
        fromRect: Rect,
        toRect: Rect,
        layoutDirection: LayoutDirection,
        direction: Offset,
    ): ConnectorEndpoints =
        resolveConnectorEndpoints(
            fromRect = fromRect,
            toRect = toRect,
            // Unknown names fall back to the defaults here; the deck lint reports them.
            fromAnchor = connectorAnchorOf(payload.fromAnchor) ?: ConnectorAnchor.Auto,
            toAnchor = connectorAnchorOf(payload.toAnchor) ?: ConnectorAnchor.Auto,
            gapPx = (payload.gap ?: 0.0).toFloat().coerceAtLeast(0f),
            layoutDirection = layoutDirection,
            direction = direction,
        )

    private fun subscribeTo(elementId: String) {
        overlayAnchors?.versionOf(elementId)
        anchors?.versionOf(elementId)
        dragPreview?.offsetFor(elementId)
    }

    private fun boundsOf(elementId: String, canvas: LayoutCoordinates?): Rect? {
        overlayAnchors?.boundsRelativeTo(elementId, canvas)?.let { return it }
        anchors?.boundsRelativeTo(elementId, canvas)?.let { return it }
        val onStage = inspection?.liveStageBoundsOf(elementId) ?: inspection?.nodes?.get(elementId)?.stageBounds ?: return null
        val origin = resolveStageBounds(canvas, rootHolder)?.topLeft ?: return onStage
        return onStage.translate(-origin.x, -origin.y)
    }
}
