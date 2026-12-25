package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.MarkStyles
import dev.sebastiano.ciacola.document.NodeSpec
import org.jetbrains.jewel.ui.component.InlineInformationBanner
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.icons.AllIconsKeys

/** What a paste left out, and the slide, selection and document revision that it left behind. */
internal data class PasteNotice(val text: String, val slideId: String, val selection: Set<String>, val revision: Long)

/**
 * What the stage says about the [copied] elements that are not among the [pasted] ones, or `null` when
 * all arrived. Only connectors and text marks stay out: they need the elements they belong to.
 */
internal fun pasteNoticeText(copied: List<NodeSpec>, pasted: List<NodeSpec>): String? {
    val left = linkedNames(copied).toMutableList()
    linkedNames(pasted).forEach { left.remove(it) }
    if (left.isEmpty()) return null
    val (connectors, marks) = left.partition { it == CONNECTOR }
    fun named(names: List<String>, plural: String) = if (names.size > 1) "${names.size} $plural" else names.firstOrNull()
    val what = listOfNotNull(named(connectors, "connectors"), named(marks, "text marks")).joinToString(" and ")
    val whose = if (left.size == 1) "its" else "their"
    val missing = if (connectors.isEmpty()) "text is" else "elements are"
    return "${what.replaceFirstChar { it.uppercase() }} not pasted: $whose $missing not on this slide."
}

/** What the stage says about a paste on a slide that shows another slide's elements. */
internal const val HUB_PASTE_NOTICE = "Nothing pasted: this slide shows the elements of its hub."

private const val CONNECTOR = "connector"

private fun linkedNames(nodes: List<NodeSpec>): List<String> = nodes.flatMap { node ->
    val name = when {
        node.connector != null -> CONNECTOR
        node.mark != null -> StageTextMarks.styles.toMap()[MarkStyles.styleOf(node.mark!!)]?.lowercase() ?: "text mark"
        else -> null
    }
    listOfNotNull(name) + linkedNames(node.children)
}

/**
 * A short notice on the stage after a paste that left elements out, so that it does not fail in
 * silence. It is a stock Jewel information banner, and stays until the selection, the slide or the
 * document changes or the user dismisses it.
 */
@Composable
internal fun StagePasteNotice(controller: DocumentElementInspectorController, modifier: Modifier = Modifier) {
    val notice = controller.pasteNotice ?: return
    val shown = notice.slideId == controller.activeSlideId && notice.selection == controller.selectedNodeIds &&
        notice.revision == controller.store.revision
    LaunchedEffect(shown) { if (!shown) controller.pasteNotice = null }
    if (!shown) return
    InlineInformationBanner(
        modifier = modifier.widthIn(max = 360.dp).testTag("ciacola-stage-paste-notice"),
        iconActions = {
            iconAction(AllIconsKeys.General.Close, "Dismiss", "Dismiss") { controller.pasteNotice = null }
        },
    ) {
        Text(notice.text)
    }
}
