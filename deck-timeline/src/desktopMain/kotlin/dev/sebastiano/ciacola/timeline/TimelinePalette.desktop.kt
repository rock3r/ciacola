package dev.sebastiano.ciacola.timeline

import androidx.compose.ui.graphics.Color
import dev.sebastiano.ciacola.document.SlotPhase
import dev.sebastiano.ciacola.theme.contrastRatio
import dev.sebastiano.ciacola.theme.relativeLuminance
import dev.sebastiano.ciacola.ui.studioSecondaryTextColor

/*
 * The timeline's data palette.
 *
 * These colours carry meaning. A bar's colour says what kind of animation it is (Magic Text, Warp
 * Code, a shared element, a loop). A lane's colour says which phase of a Magic Move it shows (exit,
 * move, enter). The playhead and the transition purple mark positions on the time axis. Jewel has
 * no tokens for these roles, so they stay a named palette here instead of being forced into
 * `JewelTheme` tokens. Each role has a dark and a light value. The two values are the same when the
 * colour is a mid-tone fill that reads on both panels.
 *
 * The timeline chrome around this data (panel, text, borders, focus, hover) still comes from
 * `JewelTheme` and from `dev.sebastiano.ciacola.ui.StudioColors`.
 *
 * This is the only file in `deck-timeline` that may write a `Color(0x…)` literal. The Jewel-first
 * check (`:deck-core:jewelFirstCheck`) enforces this.
 */

/** The playhead line and its cap on the ruler and the header band. */
internal val TimelinePlayheadColor = Color(0xFFFF6B57)

/** The fill of a manual stagger override: its badge, its dot and its fragment ticks. */
internal val TimelineManualOverrideColor = Color(0xFFF5A623)

/**
 * Text that marks a manual stagger override. The amber fill is too light for text on the light
 * panel (about 1.9:1), so the light theme uses a dark amber that reaches WCAG AA.
 */
internal fun timelineManualOverrideInk(isDark: Boolean): Color =
    if (isDark) TimelineManualOverrideColor else Color(0xFF8A5A00)

/** The fill of a track bar in the document timeline, by the kind of animation it shows. */
internal fun timelineTrackBarColor(category: TrackCategory): Color = when (category) {
    TrackCategory.MagicText -> Color(0xFF4FB3D9)
    TrackCategory.WarpCode -> Color(0xFFD59BF6)
    TrackCategory.SharedElement -> Color(0xFF66C285)
    TrackCategory.LoopSubComp -> TimelineManualOverrideColor
    else -> Color(0xFF7B93DB)
}

/**
 * The outline of a selected track bar. White disappears against the light panel, so the light
 * theme uses dark navy, the same as the loop timeline's selected bar ring.
 */
internal fun timelineSelectedBarOutline(isDark: Boolean): Color =
    if (isDark) Color.White else Color(0xFF1B3A7A)

/** The accent of a Magic Move phase lane: red for exit, blue for move, green for enter. */
internal fun phaseAccentColor(phase: SlotPhase): Color = when (phase) {
    SlotPhase.Exit -> Color(0xFFE06C75)
    SlotPhase.Move -> Color(0xFF4FB3D9)
    SlotPhase.Enter -> Color(0xFF66C285)
}

/**
 * The purple that marks slide transitions in the timeline. The header band paints its transition
 * chips with it, and the track guides paint their transition columns with a faint version of it.
 */
internal fun timelineTransitionAccent(isDark: Boolean): Color =
    if (isDark) Color(0xFFA77BFF) else Color(0xFF7A4CE0)

/** The outline of a selected transition chip in the header band. */
internal fun timelineSelectedTransitionOutline(isDark: Boolean): Color =
    if (isDark) Color.White else Color(0xFF2B145C)

/** The palette of the loop sub-composition canvas, built for a dark or a light theme. */
data class TimelineCanvasPalette(
    val bg: Color,
    val headerBg: Color,
    val gridLine: Color,
    val beatLine: Color,
    val injectedBeatLine: Color,
    val boundaryLine: Color,
    val playhead: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val selectedBorder: Color,
    val selectedBarOuterRing: Color,
    val selectedBarInnerRing: Color,
    val sharedBar: Color,
    val magicTextBar: Color,
    val warpBar: Color,
    val staggerBar: Color,
    val buildBar: Color,
    val lineDrawBar: Color,
    val loopBar: Color,
    val slideColors: List<Color>,
) {
    fun colorForCategory(category: TrackCategory): Color = when (category) {
        TrackCategory.SharedElement -> sharedBar
        TrackCategory.MagicText -> magicTextBar
        TrackCategory.WarpCode -> warpBar
        TrackCategory.StaggerGroup, TrackCategory.StaggerItem -> staggerBar
        TrackCategory.Build -> buildBar
        TrackCategory.LineDraw -> lineDrawBar
        TrackCategory.LoopSubComp -> loopBar
    }
}

fun buildStudioCanvasPaletteForTheme(
    isDark: Boolean,
    panelBg: Color = if (isDark) Color(0xFF2B2D30) else Color(0xFFF7F8FA),
    borderNormal: Color = if (isDark) Color(0xFF393B40) else Color(0xFFD3D5DB),
    textPrimary: Color = if (isDark) Color(0xFFDFE1E5) else Color(0xFF1E1F22),
    focusedOutline: Color = if (isDark) Color(0xFF3574F0) else Color(0xFF2563EB),
    injectedBeatLine: Color = Color(0xFFE0A82E),
    boundaryLine: Color = Color(0xFF2FA896),
    playhead: Color = Color(0xFFE5534B),
): TimelineCanvasPalette = TimelineCanvasPalette(
    bg = panelBg,
    headerBg = if (isDark) Color(0xFF1A1E27) else Color(0xFFEBEEF4),
    gridLine = borderNormal.copy(alpha = 0.45f),
    beatLine = if (isDark) Color(0xFF94A0B8) else Color(0xFF5A6578),
    injectedBeatLine = injectedBeatLine,
    boundaryLine = boundaryLine,
    playhead = playhead,
    textPrimary = textPrimary,
    textSecondary = studioSecondaryTextColor(isDark),
    selectedBorder = focusedOutline,
    selectedBarOuterRing = if (isDark) Color.White else Color(0xFF1B3A7A),
    selectedBarInnerRing = if (isDark) Color(0xFF141820) else Color.White,
    sharedBar = if (isDark) Color(0xFF6D44B8) else Color(0xFF5B21B6),
    magicTextBar = if (isDark) Color(0xFF2356C2) else Color(0xFF1D4ED8),
    warpBar = if (isDark) Color(0xFF45C4BA) else Color(0xFF52C7BE),
    staggerBar = if (isDark) Color(0xFF1F7A4C) else Color(0xFF6BD19A),
    buildBar = if (isDark) Color(0xFFEB8A44) else Color(0xFFF59E56),
    lineDrawBar = if (isDark) Color(0xFFE5B546) else Color(0xFFF4C552),
    loopBar = if (isDark) Color(0xFF1B746B) else Color(0xFF68C9BF),
    slideColors = if (isDark) {
        listOf(
            Color(0xFF334466),
            Color(0xFF4A3861),
            Color(0xFF2B5450),
            Color(0xFF5A3F37),
            Color(0xFF3B4F3B),
        )
    } else {
        listOf(
            Color(0xFFD4E1F5),
            Color(0xFFE4D8F2),
            Color(0xFFCDE9E5),
            Color(0xFFF2DDD4),
            Color(0xFFD8EAD9),
        )
    },
)

fun wcagRelativeLuminance(color: Color): Float = relativeLuminance(color)

fun wcagContrastRatio(fg: Color, bg: Color): Float = contrastRatio(fg, bg)

fun compositeColorOver(fg: Color, bg: Color): Color {
    val a = fg.alpha.coerceIn(0f, 1f)
    return Color(
        red = fg.red * a + bg.red * (1f - a),
        green = fg.green * a + bg.green * (1f - a),
        blue = fg.blue * a + bg.blue * (1f - a),
        alpha = 1f,
    )
}

fun barLabelInkForFill(compositedBarFill: Color): Color {
    val darkInk = Color(0xFF101318)
    val lightInk = Color.White
    return if (wcagContrastRatio(darkInk, compositedBarFill) >= wcagContrastRatio(lightInk, compositedBarFill)) {
        darkInk
    } else {
        lightInk
    }
}
