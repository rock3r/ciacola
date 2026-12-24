package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.PopupProperties
import dev.sebastiano.ciacola.ui.clipDisabledFilter
import dev.sebastiano.ciacola.ui.shortcut.ShortcutTooltipContent
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import dev.sebastiano.ciacola.ui.shortcut.StudioKeymap
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.IconActionButton
import org.jetbrains.jewel.ui.component.PopupMenu
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.component.Tooltip
import org.jetbrains.jewel.ui.icons.AllIconsKeys

/**
 * The header `+` (#145): opens a menu with Add Build Step (a click step at the end of the slide) and
 * Add Animation to the stage selection, which is unavailable with nothing selected.
 *
 * The header band owns [open], so `Enter` on the `+` in its keyboard group opens the same menu.
 * [focusModifier] makes the button an item of that group instead of a Tab stop of its own.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun AddToSlideButton(
    controller: DocumentTimelineController,
    slideId: String,
    slideTitle: String,
    beatCount: Int,
    open: Boolean,
    onOpenChange: (Boolean) -> Unit,
    focusModifier: Modifier = Modifier,
) {
    val targetId = controller.stageSelectionIds.firstOrNull()
    val targetName = targetId?.let { id ->
        TimelineDisplayNames.nodeName(DocumentTimelineMutationSupport.findNodeOnSlide(controller.store.document, slideId, id), id, controller.specimens)
    }
    val keymap = StudioKeymap.Default
    Tooltip(
        tooltip = {
            ShortcutTooltipContent(
                addToSlideLabel(slideTitle),
                keymap.allShortcutsText(StudioActions.AddBuildStep, StudioActions.AddAnimation),
            )
        },
    ) {
        IconActionButton(
            key = AllIconsKeys.General.Add,
            contentDescription = addToSlideLabel(slideTitle),
            onClick = { onOpenChange(!open) },
            modifier = focusModifier.size(ADD_BEAT_SIZE).testTag("ciacola-doc-timeline-insert-beat").clipDisabledFilter(),
        )
    }
    if (!open) return
    PopupMenu(
        onDismissRequest = {
            onOpenChange(false)
            true
        },
        horizontalAlignment = Alignment.Start,
        popupProperties = PopupProperties(focusable = true),
        modifier = Modifier.testTag("ciacola-timeline-add-menu"),
    ) {
        selectableItem(
            selected = false,
            enabled = controller.canAddBuildStep(slideId),
            onClick = {
                onOpenChange(false)
                controller.insertBeat(slideId, beatCount)
            },
        ) { AddMenuRow("Add Build Step", keymap.shortcutText(StudioActions.AddBuildStep), "ciacola-timeline-add-build-step") }
        selectableItem(
            selected = false,
            enabled = targetId != null && controller.onAddAnimationRequest != null,
            onClick = {
                onOpenChange(false)
                if (targetId != null) controller.onAddAnimationRequest?.invoke(targetId)
            },
        ) {
            AddMenuRow(
                if (targetName != null) "Add Animation to $targetName" else "Add Animation to Selection",
                keymap.shortcutText(StudioActions.AddAnimation),
                "ciacola-timeline-add-animation",
            )
        }
    }
}

@Composable
private fun AddMenuRow(label: String, shortcut: String?, tag: String) {
    Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = studioLabelStyle(), modifier = Modifier.testTag(tag))
        if (shortcut != null) Text(shortcut, style = studioCaptionStyle(), color = JewelTheme.globalColors.text.info)
    }
}
