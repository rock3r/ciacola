package dev.bnorm.storyboard.example.shared

// A small foundation-only theme for the examples. The colours and text styles match the Material
// defaults that the examples used before, so the scenes look the same.

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.bnorm.storyboard.easel.EaselColors
import dev.bnorm.storyboard.easel.LocalEaselColors
import dev.bnorm.storyboard.layout.template.LocalTemplateStyle
import dev.bnorm.storyboard.layout.template.TemplateStyle
import dev.bnorm.storyboard.text.DefaultTextStyle
import dev.bnorm.storyboard.text.LocalContentColor
import dev.bnorm.storyboard.text.LocalTextStyle
import dev.bnorm.storyboard.text.ProvideTextStyle

/** Colours of the example storyboards. */
@Immutable
class ExampleColors(
    val primary: Color,
    val primaryVariant: Color,
    val secondary: Color,
    val background: Color,
    val surface: Color,
    val error: Color,
    val onPrimary: Color,
    val onBackground: Color,
    val onSurface: Color,
    val isLight: Boolean,
)

/** Light colours. The defaults are the Material light defaults. */
fun exampleLightColors(
    primary: Color = Color(0xFF6200EE),
    primaryVariant: Color = Color(0xFF3700B3),
    secondary: Color = Color(0xFF03DAC6),
    background: Color = Color.White,
    surface: Color = Color.White,
    error: Color = Color(0xFFB00020),
    onPrimary: Color = Color.White,
    onBackground: Color = Color.Black,
    onSurface: Color = Color.Black,
): ExampleColors = ExampleColors(
    primary, primaryVariant, secondary, background, surface, error, onPrimary, onBackground, onSurface, isLight = true,
)

/** Dark colours. The defaults are the Material dark defaults. */
fun exampleDarkColors(
    primary: Color = Color(0xFFBB86FC),
    primaryVariant: Color = Color(0xFF3700B3),
    secondary: Color = Color(0xFF03DAC6),
    background: Color = Color(0xFF121212),
    surface: Color = Color(0xFF121212),
    error: Color = Color(0xFFCF6679),
    onPrimary: Color = Color.Black,
    onBackground: Color = Color.White,
    onSurface: Color = Color.White,
): ExampleColors = ExampleColors(
    primary, primaryVariant, secondary, background, surface, error, onPrimary, onBackground, onSurface, isLight = false,
)

/** Text styles of the example storyboards. The values are the Material default typography. */
object ExampleTypography {
    private fun style(weight: FontWeight, size: Int, lineHeight: Int, letterSpacing: Double) = DefaultTextStyle.copy(
        fontFamily = FontFamily.Default,
        fontWeight = weight,
        fontSize = size.sp,
        lineHeight = lineHeight.sp,
        letterSpacing = letterSpacing.sp,
    )

    val h1: TextStyle = style(FontWeight.Light, 96, 112, -1.5)
    val h2: TextStyle = style(FontWeight.Light, 60, 72, -0.5)
    val h3: TextStyle = style(FontWeight.Normal, 48, 56, 0.0)
    val h4: TextStyle = style(FontWeight.Normal, 34, 36, 0.25)
    val h5: TextStyle = style(FontWeight.Normal, 24, 24, 0.0)
    val h6: TextStyle = style(FontWeight.Medium, 20, 24, 0.15)
    val body1: TextStyle = style(FontWeight.Normal, 16, 24, 0.5)
    val button: TextStyle = style(FontWeight.Medium, 14, 16, 1.25)
    val caption: TextStyle = style(FontWeight.Normal, 12, 16, 0.4)
}

private val LocalExampleColors = staticCompositionLocalOf { exampleLightColors() }

/** Access to the current example theme values. */
object ExampleTheme {
    val colors: ExampleColors
        @Composable @ReadOnlyComposable get() = LocalExampleColors.current

    val typography: ExampleTypography get() = ExampleTypography
}

/**
 * Provides [colors] to the example content, the layout templates and the Easel chrome, and
 * makes [ExampleTypography.body1] the default text style.
 */
@Composable
fun ExampleTheme(colors: ExampleColors, content: @Composable () -> Unit) {
    val templateStyle = remember(colors) { TemplateStyle(accent = colors.primary) }
    val easelColors = remember(colors) {
        EaselColors(
            primary = colors.primary,
            onPrimary = colors.onPrimary,
            background = colors.background,
            onBackground = colors.onBackground,
            surface = colors.surface,
            onSurface = colors.onSurface,
            error = colors.error,
            isLight = colors.isLight,
        )
    }
    CompositionLocalProvider(
        LocalExampleColors provides colors,
        LocalTemplateStyle provides templateStyle,
        LocalEaselColors provides easelColors,
    ) {
        ProvideTextStyle(ExampleTypography.body1, content)
    }
}

/** A background container that sets the content colour, like a Material surface. */
@Composable
fun ExampleSurface(
    modifier: Modifier = Modifier,
    shape: Shape = RectangleShape,
    color: Color = ExampleTheme.colors.surface,
    contentColor: Color = ExampleTheme.colors.onSurface,
    border: BorderStroke? = null,
    elevation: Dp = 0.dp,
    content: @Composable () -> Unit,
) {
    CompositionLocalProvider(LocalContentColor provides contentColor) {
        Box(
            modifier = modifier
                .then(if (elevation > 0.dp) Modifier.shadow(elevation, shape, clip = false) else Modifier)
                .then(if (border != null) Modifier.border(border, shape) else Modifier)
                .background(color, shape)
                .clip(shape),
            propagateMinConstraints = true,
        ) {
            content()
        }
    }
}

/** A horizontal line across the available width. */
@Composable
fun ExampleDivider(
    modifier: Modifier = Modifier,
    color: Color = ExampleTheme.colors.onSurface.copy(alpha = 0.12f),
    thickness: Dp = 1.dp,
) {
    Box(modifier.fillMaxWidth().height(thickness).background(color))
}

/** A filled button in the primary colour, with a hover highlight. */
@Composable
fun ExampleButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable RowScope.() -> Unit,
) {
    val colors = ExampleTheme.colors
    val interactionSource = remember { MutableInteractionSource() }
    val hovered by interactionSource.collectIsHoveredAsState()
    val shape = RoundedCornerShape(4.dp)
    CompositionLocalProvider(LocalContentColor provides colors.onPrimary) {
        ProvideTextStyle(ExampleTypography.button) {
            Row(
                modifier = modifier
                    .defaultMinSize(minWidth = 64.dp, minHeight = 36.dp)
                    .clip(shape)
                    .background(colors.primary, shape)
                    .background(colors.onPrimary.copy(alpha = if (hovered) 0.08f else 0f), shape)
                    .hoverable(interactionSource)
                    .clickable(interactionSource = interactionSource, indication = null, role = Role.Button, onClick = onClick)
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
                content = content,
            )
        }
    }
}

/** A filled single-line text field with an optional label above the text. */
@Composable
fun ExampleTextField(
    state: TextFieldState,
    modifier: Modifier = Modifier,
    label: (@Composable () -> Unit)? = null,
) {
    val colors = ExampleTheme.colors
    val textStyle = LocalTextStyle.current.merge(TextStyle(color = colors.onSurface))
    val shape = RoundedCornerShape(topStart = 4.dp, topEnd = 4.dp)
    Column(
        modifier
            .defaultMinSize(minWidth = 280.dp, minHeight = 56.dp)
            .clip(shape)
            .background(colors.onSurface.copy(alpha = 0.12f), shape),
    ) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
            if (label != null) {
                CompositionLocalProvider(LocalContentColor provides colors.onSurface.copy(alpha = 0.6f)) {
                    ProvideTextStyle(ExampleTypography.caption) { label() }
                }
            }
            BasicTextField(
                state = state,
                textStyle = textStyle,
                cursorBrush = SolidColor(colors.primary),
                lineLimits = TextFieldLineLimits.SingleLine,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(colors.onSurface.copy(alpha = 0.42f)))
    }
}
