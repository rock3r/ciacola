package dev.sebastiano.ciacola.inspector.element

import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import dev.sebastiano.ciacola.document.MarkEdits
import dev.sebastiano.ciacola.document.MarkStyles
import dev.sebastiano.ciacola.ui.inspectorBodyStyle
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import dev.sebastiano.ciacola.ui.shortcut.StudioKeymap
import org.jetbrains.jewel.ui.component.MenuScope
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.icons.AllIconsKeys

/**
 * The deck marks in the floating text toolbar (#162): a highlighter band, an underline, a strike
 * and a box, drawn over characters of the text by their own `mark` elements ([MarkEdits]).
 *
 * Each one is on or off for the selection. It is on when a mark of that style covers any selected
 * character (any character of the text at a collapsed caret). Turning it on adds one mark over the
 * selection, or over the whole text at a collapsed caret. Turning it off removes every mark of that
 * style that covers a selected character. Each toggle is one undo step.
 */
internal object StageTextMarks {

    /** The mark styles in menu order, with their menu labels. */
    val styles: List<Pair<String, String>> = listOf(
        MarkStyles.HIGHLIGHTER to "Highlight",
        MarkStyles.UNDERLINE to "Underline mark",
        MarkStyles.STRIKE to "Strike mark",
        MarkStyles.BOX to "Box",
    )

    /** The keymap action that toggles [style] while text is edited, or `null` when it has no key. */
    fun action(style: String) = when (style) {
        MarkStyles.HIGHLIGHTER -> StudioActions.AddHighlight
        MarkStyles.UNDERLINE -> StudioActions.AddUnderline
        else -> null
    }

    /** The undo label of a toggle of [style]. */
    fun label(style: String, on: Boolean): String = (if (on) "Add " else "Remove ") + (styles.firstOrNull { it.first == style }?.second ?: style).lowercase()

    /** Whether a [style] mark covers any character of `[start, end)` of [nodeId] (any character when the range is empty). */
    fun isOn(controller: DocumentElementInspectorController, nodeId: String, style: String, start: Int, end: Int): Boolean {
        val slideId = controller.activeSlide()?.id ?: return false
        return MarkEdits.marksOver(controller.store.document, slideId, nodeId, style, start, end, controller.activeBeat).isNotEmpty()
    }

    /** Toggles [style] over the whole text of the selected text element that is not being edited. One undo step. */
    fun toggleBlock(controller: DocumentElementInspectorController, style: String): Boolean {
        val nodeId = StageTextFormatOps.blockTargetId(controller) ?: return false
        val slideId = controller.activeSlide()?.id ?: return false
        val beat = controller.activeBeat
        val on = !isOn(controller, nodeId, style, 0, 0)
        return controller.applyMutation(label(style, on), useActiveGesture = false) { doc ->
            MarkEdits.setMark(doc, slideId, nodeId, style, 0, 0, on, beat) ?: doc
        }
    }

    /**
     * The Marks menu: one checkable item per style, with its key from the keymap when it has one.
     * An item that is on is `selected`, so a screen reader says so. Jewel draws nothing for a
     * selected menu item, so the item also shows the stock check icon, as the timeline View menu does.
     */
    fun MenuScope.items(isOn: (String) -> Boolean, onToggle: (String) -> Unit) {
        for ((style, name) in styles) {
            val on = isOn(style)
            selectableItem(
                selected = on,
                iconKey = if (on) AllIconsKeys.Actions.Checked else null,
                keybinding = action(style)?.let(StudioKeymap.Default::shortcutText)?.let { setOf(it) },
                onClick = { onToggle(style) },
            ) {
                Text(name, style = inspectorBodyStyle(), modifier = Modifier.testTag("ciacola-text-toolbar-mark-choice-$style"))
            }
        }
    }
}
