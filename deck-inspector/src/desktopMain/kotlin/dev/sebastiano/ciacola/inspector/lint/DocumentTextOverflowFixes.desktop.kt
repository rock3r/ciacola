package dev.sebastiano.ciacola.inspector.lint

import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.RichTextValueEdits
import dev.sebastiano.ciacola.document.TextLayouts
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.explicitPosition
import dev.sebastiano.ciacola.document.render.DocumentTextFitter
import dev.sebastiano.ciacola.document.render.DocumentTextHeightMeasurer
import dev.sebastiano.ciacola.inspector.document.snapHalfUnit
import dev.sebastiano.ciacola.inspector.element.switchedToTextBox
import dev.sebastiano.ciacola.inspector.element.textFrameOverflow
import dev.sebastiano.ciacola.inspector.element.textLayoutSwitchPatch
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

/**
 * The quick fixes for `TEXT_EXCEEDS_FRAME` (see [DocumentTextOverflowLint]):
 *
 * - [FIT_FRAME] makes the text area a text box, so its frame takes the height of its text.
 * - [SHRINK_TEXT] sets the font size to the largest whole size whose text fits the frame. It is
 *   offered only when that size is at least [MIN_FONT_SIZE_UNITS], the stage minimum.
 *
 * Both work on the node as it resolves at the issue's build and return a merge patch, so the Issues
 * panel applies them like every other fix: one undo step at that build.
 */
internal object TextOverflowFixes {
    const val FIT_FRAME: String = "fit-frame"
    const val SHRINK_TEXT: String = "shrink-text"

    /**
     * The smallest font size, in document units, that [SHRINK_TEXT] sets: the `TINY_STAGE_TEXT`
     * minimum (two units per sp), so the fix never makes text too small to read from the room.
     */
    val MIN_FONT_SIZE_UNITS: Double = TINY_TEXT_MIN_SP * 2.0

    /** How many whole sizes below the fitted size [shrunkText] tries before it gives up. */
    private const val SHRINK_RETRIES = 8

    /** The fixes worth offering for [node] (resolved at the issue's build), best first. */
    fun offeredFixes(node: NodeSpec, measurer: DocumentTextHeightMeasurer, fitter: DocumentTextFitter): List<String> {
        val text = node.text ?: return emptyList()
        if (textFrameOverflow(text, node.frame, measurer) <= 0.0) return emptyList()
        return buildList {
            add(FIT_FRAME)
            if (shrunkText(text, node.frame, measurer, fitter) != null) add(SHRINK_TEXT)
        }
    }

    /** The merge patch for fix [fixId] on [node] (resolved at the issue's build), or `null` when it cannot help. */
    fun patch(fixId: String, node: NodeSpec, measurer: DocumentTextHeightMeasurer, fitter: DocumentTextFitter): JsonObject? {
        val text = node.text ?: return null
        if (textFrameOverflow(text, node.frame, measurer) <= 0.0) return null
        return when (fixId) {
            FIT_FRAME -> fitFramePatch(node, text, measurer)
            SHRINK_TEXT -> shrunkText(text, node.frame, measurer, fitter)?.let { shrinkPatch(text, it) }
            else -> null
        }
    }

    /**
     * The text box [node] becomes. Its text stays where it is drawn: the box starts where the text
     * starts (see [switchedToTextBox]), and for a turned or scaled frame the position moves so the
     * turned box lands on the text too, not just its unturned frame.
     *
     * A frame with only one coordinate is placed with the other at 0 (see [explicitPosition]), so
     * the fix works from that position and writes the missing coordinate only when it changes. A
     * frame with neither is placed by its parent's alignment and keeps no position.
     */
    private fun fitFramePatch(node: NodeSpec, text: TextPayload, measurer: DocumentTextHeightMeasurer): JsonObject? {
        val frame = node.frame ?: return null
        val width = frame.w ?: return null
        val areaHeight = frame.h ?: return null
        val textHeight = measurer.heightAt(text.copy(layout = TextLayouts.BOX, verticalAlign = null, autofit = null), width)
        val position = frame.explicitPosition
        val placed = position?.let { frame.copy(x = it.x, y = it.y) } ?: frame
        val level = node.copy(frame = placed).switchedToTextBox(textHeight)
        // How far down the box's top edge sits from the area's, in the frame's own axes.
        val shift = (level.frame?.y ?: 0.0) - (placed.y ?: 0.0)
        val turned = turnedBoxPosition(node, placed, areaHeight, textHeight, shift)
        val levelFrame = level.frame ?: return null
        val moved = if (turned == null) levelFrame else levelFrame.copy(x = turned.first, y = turned.second)
        // A coordinate the author left out stays out unless the fix moves it.
        val afterFrame = moved.copy(
            x = moved.x.takeUnless { frame.x == null && it == placed.x },
            y = moved.y.takeUnless { frame.y == null && it == placed.y },
        )
        val after = level.copy(frame = afterFrame)
        val base = textLayoutSwitchPatch(node, after) ?: return null
        if (afterFrame.x == frame.x) return base
        return buildJsonObject {
            base.forEach { (key, value) ->
                if (key == "frame") {
                    put(key, JsonObject(value.jsonObject + ("x" to JsonPrimitive(afterFrame.x))))
                } else {
                    put(key, value)
                }
            }
        }
    }

    /**
     * The x and y of a box that draws where the text of a turned (or scaled) area draws, or `null`
     * for a level, unscaled frame. A node turns and scales about its origin (its centre by default),
     * which sits at a share of the frame's height, so a new height moves the origin. This moves the
     * frame so the box's top-left corner lands where the text's top-left corner is drawn now.
     */
    private fun turnedBoxPosition(
        node: NodeSpec,
        frame: FrameSpec,
        areaHeight: Double,
        textHeight: Double,
        shift: Double,
    ): Pair<Double, Double>? {
        val x = frame.x ?: return null
        val y = frame.y ?: return null
        val scaleY = node.scale?.scaleY ?: 1.0
        if (abs(node.rotation % 360.0) < 1e-9 && scaleY == 1.0) return null
        val originY = node.origin?.y ?: 0.5
        val radians = node.rotation * PI / 180.0
        // The text's top-left corner, measured down the frame's y axis from the area's origin, minus
        // where the box's own origin puts it: the origin must move by that much, turned and scaled.
        val down = (shift + originY * (textHeight - areaHeight)) * scaleY
        val newX = x - sin(radians) * down
        val newY = y - originY * (textHeight - areaHeight) + cos(radians) * down
        return snapHalfUnit(newX) to snapHalfUnit(newY)
    }

    /**
     * [text] at the largest whole font size, not below [MIN_FONT_SIZE_UNITS], whose text fits [frame]
     * at its width, or `null` when no such size exists (or the text already fits). Absolute sizes in
     * the text's runs, and its tracking, shrink in step with the font size.
     */
    fun shrunkText(
        text: TextPayload,
        frame: FrameSpec?,
        measurer: DocumentTextHeightMeasurer,
        fitter: DocumentTextFitter,
    ): TextPayload? {
        if (text.isTextBox || text.shrinksToFit) return null
        val width = frame?.w ?: return null
        val height = frame.h ?: return null
        if (textFrameOverflow(text, frame, measurer) <= 0.0) return null
        val fitted = fitter.fit(text, width, height)
        val fittedSize = fitted.size ?: return null
        if (fitted == text || fittedSize <= 0.0) return null
        var size = floor(fittedSize)
        repeat(SHRINK_RETRIES) {
            if (size < MIN_FONT_SIZE_UNITS) return null
            val candidate = fitted.scaledBy(size / fittedSize, size)
            if (measurer.heightAt(candidate, width) <= height) return candidate
            size -= 1.0
        }
        return null
    }

    /** [this] fitted payload with its font size set to [size] and every other absolute size scaled by [factor]. */
    private fun TextPayload.scaledBy(factor: Double, size: Double): TextPayload {
        val scaledValue = when (val v = value) {
            is RichTextValue.Plain -> v
            is RichTextValue.Runs -> RichTextValue.Runs(
                v.runs.map { run -> run.copy(size = run.size?.times(factor), tracking = run.tracking?.times(factor)) },
            )
        }
        return copy(value = scaledValue, size = size, tracking = tracking?.times(factor))
    }

    /** The merge patch that turns [before] into [after] for the keys [shrunkText] changes. */
    private fun shrinkPatch(before: TextPayload, after: TextPayload): JsonObject {
        fun element(value: Double?): JsonElement = value?.let(::JsonPrimitive) ?: JsonNull
        return buildJsonObject {
            put(
                "text",
                buildJsonObject {
                    put("size", element(after.size))
                    if (after.lineHeight != before.lineHeight) put("lineHeight", element(after.lineHeight))
                    if (after.tracking != before.tracking) put("tracking", element(after.tracking))
                    if (after.value != before.value) put("value", RichTextValueEdits.encodeJson(after.value))
                },
            )
        }
    }
}
