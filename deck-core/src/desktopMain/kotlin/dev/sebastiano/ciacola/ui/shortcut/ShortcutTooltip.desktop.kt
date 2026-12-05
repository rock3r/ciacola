package dev.sebastiano.ciacola.ui.shortcut

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.TooltipPlacement
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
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
 * With [hideAfterClick], a click hides the tooltip until the pointer leaves the control and comes
 * back, as desktop tooltips do, so it never lingers over what the click just opened.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ShortcutTooltip(
    description: String,
    shortcut: String?,
    modifier: Modifier = Modifier,
    detail: String? = null,
    enabled: Boolean = true,
    hideAfterClick: Boolean = false,
    content: @Composable () -> Unit,
) {
    var hiddenByClick by remember { mutableStateOf(false) }
    Tooltip(
        tooltip = { ShortcutTooltipContent(description, shortcut, detail) },
        modifier = if (hideAfterClick) modifier.hideOnPressUntilExit { hiddenByClick = it } else modifier,
        enabled = enabled && !hiddenByClick,
        content = content,
    )
}

/** Reports `true` on a press inside the element and `false` once the pointer leaves it. */
private fun Modifier.hideOnPressUntilExit(onHidden: (Boolean) -> Unit): Modifier =
    pointerInput(Unit) {
        awaitPointerEventScope {
            while (true) {
                when (awaitPointerEvent(PointerEventPass.Initial).type) {
                    PointerEventType.Press -> onHidden(true)
                    PointerEventType.Exit -> onHidden(false)
                }
            }
        }
    }

/**
 * Centres a tooltip just above its component. Jewel's default goes below the pointer, which covers
 * the row under a control: a pane header under a tab, a Preset row under a chip (#199).
 */
@OptIn(ExperimentalFoundationApi::class)
val TooltipAboveComponent: TooltipPlacement =
    TooltipPlacement.ComponentRect(anchor = Alignment.TopCenter, alignment = Alignment.TopCenter, offset = DpOffset(0.dp, (-6).dp))

/** How wide a tooltip's detail text grows before it wraps, like the IDE's help tooltips. */
val TooltipDetailMaxWidth = 320.dp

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
            // A detail is a sentence or two; unbounded, it renders as one line across the window.
            Text(
                detail,
                color = info,
                modifier = Modifier.widthIn(max = TooltipDetailMaxWidth).testTag("ciacola-tooltip-detail"),
            )
        }
    }
}

/** [keys] in host OS notation, joined the way the shortcut reference joins them (`␣ / K`). */
fun shortcutText(vararg keys: ShortcutKeys, isMac: Boolean = hostOs.isMacOS): String =
    keys.joinToString(" / ") { it.text(isMac) }
