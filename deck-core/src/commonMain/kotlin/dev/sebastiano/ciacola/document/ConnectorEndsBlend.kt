package dev.sebastiano.ciacola.document

import androidx.compose.runtime.Immutable

/**
 * The ends of a connector while an animation changes what it points at: [share] of the way from where
 * [from] puts them (0) to where [to] puts them (1). Only the stage knows where the elements are, so the
 * renderer finds both places and draws the line between them.
 */
@Immutable
data class ConnectorEndsBlend(val from: ConnectorPayload, val to: ConnectorPayload, val share: Float)

/** Whether this connector and [other] join the same elements on the same sides, with the same gap. */
fun ConnectorPayload.hasSameEndsAs(other: ConnectorPayload): Boolean =
    from == other.from && to == other.to && fromAnchor == other.fromAnchor && toAnchor == other.toAnchor && gap == other.gap
