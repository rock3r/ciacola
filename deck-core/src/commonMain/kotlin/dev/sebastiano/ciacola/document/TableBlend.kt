package dev.sebastiano.ciacola.document

import androidx.compose.runtime.Immutable

/**
 * The two states of a table that a `change` build animates. The frames are those of its node: the
 * renderer lays the text out once for the size at each end, also when the node changes size meanwhile.
 */
@Immutable
data class TableChange(val from: TablePayload, val to: TablePayload, val fromFrame: FrameSpec?, val toFrame: FrameSpec?)

/** A table while a `change` build animates it: [share] of the way through [change], from 0 to 1. */
@Immutable
data class TableBlend(val change: TableChange, val share: Float)
