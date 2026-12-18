package dev.sebastiano.ciacola.timeline

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import dev.sebastiano.ciacola.document.TransitionType
import dev.sebastiano.ciacola.ui.RovingFocusState

/**
 * One keyboard stop inside the header band's single Tab stop: a build step tick, a transition join,
 * or the `+` at the end of the active slide. Items are in the order they sit on the band, so `Left`
 * and `Right` move through them from left to right.
 */
@Immutable
internal sealed interface HeaderFocusItem {
    val key: String
    val startMs: Int
    val endMs: Int

    /** What a screen reader says for the item, the same as the pointer's tooltip and name. */
    val label: String

    @Immutable
    data class Beat(val entry: HeaderBandEntry.Beat, val slideTitle: String) : HeaderFocusItem {
        override val key: String get() = entry.key
        override val startMs: Int get() = entry.info.startMs
        override val endMs: Int get() = entry.info.startMs + entry.info.segmentMs
        override val label: String get() = "${entry.label} of $slideTitle"
    }

    @Immutable
    data class Transition(val entry: HeaderBandEntry.Transition) : HeaderFocusItem {
        override val key: String get() = entry.key
        override val startMs: Int get() = entry.info.startMs
        override val endMs: Int get() = entry.info.startMs + entry.info.segmentMs
        override val label: String get() = headerTransitionLabel(entry)
    }

    @Immutable
    data class AddToSlide(val slide: HeaderBandEntry.Slide) : HeaderFocusItem {
        override val key: String get() = "add:${slide.slideId}"
        override val startMs: Int get() = slide.startMs
        override val endMs: Int get() = slide.endMs
        override val label: String get() = addToSlideLabel(slide.title)
    }
}

/** [this] item with the times of the same entry in [entries]. */
internal fun HeaderFocusItem.current(entries: HeaderBandEntries): HeaderFocusItem = when (this) {
    is HeaderFocusItem.Beat -> copy(entry = entries.current(entry))
    is HeaderFocusItem.Transition -> copy(entry = entries.current(entry))
    is HeaderFocusItem.AddToSlide -> copy(slide = entries.current(slide))
}

/** Whether [this] join holds a transition that plays, rather than an empty seam that offers to add one. */
internal fun HeaderBandEntry.Transition.hasActiveTransition(): Boolean = info.hasActiveTransition()

/** Whether [this] seam holds a transition that plays; an empty seam offers to add one. */
internal fun DocumentTransitionHeaderInfo.hasActiveTransition(): Boolean =
    transitionSpec.type != TransitionType.None && segmentMs > 0

/** The tooltip and accessible name of a transition join. */
internal fun headerTransitionLabel(t: HeaderBandEntry.Transition): String = if (t.hasActiveTransition()) {
    "Edit transition · ${TimelineDisplayNames.transitionTypeName(t.info.transitionSpec.type)} (${t.info.segmentMs}ms)"
} else {
    "Add transition (Slide ${t.info.fromSceneIndex + 1} → ${t.info.toSceneIndex + 1})"
}

/** The tooltip and accessible name of the `+` at the end of a slide. */
internal fun addToSlideLabel(slideTitle: String): String = "Add Build Step or Animation to $slideTitle"

/**
 * The header band's keyboard stops in band order: each slide's build step ticks, then the `+` when
 * [addSlideSceneIndex] is that slide, then the transition that leaves it. [entries] come from
 * [buildHeaderBandEntries], which already orders them that way.
 */
internal fun headerFocusItems(entries: List<HeaderBandEntry>, addSlideSceneIndex: Int?): List<HeaderFocusItem> {
    val slides = entries.filterIsInstance<HeaderBandEntry.Slide>()
    fun titleOf(sceneIndex: Int) = slides.firstOrNull { it.sceneIndex == sceneIndex }?.title ?: "Slide ${sceneIndex + 1}"
    val out = ArrayList<HeaderFocusItem>(entries.size)
    var pendingAdd = slides.firstOrNull { it.sceneIndex == addSlideSceneIndex }
    for (entry in entries) {
        when (entry) {
            is HeaderBandEntry.Slide -> Unit
            is HeaderBandEntry.Beat -> out += HeaderFocusItem.Beat(entry, titleOf(entry.sceneIndex))
            is HeaderBandEntry.Transition -> {
                if (pendingAdd != null && pendingAdd.sceneIndex == entry.sceneIndex) {
                    out += HeaderFocusItem.AddToSlide(pendingAdd)
                    pendingAdd = null
                }
                out += HeaderFocusItem.Transition(entry)
            }
        }
    }
    // The last slide has no outgoing transition: its `+` closes the band.
    if (pendingAdd != null) out += HeaderFocusItem.AddToSlide(pendingAdd)
    return out
}

/** A click on a build step tick, or `Enter` / `Space` on it: seek there, select it and show it. */
internal fun DocumentTimelineController.activateHeaderBeat(info: DocumentBeatHeaderInfo, surface: TimelineSurface) {
    viewport.markSurfaceActive(surface)
    seekToMs(info.startMs, allowCrossSlide = true)
    selectBeatHeader(info.slideId, info.beatIndex)
    onPointerSelection?.invoke()
    viewport.revealHeaderRange(info.startMs, info.startMs + info.segmentMs, surface)
}

/**
 * A click on a transition join, or `Enter` / `Space` on it: seek there, select it and show it. An empty
 * seam also opens its Type picker ([requestAddTransition]).
 */
internal fun DocumentTimelineController.activateHeaderTransition(info: DocumentTransitionHeaderInfo, surface: TimelineSurface) {
    viewport.markSurfaceActive(surface)
    // An empty seam is an Add Transition button: it also opens the Type picker, as Edit ▸ Add
    // Transition… does (#512). A seam that holds a transition only selects it.
    val addsTransition = !info.hasActiveTransition() && !store.isReadOnly && requestAddTransition(info.fromSlideId)
    if (!addsTransition) {
        // Keep 0 ms seams anchored to the outgoing slide so selecting a cut
        // transition never accidentally highlights the next slide.
        val seekMs = if (info.segmentMs > 0) info.startMs else (info.startMs - 1).coerceAtLeast(0)
        seekToMs(seekMs, allowCrossSlide = true)
        selectTransitionHeader(info.fromSlideId, info.toSlideId)
    }
    onPointerSelection?.invoke()
    viewport.revealHeaderRange(info.startMs, info.startMs + info.segmentMs, surface)
}

/** Scrolls the band so the highlighted item is on screen while the arrows move it. */
@Composable
internal fun RevealRovingHeaderItem(
    controller: DocumentTimelineController,
    roving: RovingFocusState,
    items: List<HeaderFocusItem>,
    surface: TimelineSurface,
    /** The highlighted index for [items]; see [RovingFocusState.reconciled]. */
    index: Int,
    /** The current plan's entries, for the item's times; [items] may come from a copy without times. */
    entries: () -> HeaderBandEntries,
) {
    val item = items.getOrNull(index)
    LaunchedEffect(item?.key, roving.hasFocus) {
        if (!roving.hasFocus || item == null) return@LaunchedEffect
        val shown = item.current(entries())
        controller.viewport.revealHeaderRange(shown.startMs, shown.endMs, surface)
    }
}

/** The item the band's Tab stop starts on: the selected header, else the active slide's first step. */
internal fun headerFocusStartIndex(
    items: List<HeaderFocusItem>,
    selection: DocumentTimelineSelection,
    activeScene: Int,
): Int {
    val selected = when (selection) {
        is DocumentTimelineSelection.BeatHeader -> items.indexOfFirst {
            it is HeaderFocusItem.Beat && it.entry.info.slideId == selection.slideId && it.entry.info.beatIndex == selection.beatIndex
        }
        is DocumentTimelineSelection.TransitionHeader -> items.indexOfFirst {
            it is HeaderFocusItem.Transition && it.entry.info.fromSlideId == selection.fromSlideId && it.entry.info.toSlideId == selection.toSlideId
        }
        else -> -1
    }
    if (selected >= 0) return selected
    val firstOfActive = items.indexOfFirst { it is HeaderFocusItem.Beat && it.entry.sceneIndex == activeScene }
    return if (firstOfActive >= 0) firstOfActive else 0
}
