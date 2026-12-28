package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.platform.testTag
import dev.sebastiano.ciacola.ui.InspectorTokens
import dev.sebastiano.ciacola.ui.InspectorTooltip
import dev.sebastiano.ciacola.ui.LocalPendingTextEdits
import dev.sebastiano.ciacola.ui.clipDisabledFilter
import org.jetbrains.jewel.ui.component.IconActionButton
import org.jetbrains.jewel.ui.component.SelectableIconActionButton
import org.jetbrains.jewel.ui.icon.IconKey
import org.jetbrains.jewel.ui.icon.PathIconKey

/**
 * Inspector icons that Jewel's `AllIconsKeys` does not have (#201): align, distribute, text
 * alignment, rotation, and the Layers tree's rectangle, ellipse, line and other layers. They are 16×16 SVGs in `resources/icons/inspector`, drawn on the IntelliJ
 * new UI grid with its icon colours, and each has a `_dark` file that Jewel picks in a dark theme.
 */
internal object InspectorIcons {
    val AlignLeft: IconKey = key("alignLeft")
    val AlignCenterH: IconKey = key("alignCenterH")
    val AlignRight: IconKey = key("alignRight")
    val AlignTop: IconKey = key("alignTop")
    val AlignCenterV: IconKey = key("alignCenterV")
    val AlignBottom: IconKey = key("alignBottom")
    val DistributeHorizontal: IconKey = key("distributeHorizontal")
    val DistributeVertical: IconKey = key("distributeVertical")
    val TextAlignLeft: IconKey = key("textAlignLeft")
    val TextAlignCenter: IconKey = key("textAlignCenter")
    val TextAlignRight: IconKey = key("textAlignRight")
    val Rotate: IconKey = key("rotate")
    val LayerRectangle: IconKey = key("layerRectangle")
    val LayerEllipse: IconKey = key("layerEllipse")
    val LayerLine: IconKey = key("layerLine")
    val LayerOther: IconKey = key("layerOther")

    private fun key(name: String): IconKey = PathIconKey("icons/inspector/$name.svg", InspectorIcons::class.java)
}

internal fun NodeAlignment.icon(): IconKey = when (this) {
    NodeAlignment.Left -> InspectorIcons.AlignLeft
    NodeAlignment.CenterH -> InspectorIcons.AlignCenterH
    NodeAlignment.Right -> InspectorIcons.AlignRight
    NodeAlignment.Top -> InspectorIcons.AlignTop
    NodeAlignment.CenterV -> InspectorIcons.AlignCenterV
    NodeAlignment.Bottom -> InspectorIcons.AlignBottom
}

internal fun DistributeAxis.icon(): IconKey = when (this) {
    DistributeAxis.Horizontal -> InspectorIcons.DistributeHorizontal
    DistributeAxis.Vertical -> InspectorIcons.DistributeVertical
}

/** Greys a disabled icon out, as IntelliJ does: Jewel's icon buttons draw the icon unchanged. */
private val DisabledIconFilter: ColorFilter = ColorFilter.colorMatrix(
    ColorMatrix().apply {
        setToSaturation(0f)
        this[3, 3] = 0.5f
    },
)

/**
 * An inspector toolbar button: Jewel's [IconActionButton], or its [SelectableIconActionButton] when
 * [selected] is set (one of a set of exclusive options), with a [InspectorTooltip] naming the action.
 * The button is not a focus stop of its own: its toolbar is one roving focus group, so pass the
 * group's `rovingFocusItem` modifier in [modifier].
 *
 * A click leaves the focus where it is, for example in a field with a typed value. So it saves that
 * value before [onClick]: saved later, it would undo what the button did.
 */
@Composable
internal fun InspectorToolbarIconButton(
    key: IconKey,
    tooltip: String,
    tag: String,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    selected: Boolean? = null,
) {
    val typing = LocalPendingTextEdits.current
    val saveTypingThenClick = {
        typing?.flushAll()
        onClick()
    }
    val buttonModifier = modifier.size(InspectorTokens.RowHeight).testTag(tag)
    val colorFilter = if (enabled) null else DisabledIconFilter
    InspectorTooltip(tooltip) {
        if (selected == null) {
            IconActionButton(
                key = key,
                contentDescription = tooltip,
                onClick = saveTypingThenClick,
                modifier = buttonModifier.clipDisabledFilter(),
                enabled = enabled,
                focusable = false,
                colorFilter = colorFilter,
            )
        } else {
            SelectableIconActionButton(
                key = key,
                contentDescription = tooltip,
                selected = selected,
                onClick = saveTypingThenClick,
                modifier = buttonModifier.clipDisabledFilter(),
                enabled = enabled,
                focusable = false,
                colorFilter = colorFilter,
            )
        }
    }
}
