package dev.bnorm.storyboard.layout.template

// Ciacola addition: the templates read their text styles and accent colour from here instead of
// the Material theme. The defaults match the Material defaults (h1, h3, body1 and the light
// primary colour) that the templates used before.

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import dev.bnorm.storyboard.text.DefaultTextStyle

/** Text styles and accent colour that the layout templates use. */
@Immutable
class TemplateStyle(
    /** The style of [Title]. */
    val title: TextStyle = DefaultTitleStyle,
    /** The style of [Header]. */
    val header: TextStyle = DefaultHeaderStyle,
    /** The style of [Body]. */
    val body: TextStyle = DefaultBodyStyle,
    /** The accent colour, for example for dividers under a header. */
    val accent: Color = Color(0xFF6200EE),
) {
    companion object {
        val DefaultTitleStyle: TextStyle = DefaultTextStyle.copy(
            fontFamily = FontFamily.Default,
            fontWeight = FontWeight.Light,
            fontSize = 96.sp,
            lineHeight = 112.sp,
            letterSpacing = (-1.5).sp,
        )
        val DefaultHeaderStyle: TextStyle = DefaultTextStyle.copy(
            fontFamily = FontFamily.Default,
            fontWeight = FontWeight.Normal,
            fontSize = 48.sp,
            lineHeight = 56.sp,
            letterSpacing = 0.sp,
        )
        val DefaultBodyStyle: TextStyle = DefaultTextStyle.copy(
            fontFamily = FontFamily.Default,
            fontWeight = FontWeight.Normal,
            fontSize = 16.sp,
            lineHeight = 24.sp,
            letterSpacing = 0.5.sp,
        )
    }
}

/** The [TemplateStyle] that [Title], [Header] and [Body] use. */
val LocalTemplateStyle: ProvidableCompositionLocal<TemplateStyle> = staticCompositionLocalOf { TemplateStyle() }
