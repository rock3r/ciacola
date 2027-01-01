package dev.sebastiano.ciacola.ui

import org.jetbrains.jewel.ui.theme.dropdownStyle
import org.jetbrains.jewel.ui.theme.comboBoxStyle
import org.jetbrains.jewel.ui.component.styling.LocalDefaultComboBoxStyle
import org.jetbrains.jewel.ui.component.styling.ComboBoxStyle
import org.jetbrains.jewel.ui.component.styling.ComboBoxMetrics
import org.jetbrains.jewel.ui.component.styling.ComboBoxColors
import androidx.compose.foundation.text.selection.LocalTextSelectionColors
import androidx.compose.foundation.text.selection.TextSelectionColors
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.FrameWindowScope
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.WindowState
import androidx.compose.ui.window.rememberWindowState
import dev.bnorm.storyboard.ContentDecorator
import dev.sebastiano.ciacola.review.ReviewCommentStatus
import dev.sebastiano.ciacola.theme.LocalSelectionColorsFromStudioChrome
import dev.sebastiano.ciacola.theme.contrastRatio
import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import org.jetbrains.jewel.foundation.JewelFlags
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.intui.standalone.styling.default
import org.jetbrains.jewel.intui.standalone.theme.IntUiTheme
import org.jetbrains.jewel.intui.standalone.theme.darkThemeDefinition
import org.jetbrains.jewel.intui.standalone.theme.default
import org.jetbrains.jewel.intui.standalone.theme.lightThemeDefinition
import org.jetbrains.jewel.intui.standalone.window.Window as JewelStandaloneWindow
import org.jetbrains.jewel.ui.ComponentStyling
import org.jetbrains.jewel.ui.icon.IconKey
import org.jetbrains.jewel.ui.LocalTypography
import org.jetbrains.jewel.ui.icons.AllIconsKeys
import org.jetbrains.jewel.ui.theme.colorPalette

/**
 * Opens a Compose Desktop window backed by Jewel's standalone [JewelStandaloneWindow], which
 * provides `LocalComponent` and `JDialogRenderer` (`LocalPopupRenderer`) per window. With
 * [JewelFlags.useCustomPopupRenderer], which `main()` sets once at startup, Jewel `PopupMenu`,
 * `Dropdown`, and `Tooltip` popups render in native `JDialog` surfaces instead of being clipped to
 * the parent window's Skiko canvas.
 *
 * Headless Compose UI tests (`runComposeUiTest` / `runDesktopComposeUiTest`) do not open a
 * [CiacolaJewelWindow], so `LocalPopupRenderer` remains Jewel's default in-canvas renderer there.
 */
@OptIn(ExperimentalJewelApi::class)
@Composable
fun CiacolaJewelWindow(
    onCloseRequest: () -> Unit,
    state: WindowState = rememberWindowState(),
    visible: Boolean = true,
    title: String = "Untitled",
    content: @Composable FrameWindowScope.() -> Unit,
) {
    remember { keepFullscreenOfOtherWindows() }
    JewelStandaloneWindow(
        onCloseRequest = onCloseRequest,
        state = state,
        visible = visible,
        title = title,
    ) {
        KeepOpeningWindowSize(window, state)
        KeepContentPlaceOnScreenChange(window)
        RepaintMenuBarAfterOpening { window.jMenuBar }
        HideWindowFrameInFullscreen(window, isFullscreen = state.placement == WindowPlacement.Fullscreen)
        CompositionLocalProvider(
            LocalInCiacolaJewelWindow provides true,
            // Read here, before any scene sets its own density: this is the window's real density,
            // and it follows the window when it moves to a screen with another scale.
            LocalHostWindowDensity provides LocalDensity.current,
        ) {
            // Each window provides its own motion values, so Reduce motion reaches every call site.
            // Tooltips in the window step aside while one of its menus or popovers is open.
            ProvideStudioMotion {
                ProvidePopupWindowBorders { ProvideTooltipsYieldToPopups({ mayOpenTooltipsIn(window) }) { content() } }
            }
        }
    }
}

/**
 * Applies standalone JetBrains Jewel Int UI theming for Ciacola's desktop chrome, popups,
 * and tool windows.
 *
 * @param isDark Whether to use the dark Int UI theme definition (matching StageDark vs KeynoteLight).
 * @param content Composable content styled with Jewel theme locals.
 */
@Composable
fun CiacolaJewelTheme(
    isDark: Boolean,
    content: @Composable () -> Unit,
) {
    val themeDefinition = remember(isDark) {
        if (isDark) JewelTheme.darkThemeDefinition() else JewelTheme.lightThemeDefinition()
    }
    IntUiTheme(
        theme = themeDefinition,
        styling = ComponentStyling.default(),
        swingCompatMode = false,
    ) {
        // Each text style is built once per theme instead of once per call site (#514).
        CompositionLocalProvider(LocalTypography provides rememberCachedTypography(LocalTypography.current)) {
            CompositionLocalProvider(
                LocalDefaultComboBoxStyle provides inspectorComboBoxStyle(),
                // Jewel sets no selection colours, so without this a text field selects with whatever
                // a host above provided, such as a deck's accent (#217). Deck surfaces inside set
                // their own again: see DeckSurfaceSelectionColors.
                LocalTextSelectionColors provides rememberJewelTextSelectionColors(),
                LocalSelectionColorsFromStudioChrome provides true,
                content = content,
            )
        }
    }
}

/**
 * The text selection colours of the Studio chrome, taken from the Jewel theme's focus colour: a
 * text field marks its selection in the same blue that outlines it.
 */
@Composable
fun rememberJewelTextSelectionColors(): TextSelectionColors {
    val focused = JewelTheme.globalColors.outlines.focused
    return remember(focused) {
        TextSelectionColors(handleColor = focused, backgroundColor = focused.copy(alpha = JEWEL_SELECTION_ALPHA))
    }
}

private const val JEWEL_SELECTION_ALPHA = 0.4f

/**
 * Jewel's combo box with the metrics and background the deprecated `Dropdown` had (#315): 24dp tall,
 * the dropdown's padding and arrow area, and its background when not editable, so the inspector's
 * pickers did not change when they moved to `MenuComboBox`. Everything else is Jewel's own.
 */
@Composable
private fun inspectorComboBoxStyle(): ComboBoxStyle {
    val combo = JewelTheme.comboBoxStyle
    val dropdown = JewelTheme.dropdownStyle
    val colors = combo.colors
    return ComboBoxStyle(
        colors = ComboBoxColors(
            background = colors.background,
            nonEditableBackground = dropdown.colors.background,
            backgroundDisabled = colors.backgroundDisabled,
            backgroundFocused = colors.backgroundFocused,
            backgroundPressed = colors.backgroundPressed,
            backgroundHovered = colors.backgroundHovered,
            content = colors.content,
            contentDisabled = colors.contentDisabled,
            contentFocused = colors.contentFocused,
            contentPressed = colors.contentPressed,
            contentHovered = colors.contentHovered,
            border = colors.border,
            borderDisabled = colors.borderDisabled,
            borderFocused = colors.borderFocused,
            borderPressed = colors.borderPressed,
            borderHovered = colors.borderHovered,
        ),
        metrics = ComboBoxMetrics(
            arrowAreaSize = dropdown.metrics.arrowMinSize,
            minSize = dropdown.metrics.minSize,
            cornerSize = combo.metrics.cornerSize,
            contentPadding = dropdown.metrics.contentPadding,
            popupContentPadding = combo.metrics.popupContentPadding,
            borderWidth = combo.metrics.borderWidth,
            maxPopupHeight = combo.metrics.maxPopupHeight,
            maxPopupRowCount = combo.metrics.maxPopupRowCount,
        ),
        icons = combo.icons,
    )
}

/**
 * Applies a Story-window [ContentDecorator] under [CiacolaJewelTheme], as the Studio root does.
 *
 * Ciacola's window decorators (Timeline, Review, Presenter) read Jewel's theme from their host
 * instead of re-applying it; this is how a host or a test that composes one outside the Studio root
 * gives it that theme.
 */
@Composable
fun ContentDecorator.decorateInTheme(isDark: Boolean, content: @Composable () -> Unit) {
    CiacolaJewelTheme(isDark = isDark) { decorate(content) }
}

@Immutable
data class ReviewStatusPalette(
    val queued: Color,
    val applying: Color,
    val applied: Color,
    val failed: Color,
    val inspectAccent: Color,
    val marqueeAccent: Color,
    val pinBadgeForeground: Color,
) {
    fun colorFor(status: ReviewCommentStatus): Color = when (status) {
        ReviewCommentStatus.Queued -> queued
        ReviewCommentStatus.Applying -> applying
        ReviewCommentStatus.Applied -> applied
        ReviewCommentStatus.Failed -> failed
    }
}

/**
 * Resolves light/dark-aware status colors from Jewel's semantic global colors and Int UI
 * color palette with safe fallbacks, keyed on [JewelTheme.instanceUuid].
 */
@Composable
fun rememberReviewStatusPalette(): ReviewStatusPalette {
    val globalColors = JewelTheme.globalColors
    val palette = JewelTheme.colorPalette
    val isDark = JewelTheme.isDark
    val instanceUuid = JewelTheme.instanceUuid

    return remember(instanceUuid, isDark) {
        val fallbackFocus = globalColors.outlines.focused
        val fallbackWarning = globalColors.outlines.warning
        val fallbackError = globalColors.outlines.error
        ReviewStatusPalette(
            queued = palette.yellowOrNull(if (isDark) 6 else 5) ?: fallbackWarning,
            applying = palette.blueOrNull(if (isDark) 7 else 5) ?: fallbackFocus,
            applied = palette.greenOrNull(if (isDark) 6 else 5) ?: fallbackFocus,
            failed = palette.redOrNull(if (isDark) 6 else 5) ?: fallbackError,
            inspectAccent = palette.tealOrNull(if (isDark) 6 else 5) ?: fallbackFocus,
            marqueeAccent = palette.orangeOrNull(if (isDark) 6 else 5) ?: fallbackWarning,
            pinBadgeForeground = if (isDark) Color(0xFF0E1117) else Color(0xFFFFFFFF),
        )
    }
}

fun ReviewCommentStatus.iconKey(): IconKey = when (this) {
    // Not a warning: waiting in the outbox for an agent to collect is the normal, expected state
    // of a comment, and a warning triangle on it teaches the author to ignore the whole row.
    ReviewCommentStatus.Queued -> AllIconsKeys.Actions.Upload
    ReviewCommentStatus.Applying -> AllIconsKeys.Actions.Refresh
    ReviewCommentStatus.Applied -> AllIconsKeys.General.GreenCheckmark
    ReviewCommentStatus.Failed -> AllIconsKeys.General.Error
}

/**
 * @param delivering `true` while a push of this comment is in flight. `Applying` is persisted both
 *   for the seconds a push takes and for however long the agent then holds the comment, and those
 *   are different answers to "what is happening right now?".
 * @param claimed `true` when an agent has taken this comment from the queue. The status stays
 *   `Queued` until that agent reports back, so without this the UI calls a comment somebody is
 *   working on "waiting for an agent".
 */
fun ReviewCommentStatus.labelText(delivering: Boolean = false, claimed: Boolean = false): String =
    when (this) {
        // "Queued" read as something the author still had to do; the comment is in fact already
        // waiting where an agent reads it, which is the whole point when nothing is pushing.
        // Once an agent has claimed it, saying it is waiting is simply false.
        ReviewCommentStatus.Queued -> if (claimed) "With an agent" else "Waiting for an agent"
        ReviewCommentStatus.Applying -> if (delivering) "Sending to the agent…" else "With the agent"
        ReviewCommentStatus.Applied -> "Applied"
        // Claimed and failed is not work in progress: an agent took the note and reported that it
        // could not do it. Calling that "with an agent" leaves the comment looking busy for ever,
        // when what it actually needs is the author's attention.
        ReviewCommentStatus.Failed -> if (claimed) "Needs attention" else "Delivery failed"
    }

/**
 * Resolves a focus ring color derived from Jewel's focused outline token that guarantees at least
 * 3:1 WCAG graphical contrast against [surface] in both dark and light themes.
 */
fun accessibleFocusRingColor(
    focused: Color,
    isDark: Boolean,
    surface: Color,
): Color {
    if (focused != Color.Unspecified && contrastRatio(focused, surface) >= 3.0f) {
        return focused
    }
    val fallback = if (isDark) Color(0xFF6BA8FF) else Color(0xFF1D4ED8)
    if (contrastRatio(fallback, surface) >= 3.0f) {
        return fallback
    }
    return if (isDark) Color.White else Color(0xFF0F2B6B)
}

@Composable
fun rememberAccessibleFocusRingColor(): Color {
    val globalColors = JewelTheme.globalColors
    val isDark = JewelTheme.isDark
    val surface = globalColors.panelBackground
    val focused = globalColors.outlines.focused
    return remember(JewelTheme.instanceUuid, isDark, surface, focused) {
        accessibleFocusRingColor(focused = focused, isDark = isDark, surface = surface)
    }
}

/**
 * Draws a crisp, non-layout-shifting focus ring when [focused] is true.
 */
fun Modifier.accessibleFocusRing(
    focused: Boolean,
    ringColor: Color,
    cornerRadius: Dp = 4.dp,
    strokeWidth: Dp = 2.dp,
): Modifier = if (!focused) {
    this
} else {
    drawWithContent {
        drawContent()
        drawAccessibleFocusRing(ringColor, cornerRadius, strokeWidth)
    }
}

/**
 * Tracks whether any authoring `TextField` or `TextArea` across Studio, Design System, Element
 * Inspector, Inline Stage Editor, or Curve Editor currently holds focus so global single-key and
 * Studio shortcuts (`B`, `W`, `Space`, `Arrows`, `Cmd+Z`) yield cleanly to text entry.
 *
 * A field keeps its focus while another window is active. A window whose keys must not wait for a
 * field in another window has a tracker of its own, which also counts its fields in [parent].
 */
@Stable
class AuthoringTextInputFocusTracker(private val parent: AuthoringTextInputFocusTracker? = null) {
    private var focusedCount by mutableIntStateOf(0)

    val hasFocusedTextInput: Boolean
        get() = focusedCount > 0

    fun onFocusAcquired() {
        focusedCount++
        parent?.onFocusAcquired()
    }

    fun onFocusReleased() {
        focusedCount = (focusedCount - 1).coerceAtLeast(0)
        parent?.onFocusReleased()
    }
}

val LocalAuthoringTextInputTracker = staticCompositionLocalOf<AuthoringTextInputFocusTracker?> { null }

/**
 * Registers this modifier's focus subtree as an authoring text input in [LocalAuthoringTextInputTracker],
 * automatically releasing on unmount if the field disappears while focused.
 */
fun Modifier.trackAuthoringTextInputFocus(): Modifier = this then AuthoringTextInputFocusElement
