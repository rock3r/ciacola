package dev.sebastiano.ciacola.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.traversalIndex
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.Orientation
import org.jetbrains.jewel.ui.component.Divider
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.component.Tooltip

/**
 * The Design and Animate panes' selection header (#149): the selection's [title] and an optional
 * [subtitle], an optional [trailing] action, and a rule underneath. Hosts draw it above their
 * scrolling content so it stays put. [tooltip] (such as a raw id) shows over the title.
 *
 * Tagged [tag], with `$tag-title` and `$tag-subtitle` on the two lines.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun InspectorHeader(
    title: String,
    subtitle: String?,
    tag: String,
    modifier: Modifier = Modifier,
    tooltip: String? = null,
    trailing: (@Composable RowScope.() -> Unit)? = null,
) {
    val colors = JewelTheme.globalColors
    Column(modifier.fillMaxWidth().background(colors.panelBackground)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = InspectorTokens.SectionHorizontalPadding, vertical = 8.dp)
                .testTag(tag),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val lines: @Composable () -> Unit = {
                Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                    Text(
                        text = title,
                        style = inspectorBodyStyle().copy(fontSize = InspectorTokens.Title),
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.testTag("$tag-title"),
                    )
                    if (subtitle != null) {
                        Text(
                            text = subtitle,
                            style = inspectorCaptionStyle(),
                            color = colors.text.info,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.testTag("$tag-subtitle"),
                        )
                    }
                }
            }
            Box(Modifier.weight(1f)) {
                if (tooltip != null) Tooltip(tooltip = { Text(tooltip) }) { lines() } else lines()
            }
            trailing?.invoke(this)
        }
        Divider(Orientation.Horizontal, Modifier.fillMaxWidth())
    }
}

/** What an [InspectorHeaderContent] deep in a pane asks its [InspectorHeaderHost] to show. */
private data class InspectorHeaderSpec(val title: String, val subtitle: String?, val tag: String, val tooltip: String?)

private class InspectorHeaderSlot {
    var spec by mutableStateOf<InspectorHeaderSpec?>(null)
}

private val LocalInspectorHeaderSlot = staticCompositionLocalOf<InspectorHeaderSlot?> { null }

/**
 * A pane with a sticky [InspectorHeader] whose contents are decided inside [content] (by an
 * [InspectorHeaderContent] in whichever view the selection shows), drawn above it. [content] should
 * scroll on its own and fill the rest of the height. The header's area is tagged [tag].
 *
 * [content] is composed before the header, so the header of a view's first frame is already that
 * view's: switching views or tabs never draws a frame without it. The last header stays until a
 * view sets another.
 */
@Composable
fun InspectorHeaderHost(
    tag: String,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val slot = remember { InspectorHeaderSlot() }
    Layout(
        modifier = modifier,
        content = {
            Box {
                CompositionLocalProvider(LocalInspectorHeaderSlot provides slot, content = content)
            }
            HostedHeader(slot, tag)
        },
    ) { measurables, constraints ->
        val header = measurables[1].measure(constraints.copy(minHeight = 0))
        val bodyMax = if (constraints.hasBoundedHeight) (constraints.maxHeight - header.height).coerceAtLeast(0) else constraints.maxHeight
        val body = measurables[0].measure(
            constraints.copy(minHeight = (constraints.minHeight - header.height).coerceAtLeast(0), maxHeight = bodyMax),
        )
        val width = maxOf(header.width, body.width).coerceIn(constraints.minWidth, constraints.maxWidth)
        val height = (header.height + body.height).coerceIn(constraints.minHeight, constraints.maxHeight)
        layout(width, height) {
            header.place(0, 0)
            body.place(0, header.height)
        }
    }
}

/**
 * The host's header, in a scope of its own after the content: a view that sets the header while
 * composing invalidates this scope, which then recomposes in the same pass rather than a frame later.
 */
@Composable
private fun HostedHeader(slot: InspectorHeaderSlot, tag: String) {
    // Read in reading order before the content it heads.
    Box(Modifier.semantics { isTraversalGroup = true; traversalIndex = -1f }) {
        slot.spec?.let { spec ->
            InspectorHeader(
                title = spec.title,
                subtitle = spec.subtitle,
                tag = spec.tag,
                tooltip = spec.tooltip,
                modifier = Modifier.testTag(tag),
            )
        }
    }
}

/**
 * The selection header for the view that draws it: shown in the enclosing [InspectorHeaderHost]'s
 * sticky header, or drawn here when there is no host.
 */
@Composable
fun InspectorHeaderContent(title: String, subtitle: String?, tag: String, tooltip: String? = null) {
    val slot = LocalInspectorHeaderSlot.current
    if (slot == null) {
        InspectorHeader(title = title, subtitle = subtitle, tag = tag, tooltip = tooltip)
        return
    }
    // Set while composing, not in an effect: the host composes the header after its content, so it
    // already has this one in the same frame.
    val spec = InspectorHeaderSpec(title, subtitle, tag, tooltip)
    if (slot.spec != spec) slot.spec = spec
}

/**
 * The subtitle both panes put under a selection's name (#149): the type (`Text`), or `Text · 2 selected`; omitted when
 * the name already starts with the type (`Group · 17 items` needs no second `Group`).
 */
fun inspectorSelectionSubtitle(name: String, typeLabel: String, selectedCount: Int): String? = when {
    selectedCount > 1 -> "$typeLabel · $selectedCount selected"
    name.startsWith(typeLabel) -> null
    else -> typeLabel
}
