package dev.sebastiano.ciacola.inspector.lint

import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.RichTextValueEdits
import dev.sebastiano.ciacola.document.TextLayouts
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.render.DocumentTextFitter
import dev.sebastiano.ciacola.document.render.DocumentTextHeightMeasurer
import dev.sebastiano.ciacola.inspector.element.switchedToTextBox
import dev.sebastiano.ciacola.inspector.element.textFrameOverflow
import dev.sebastiano.ciacola.inspector.element.textLayoutSwitchPatch
import kotlin.math.floor
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * The quick fixes for `TEXT_EXCEEDS_FRAME` (see [DocumentTextOverflowLint]):
 *
 * - [FIT_FRAME] makes the text area a text box, so its frame takes the height of its text.
 * - [SHRINK_TEXT] sets the font size to the largest whole size whose text fits the frame. It is
 *   offered only when that size is at least [MIN_FONT_SIZE_UNITS], the stage minimum.
 *
 * Both work on the node as it resolves at the issue's build and return a merge patch, so the Issues
 * panel applies them like every other fix: one undo step, on the build that [lintFixBeat] gives.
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

    /** The text box [node] becomes. Its text stays where it is drawn, see [switchedToTextBox]. */
    private fun fitFramePatch(node: NodeSpec, text: TextPayload, measurer: DocumentTextHeightMeasurer): JsonObject? {
        val width = node.frame?.w ?: return null
        val textHeight = measurer.heightAt(text.copy(layout = TextLayouts.BOX, verticalAlign = null, autofit = null), width)
        return textLayoutSwitchPatch(node, node.switchedToTextBox(textHeight))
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
