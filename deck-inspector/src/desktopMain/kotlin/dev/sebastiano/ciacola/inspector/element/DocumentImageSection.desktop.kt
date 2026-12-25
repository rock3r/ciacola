@file:OptIn(ExperimentalJewelApi::class)

package dev.sebastiano.ciacola.inspector.element

import dev.sebastiano.ciacola.ui.InspectorNumberFormat
import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.ImagePayload
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.imageStates
import dev.sebastiano.ciacola.inspector.document.DocumentThemeResolver
import dev.sebastiano.ciacola.ui.InspectorMenuComboBox
import dev.sebastiano.ciacola.ui.InspectorSection
import dev.sebastiano.ciacola.ui.InspectorTokens
import dev.sebastiano.ciacola.ui.LocalInspectorEnabled
import dev.sebastiano.ciacola.ui.inspectorBodyStyle
import dev.sebastiano.ciacola.ui.inspectorCaptionStyle
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.Outline
import org.jetbrains.jewel.ui.component.InlineInformationBanner
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.component.TextField
import org.jetbrains.jewel.foundation.shortcut.claimShortcut
import org.jetbrains.jewel.foundation.shortcut.JewelKeySequence
import org.jetbrains.jewel.foundation.shortcut.JewelKeyStroke
import org.jetbrains.jewel.foundation.shortcut.shortcut
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import org.jetbrains.jewel.ui.component.TriStateCheckbox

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
 * or to every selected image when it is `null`. [at] replaces the image, slide and build.
 */
internal fun DocumentElementInspectorController.setImageField(
    field: String,
    value: JsonElement,
    label: String,
    nodeId: String? = null,
    useActiveGesture: Boolean = false,
    at: NodeEditTarget? = null,
): Boolean = applyPatchAtCurrentBeat(
    label = label,
    patch = JsonMergePatch.nestedPatch(listOf("image", field), value),
    nodeId = nodeId,
    useActiveGesture = useActiveGesture,
    at = at,
)

/** The `image` fields that only a clip reads. */
private val ClipFields = listOf("loop", "playbackRate", "startMs", "endMs", "posterMs", "maxPixels")

/**
 * Writes the file [src] of the image at [target], in one undo step. When no build of it can be a clip
 * any more, its clip settings go too: nothing reads them, and their rows only show for a clip.
 */
private fun DocumentElementInspectorController.setImageSource(src: String, target: NodeEditTarget): Boolean {
    val patch = JsonMergePatch.nestedPatch(listOf("image", "src"), JsonPrimitive(src))
    val write = patchNodesTransform(target.nodeIds.associateWith { patch }, target) ?: return false
    return applyMutation("Edit image file", useActiveGesture = false) { doc ->
        target.nodeIds.fold(write(doc)) { acc, id ->
            val anchorBeats = acc.slides.firstOrNull { it.id == target.slideId }?.let { JsonMergePatch.referencedNodeAnchorBeats(it, id) }.orEmpty()
            DocumentThemeResolver.updateNodeInSlide(acc, target.slideId, id) { node ->
                val images = node.imageStates().mapNotNull { it.image }
                if (images.any { it.mayBeClip() } || images.all { it.copy(fit = null, tint = null) == ImagePayload(it.src) }) {
                    node
                } else {
                    val noClipFields = JsonObject(mapOf("image" to JsonObject(ClipFields.associateWith { JsonNull })))
                    JsonMergePatch.applyToAllBeats(node, noClipFields, anchorBeats)
                }
            }
        }
    }
}

/**
 * The **Image** section (#154): the file, the fit and the tint, and for a GIF or WebP the clip's
 * playback (loop, rate, trim and poster frame). The file belongs to one image, so it locks with
 * several selected; fit and tint apply to every selected image, and playback to every selected clip.
 * A value they do not share shows as mixed. Crop and corner radius are not part of an image, so a
 * banner says so.
 */
@Composable
internal fun DocumentImageSection(controller: DocumentElementInspectorController, node: NodeSpec, targets: List<EditTarget>) {
    val image = node.image ?: return
    val single = controller.selectedNodeIds.size <= 1
    val images = targets.mapNotNull { it.resolved.image }
    InspectorSection(title = "Image", testTag = "ciacola-doc-inspector-image-section") {
        if (!single) {
            InlineInformationBanner(
                text = "Select one image to change its file.",
                modifier = Modifier.fillMaxWidth().testTag("ciacola-doc-image-single-notice"),
            )
        }
        InspectorLabeledRow("File") {
            // Keyed by image and build: leaving either disposes this field, which saves where it was typed.
            val target = controller.nodeEditTarget(listOf(node.id))
            if (target != null) key(target) { ImageSourceField(controller, target, image, enabled = single, modifier = Modifier.weight(1f)) }
        }
        InspectorLabeledRow("Fit") {
            fun shownFit(image: ImagePayload) = image.fit ?: "contain"
            val current = images.map(::shownFit).distinct().singleOrNull()
            InspectorMenuComboBox(
                labelContent = { Text(ImageFits.firstOrNull { it.first == current }?.second ?: current ?: MIXED_VALUE_PLACEHOLDER, style = inspectorBodyStyle()) },
                enabled = LocalInspectorEnabled.current,
                modifier = Modifier.weight(1f).height(InspectorTokens.RowHeight).testTag("ciacola-doc-image-fit"),
                content = {
                    for ((value, text) in ImageFits) {
                        selectableItem(
                            selected = current == value,
                            onClick = {
                                controller.setImageField("fit", JsonPrimitive(value), "Edit image fit", at = controller.choiceTarget(value) { it.image?.let(::shownFit) })
                            },
                        ) { Text(text, style = inspectorBodyStyle()) }
                    }
                },
            )
        }
        val mixedTint = images.distinctBy { it.tint }.size > 1
        InspectorColorRow(
            label = "Tint",
            currentValue = image.tint.takeUnless { mixedTint },
            mixed = mixedTint,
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
        val clips = targets.filter { it.resolved.image?.mayBeClip() == true }
        if (clips.isNotEmpty()) ClipPlayback(controller, clips)
    }
}

/** The file, relative to the deck's assets: Enter or leaving saves it to this image; an empty one is refused. */
@Composable
private fun ImageSourceField(
    controller: DocumentElementInspectorController,
    target: NodeEditTarget,
    image: ImagePayload,
    enabled: Boolean,
    modifier: Modifier,
) {
    val edit = rememberElementTextEdit(image.src) { text ->
        val src = text.trim()
        src.isNotEmpty() && (src == image.src || controller.setImageSource(src, target))
    }
    TextField(
        state = edit.state,
        readOnly = edit.readOnly,
        enabled = enabled && LocalInspectorEnabled.current,
        outline = if (edit.invalid) Outline.Error else Outline.None,
        textStyle = inspectorBodyStyle(),
        modifier = modifier
            .height(InspectorTokens.RowHeight)
            .elementTextEdit(edit, controller)
            // Enter commits the file name; the field owns it ahead of the stage and timeline keys.
            .claimShortcut(JewelKeySequence(JewelKeyStroke(Key.Enter))) { edit.commit() }
            // Esc reverts the edit.
            .shortcut(StudioActions.Cancel) { edit.revert() }
            .testTag("ciacola-doc-image-source"),
    )
}

/** Loop, rate, trim and poster frame for a GIF or WebP; a single-frame file ignores them. */
@Composable
private fun ClipPlayback(controller: DocumentElementInspectorController, clips: List<EditTarget>) {
    InspectorLabeledRow("Loop") {
        val loops = sharedToggleState(clips.map { it.resolved.image?.loop == true })
        TriStateCheckbox(
            state = loops,
            enabled = LocalInspectorEnabled.current,
            onClick = {
                val at = controller.nodeEditTarget(clips.map { it.id })
                controller.setImageField("loop", JsonPrimitive(loops != ToggleableState.On), "Edit clip loop", at = at)
            },
            modifier = Modifier.semantics { contentDescription = "Loop" }.testTag("ciacola-doc-image-loop"),
        )
    }
    val properties = remember {
        listOf(
            clipProperty("Rate", "rate", "playbackRate", format = InspectorNumberFormat.plain(2), step = 0.1, range = 0.05..16.0, default = 1.0) { it.playbackRate },
            clipProperty("Start", "start", "startMs", format = InspectorNumberFormat.Duration, step = 10.0, range = 0.0..1e7, default = 0.0) { it.startMs?.toDouble() },
            clipProperty("End", "end", "endMs", format = InspectorNumberFormat.Duration, step = 10.0, range = 0.0..1e7, empty = "Clip end") { it.endMs?.toDouble() },
            clipProperty("Poster", "poster", "posterMs", format = InspectorNumberFormat.Duration, step = 10.0, range = 0.0..1e7, empty = "Start") { it.posterMs?.toDouble() },
        )
    }
    for (property in properties) GridPropertyField(controller, property, clips)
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
    format: InspectorNumberFormat = InspectorNumberFormat.Count,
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
    format = format,
    range = range,
    defaultValue = default,
    emptyPlaceholder = empty,
    read = { _, t -> t.resolved.image?.let(read) },
    write = { v ->
        buildJsonObject {
            put("image", buildJsonObject { if (format.decimals == 0) put(field, v.toLong()) else put(field, v) })
        }
    },
)
