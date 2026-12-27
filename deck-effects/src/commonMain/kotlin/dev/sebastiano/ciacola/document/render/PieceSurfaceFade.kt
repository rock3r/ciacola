package dev.sebastiano.ciacola.document.render

import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeliveryBy
import dev.sebastiano.ciacola.document.NodeKind
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.PieceDelivery
import dev.sebastiano.ciacola.document.TrackPlan
import dev.sebastiano.ciacola.effects.v2.BuildEffects
import dev.sebastiano.ciacola.effects.v2.EffectBuildKind

/**
 * True when [build] can bring in or take away [node] piece by piece (the children of a container, or
 * the words, characters or paragraphs of a text). Such a build does not fade the node itself, so the
 * node's surface follows the pieces: see [pieceSurfaceAlpha].
 */
internal fun playsSurfaceByPieces(node: NodeSpec, build: Build): Boolean {
    val (effectId, by) = when (build) {
        is Build.Enter -> build.effect to build.by
        is Build.Exit -> build.effect to build.by
        is Build.Emphasis, is Build.Change, is Build.Playback, is Build.Sim -> return false
    }
    if (node.text == null) return by == DeliveryBy.Child && node.children.isNotEmpty() && node.kind != NodeKind.Loupe
    return effectId == BuildEffects.KEYBOARD ||
        by == DeliveryBy.Paragraph || by == DeliveryBy.Word || by == DeliveryBy.Character ||
        PieceDelivery.glyphDrawUnit(effectId, by) != null
}

/**
 * How visible the surface of a node is at segment time [tMs], while [track] plays a build of [kind] on
 * its pieces. On enter the surface fades in during the slot of the piece that starts first. On exit it
 * fades out during the slot of the piece that ends last. `appear` and `keyboard` pieces do not fade, so
 * there the surface shows when the first piece starts, and goes when the last piece has gone.
 *
 * A track without pieces (a glyph effect on whole text, or `keyboard` in reduced motion) is one slot.
 * The fade is linear: a spring that overshoots would make the surface flicker.
 */
internal fun pieceSurfaceAlpha(kind: EffectBuildKind, effectId: String, track: TrackPlan, tMs: Float, reducedMotion: Boolean): Float {
    if (kind == EffectBuildKind.Emphasis) return 1f
    val slots = track.pieces?.slots.orEmpty()
    val slot = if (kind == EffectBuildKind.Enter) slots.minByOrNull { it.startMs } else slots.maxByOrNull { it.endMs }
    val slotStartMs = slot?.startMs ?: 0
    val slotDurationMs = slot?.durationMs ?: track.durationMs
    val progress = rawProgress(track.drawnTimeFor(tMs, slotStartMs, slotDurationMs), track.startMs + slotStartMs, slotDurationMs)
    // Reduced motion draws `keyboard` as a fade of the whole text.
    val instant = effectId == BuildEffects.APPEAR || (effectId == BuildEffects.KEYBOARD && !reducedMotion)
    return when {
        kind == EffectBuildKind.Enter -> if (instant && progress > 0f) 1f else progress
        instant -> if (progress >= 1f) 0f else 1f
        else -> 1f - progress
    }
}
