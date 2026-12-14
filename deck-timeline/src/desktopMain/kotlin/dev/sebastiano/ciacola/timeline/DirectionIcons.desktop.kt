package dev.sebastiano.ciacola.timeline

import org.jetbrains.jewel.ui.icon.IconKey
import org.jetbrains.jewel.ui.icon.PathIconKey
import org.jetbrains.jewel.ui.icons.AllIconsKeys

/**
 * Icons for an effect's direction in the Animate pane's Direction row (#201). The four straight
 * directions are stock IntelliJ arrows. Jewel has no diagonal arrows, so the four diagonals are the
 * same arrow turned by 45°: 16×16 SVGs in `resources/icons/timeline`, each with a `_dark` file that
 * Jewel picks in a dark theme. Other directions (`in`, `clockwise`, …) have no icon and keep their name.
 */
internal fun directionIcon(direction: String): IconKey? = when (direction) {
    "left" -> AllIconsKeys.Chooser.Left
    "up" -> AllIconsKeys.Chooser.Top
    "right" -> AllIconsKeys.Chooser.Right
    "down" -> AllIconsKeys.Chooser.Bottom
    "upLeft" -> DirectionIcons.UpLeft
    "upRight" -> DirectionIcons.UpRight
    "downLeft" -> DirectionIcons.DownLeft
    "downRight" -> DirectionIcons.DownRight
    else -> null
}

private object DirectionIcons {
    val UpLeft: IconKey = key("arrowUpLeft")
    val UpRight: IconKey = key("arrowUpRight")
    val DownLeft: IconKey = key("arrowDownLeft")
    val DownRight: IconKey = key("arrowDownRight")

    private fun key(name: String): IconKey = PathIconKey("icons/timeline/$name.svg", DirectionIcons::class.java)
}
