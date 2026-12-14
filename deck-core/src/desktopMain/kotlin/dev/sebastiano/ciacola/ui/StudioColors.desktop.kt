package dev.sebastiano.ciacola.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.theme.dividerStyle
import org.jetbrains.jewel.ui.theme.horizontalProgressBarStyle
import org.jetbrains.jewel.ui.theme.iconButtonStyle

/*
 * Studio's named semantic colours.
 *
 * Studio chrome reads colours from Jewel first: `JewelTheme.globalColors`, `JewelTheme.colorPalette`
 * and the component styles. This file holds the few roles that Jewel has no token for. Each one is
 * either derived from a Jewel token or is a contrast-checked pair with one value for the dark theme
 * and one for the light theme.
 *
 * This file and `CiacolaJewelTheme.desktop.kt` are the only Studio chrome files in `deck-core` that
 * may write a `Color(0x…)` literal. The Jewel-first check (`:deck-core:jewelFirstCheck`) enforces
 * this: add a role here instead of writing a hex literal in a composable.
 *
 * Fills and surfaces:
 * - Hover fill: Jewel's own hover background for icon buttons, so a custom clickable row or segment
 *   highlights like the toolbar buttons next to it.
 * - Track fill: Jewel's progress bar track, for thin progress bars that Studio draws itself.
 * - Inset fill: a faint version of the track fill, for lanes and header rows that sit inside a panel.
 * - Divider colour: Jewel's divider colour, for splitters that are wider than a `Divider` because
 *   they are also a drag target.
 *
 * Never paint a fill with `globalColors.borders.*`: that token is a 1dp stroke colour. In the dark
 * theme it is darker than the panel, so a hover fill made from it is almost invisible.
 */

/**
 * Secondary chrome text: captions, units, ruler ticks and readout labels. Both values reach WCAG AA
 * (at least 4.5:1) on the Studio panels. Jewel's `text.info` is lower contrast, so Studio does not
 * use it for text that people need to read.
 */
fun studioSecondaryTextColor(isDark: Boolean): Color =
    if (isDark) Color(0xFFB4BCC8) else Color(0xFF475061)

/** [studioSecondaryTextColor] for the current Jewel theme. */
@Composable
fun studioSecondaryTextColor(): Color = studioSecondaryTextColor(JewelTheme.isDark)

/** Error text that reaches WCAG AA on the Studio panels, for messages longer than one field. */
fun studioErrorTextColor(isDark: Boolean): Color =
    if (isDark) Color(0xFFF28B82) else Color(0xFFC62828)

/** Link-style text that reaches WCAG AA on the Studio panels. */
fun studioLinkTextColor(isDark: Boolean): Color =
    if (isDark) Color(0xFF7CB4FF) else Color(0xFF1D4ED8)

/**
 * The outline around a colour swatch. It must show on any swatch colour, so it is a translucent
 * white in the dark theme and a translucent black in the light theme.
 */
fun studioSwatchOutlineColor(isDark: Boolean): Color =
    if (isDark) Color(0x4DFFFFFF) else Color(0x3D000000)

/** The hover fill of a custom clickable: Jewel's icon button hover background. */
@Composable
fun studioHoverFill(): Color = JewelTheme.iconButtonStyle.colors.backgroundHovered

/** The track behind a thin progress bar that Studio draws itself: Jewel's progress bar track. */
@Composable
fun studioTrackFill(): Color = JewelTheme.horizontalProgressBarStyle.colors.track

/** A faint fill for a lane or header row inside a panel: half of [studioTrackFill]. */
@Composable
fun studioInsetFill(): Color = studioTrackFill().copy(alpha = 0.5f)

/** The colour of a splitter at rest: Jewel's divider colour. */
@Composable
fun studioDividerColor(): Color = JewelTheme.dividerStyle.color

/**
 * Status text and surfaces for Studio chrome, such as the Presenter readiness banner and the pace
 * readout. The colour of a status mark (a dot, a border) comes from `JewelTheme.colorPalette`; these
 * are the readable versions for text, and the tinted surfaces that sit behind that text.
 *
 * Every ink reaches WCAG AA (at least 4.5:1) on the panel, and on its own surface.
 */
@Immutable
data class StudioStatusInks(
    val success: Color,
    val info: Color,
    val warning: Color,
    val danger: Color,
    val warningSurface: Color,
    val dangerSurface: Color,
    val onDangerSurface: Color,
)

private val DarkStatusInks = StudioStatusInks(
    success = Color(0xFF8BE2B1),
    info = Color(0xFF91BCFF),
    warning = Color(0xFFFFD87A),
    danger = Color(0xFFFF9C9C),
    warningSurface = Color(0xFF3A2D12),
    dangerSurface = Color(0xFF3A2124),
    onDangerSurface = Color(0xFFFFB0B0),
)

private val LightStatusInks = StudioStatusInks(
    success = Color(0xFF145A32),
    info = Color(0xFF1A4B8C),
    warning = Color(0xFF6B4C00),
    danger = Color(0xFF8B1A1A),
    warningSurface = Color(0xFFFFF4D6),
    dangerSurface = Color(0xFFFDECEC),
    onDangerSurface = Color(0xFF8B1A1A),
)

/** The [StudioStatusInks] for a dark or a light theme. */
fun studioStatusInks(isDark: Boolean): StudioStatusInks = if (isDark) DarkStatusInks else LightStatusInks
