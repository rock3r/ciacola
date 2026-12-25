package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import dev.bnorm.storyboard.easel.isEnterKey
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import dev.sebastiano.ciacola.ui.InspectorPickerButton
import dev.sebastiano.ciacola.ui.LocalInspectorEnabled
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.Text

/**
 * The transition type of the slide change [fromSlideId] → [toSlideId], as one picker. Clicking it,
 * Enter or Space opens a browser of every transition type with an animated preview between two
 * sample slides. The hovered or highlighted type plays on the real slides on stage, without
 * editing the document. Picking a different type is one undo step, and the stage then plays the
 * transition once.
 */
@Composable
internal fun TransitionTypePickerField(
    controller: DocumentTimelineController,
    fromSlideId: String,
    toSlideId: String,
    transition: TransitionSpec,
    modifier: Modifier = Modifier,
) {
    var open by remember(fromSlideId) { mutableStateOf(false) }
    // Edit ▸ Add Transition… opens this picker once it shows its transition.
    LaunchedEffect(controller.transitionPickerRequest, fromSlideId, toSlideId) {
        if (controller.consumeTransitionPickerRequest(fromSlideId, toSlideId)) open = true
    }
    val enabled = LocalInspectorEnabled.current
    val label = TimelineDisplayNames.transitionTypeName(transition.type)
    Box(modifier) {
        InspectorPickerButton(
            onClick = { open = !open },
            contentDescription = "Transition: $label. Opens the transition browser",
            modifier = Modifier
                .fillMaxWidth()
                // Enter or Space opens the browser on key-down; the key-up is eaten too, so the
                // button's own key handling does not close it again.
                .onPreviewKeyEvent { ev ->
                    val opens = enabled && (ev.key.isEnterKey() || ev.key == Key.Spacebar)
                    if (opens && ev.type == KeyEventType.KeyDown) open = true
                    opens
                }
                .testTag("ciacola-transition-type-dropdown"),
        ) {
            Text(label, style = studioLabelStyle(), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        }
        if (open) {
            PreviewBrowserPopup(
                controller = controller,
                rootTag = "ciacola-transition-browser",
                tagPrefix = "ciacola-transition-browser",
                horizontalAlignment = Alignment.End,
                groupsFor = { query -> TransitionCatalog.groups(query, transition.type) },
                emptyText = { query -> "No transitions match “${query.trim()}”" },
                tile = { item, playing ->
                    val renderer = controller.effectPreviewRenderer
                    if (renderer != null) {
                        val request = remember(item.value) { TransitionCatalog.previewRequest(item.value) }
                        renderer.TransitionPreview(request, playing, Modifier.size(PREVIEW_WIDTH, PREVIEW_HEIGHT))
                    } else {
                        Text("A → B", style = studioCaptionStyle(), color = JewelTheme.globalColors.text.info)
                    }
                },
                stagePreview = { type ->
                    val next = ZoomNavigationEdits.withType(controller.store.document, fromSlideId, transition, type)
                    StageTransitionPreview(fromSlideId, toSlideId, next, stageSweepMs(next))
                },
                onPick = { type ->
                    if (type != transition.type) controller.updateTransitionType(fromSlideId, type)
                    controller.playChosenTransition(fromSlideId, toSlideId)
                },
                onDismiss = { open = false },
                searchPlaceholder = "Search transitions",
            )
        }
    }
}

/** The transition browser's model: every [TransitionType], grouped, with a caption each. */
internal object TransitionCatalog {
    private data class Group(val key: String, val label: String, val types: List<TransitionType>)

    private val groups = listOf(
        Group("basic", "Basic", listOf(TransitionType.None, TransitionType.Dissolve, TransitionType.FadeThroughColor)),
        Group("smart", "Smart", listOf(TransitionType.MagicMove, TransitionType.Zoom)),
        Group(
            "move",
            "Move and reveal",
            listOf(TransitionType.Push, TransitionType.Slide, TransitionType.Reveal, TransitionType.Wipe, TransitionType.Iris, TransitionType.Split),
        ),
        Group("depth", "Depth", listOf(TransitionType.Scale, TransitionType.Flip, TransitionType.Cube)),
    )

    /** Every type, each in exactly one group; a type added later lands in "Other". */
    fun allGroups(): List<Pair<String, List<TransitionType>>> {
        val listed = groups.flatMap { it.types }.toSet()
        val other = TransitionType.entries.filter { it !in listed }
        return groups.map { it.label to it.types } + (if (other.isEmpty()) emptyList() else listOf("Other" to other))
    }

    fun caption(type: TransitionType): String = when (type) {
        TransitionType.None -> "Cut straight to the next slide"
        TransitionType.Dissolve -> "Cross-fade"
        TransitionType.MagicMove -> "Matching objects move between slides"
        TransitionType.Push -> "The next slide pushes this one out"
        TransitionType.Slide -> "The next slide slides in over this one"
        TransitionType.Reveal -> "This slide moves away to show the next"
        TransitionType.Wipe -> "An edge wipes across"
        TransitionType.Iris -> "A circle opens or closes"
        TransitionType.FadeThroughColor -> "Fades out to a colour, then in"
        TransitionType.Split -> "Opens from a centre seam"
        TransitionType.Scale -> "The next slide grows in"
        TransitionType.Flip -> "Turns over like a card"
        TransitionType.Cube -> "Turns like a cube"
        TransitionType.Zoom -> "Flies into a zoom thumbnail"
    }

    fun groups(query: String, current: TransitionType): List<PreviewBrowserGroup<TransitionType>> {
        val words = query.trim().lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
        fun matches(type: TransitionType): Boolean {
            val haystack = "${TimelineDisplayNames.transitionTypeName(type)} ${type.name} ${caption(type)}".lowercase()
            return words.all { it in haystack || it in haystack.replace(" ", "") }
        }
        return allGroups().mapNotNull { (label, types) ->
            val key = label.lowercase().replace(" ", "-")
            val items = types.filter(::matches).map { type ->
                PreviewBrowserItem(
                    value = type,
                    key = type.name,
                    name = TimelineDisplayNames.transitionTypeName(type),
                    caption = caption(type),
                    tag = "ciacola-transition-browser-${type.name.lowercase()}",
                    isCurrent = type == current,
                )
            }
            if (items.isEmpty()) null else PreviewBrowserGroup(key, label, "ciacola-transition-browser-category-$key", items)
        }
    }

    /**
     * The preview of [type] between the two sample slides, with the type's defaults. A zoom flies
     * through the sample's thumbnail of the second slide, so it names that thumbnail as `via`.
     */
    fun previewRequest(type: TransitionType): TransitionPreviewRequest =
        TransitionPreviewRequest(
            TransitionSpec(type = type, via = if (type == TransitionType.Zoom) TRANSITION_PREVIEW_ZOOM_VIA else null),
            sweepMs = if (type == TransitionType.None) 400 else 900,
            stillFraction = restFraction(type),
        )

    /**
     * Where a tile of [type] rests: a frame in the middle of the transition that shows how this
     * type differs from the others, with both sample slides partly visible and no letter cut.
     * A cut has no middle, so it rests on the second slide. Halfway through a fade through colour
     * is only the colour, so it rests where the first slide fades out.
     */
    fun restFraction(type: TransitionType): Float = when (type) {
        TransitionType.None -> 1f
        TransitionType.FadeThroughColor -> 0.3f
        TransitionType.MagicMove, TransitionType.Slide -> 0.4f
        TransitionType.Flip -> 0.6f
        TransitionType.Dissolve, TransitionType.Push, TransitionType.Reveal, TransitionType.Wipe, TransitionType.Iris,
        TransitionType.Split, TransitionType.Scale, TransitionType.Cube, TransitionType.Zoom -> 0.5f
    }
}

/** Previews of every transition type, keyed by its name. For tools and tests. */
fun allTransitionPreviewRequests(): Map<String, TransitionPreviewRequest> =
    TransitionType.entries.associate { it.name to TransitionCatalog.previewRequest(it) }
