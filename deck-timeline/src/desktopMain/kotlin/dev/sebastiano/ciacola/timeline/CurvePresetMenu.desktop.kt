package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.CurvePresetCatalog
import dev.sebastiano.ciacola.ui.InspectorRowLabel
import dev.sebastiano.ciacola.ui.inspectorCaptionStyle
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.MenuScope
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.component.separator

/**
 * The closed curve picker's label: the curve's [name] on one line. The open menu sizes itself to
 * its widest item, so every name shows there in full. A combobox in a narrow column can still cut
 * a long name such as "Move out: accelerate away": then the label ends in an ellipsis and a Jewel
 * tooltip shows the full name on hover, so a cut name can always be read (#504).
 */
@Composable
internal fun CurveComboLabel(name: String, style: TextStyle = studioLabelStyle()) {
    InspectorRowLabel(label = name, style = style)
}

/**
 * The curve picker's items, read from [CurvePresetCatalog]: one header per group, then the group's
 * presets. The preset that [current] names is always listed and selected. When [current] is a
 * hand-edited bezier (or an unknown id), a selected `Custom` item comes first, so the picker never
 * shows a value that is not in its list.
 */
internal fun MenuScope.curvePresetItems(current: Curve?, onPick: (Curve) -> Unit) {
    val currentEntry = CurvePresetCatalog.entryFor(current)
    if (current != null && currentEntry == null) {
        selectableItem(selected = true, onClick = {}) {
            Text(CurvePresetCatalog.CUSTOM_NAME, style = studioLabelStyle())
        }
        separator()
    }
    CurvePresetCatalog.Group.entries.forEachIndexed { groupIndex, group ->
        if (groupIndex > 0) separator()
        passiveItem {
            Text(
                text = group.title,
                style = inspectorCaptionStyle(),
                fontWeight = FontWeight.SemiBold,
                color = JewelTheme.globalColors.text.info,
                modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp),
            )
        }
        for (entry in CurvePresetCatalog.entries) {
            if (entry.group != group) continue
            // Picking the selected entry again keeps a tuned spring's settings.
            val selected = entry == currentEntry
            selectableItem(selected = selected, onClick = { if (!selected) onPick(entry.curve) }) {
                Text(entry.name, style = studioLabelStyle())
            }
        }
    }
}
