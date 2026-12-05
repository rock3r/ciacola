package dev.sebastiano.ciacola.studio

import dev.bnorm.storyboard.easel.EaselMenuItems
import dev.bnorm.storyboard.easel.EaselWindow

/**
 * The sidecar windows whose menu items [StudioMenus] places in Studio's own menus. Each window keeps
 * its `Menu()` content; only where that content appears in the menu bar changes.
 */
class StudioMenuWindows(
    val deck: EaselWindow,
    val presenter: EaselWindow,
    val studio: StudioShellWindow,
    val timeline: EaselWindow,
    val review: EaselWindow,
    val theme: EaselWindow,
    val linter: EaselWindow,
) {
    /** The menu sections for [StudioMenus], with the Story window's items taken from [easel]. */
    fun sections(easel: EaselMenuItems): StudioMenuSections = StudioMenuSections(
        // Overview is View ▸ Overview, with its keymap accelerator; only Fullscreen and Scale come from Easel.
        stageWindowItems = { with(easel) { WindowItems(includeOverview = false) } },
        deckItems = { with(deck) { Menu() } },
        showItems = { with(presenter) { Menu() } },
        timelineItems = { with(timeline) { Menu() } },
        reviewItems = { with(review) { Menu() } },
        themeItems = { with(theme) { Menu() } },
        linterItems = { with(linter) { Menu() } },
        insightsSettingsItem = { with(studio) { InsightsSettingsItem() } },
        inspectorTabItems = { with(studio) { InspectorTabItems() } },
    )
}
