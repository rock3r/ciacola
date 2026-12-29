@file:OptIn(ExperimentalFoundationApi::class)

package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.PopupProperties
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.timeline.ChangePropertyEdits.Property
import dev.sebastiano.ciacola.ui.InspectorNumberField
import dev.sebastiano.ciacola.ui.InspectorRow
import dev.sebastiano.ciacola.ui.InspectorSection
import dev.sebastiano.ciacola.ui.LocalInspectorEnabled
import dev.sebastiano.ciacola.ui.clipDisabledFilter
import dev.sebastiano.ciacola.ui.numberScrubLabel
import dev.sebastiano.ciacola.ui.rememberNumberScrubLink
import org.jetbrains.jewel.ui.component.IconActionButton
import org.jetbrains.jewel.ui.component.InfoText
import org.jetbrains.jewel.ui.component.PopupMenu
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.icons.AllIconsKeys

/**
 * The `Changes` section of a Change build (#486): one row per property the build moves, with its
 * value at the end of the build. Each value can be edited (typed, stepped or scrubbed, one undo step
 * per edit or drag) and each property removed. `Add property` offers the properties the build does
 * not move yet; a new property starts at the element's value before the build. Properties that are
 * not numbers, such as new text, show as read-only rows.
 */
@Composable
internal fun BuildChangePropertiesSection(
    controller: DocumentTimelineController,
    ref: DocumentTimelineTrackRef.SlideBuildTrack,
    node: NodeSpec,
    build: Build.Change,
) {
    val editable = ChangePropertyEdits.editable(build)
    val others = ChangePropertyEdits.otherNames(build)
    val enabled = !controller.store.isReadOnly && LocalInspectorEnabled.current

    val edited = controller.editedTimings.of(ref)

    fun mutate(label: String, inGesture: Boolean, transform: (node: NodeSpec, buildIndex: Int) -> NodeSpec) = controller.editTiming(edited) { now ->
        controller.applyDocumentMutation(label, useActiveGesture = inGesture) { doc ->
            DocumentTimelineMutationSupport.updateNodeOnSlide(doc, now.slideId, now.nodeId) { transform(it, now.buildIndex) }
        }
    }

    InspectorSection(title = "Changes", testTag = "ciacola-animate-section-track-changes") {
        if (editable.isEmpty() && others.isEmpty()) {
            InfoText("This animation does not change anything yet.", modifier = Modifier.testTag("ciacola-change-empty"))
        }
        for (property in editable) {
            // A reload can add or remove a row before this one: the typed value and the keyboard stay with the property.
            key(property) {
                ChangePropertyRow(
                    controller = controller,
                    ref = ref,
                    node = node,
                    property = property,
                    enabled = enabled,
                    onValue = { index, value, inGesture ->
                        mutate("Change ${property.valueName(index)}", inGesture) { target, at ->
                            ChangePropertyEdits.withValue(target, at, property, index, value)
                        }
                    },
                    onRemove = {
                        mutate("Remove ${property.label} from animation", inGesture = false) { target, at ->
                            ChangePropertyEdits.withRemoved(target, at, property)
                        }
                    },
                )
            }
        }
        for (name in others) {
            InspectorRow(name, labelStyle = studioLabelStyle(), modifier = Modifier.testTag("ciacola-change-other-${name.lowercase().replace(' ', '-')}")) {
                InfoText("Not editable here")
            }
        }
        AddChangePropertyButton(
            addable = ChangePropertyEdits.addable(node, ref.buildIndex),
            enabled = enabled,
            onAdd = { property ->
                mutate("Add ${property.label} to animation", inGesture = false) { target, at ->
                    ChangePropertyEdits.withAdded(target, at, property)
                }
            },
        )
    }
}

/** One property's row: its label (which scrubs a single value), one or two number fields, and Remove. */
@Composable
private fun ChangePropertyRow(
    controller: DocumentTimelineController,
    ref: DocumentTimelineTrackRef.SlideBuildTrack,
    node: NodeSpec,
    property: Property,
    enabled: Boolean,
    onValue: (index: Int, value: Double, inGesture: Boolean) -> Unit,
    onRemove: () -> Unit,
) {
    val values = ChangePropertyEdits.values(node, ref.buildIndex, property)
    val scrub = rememberNumberScrubLink()
    val labelModifier = if (property.isPair) Modifier else Modifier.numberScrubLabel(scrub)
    InspectorRow(
        property.label,
        labelStyle = studioLabelStyle(),
        labelModifier = labelModifier,
        modifier = Modifier.testTag("ciacola-change-prop-${property.id}"),
    ) {
        values.forEachIndexed { index, value ->
            val name = property.valueName(index)
            InspectorNumberField(
                // A pair names its two values in the field; a single value uses the row's label.
                label = if (property.isPair) property.fields[index].uppercase() else "",
                labelWidth = PAIR_LABEL_WIDTH,
                leading = null,
                accessibleName = name,
                scrubLink = if (property.isPair) null else scrub,
                value = value,
                step = property.step,
                range = property.range,
                format = property.format,
                enabled = enabled,
                tag = "change-${property.id}-$index",
                editTarget = controller.editedTimings.of(ref),
                onValueChange = { v, inGesture -> onValue(index, v, inGesture) },
                onBeginGesture = { controller.beginGesture("Change $name") },
                onCommitGesture = { controller.commitActiveGesture() },
                modifier = Modifier.weight(1f),
                textInputModifier = Modifier.studioTextInputFocus(),
            )
        }
        IconActionButton(
            key = AllIconsKeys.General.Remove,
            contentDescription = "Remove ${property.label}",
            enabled = enabled,
            onClick = onRemove,
            modifier = Modifier.size(24.dp).testTag("ciacola-change-prop-${property.id}-remove").clipDisabledFilter(),
            tooltip = { Text("Remove ${property.label} from this animation") },
        )
    }
}

/** `Add property`: a menu of the properties the build does not change yet. */
@Composable
private fun AddChangePropertyButton(addable: List<Property>, enabled: Boolean, onAdd: (Property) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        CompactTextButton(
            label = "Add property",
            onClick = { open = !open },
            tag = "ciacola-change-add",
            enabled = enabled && addable.isNotEmpty(),
        )
        if (open) {
            PopupMenu(
                onDismissRequest = {
                    open = false
                    true
                },
                horizontalAlignment = Alignment.Start,
                popupProperties = PopupProperties(focusable = true),
                modifier = Modifier.testTag("ciacola-change-add-menu"),
            ) {
                for (property in addable) {
                    selectableItem(selected = false, onClick = { open = false; onAdd(property) }) {
                        Text(property.label, style = studioLabelStyle(), modifier = Modifier.testTag("ciacola-change-add-${property.id}"))
                    }
                }
            }
        }
    }
}

private val PAIR_LABEL_WIDTH = 14.dp
