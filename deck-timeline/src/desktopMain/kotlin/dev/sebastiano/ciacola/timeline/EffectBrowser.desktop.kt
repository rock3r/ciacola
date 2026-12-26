package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import dev.sebastiano.ciacola.document.BuildEffectDeclaration
import dev.sebastiano.ciacola.document.DeliveryBy
import dev.sebastiano.ciacola.document.NodeKind
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.SegmentedControl
import org.jetbrains.jewel.ui.component.SegmentedControlButtonData
import org.jetbrains.jewel.ui.component.Text

/**
 * The effect browser: every effect a build of the element can use, grouped by kind of effect,
 * filtered as you type, each with an animated preview drawn by
 * [DocumentTimelineController.effectPreviewRenderer] on fixed sample content (delivered by
 * [previewBy] when the effect can play text per piece). See [PreviewBrowserPopup] for the keys and
 * the stage preview ([stagePreview]). Picking one calls [onPick] once and closes the browser. An
 * effect with an [unavailableReason] for its kind (an axis effect on a static font) is listed
 * disabled, with the reason as its secondary line. A loupe is offered only the effects that its lens
 * plays, which depends on its mode ([isGlassLoupe]), and the [currentEffect] of the build.
 *
 * Tags start with [tagPrefix]: `<prefix>-group-<kind>` for the kind segments, `<prefix>-<kind>-<id>`
 * for the entries and `<prefix>-search` for the search field.
 */
@Composable
internal fun EffectBrowserPopup(
    controller: DocumentTimelineController,
    nodeKind: NodeKind?,
    initialKind: BuildEffectEdits.Kind,
    currentEffect: String?,
    tagPrefix: String,
    rootTag: String,
    horizontalAlignment: Alignment.Horizontal,
    onPick: (BuildEffectEdits.Kind, BuildEffectDeclaration) -> Unit,
    onDismiss: () -> Unit,
    previewBy: DeliveryBy = DeliveryBy.Whole,
    stagePreview: ((EffectCatalogEntry) -> StagePreview?)? = null,
    footer: (@Composable () -> Unit)? = null,
    isGlassLoupe: (BuildEffectEdits.Kind) -> Boolean = { true },
    unavailableReason: (BuildEffectEdits.Kind, BuildEffectDeclaration) -> String? = { _, _ -> null },
) {
    var kind by remember { mutableStateOf(initialKind) }
    PreviewBrowserPopup(
        controller = controller,
        rootTag = rootTag,
        tagPrefix = tagPrefix,
        horizontalAlignment = horizontalAlignment,
        groupsFor = { query ->
            val current = currentEffect.takeIf { kind == initialKind }
            EffectCatalog.groups(controller.effects, kind, nodeKind, query, isGlassLoupe(kind), current).map { group ->
                PreviewBrowserGroup(
                    key = group.category.key,
                    label = group.category.label,
                    tag = "$tagPrefix-category-${group.category.key}",
                    items = group.entries.map { entry ->
                        PreviewBrowserItem(
                            value = entry,
                            key = "${entry.kind}-${entry.declaration.id}",
                            name = entry.name,
                            caption = entry.caption,
                            tag = "$tagPrefix-${entry.kind.name.lowercase()}-${entry.declaration.id}",
                            isCurrent = entry.kind == initialKind && entry.declaration.id == currentEffect,
                            disabledReason = unavailableReason(entry.kind, entry.declaration),
                        )
                    },
                )
            }
        },
        emptyText = { query ->
            if (query.isBlank()) "No ${kind.name.lowercase()} effects for this element" else "No effects match “${query.trim()}”"
        },
        tile = { item, playing ->
            val request = remember(item.value, nodeKind, previewBy) { EffectCatalog.previewRequest(item.value, nodeKind, previewBy) }
            EffectPreviewTileContent(controller.effectPreviewRenderer, request, playing)
        },
        stagePreview = stagePreview,
        onPick = { entry -> onPick(entry.kind, entry.declaration) },
        onDismiss = onDismiss,
        searchPlaceholder = "Search effects",
        listKey = kind,
        header = {
            SegmentedControl(
                buttonStyle = rememberCompactSegmentedStyle(),
                buttons = BuildEffectEdits.Kind.entries.map { option ->
                    SegmentedControlButtonData(
                        selected = option == kind,
                        content = { _ ->
                            Text(
                                option.name,
                                style = studioLabelStyle(),
                                modifier = Modifier.testTag("$tagPrefix-group-${option.name.lowercase()}"),
                            )
                        },
                        onSelect = { kind = option },
                    )
                },
            )
        },
        footer = footer,
    )
}

/** A preview drawn by [renderer], or a plain placeholder when nothing can draw one. */
@Composable
private fun EffectPreviewTileContent(renderer: EffectPreviewRenderer?, request: EffectPreviewRequest, playing: Boolean) {
    if (renderer != null && request.subject != EffectPreviewSubject.None) {
        renderer.Preview(request, playing, Modifier.size(PREVIEW_WIDTH, PREVIEW_HEIGHT))
    } else {
        Text(
            if (request.subject == EffectPreviewSubject.None) "No preview" else "Aa",
            style = studioCaptionStyle(),
            color = JewelTheme.globalColors.text.info,
        )
    }
}
