package dev.sebastiano.ciacola.ui.shortcut

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.TooltipPlacement
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.component.Tooltip
import org.jetbrains.skiko.hostOs

/**
 * A Jewel [Tooltip] in the IntelliJ style: [description] in regular text, then [shortcut] in muted
 * info text. A [detail] goes on its own info line below: why a disabled control is disabled, or the
 * state a badge summarises.
 *
 * Feed [shortcut] from [StudioKeymap.shortcutText], [shortcutText] or [primaryShortcutText], never
 * hand-written glyphs, so tooltips always match the handlers and the shortcut reference.
 *
 * With [above], the tooltip sits just above the component ([TooltipAboveComponent]) instead of
 * below the pointer, for controls with content right under them that the tooltip would cover.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ShortcutTooltip(
    description: String,
    shortcut: String?,
    modifier: Modifier = Modifier,
    detail: String? = null,
    enabled: Boolean = true,
    above: Boolean = false,
    content: @Composable () -> Unit,
) {
    val tooltip = @Composable { ShortcutTooltipContent(description, shortcut, detail) }
    if (above) {
        Tooltip(tooltip = tooltip, modifier = modifier, enabled = enabled, tooltipPlacement = TooltipAboveComponent, content = content)
    } else {
        Tooltip(tooltip = tooltip, modifier = modifier, enabled = enabled, content = content)
    }
}

/**
 * Centres a tooltip just above its component. Jewel's default goes below the pointer, which covers
 * the row under a control: a pane header under a tab, a Preset row under a chip (#199).
 */
@OptIn(ExperimentalFoundationApi::class)
val TooltipAboveComponent: TooltipPlacement =
    TooltipPlacement.ComponentRect(anchor = Alignment.TopCenter, alignment = Alignment.TopCenter, offset = DpOffset(0.dp, (-6).dp))

/** The body of a [ShortcutTooltip], for components that take a tooltip slot of their own. */
@Composable
fun ShortcutTooltipContent(description: String, shortcut: String?, detail: String? = null) {
    val info = JewelTheme.globalColors.text.info
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(description, modifier = Modifier.testTag("ciacola-tooltip-description"))
            if (!shortcut.isNullOrEmpty()) {
                Text(shortcut, color = info, modifier = Modifier.testTag("ciacola-tooltip-shortcut"))
            }
        }
        if (!detail.isNullOrEmpty()) {
            Text(detail, color = info, modifier = Modifier.testTag("ciacola-tooltip-detail"))
        }
    }
}

/** [keys] in host OS notation, joined the way the shortcut reference joins them (`␣ / K`). */
fun shortcutText(vararg keys: ShortcutKeys, isMac: Boolean = hostOs.isMacOS): String =
    keys.joinToString(" / ") { it.text(isMac) }
