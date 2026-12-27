@file:OptIn(ExperimentalJewelApi::class)

package dev.sebastiano.ciacola.inspector.element

import dev.sebastiano.ciacola.ui.InspectorNumberFormat
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckSlideEdits
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.GradientSpec
import dev.sebastiano.ciacola.document.GradientStop
import dev.sebastiano.ciacola.document.GradientType
import dev.sebastiano.ciacola.document.ImageFillSpec
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.ui.InspectorMenuComboBox
import dev.sebastiano.ciacola.ui.InspectorNumberField
import dev.sebastiano.ciacola.ui.InspectorSection
import dev.sebastiano.ciacola.ui.InspectorTokens
import dev.sebastiano.ciacola.ui.LocalInspectorEnabled
import dev.sebastiano.ciacola.ui.NoTouchSelectionHandles
import dev.sebastiano.ciacola.ui.inspectorBodyStyle
import dev.sebastiano.ciacola.ui.rememberRowKeys
import dev.sebastiano.ciacola.ui.rowsAfterChange
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import org.jetbrains.jewel.foundation.shortcut.JewelKeySequence
import org.jetbrains.jewel.foundation.shortcut.JewelKeyStroke
import org.jetbrains.jewel.foundation.shortcut.claimShortcut
import org.jetbrains.jewel.foundation.shortcut.shortcut
import org.jetbrains.jewel.ui.Outline
import org.jetbrains.jewel.ui.component.Checkbox
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.component.TextField

/** Id (and test tag) of the Design inspector's Slide section, the key of its expanded state. */
const val SLIDE_SECTION_ID: String = "ciacola-doc-slide-section"

/** Requests from outside the inspector for the Slide section, such as Rename Slide focusing its title. */
@Stable
class SlideSectionRequests {
    /** Set by Rename Slide; the Title field takes focus once it is composed, then clears it. */
    var focusTitle: Boolean by mutableStateOf(false)
}

/**
 * Applies a [DeckSlideEdits] change to [slideId] as one undo step (or as part of an open gesture).
 * Callers pass the id of the slide the field was showing, never the active slide at save time: a
 * text field saves when it loses focus, which can happen after the stage has moved to another slide.
 */
private fun DocumentElementInspectorController.editSlide(
    slideId: String,
    label: String,
    inGesture: Boolean = false,
    transform: (DeckDocument, String) -> DeckDocument,
): Boolean {
    if (store.document.slides.none { it.id == slideId }) return false
    return applyMutation(label, useActiveGesture = inGesture) { transform(it, slideId) }
}

/**
 * The Design inspector's `Slide` section, shown when no element is selected: the slide's title,
 * background, palette, whether it is skipped, and the current build step's auto-advance. Every
 * change is one undo step; a scrub or a colour drag is one step for the whole gesture.
 */
@Composable
internal fun DocumentSlideSection(controller: DocumentElementInspectorController) {
    val slide = controller.activeSlide() ?: return
    val document = controller.store.document
    key(slide.id) {
        InspectorSection(title = "Slide", testTag = SLIDE_SECTION_ID) {
            SlideTitleRow(controller, slide)
            SlideBackgroundRows(controller, slide)
            SlidePaletteRow(controller, slide, document)
            InspectorLabeledRow("Skipped") {
                Checkbox(
                    checked = slide.skipped,
                    enabled = LocalInspectorEnabled.current && (slide.skipped || DeckSlideEdits.canSkipSlide(document, slide.id)),
                    onCheckedChange = { skip ->
                        controller.editSlide(slide.id, if (skip) "Skip slide" else "Unskip slide") { d, id -> DeckSlideEdits.setSkipped(d, id, skip) }
                    },
                    modifier = Modifier.semantics { contentDescription = "Skipped" }.testTag("ciacola-doc-slide-skipped"),
                )
            }
            SlideAutoAdvanceRows(controller, slide)
        }
    }
}

@Composable
private fun SlideTitleRow(controller: DocumentElementInspectorController, slide: SlideSpec) {
    val slideId = slide.id
    val edit = rememberElementTextEdit(slide.title.orEmpty()) { text ->
        controller.editSlide(slideId, "Rename slide") { d, id -> DeckSlideEdits.setTitle(d, id, text) }
    }
    val focusRequester = remember { FocusRequester() }
    val requests = controller.slideSectionRequests
    LaunchedEffect(requests.focusTitle) {
        if (requests.focusTitle) {
            requests.focusTitle = false
            runCatching { focusRequester.requestFocus() }
        }
    }
    InspectorLabeledRow("Title") {
        // Code focuses this field after a click: keep ⌘A from showing touch handles (CMP-8946).
        // It adds no layout node, so the field stays the row's weighted child.
        NoTouchSelectionHandles {
            TextField(
                state = edit.state,
                readOnly = edit.readOnly,
                enabled = LocalInspectorEnabled.current,
                outline = if (edit.invalid) Outline.Error else Outline.None,
                textStyle = inspectorBodyStyle(),
                placeholder = { Text("Untitled", style = inspectorBodyStyle()) },
                modifier = Modifier
                    .weight(1f)
                    .height(InspectorTokens.RowHeight)
                    .focusRequester(focusRequester)
                    .elementTextEdit(edit, controller)
                    // Enter saves the title; the field owns it ahead of the stage and timeline keys.
                    .claimShortcut(JewelKeySequence(JewelKeyStroke(Key.Enter))) { edit.commit() }
                    // Esc puts the saved title back.
                    .shortcut(StudioActions.Cancel) { edit.revert() }
                    .semantics { contentDescription = "Slide title" }
                    .testTag("ciacola-doc-slide-title"),
            )
        }
    }
}

private enum class BackgroundKind(val label: String) { Theme("Theme"), Color("Color"), Gradient("Gradient"), Image("Image") }

private fun Fill?.kind(): BackgroundKind = when (this) {
    null -> BackgroundKind.Theme
    is Fill.Solid -> BackgroundKind.Color
    is Fill.Gradient -> BackgroundKind.Gradient
    is Fill.Image -> BackgroundKind.Image
}

/**
 * The background [kind] starts from: the current colour (a gradient's first), or the theme's background and accent.
 * An image has none until its file is named.
 */
private fun defaultBackground(kind: BackgroundKind, current: Fill?): Fill? {
    val base = when (current) {
        is Fill.Solid -> current.color
        is Fill.Gradient -> current.gradient.stops.minByOrNull { it.at }?.color
        else -> null
    } ?: "background"
    return when (kind) {
        BackgroundKind.Theme, BackgroundKind.Image -> null
        BackgroundKind.Color -> Fill.Solid(base)
        BackgroundKind.Gradient -> Fill.Gradient(
            GradientSpec(type = GradientType.Linear, angle = 90.0, stops = listOf(GradientStop(0.0, base), GradientStop(1.0, "accent"))),
        )
    }
}

@Composable
private fun SlideBackgroundRows(controller: DocumentElementInspectorController, slide: SlideSpec) {
    val slideId = slide.id
    val background = slide.background
    // Image is picked, but its file has no name yet: until then the slide keeps its background.
    var namingImage by remember(background) { mutableStateOf(false) }
    fun set(fill: Fill?, inGesture: Boolean = false, label: String = "Edit slide background") =
        controller.editSlide(slideId, label, inGesture) { d, id -> DeckSlideEdits.setBackground(d, id, fill) }
    fun editImage(inGesture: Boolean, edit: (ImageFillSpec) -> ImageFillSpec) =
        // Reads the image when it writes, as the gradient does.
        controller.editSlide(slideId, "Edit slide background", inGesture) { d, id ->
            val current = d.slides.firstOrNull { it.id == id }?.background as? Fill.Image
            if (current == null) d else DeckSlideEdits.setBackground(d, id, Fill.Image(edit(current.image)))
        }

    SlideChoiceRow(
        label = "Background",
        tag = "background-kind",
        choices = BackgroundKind.entries.map { it to it.label },
        current = if (namingImage) BackgroundKind.Image else background.kind(),
    ) { kind ->
        namingImage = kind == BackgroundKind.Image && background !is Fill.Image
        if (!namingImage && kind != background.kind()) set(defaultBackground(kind, background))
    }
    if (namingImage || background is Fill.Image) {
        ImageSourceRow(controller, (background as? Fill.Image)?.image?.src.orEmpty()) { src ->
            if (background is Fill.Image) {
                editImage(false) { it.copy(src = src) }
            } else {
                // The field also saves when it closes: that must not replace a background picked or restored meanwhile.
                val current = controller.store.document.slides.firstOrNull { it.id == slideId }?.background
                namingImage && current == background && set(Fill.Image(ImageFillSpec(src = src, fit = "cover")))
            }
        }
    }
    if (namingImage) return

    when (background) {
        null -> Unit
        is Fill.Solid -> InspectorColorRow(
            label = "Color",
            currentValue = background.color,
            controller = controller,
            tagPrefix = "slide-background",
            modified = true,
            onChanged = { value, inGesture -> set(value?.let(Fill::Solid), inGesture) },
            onReset = { set(null) },
        )
        is Fill.Gradient -> GradientRows(controller, background.gradient) { inGesture, edit ->
            // Reads the gradient when it writes: a number typed before another change must not undo that change.
            controller.editSlide(slideId, "Edit slide background", inGesture) { d, id ->
                val current = d.slides.firstOrNull { it.id == id }?.background as? Fill.Gradient
                if (current == null) d else DeckSlideEdits.setBackground(d, id, Fill.Gradient(edit(current.gradient)))
            }
        }
        is Fill.Image -> ImageRows(controller, background.image, ::editImage)
    }
}

@Composable
private fun GradientRows(
    controller: DocumentElementInspectorController,
    gradient: GradientSpec,
    onChange: (inGesture: Boolean, edit: (GradientSpec) -> GradientSpec) -> Unit,
) {
    SlideChoiceRow(
        label = "Type",
        tag = "gradient-type",
        choices = listOf(GradientType.Linear to "Linear", GradientType.Radial to "Radial"),
        current = gradient.type,
    ) { type -> onChange(false) { it.copy(type = type) } }
    if (gradient.type == GradientType.Linear) {
        InspectorNumberField(
            // Without an angle the stage draws the gradient from top to bottom.
            value = gradient.angle ?: 180.0,
            onValueChange = { v, inGesture -> onChange(inGesture) { it.copy(angle = v) } },
            tag = "ciacola-doc-slide-gradient-angle",
            label = "Angle",
            step = 1.0,
            range = -360.0..360.0,
            format = InspectorNumberFormat.Angle,
            enabled = LocalInspectorEnabled.current,
            onBeginGesture = { controller.beginGesture("Edit slide background") },
            onCommitGesture = { controller.commitGesture() },
        )
    }
    val rowKeys = rememberRowKeys(gradient.stops)
    gradient.stops.forEachIndexed { index, stop ->
        key(rowKeys[index]) {
            fun editStop(inGesture: Boolean, edit: (GradientStop) -> GradientStop) =
                onChange(inGesture) { g ->
                    // A reload can move the stop while its value is typed.
                    val at = rowsAfterChange(gradient.stops, g.stops)[index]
                    g.copy(stops = g.stops.mapIndexed { i, s -> if (i == at) edit(s) else s })
                }
            InspectorColorRow(
                label = "Stop ${index + 1}",
                currentValue = stop.color,
                controller = controller,
                tagPrefix = "slide-gradient-stop-$index",
                modified = false,
                onChanged = { value, inGesture -> if (value != null) editStop(inGesture) { it.copy(color = value) } },
                onReset = null,
                allowClear = false,
            )
            InspectorNumberField(
                value = stop.at * 100.0,
                onValueChange = { v, inGesture -> editStop(inGesture) { it.copy(at = v / 100.0) } },
                tag = "ciacola-doc-slide-gradient-at-$index",
                label = "At",
                // Every stop has an `At` row, so the name says which stop it moves.
                accessibleName = "Stop ${index + 1} position",
                step = 1.0,
                range = 0.0..100.0,
                format = InspectorNumberFormat.Percent,
                enabled = LocalInspectorEnabled.current,
                onBeginGesture = { controller.beginGesture("Edit slide background") },
                onCommitGesture = { controller.commitGesture() },
            )
        }
    }
}

@Composable
private fun ImageSourceRow(controller: DocumentElementInspectorController, src: String, onNamed: (String) -> Boolean) {
    val edit = rememberElementTextEdit(src) { text ->
        val name = text.trim()
        name.isNotEmpty() && (name == src || onNamed(name))
    }
    InspectorLabeledRow("Source") {
        TextField(
            state = edit.state,
            readOnly = edit.readOnly,
            enabled = LocalInspectorEnabled.current,
            outline = if (edit.invalid || src.isBlank()) Outline.Error else Outline.None,
            textStyle = inspectorBodyStyle(),
            placeholder = { Text("File in the deck's assets", style = inspectorBodyStyle()) },
            modifier = Modifier
                .weight(1f)
                .height(InspectorTokens.RowHeight)
                .elementTextEdit(edit, controller)
                .claimShortcut(JewelKeySequence(JewelKeyStroke(Key.Enter))) { edit.commit() }
                .shortcut(StudioActions.Cancel) { edit.revert() }
                .semantics { contentDescription = "Background image source" }
                .testTag("ciacola-doc-slide-image-src"),
        )
    }
}

@Composable
private fun ImageRows(
    controller: DocumentElementInspectorController,
    image: ImageFillSpec,
    onChange: (inGesture: Boolean, edit: (ImageFillSpec) -> ImageFillSpec) -> Boolean,
) {
    SlideChoiceRow(
        label = "Fit",
        tag = "image-fit",
        choices = listOf("cover" to "Cover", "contain" to "Contain", "fill" to "Fill"),
        current = image.fit ?: "cover",
    ) { fit -> onChange(false) { it.copy(fit = fit) } }
    InspectorColorRow(
        label = "Tint",
        currentValue = image.tint,
        controller = controller,
        tagPrefix = "slide-image-tint",
        modified = image.tint != null,
        onChanged = { value, inGesture -> onChange(inGesture) { it.copy(tint = value) } },
        onReset = { onChange(false) { it.copy(tint = null) } },
    )
}

@Composable
private fun SlidePaletteRow(controller: DocumentElementInspectorController, slide: SlideSpec, document: DeckDocument) {
    val slideId = slide.id
    val keys = document.palettes.keys.sorted()
    val choices: List<Pair<String?, String>> = listOf<Pair<String?, String>>(null to "None") + keys.map { it to it }
    SlideChoiceRow(
        label = "Palette",
        tag = "palette",
        choices = choices,
        current = slide.palette,
        enabled = keys.isNotEmpty() || slide.palette != null,
    ) { palette -> controller.editSlide(slideId, "Edit slide palette") { d, id -> DeckSlideEdits.setPalette(d, id, palette) } }
}

@Composable
private fun SlideAutoAdvanceRows(controller: DocumentElementInspectorController, slide: SlideSpec) {
    val slideId = slide.id
    val beat = controller.activeBeat.coerceIn(0, slide.beats.lastIndex.coerceAtLeast(0))
    val autoAdvance = slide.beats.getOrNull(beat)?.autoAdvanceMs
    val step = controller.editedStep
    fun set(ms: Int?, inGesture: Boolean = false) =
        controller.editSlide(slideId, "Edit auto-advance", inGesture) { d, id -> DeckSlideEdits.setBeatAutoAdvance(d, id, step.beat, ms) }
    InspectorLabeledRow("Advance") {
        Checkbox(
            checked = autoAdvance != null,
            enabled = LocalInspectorEnabled.current,
            onCheckedChange = { on -> set(if (on) DEFAULT_AUTO_ADVANCE_MS else null) },
            modifier = Modifier
                .semantics { contentDescription = "Auto-advance build step ${beat + 1}" }
                .testTag("ciacola-doc-slide-auto-advance"),
        )
        Text("Automatically on Build Step ${beat + 1}", style = inspectorBodyStyle())
    }
    if (autoAdvance != null) {
        InspectorNumberField(
            value = autoAdvance,
            onValueChange = { v, inGesture ->
                // A time typed before another change turned auto-advance off must not turn it on again.
                val current = controller.store.document.slides.firstOrNull { it.id == slideId }?.beats?.getOrNull(step.beat)
                if (!step.isGone && current?.autoAdvanceMs != null) set(v, inGesture)
            },
            tag = "ciacola-doc-slide-auto-advance-ms",
            editTarget = step,
            label = "After",
            step = 100,
            range = 0..600_000,
            format = InspectorNumberFormat.Duration,
            enabled = LocalInspectorEnabled.current,
            onBeginGesture = { controller.beginGesture("Edit auto-advance") },
            onCommitGesture = { controller.commitGesture() },
        )
    }
}

@Composable
private fun <T> SlideChoiceRow(
    label: String,
    tag: String,
    choices: List<Pair<T, String>>,
    current: T,
    enabled: Boolean = true,
    onPick: (T) -> Unit,
) {
    InspectorLabeledRow(label) {
        InspectorMenuComboBox(
            labelContent = { Text(choices.firstOrNull { it.first == current }?.second ?: current.toString(), style = inspectorBodyStyle()) },
            enabled = enabled && LocalInspectorEnabled.current,
            modifier = Modifier.weight(1f).height(InspectorTokens.RowHeight).testTag("ciacola-doc-slide-$tag"),
            content = {
                for ((value, text) in choices) {
                    selectableItem(selected = current == value, onClick = { onPick(value) }) { Text(text, style = inspectorBodyStyle()) }
                }
            },
        )
    }
}

private const val DEFAULT_AUTO_ADVANCE_MS = 2000
