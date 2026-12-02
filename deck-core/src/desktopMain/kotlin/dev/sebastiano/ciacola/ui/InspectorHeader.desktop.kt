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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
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
private class InspectorHeaderSpec(val title: String, val subtitle: String?, val tag: String, val tooltip: String?)

private class InspectorHeaderSlot {
    var spec by mutableStateOf<InspectorHeaderSpec?>(null)
}

private val LocalInspectorHeaderSlot = staticCompositionLocalOf<InspectorHeaderSlot?> { null }

/**
 * A pane with a sticky [InspectorHeader] whose contents are decided inside [content] (by an
 * [InspectorHeaderContent] in whichever view the selection shows), drawn above it. [content] should
 * scroll on its own and fill the rest of the height. The header's area is tagged [tag].
 */
@Composable
fun InspectorHeaderHost(
    tag: String,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val slot = remember { InspectorHeaderSlot() }
    Column(modifier) {
        slot.spec?.let { spec ->
            InspectorHeader(
                title = spec.title,
                subtitle = spec.subtitle,
                tag = spec.tag,
                tooltip = spec.tooltip,
                modifier = Modifier.testTag(tag),
            )
        }
        Box(Modifier.weight(1f)) {
            CompositionLocalProvider(LocalInspectorHeaderSlot provides slot, content = content)
        }
    }
}

/**
 * The selection header for the view that draws it: shown in the enclosing [InspectorHeaderHost]'s
 * sticky header while this is composed, or drawn here when there is no host.
 */
@Composable
fun InspectorHeaderContent(title: String, subtitle: String?, tag: String, tooltip: String? = null) {
    val slot = LocalInspectorHeaderSlot.current
    if (slot == null) {
        InspectorHeader(title = title, subtitle = subtitle, tag = tag, tooltip = tooltip)
        return
    }
    val spec = remember(title, subtitle, tag, tooltip) { InspectorHeaderSpec(title, subtitle, tag, tooltip) }
    DisposableEffect(slot, spec) {
        slot.spec = spec
        // A newer view may already have put its own header in the slot; leave that one alone.
        onDispose { if (slot.spec === spec) slot.spec = null }
    }
}
