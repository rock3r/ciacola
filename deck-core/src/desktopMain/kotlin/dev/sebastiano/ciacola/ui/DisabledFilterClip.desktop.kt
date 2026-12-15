package dev.sebastiano.ciacola.ui

import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Keeps the disabled filter of a stock Jewel control close to the control. Put it in the `modifier`
 * of every Jewel control that greys itself out with `disabledAppearance`: the icon buttons
 * (`IconButton`, `IconActionButton`, `ActionButton` and their selectable and toggleable forms), the
 * split buttons, `Dropdown`, and a menu item that has an icon and can be disabled.
 *
 * `disabledAppearance` draws the control into a saved layer with an SkSL image filter. Skia cannot
 * tell that this filter keeps transparent pixels transparent, so on restore it runs the filter over
 * the whole clip. Without a clip around the control, that is the whole window, on every frame. With
 * GPU rendering this costs little. With software rendering (Linux and Windows machines without a
 * usable GPU, and the packaging CI runners) each disabled control can double the Studio frame time.
 *
 * The clip is [DisabledFilterClipOutset] larger than the control on each side, so a focus ring that
 * Jewel draws outside the control (split buttons and dropdowns do) stays whole. It adds no graphics
 * layer. The filter keeps transparent pixels transparent, so the clip changes nothing on screen.
 *
 * `:deck-core:jewelFirstCheck` fails when a Studio call of one of these controls has no clip.
 */
fun Modifier.clipDisabledFilter(): Modifier = this then ClipDisabledFilterElement

/**
 * How far the [clipDisabledFilter] clip reaches outside the control on each side. Jewel's widest
 * outside drawing is the focus ring: a 2dp outline, 1.5dp away from a button.
 */
val DisabledFilterClipOutset: Dp = 4.dp

internal data object ClipDisabledFilterElement : ModifierNodeElement<ClipDisabledFilterNode>() {
    override fun create(): ClipDisabledFilterNode = ClipDisabledFilterNode()

    override fun update(node: ClipDisabledFilterNode) = Unit

    override fun InspectorInfo.inspectableProperties() {
        name = "clipDisabledFilter"
    }
}

internal class ClipDisabledFilterNode : Modifier.Node(), DrawModifierNode {
    override fun ContentDrawScope.draw() {
        val outset = DisabledFilterClipOutset.toPx()
        clipRect(-outset, -outset, size.width + outset, size.height + outset) {
            this@draw.drawContent()
        }
    }
}
