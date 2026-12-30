package dev.sebastiano.ciacola.inspector.element

import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ScaleValue
import dev.sebastiano.ciacola.document.Vec2
import dev.sebastiano.ciacola.document.explicitPosition
import dev.sebastiano.ciacola.document.layoutFrameHeight
import dev.sebastiano.ciacola.document.render.DocumentTextHeightMeasurer
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * [after], an edit of the text or the width of [before], with the top-left corner of the text drawn
 * where it was on [firstBeat] and on every later build.
 *
 * A node turns and scales about its origin, a share of its size, so a turned text that gets taller
 * would slide sideways. This writes a new position for it. A later build that takes its position from
 * an edited one, but does not have the same angle or size, gets the position that keeps it in place.
 *
 * Text that is level and has no scale on any build comes back as it is, without measuring anything.
 */
internal fun withTurnedTextInPlace(
    before: NodeSpec,
    after: NodeSpec,
    firstBeat: Int,
    anchorBeats: Set<Int>,
    measurer: DocumentTextHeightMeasurer,
): NodeSpec {
    if (!after.isTurnedOnABuild) return after
    // One for each build that the edit below visits, in the same order.
    val originals = buildList {
        add(JsonMergePatch.resolveNodeAtBeat(before, firstBeat))
        after.changesAfter(firstBeat).forEach { add(stateOfSameChange(before, after, it)) }
    }.iterator()
    return editEachBuild(after, anchorBeats, firstBeat) { _, now, _ -> placePatch(originals.next(), now, measurer) }
}

/** Whether this node, as it is now, turns or scales about its origin. */
private val NodeSpec.isTurned: Boolean
    get() = rotation % 360.0 != 0.0 || (scale ?: ScaleValue.Identity).let { it.scaleX != 1.0 || it.scaleY != 1.0 }

/** Whether this node turns or scales, at the start or in a change. */
private val NodeSpec.isTurnedOnABuild: Boolean
    get() = isTurned || builds.any { it is Build.Change && ("rotation" in it.set || "scale" in it.set) }

/**
 * [before] after the change that is at [index] in [after]. The edit can have added or removed a change
 * on that step. Then it is [before] at the end of the step.
 */
internal fun stateOfSameChange(before: NodeSpec, after: NodeSpec, index: Int): NodeSpec {
    val beat = after.builds[index].beat
    fun changesOf(node: NodeSpec) = node.builds.indices.filter { node.builds[it] is Build.Change && node.builds[it].beat == beat }
    val old = changesOf(before)
    val new = changesOf(after)
    if (old.size != new.size) return JsonMergePatch.resolveNodeAtBeat(before, beat)
    return JsonMergePatch.resolveNodeAfterBuild(before, old[new.indexOf(index)])
}

/** The position to write so that [now] draws its text where [was] did, or `null` when it does already. */
private fun placePatch(was: NodeSpec, now: NodeSpec, measurer: DocumentTextHeightMeasurer): JsonObject? {
    // Without a position, its container aligns it.
    val position = was.frame.explicitPosition ?: return null
    val current = now.frame.explicitPosition ?: return null
    val place = turnedPlace(position, was, now, measurer) ?: position
    if (place == current) return null
    return buildJsonObject {
        put("frame", buildJsonObject {
            if (place.x != current.x) put("x", place.x)
            if (place.y != current.y) put("y", place.y)
        })
    }
}

/**
 * The position that keeps the top-left corner of [now] where [was] draws it from [position], or `null`
 * when that is [position] itself. Text that shrinks to fit never gets taller, and the width of a text
 * box without `frame.w` is known only to the stage, so both keep their position.
 */
private fun turnedPlace(position: Vec2, was: NodeSpec, now: NodeSpec, measurer: DocumentTextHeightMeasurer): Vec2? {
    if (!now.isTurned) return null
    val oldText = was.text ?: return null
    val newText = now.text ?: return null
    if (oldText.shrinksToFit || newText.shrinksToFit) return null
    val oldWidth = was.frame?.w ?: return null
    val newWidth = now.frame?.w ?: return null
    if (oldText == newText && oldWidth == newWidth && was.layoutFrameHeight == now.layoutFrameHeight) return null
    val oldHeight = was.layoutFrameHeight ?: measurer.heightAt(oldText, oldWidth)
    val newHeight = now.layoutFrameHeight ?: measurer.heightAt(newText, newWidth)
    if (oldHeight == newHeight && oldWidth == newWidth) return null
    return now.turnedBoxPosition(position, oldHeight, newHeight, shift = 0.0, widerBy = newWidth - oldWidth)
}
