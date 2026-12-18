package dev.sebastiano.ciacola.ui.shortcut

import androidx.compose.runtime.compositionLocalOf
import org.jetbrains.jewel.foundation.shortcut.JewelAction

/**
 * Whether a Studio command can run now. The default lets every command run.
 *
 * Studio provides it around its menu bar. A side window (Presenter, Timeline, Review, Theme or
 * Linter) puts its own menu items into that menu bar, so each item asks this rule with the command
 * it belongs to and is disabled when the rule says no. The side window does not need to know why a
 * command is off: for Studio, the reason is a deck that cannot show a slide.
 */
val LocalStudioCommandAvailability = compositionLocalOf<(JewelAction) -> Boolean> { { true } }
