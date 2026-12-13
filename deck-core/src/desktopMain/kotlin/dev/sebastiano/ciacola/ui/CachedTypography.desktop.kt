package dev.sebastiano.ciacola.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.TextUnit
import org.jetbrains.jewel.ui.Typography

/**
 * A [Typography] that asks [base] for each text style once and then returns the same value.
 *
 * Jewel's standalone typography builds a new text style each time a composable reads one for the
 * first time, and each build reads the Inter font file from the class path to measure its line
 * height. Studio panels read `JewelTheme.typography.regular` and `small` in hundreds of places, so
 * the first frame of a panel spent several milliseconds reading the same font file again (#514).
 *
 * The styles do not depend on the composition that reads them, so one value per style is enough.
 * [CiacolaJewelTheme] makes a new instance whenever the theme provides another base typography,
 * which drops every cached style. Reads happen on the UI thread only.
 */
@Stable
class CachedTypography(private val base: Typography) : Typography {
    private var label: TextStyle? = null
    private var labelSize: TextUnit = TextUnit.Unspecified
    private var h0: TextStyle? = null
    private var h1: TextStyle? = null
    private var h2: TextStyle? = null
    private var h3: TextStyle? = null
    private var h4: TextStyle? = null
    private var regularStyle: TextStyle? = null
    private var mediumStyle: TextStyle? = null
    private var smallStyle: TextStyle? = null
    private var editor: TextStyle? = null
    private var console: TextStyle? = null

    // Sized styles stay with the base: it remembers them per call site, keyed by the request.
    @Composable
    override fun rememberDefaultTextStyle(fontSize: TextUnit, fontWeight: FontWeight?, fontStyle: FontStyle?): TextStyle =
        base.rememberDefaultTextStyle(fontSize, fontWeight, fontStyle)

    @Composable
    override fun rememberEditorTextStyle(fontSize: TextUnit, fontWeight: FontWeight?, fontStyle: FontStyle?): TextStyle =
        base.rememberEditorTextStyle(fontSize, fontWeight, fontStyle)

    @Composable
    override fun rememberConsoleTextStyle(fontSize: TextUnit, fontWeight: FontWeight?, fontStyle: FontStyle?): TextStyle =
        base.rememberConsoleTextStyle(fontSize, fontWeight, fontStyle)

    override val labelTextStyle: TextStyle
        @Composable get() = label ?: base.labelTextStyle.also { label = it }

    override val labelTextSize: TextUnit
        @Composable get() = labelSize.takeIf { it != TextUnit.Unspecified } ?: base.labelTextSize.also { labelSize = it }

    override val h0TextStyle: TextStyle
        @Composable get() = h0 ?: base.h0TextStyle.also { h0 = it }

    override val h1TextStyle: TextStyle
        @Composable get() = h1 ?: base.h1TextStyle.also { h1 = it }

    override val h2TextStyle: TextStyle
        @Composable get() = h2 ?: base.h2TextStyle.also { h2 = it }

    override val h3TextStyle: TextStyle
        @Composable get() = h3 ?: base.h3TextStyle.also { h3 = it }

    override val h4TextStyle: TextStyle
        @Composable get() = h4 ?: base.h4TextStyle.also { h4 = it }

    override val regular: TextStyle
        @Composable get() = regularStyle ?: base.regular.also { regularStyle = it }

    override val medium: TextStyle
        @Composable get() = mediumStyle ?: base.medium.also { mediumStyle = it }

    override val small: TextStyle
        @Composable get() = smallStyle ?: base.small.also { smallStyle = it }

    override val editorTextStyle: TextStyle
        @Composable get() = editor ?: base.editorTextStyle.also { editor = it }

    override val consoleTextStyle: TextStyle
        @Composable get() = console ?: base.consoleTextStyle.also { console = it }
}

/** A [CachedTypography] over [base]; a new [base] (another theme) gives a new, empty cache. */
@Composable
fun rememberCachedTypography(base: Typography): Typography = remember(base) { CachedTypography(base) }
