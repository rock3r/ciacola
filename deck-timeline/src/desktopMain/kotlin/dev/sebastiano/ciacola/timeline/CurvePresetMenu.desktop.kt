package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.CurvePresetCatalog
import dev.sebastiano.ciacola.ui.inspectorCaptionStyle
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.MenuScope
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.component.separator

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
