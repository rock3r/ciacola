@file:OptIn(ExperimentalJewelApi::class)

package dev.sebastiano.ciacola.inspector.element

import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.ImagePayload
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.ui.InspectorMenuComboBox
import dev.sebastiano.ciacola.ui.InspectorSection
import dev.sebastiano.ciacola.ui.InspectorTokens
import dev.sebastiano.ciacola.ui.LocalInspectorEnabled
import dev.sebastiano.ciacola.ui.inspectorBodyStyle
import dev.sebastiano.ciacola.ui.inspectorCaptionStyle
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.Outline
import org.jetbrains.jewel.ui.component.Checkbox
import org.jetbrains.jewel.ui.component.InlineInformationBanner
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.component.TextField
import org.jetbrains.jewel.foundation.shortcut.claimShortcut
import org.jetbrains.jewel.foundation.shortcut.JewelKeySequence
import org.jetbrains.jewel.foundation.shortcut.JewelKeyStroke

/** The fit values the renderer reads (`parseDocumentContentScale`), with how they read. */
private val ImageFits = listOf(
    "contain" to "Contain",
    "cover" to "Cover",
    "fill" to "Stretch",
    "fitWidth" to "Fit width",
    "fitHeight" to "Fit height",
    "none" to "Original size",
)

/** The renderer plays only these as clips (a single-frame one is a still). */
private fun ImagePayload.mayBeClip(): Boolean = src.endsWith(".gif", ignoreCase = true) || src.endsWith(".webp", ignoreCase = true)

/**
 * Writes one field of the `image` payload at the current build, in one undo step: to [nodeId] only,
 * or to every selected image when it is `null`.
 */
internal fun DocumentElementInspectorController.setImageField(
    field: String,
    value: JsonElement,
    label: String,
    nodeId: String? = null,
    useActiveGesture: Boolean = false,
): Boolean = applyPatchAtCurrentBeat(label, JsonMergePatch.nestedPatch(listOf("image", field), value), nodeId = nodeId, useActiveGesture = useActiveGesture)

/**
 * The **Image** section (#154): the file, the fit and the tint, and for a GIF or WebP the clip's
 * playback (loop, rate, trim and poster frame). The file belongs to one image, so it locks with
 * several selected; fit, tint and playback apply to every selected image. Crop and corner radius are
 * not part of an image, so a banner says so.
 */
@Composable
internal fun DocumentImageSection(controller: DocumentElementInspectorController, node: NodeSpec) {
    val image = node.image ?: return
    val single = controller.selectedNodeIds.size <= 1
    val targets = controller.editTargets().filter { it.resolved.image != null }
    InspectorSection(title = "Image", testTag = "ciacola-doc-inspector-image-section") {
        if (!single) {
            InlineInformationBanner(
                text = "Select one image to change its file.",
                modifier = Modifier.fillMaxWidth().testTag("ciacola-doc-image-single-notice"),
            )
        }
        InspectorLabeledRow("File") {
            // Keyed by image: selecting another one disposes this field, which saves to its own image.
            key(node.id) { ImageSourceField(controller, node.id, image, enabled = single, modifier = Modifier.weight(1f)) }
        }
        InspectorLabeledRow("Fit") {
            val current = image.fit ?: "contain"
            InspectorMenuComboBox(
                labelContent = { Text(ImageFits.firstOrNull { it.first == current }?.second ?: current, style = inspectorBodyStyle()) },
                enabled = LocalInspectorEnabled.current,
                modifier = Modifier.weight(1f).height(InspectorTokens.RowHeight).testTag("ciacola-doc-image-fit"),
                content = {
                    for ((value, text) in ImageFits) {
                        selectableItem(
                            selected = current == value,
                            onClick = { controller.setImageField("fit", JsonPrimitive(value), "Edit image fit") },
                        ) { Text(text, style = inspectorBodyStyle()) }
                    }
                },
            )
        }
        InspectorColorRow(
            label = "Tint",
            currentValue = image.tint,
            controller = controller,
            tagPrefix = "doc-image-tint",
            modified = false,
            onChanged = { value, inGesture ->
                controller.setImageField("tint", value?.let(::JsonPrimitive) ?: JsonNull, "Edit image tint", useActiveGesture = inGesture)
            },
            onReset = null,
        )
        InlineInformationBanner(
            text = "Crop and corner radius aren't available for images yet.",
            modifier = Modifier.fillMaxWidth().testTag("ciacola-doc-image-unsupported-notice"),
        )
        if (image.mayBeClip()) ClipPlayback(controller, image, targets)
    }
}

/** The file, relative to the deck's assets: Enter or leaving saves it to this image; an empty one is refused. */
@Composable
private fun ImageSourceField(
    controller: DocumentElementInspectorController,
    nodeId: String,
    image: ImagePayload,
    enabled: Boolean,
    modifier: Modifier,
) {
    val edit = rememberElementTextEdit(image.src) { text ->
        val src = text.trim()
        src.isNotEmpty() && (src == image.src || controller.setImageField("src", JsonPrimitive(src), "Edit image file", nodeId))
    }
    TextField(
        state = edit.state,
        enabled = enabled && LocalInspectorEnabled.current,
        outline = if (edit.invalid) Outline.Error else Outline.None,
        textStyle = inspectorBodyStyle(),
        modifier = modifier
            .height(InspectorTokens.RowHeight)
            .elementTextEdit(edit, controller)
            // Enter commits the file name; the field owns it ahead of the stage and timeline keys.
            .claimShortcut(JewelKeySequence(JewelKeyStroke(Key.Enter))) { edit.commit() }
            .claimShortcut(JewelKeySequence(JewelKeyStroke(Key.NumPadEnter))) { edit.commit() }
            // #329 phase 2: Esc reverts the edit.
            .onPreviewKeyEvent { ev ->
                if (ev.type != KeyEventType.KeyDown || ev.key != Key.Escape) return@onPreviewKeyEvent false
                edit.revert()
                true
            }
            .testTag("ciacola-doc-image-source"),
    )
}

/** Loop, rate, trim and poster frame for a GIF or WebP; a single-frame file ignores them. */
@Composable
private fun ClipPlayback(controller: DocumentElementInspectorController, image: ImagePayload, targets: List<EditTarget>) {
    InspectorLabeledRow("Loop") {
        Checkbox(
            checked = image.loop,
            enabled = LocalInspectorEnabled.current,
            onCheckedChange = { controller.setImageField("loop", JsonPrimitive(it), "Edit clip loop") },
            modifier = Modifier.semantics { contentDescription = "Loop" }.testTag("ciacola-doc-image-loop"),
        )
    }
    val properties = remember {
        listOf(
            clipProperty("Rate", "rate", "playbackRate", decimals = 2, step = 0.1, range = 0.05..16.0, default = 1.0) { it.playbackRate },
            clipProperty("Start", "start", "startMs", suffix = "ms", step = 10.0, range = 0.0..1e7, default = 0.0) { it.startMs?.toDouble() },
            clipProperty("End", "end", "endMs", suffix = "ms", step = 10.0, range = 0.0..1e7, empty = "Clip end") { it.endMs?.toDouble() },
            clipProperty("Poster", "poster", "posterMs", suffix = "ms", step = 10.0, range = 0.0..1e7, empty = "Start") { it.posterMs?.toDouble() },
        )
    }
    for (property in properties) GridPropertyField(controller, property, targets)
    Text(
        "These play when the file has more than one frame.",
        style = inspectorCaptionStyle(),
        color = JewelTheme.globalColors.text.info,
        modifier = Modifier.testTag("ciacola-doc-image-clip-caption"),
    )
}

private fun clipProperty(
    label: String,
    key: String,
    field: String,
    suffix: String = "",
    decimals: Int = 0,
    step: Double,
    range: ClosedFloatingPointRange<Double>,
    default: Double? = null,
    empty: String? = null,
    read: (ImagePayload) -> Double?,
) = GridProperty(
    label = label,
    tag = "ciacola-doc-image-$key",
    undoLabel = "Edit clip ${label.lowercase()}",
    keyPath = listOf("image", field),
    labelWidth = 72.dp,
    step = step,
    decimals = decimals,
    suffix = suffix,
    range = range,
    defaultValue = default,
    emptyPlaceholder = empty,
    read = { _, t -> t.resolved.image?.let(read) },
    write = { v ->
        buildJsonObject {
            put("image", buildJsonObject { if (decimals == 0) put(field, v.toLong()) else put(field, v) })
        }
    },
)
