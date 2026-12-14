package dev.sebastiano.ciacola.theme

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.text.selection.LocalTextSelectionColors
import androidx.compose.foundation.text.selection.TextSelectionColors
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ProvidedValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.bnorm.storyboard.easel.EaselColors
import dev.bnorm.storyboard.easel.LocalEaselColors
import dev.bnorm.storyboard.text.ProvideTextStyle
import dev.bnorm.storyboard.text.highlight.CodeStyle
import dev.sebastiano.ciacola.inspector.LocalEffectiveBackgroundColor
import dev.sebastiano.ciacola.syntax.SyntaxTokenKind
import dev.sebastiano.ciacola.syntax.theme.SyntaxColorScheme
import dev.sebastiano.ciacola.syntax.theme.SyntaxColorSchemes
import dev.sebastiano.ciacola.syntax.theme.SyntaxTokenStyle
import kotlin.math.pow
import ciacola.deck.generated.resources.Inter_Black
import ciacola.deck.generated.resources.Inter_Bold
import ciacola.deck.generated.resources.Inter_ExtraBold
import ciacola.deck.generated.resources.Inter_Light
import ciacola.deck.generated.resources.Inter_Medium
import ciacola.deck.generated.resources.Inter_Regular
import ciacola.deck.generated.resources.Inter_SemiBold
import ciacola.deck.generated.resources.JetBrainsMono_Bold
import ciacola.deck.generated.resources.JetBrainsMono_BoldItalic
import ciacola.deck.generated.resources.JetBrainsMono_Italic
import ciacola.deck.generated.resources.JetBrainsMono_Medium
import ciacola.deck.generated.resources.JetBrainsMono_MediumItalic
import ciacola.deck.generated.resources.JetBrainsMono_Regular
import ciacola.deck.generated.resources.JetBrainsMono_SemiBold
import ciacola.deck.generated.resources.JetBrainsMono_SemiBoldItalic
import ciacola.deck.generated.resources.Res
import org.jetbrains.compose.resources.Font

enum class DeckThemePreset {
    StageDark,
    KeynoteLight,
}

@Immutable
data class DeckCodePalette(
    val background: Color,
    val foreground: Color,
    val keyword: Color,
    val string: Color,
    val comment: Color,
    val number: Color,
    val type: Color,
    val functionDeclaration: Color,
    val functionCall: Color,
    val property: Color,
    val annotation: Color,
    val punctuation: Color,
    val invalid: Color,
    val constant: Color = keyword,
    val attribute: Color = annotation,
    val tag: Color = keyword,
    val operator: Color = punctuation,
    val preprocessor: Color = annotation,
    val scheme: SyntaxColorScheme? = null,
) {
    fun toCodeStyle(): CodeStyle = CodeStyle.build(SpanStyle(color = foreground)) {
        fun styleFor(kind: SyntaxTokenKind, paletteColor: Color): SpanStyle {
            val base = scheme?.styleFor(kind) ?: return SpanStyle(color = paletteColor)
            return base.toSpanStyle(paletteColor)
        }

        val fnDeclSpan = scheme?.effectiveFunctionDeclarationStyle()
            ?.toSpanStyle(this@DeckCodePalette.functionDeclaration)
            ?: SpanStyle(color = this@DeckCodePalette.functionDeclaration)

        keyword = simple + styleFor(SyntaxTokenKind.Keyword, this@DeckCodePalette.keyword)
        string = simple + styleFor(SyntaxTokenKind.String, this@DeckCodePalette.string)
        comment = simple + styleFor(SyntaxTokenKind.Comment, this@DeckCodePalette.comment)
        number = simple + styleFor(SyntaxTokenKind.Number, this@DeckCodePalette.number)
        typeParameters = simple + styleFor(SyntaxTokenKind.Type, this@DeckCodePalette.type)
        functionDeclaration = simple + fnDeclSpan
        staticFunctionCall = simple + styleFor(SyntaxTokenKind.Function, this@DeckCodePalette.functionCall)
        extensionFunctionCall = simple + styleFor(SyntaxTokenKind.Function, this@DeckCodePalette.functionCall)
        property = simple + styleFor(SyntaxTokenKind.Property, this@DeckCodePalette.property)
        staticProperty = simple + styleFor(SyntaxTokenKind.Property, this@DeckCodePalette.property)
        annotation = simple + styleFor(SyntaxTokenKind.Annotation, this@DeckCodePalette.annotation)
        punctuation = simple + styleFor(SyntaxTokenKind.Punctuation, this@DeckCodePalette.punctuation)
        namedArgument = simple + styleFor(SyntaxTokenKind.Property, this@DeckCodePalette.property)
        label = simple + styleFor(SyntaxTokenKind.Annotation, this@DeckCodePalette.annotation)
        constant = simple + styleFor(SyntaxTokenKind.Constant, this@DeckCodePalette.constant)
        attribute = simple + styleFor(SyntaxTokenKind.Attribute, this@DeckCodePalette.attribute)
        tag = simple + styleFor(SyntaxTokenKind.Tag, this@DeckCodePalette.tag)
        operator = simple + styleFor(SyntaxTokenKind.Operator, this@DeckCodePalette.operator)
        preprocessor = simple + styleFor(SyntaxTokenKind.Preprocessor, this@DeckCodePalette.preprocessor)
        invalid = simple + styleFor(SyntaxTokenKind.Invalid, this@DeckCodePalette.invalid)
    }

    fun styleForWarpScope(scope: String): SpanStyle {
        fun style(kind: SyntaxTokenKind, color: Color): SpanStyle {
            val base = scheme?.styleFor(kind) ?: return SpanStyle(color = color)
            return base.toSpanStyle(color)
        }
        return when {
            scope.contains("meta.annotation.preprocessor") || scope.contains("preprocessor") ->
                style(SyntaxTokenKind.Preprocessor, preprocessor)
            scope.contains("annotation") -> style(SyntaxTokenKind.Annotation, annotation)
            scope.contains("entity.other.attribute-name") || scope.contains("attribute") ->
                style(SyntaxTokenKind.Attribute, attribute)
            scope.contains("entity.name.tag") -> style(SyntaxTokenKind.Tag, tag)
            scope.contains("storage.type") -> style(SyntaxTokenKind.Type, type)
            scope.contains("keyword") || scope.contains("storage") -> style(SyntaxTokenKind.Keyword, keyword)
            scope.contains("string") -> style(SyntaxTokenKind.String, string)
            scope.contains("comment") -> style(SyntaxTokenKind.Comment, comment)
            scope.contains("constant.numeric") || scope.contains("constants.numeric") ->
                style(SyntaxTokenKind.Number, number)
            scope.contains("constant.language") || scope.contains("constant") ->
                style(SyntaxTokenKind.Constant, constant)
            scope.contains("function.declaration") -> {
                val fnDeclStyle = scheme?.effectiveFunctionDeclarationStyle()
                fnDeclStyle?.toSpanStyle(functionDeclaration) ?: SpanStyle(color = functionDeclaration)
            }
            scope.contains("function") -> style(SyntaxTokenKind.Function, functionCall)
            scope.contains("entity.name.type") || scope.contains("class") ->
                style(SyntaxTokenKind.Type, type)
            scope.contains("property") || scope.contains("variable.other.property") ->
                style(SyntaxTokenKind.Property, property)
            scope.contains("punctuation.operator") -> style(SyntaxTokenKind.Operator, operator)
            scope.contains("punctuation") -> style(SyntaxTokenKind.Punctuation, punctuation)
            scope.contains("invalid") -> style(SyntaxTokenKind.Invalid, invalid)
            else -> SpanStyle(color = foreground)
        }
    }

    fun colorForWarpScope(scope: String): Color = styleForWarpScope(scope).color

    companion object {
        /** Builds a [DeckCodePalette] from a [SyntaxColorScheme], preserving colors and font styles. */
        fun fromScheme(scheme: SyntaxColorScheme): DeckCodePalette = DeckCodePalette(
            background = Color(scheme.background.argb),
            foreground = Color(scheme.foreground.argb),
            keyword = Color(scheme.foregroundFor(SyntaxTokenKind.Keyword).argb),
            string = Color(scheme.foregroundFor(SyntaxTokenKind.String).argb),
            comment = Color(scheme.foregroundFor(SyntaxTokenKind.Comment).argb),
            number = Color(scheme.foregroundFor(SyntaxTokenKind.Number).argb),
            type = Color(scheme.foregroundFor(SyntaxTokenKind.Type).argb),
            functionDeclaration = Color(
                (scheme.effectiveFunctionDeclarationStyle().foreground ?: scheme.foregroundFor(SyntaxTokenKind.Function)).argb,
            ),
            functionCall = Color(scheme.foregroundFor(SyntaxTokenKind.Function).argb),
            property = Color(scheme.foregroundFor(SyntaxTokenKind.Property).argb),
            annotation = Color(scheme.foregroundFor(SyntaxTokenKind.Annotation).argb),
            punctuation = Color(scheme.foregroundFor(SyntaxTokenKind.Punctuation).argb),
            invalid = Color(scheme.foregroundFor(SyntaxTokenKind.Invalid).argb),
            constant = Color(scheme.foregroundFor(SyntaxTokenKind.Constant).argb),
            attribute = Color(scheme.foregroundFor(SyntaxTokenKind.Attribute).argb),
            tag = Color(scheme.foregroundFor(SyntaxTokenKind.Tag).argb),
            operator = Color(scheme.foregroundFor(SyntaxTokenKind.Operator).argb),
            preprocessor = Color(scheme.foregroundFor(SyntaxTokenKind.Preprocessor).argb),
            scheme = scheme,
        )
    }
}

private fun SyntaxTokenStyle.toSpanStyle(overrideColor: Color): SpanStyle {
    val decoration = when {
        underline && strikethrough -> TextDecoration.combine(listOf(TextDecoration.Underline, TextDecoration.LineThrough))
        underline -> TextDecoration.Underline
        strikethrough -> TextDecoration.LineThrough
        else -> null
    }
    return SpanStyle(
        color = overrideColor,
        background = background?.let { Color(it.argb) } ?: Color.Unspecified,
        fontWeight = if (bold) FontWeight.Bold else null,
        fontStyle = if (italic) FontStyle.Italic else null,
        textDecoration = decoration,
    )
}

@Immutable
data class DeckColors(
    val background: Color,
    val surface: Color,
    val elevatedSurface: Color,
    val foreground: Color,
    val muted: Color,
    val subtle: Color,
    val accent: Color,
    val secondary: Color,
    val positive: Color,
    val warning: Color,
    val danger: Color,
    val border: Color,
    val chipBackground: Color,
    val spotlightDimAlpha: Float,
    val code: DeckCodePalette,
    /** Text/icons placed on [accent] fills (e.g. the Shared Card label). */
    val onAccent: Color = background,
    /** Stage overlay colour for the motion-path (arc) preview drawn by the timeline studio. */
    val motionPathPreview: Color = Color(0xFFD59BF6),
)

@Immutable
data class DeckTypography(
    val displayFontFamily: FontFamily,
    val bodyFontFamily: FontFamily,
    val monoFontFamily: FontFamily,
    val hero: TextStyle,
    val title: TextStyle,
    val heading: TextStyle,
    val subheading: TextStyle,
    val body: TextStyle,
    val bodyEmphasis: TextStyle,
    val callout: TextStyle,
    val eyebrow: TextStyle,
    val code: TextStyle,
    val codeEmphasis: TextStyle,
    val stamp: TextStyle,
    val cardTitle: TextStyle = TextStyle(
        fontFamily = displayFontFamily,
        fontSize = 22.sp,
        lineHeight = 28.sp,
        fontWeight = FontWeight.SemiBold,
    ),
    val cardBody: TextStyle = TextStyle(
        fontFamily = bodyFontFamily,
        fontSize = 18.sp,
        lineHeight = 24.sp,
        fontWeight = FontWeight.Normal,
    ),
    val codeCompact: TextStyle = TextStyle(
        fontFamily = monoFontFamily,
        fontSize = 18.sp,
        lineHeight = 26.sp,
        fontWeight = FontWeight.Normal,
    ),
    val caption: TextStyle = TextStyle(
        fontFamily = bodyFontFamily,
        fontSize = 15.sp,
        lineHeight = 20.sp,
        fontWeight = FontWeight.Normal,
    ),
) {
    /**
     * The style of typography role [name] as documents name it (case-insensitive, with the
     * `headline`/`subtitle` and `label` aliases); `body` for `null` or unknown names.
     */
    fun roleStyle(name: String?): TextStyle = when (name?.lowercase()) {
        "hero" -> hero
        "title" -> title
        "heading", "headline", "subtitle" -> heading
        "subheading" -> subheading
        "bodyemphasis" -> bodyEmphasis
        "callout" -> callout
        "eyebrow" -> eyebrow
        "code" -> code
        "codeemphasis" -> codeEmphasis
        "codecompact" -> codeCompact
        "stamp" -> stamp
        "cardtitle" -> cardTitle
        "cardbody" -> cardBody
        "caption", "label" -> caption
        else -> body
    }
}

@Immutable
data class CodeCardStyle(
    val cornerRadius: Dp = 20.dp,
    val padding: Dp = 36.dp,
    val borderWidth: Dp = 1.dp,
)

@Immutable
data class CalloutBoxStyle(
    val cornerRadius: Dp = 12.dp,
    val strokeWidth: Dp = 3.dp,
    val dashOn: Dp = 10.dp,
    val dashOff: Dp = 7.dp,
    val inset: Dp = 8.dp,
)

@Immutable
data class LeaderArrowStyle(
    val strokeWidth: Dp = 3.dp,
    val headLength: Dp = 14.dp,
    val headAngleDegrees: Float = 28f,
    val gap: Dp = 8.dp,
)

@Immutable
data class StrikeoutStyle(
    val strokeWidth: Dp = 4.dp,
    val horizontalOverhang: Dp = 6.dp,
    val verticalTiltFraction: Float = -0.06f,
)

@Immutable
data class StampStyle(
    val cornerRadius: Dp = 12.dp,
    val horizontalPadding: Dp = 24.dp,
    val verticalPadding: Dp = 10.dp,
    val borderWidth: Dp = 3.dp,
)

@Immutable
data class DetourBadgeStyle(
    val diamondSize: Dp = 84.dp,
    val cornerRadius: Dp = 14.dp,
    val strokeWidth: Dp = 3.dp,
)

@Immutable
data class LoupeStyle(
    val diameter: Dp = 260.dp,
    val ringWidth: Dp = 3.dp,
    val defaultZoom: Float = 3.2f,
    val connectorDashOn: Dp = 4.dp,
    val connectorDashOff: Dp = 5.dp,
    /** Glass mode: width / height of a `roundedRect` lens when the deck does not set one. */
    val glassAspectRatio: Float = 1.6f,
    /** Glass mode: corner radius of a `roundedRect` lens when the deck does not set one. */
    val glassCornerRadius: Dp = 28.dp,
    /** Glass mode: zoom ceiling when the deck does not set `maxZoom`. */
    val glassMaxZoom: Float = 8f,
    /** Glass mode: resting glass thickness (0 = flat, invisible glass). */
    val glassThickness: Float = 1f,
    /** Glass mode: index of refraction for edge bending and the Fresnel rim. */
    val glassIor: Float = 1.5f,
    /** Glass mode: red/blue split at the rim, in pixels. */
    val glassDispersion: Float = 2.5f,
    /** Glass mode: contact shadow strength (0 hides it). */
    val glassShadowStrength: Float = 1f,
    /** Glass mode: colour of the Fresnel rim highlight; its alpha scales the highlight. */
    val glassRimColor: Color = Color.White.copy(alpha = 0.9f),
)

@Immutable
data class DeckStyles(
    val slidePadding: Dp = 64.dp,
    val codeCard: CodeCardStyle = CodeCardStyle(),
    val calloutBox: CalloutBoxStyle = CalloutBoxStyle(),
    val leaderArrow: LeaderArrowStyle = LeaderArrowStyle(),
    val strikeout: StrikeoutStyle = StrikeoutStyle(),
    val stamp: StampStyle = StampStyle(),
    val detourBadge: DetourBadgeStyle = DetourBadgeStyle(),
    val loupe: LoupeStyle = LoupeStyle(),
)

@Immutable
data class DeckMotion(
    val standardEasing: Easing = CubicBezierEasing(0.2f, 0.0f, 0.0f, 1.0f),
    val fadeMoveDurationMs: Int = 350,
    val fadeMoveDistance: Dp = 24.dp,
    val dissolveDurationMs: Int = 300,
    val fromDarknessDurationMs: Int = 380,
    val fromDarknessInitialScale: Float = 0.88f,
    val lineDrawDurationMs: Int = 340,
    val staggerStepMs: Int = 55,
    val spotlightDurationMs: Int = 260,
    val loupeDurationMs: Int = 380,
    val sharedBoundsDurationMs: Int = 550,
    val warpTokenDurationMs: Int = 280,
    val popDampingRatio: Float = 0.65f,
    val popStiffness: Float = 520f,
    val popInitialScale: Float = 0.72f,
    val popOvershootScale: Float = 1.06f,
) {
    fun <T> fadeMoveSpec(): FiniteAnimationSpec<T> = tween(fadeMoveDurationMs, easing = standardEasing)
    fun <T> lineDrawSpec(): FiniteAnimationSpec<T> = tween(lineDrawDurationMs, easing = standardEasing)
    fun <T> popSpringSpec(): SpringSpec<T> = spring(dampingRatio = popDampingRatio, stiffness = popStiffness)
}

@Immutable
data class DeckTheme(
    val name: String,
    val isLight: Boolean,
    val colors: DeckColors,
    val typography: DeckTypography,
    val styles: DeckStyles = DeckStyles(),
    val motion: DeckMotion = DeckMotion(),
) {
    /** Colours for the Storyboard Easel chrome (overview, overlays, popups) in this theme. */
    fun toEaselColors(): EaselColors = EaselColors(
        primary = colors.accent,
        onPrimary = colors.onAccent,
        background = colors.background,
        onBackground = colors.foreground,
        surface = colors.surface,
        onSurface = colors.foreground,
        error = colors.danger,
        isLight = isLight,
    )

    /**
     * The default style of slide text that sets no style of its own: the body style, with the body
     * font family when the body style has none.
     */
    fun defaultContentTextStyle(): TextStyle =
        if (typography.body.fontFamily != null) typography.body else typography.body.copy(fontFamily = typography.bodyFontFamily)

    /** Text selection colours derived from the accent colour. */
    fun toTextSelectionColors(): TextSelectionColors =
        TextSelectionColors(handleColor = colors.accent, backgroundColor = colors.accent.copy(alpha = 0.4f))
}

object DeckThemes {
    private val defaultTypography: DeckTypography by lazy { buildTypography() }

    /** The weight typography role [style] has by default, before any theme override. */
    fun defaultRoleWeight(style: String?): Int? = defaultTypography.roleStyle(style).fontWeight?.weight

    private val DarkCodeCardPalette: DeckCodePalette
        get() = DeckCodePalette.fromScheme(SyntaxColorSchemes.IntelliJIslandsDark)

    private val KeynoteCodeCardPalette: DeckCodePalette
        get() = DeckCodePalette.fromScheme(SyntaxColorSchemes.IntelliJLight)

    val StageDarkColors = DeckColors(
        background = Color(0xFF0B0D12),
        surface = Color(0xFF171B24),
        elevatedSurface = Color(0xFF202634),
        foreground = Color(0xFFF4F1EA),
        muted = Color(0xFFA9B0C0),
        subtle = Color(0xFF6E7687),
        accent = Color(0xFFFF6B5E),
        secondary = Color(0xFF71D7C5),
        positive = Color(0xFF66D19E),
        warning = Color(0xFFFFC857),
        danger = Color(0xFFFF6B6B),
        border = Color(0xFF2B3345),
        chipBackground = Color(0xFF232A3A),
        // Dimmed comparison text keeps >= 3:1 (large text) against the stage.
        spotlightDimAlpha = 0.4f,
        code = DarkCodeCardPalette,
        onAccent = Color(0xFF0B0D12),
        motionPathPreview = Color(0xFFD59BF6),
    )

    val KeynoteLightColors = DeckColors(
        background = Color(0xFFEBEBEB),
        surface = Color(0xFFF8F8F8),
        elevatedSurface = Color(0xFFFFFFFF),
        foreground = Color(0xFF242124),
        muted = Color(0xFF6B666B),
        subtle = Color(0xFF9A949A),
        // Slightly deeper terracotta than #D15322: white on accent reaches 4.9:1 (was 4.2:1) and the
        // stamp's accent-on-14%-tint text 3.4:1 (was 3.0:1).
        accent = Color(0xFFC24A1C),
        secondary = Color(0xFF1BA890),
        positive = Color(0xFF267D4D),
        warning = Color(0xFFD99B16),
        danger = Color(0xFFC93838),
        border = Color(0xFFD2CED2),
        chipBackground = Color(0xFFDEDADE),
        // Dimmed comparison text keeps >= 3:1 (large text) instead of washing out to ~1.4:1.
        spotlightDimAlpha = 0.55f,
        code = KeynoteCodeCardPalette,
        onAccent = Color.White,
        // A deep violet instead of pastel #D59BF6 (1.8:1), legible on the light stage (5.9:1).
        motionPathPreview = Color(0xFF7B2FBE),
    )

    fun buildTypography(
        displayFont: FontFamily = FontFamily.Default,
        bodyFont: FontFamily = displayFont,
        monoFont: FontFamily = FontFamily.Monospace,
    ): DeckTypography = DeckTypography(
        displayFontFamily = displayFont,
        bodyFontFamily = bodyFont,
        monoFontFamily = monoFont,
        hero = TextStyle(
            fontFamily = displayFont,
            fontSize = 90.sp,
            lineHeight = 96.sp,
            fontWeight = FontWeight.ExtraBold,
            letterSpacing = (-2).sp,
        ),
        title = TextStyle(
            fontFamily = displayFont,
            fontSize = 72.sp,
            lineHeight = 78.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = (-1).sp,
        ),
        heading = TextStyle(
            fontFamily = displayFont,
            fontSize = 46.sp,
            lineHeight = 54.sp,
            fontWeight = FontWeight.SemiBold,
        ),
        subheading = TextStyle(
            fontFamily = displayFont,
            fontSize = 36.sp,
            lineHeight = 44.sp,
            fontWeight = FontWeight.Medium,
        ),
        body = TextStyle(
            fontFamily = bodyFont,
            fontSize = 30.sp,
            lineHeight = 40.sp,
            fontWeight = FontWeight.Normal,
        ),
        bodyEmphasis = TextStyle(
            fontFamily = bodyFont,
            fontSize = 30.sp,
            lineHeight = 40.sp,
            fontWeight = FontWeight.SemiBold,
        ),
        callout = TextStyle(
            fontFamily = bodyFont,
            fontSize = 25.sp,
            lineHeight = 33.sp,
            fontWeight = FontWeight.Medium,
        ),
        eyebrow = TextStyle(
            fontFamily = displayFont,
            fontSize = 16.sp,
            lineHeight = 22.sp,
            letterSpacing = 3.sp,
            fontWeight = FontWeight.Bold,
        ),
        code = TextStyle(
            fontFamily = monoFont,
            fontSize = 27.sp,
            lineHeight = 36.sp,
            fontWeight = FontWeight.Normal,
        ),
        codeEmphasis = TextStyle(
            fontFamily = monoFont,
            fontSize = 27.sp,
            lineHeight = 36.sp,
            fontWeight = FontWeight.Bold,
        ),
        stamp = TextStyle(
            fontFamily = displayFont,
            fontSize = 52.sp,
            lineHeight = 58.sp,
            fontWeight = FontWeight.ExtraBold,
            letterSpacing = 1.sp,
        ),
        cardTitle = TextStyle(
            fontFamily = displayFont,
            fontSize = 22.sp,
            lineHeight = 28.sp,
            fontWeight = FontWeight.SemiBold,
        ),
        cardBody = TextStyle(
            fontFamily = bodyFont,
            fontSize = 18.sp,
            lineHeight = 24.sp,
            fontWeight = FontWeight.Normal,
        ),
        codeCompact = TextStyle(
            fontFamily = monoFont,
            fontSize = 18.sp,
            lineHeight = 26.sp,
            fontWeight = FontWeight.Normal,
        ),
        caption = TextStyle(
            fontFamily = bodyFont,
            fontSize = 15.sp,
            lineHeight = 20.sp,
            fontWeight = FontWeight.Normal,
        ),
    )

    fun stageDark(
        displayFont: FontFamily = FontFamily.Default,
        bodyFont: FontFamily = displayFont,
        monoFont: FontFamily = FontFamily.Monospace,
    ): DeckTheme = DeckTheme(
        name = "Stage Dark",
        isLight = false,
        colors = StageDarkColors,
        typography = buildTypography(displayFont, bodyFont, monoFont),
    )

    fun keynoteLight(
        displayFont: FontFamily = FontFamily.Default,
        bodyFont: FontFamily = displayFont,
        monoFont: FontFamily = FontFamily.Monospace,
    ): DeckTheme = DeckTheme(
        name = "Keynote Light",
        isLight = true,
        colors = KeynoteLightColors,
        typography = buildTypography(displayFont, bodyFont, monoFont),
    )

    fun forPreset(
        preset: DeckThemePreset,
        displayFont: FontFamily = FontFamily.Default,
        bodyFont: FontFamily = displayFont,
        monoFont: FontFamily = FontFamily.Monospace,
    ): DeckTheme = when (preset) {
        DeckThemePreset.StageDark -> stageDark(displayFont, bodyFont, monoFont)
        DeckThemePreset.KeynoteLight -> keynoteLight(displayFont, bodyFont, monoFont)
    }

    @Composable
    fun rememberBundledDeckTheme(
        preset: DeckThemePreset = DeckThemePreset.StageDark,
    ): DeckTheme {
        val interLight = Font(Res.font.Inter_Light, FontWeight.Light, FontStyle.Normal)
        val interRegular = Font(Res.font.Inter_Regular, FontWeight.Normal, FontStyle.Normal)
        val interMedium = Font(Res.font.Inter_Medium, FontWeight.Medium, FontStyle.Normal)
        val interSemiBold = Font(Res.font.Inter_SemiBold, FontWeight.SemiBold, FontStyle.Normal)
        val interBold = Font(Res.font.Inter_Bold, FontWeight.Bold, FontStyle.Normal)
        val interExtraBold = Font(Res.font.Inter_ExtraBold, FontWeight.ExtraBold, FontStyle.Normal)
        val interBlack = Font(Res.font.Inter_Black, FontWeight.Black, FontStyle.Normal)

        val monoRegular = Font(Res.font.JetBrainsMono_Regular, FontWeight.Normal, FontStyle.Normal)
        val monoItalic = Font(Res.font.JetBrainsMono_Italic, FontWeight.Normal, FontStyle.Italic)
        val monoMedium = Font(Res.font.JetBrainsMono_Medium, FontWeight.Medium, FontStyle.Normal)
        val monoMediumItalic = Font(Res.font.JetBrainsMono_MediumItalic, FontWeight.Medium, FontStyle.Italic)
        val monoSemiBold = Font(Res.font.JetBrainsMono_SemiBold, FontWeight.SemiBold, FontStyle.Normal)
        val monoSemiBoldItalic = Font(Res.font.JetBrainsMono_SemiBoldItalic, FontWeight.SemiBold, FontStyle.Italic)
        val monoBold = Font(Res.font.JetBrainsMono_Bold, FontWeight.Bold, FontStyle.Normal)
        val monoBoldItalic = Font(Res.font.JetBrainsMono_BoldItalic, FontWeight.Bold, FontStyle.Italic)

        val sansFamily = remember(
            interLight,
            interRegular,
            interMedium,
            interSemiBold,
            interBold,
            interExtraBold,
            interBlack,
        ) {
            FontFamily(
                interLight,
                interRegular,
                interMedium,
                interSemiBold,
                interBold,
                interExtraBold,
                interBlack,
            )
        }

        val monoFamily = remember(
            monoRegular,
            monoItalic,
            monoMedium,
            monoMediumItalic,
            monoSemiBold,
            monoSemiBoldItalic,
            monoBold,
            monoBoldItalic,
        ) {
            FontFamily(
                monoRegular,
                monoItalic,
                monoMedium,
                monoMediumItalic,
                monoSemiBold,
                monoSemiBoldItalic,
                monoBold,
                monoBoldItalic,
            )
        }

        return remember(preset, sansFamily, monoFamily) {
            when (preset) {
                DeckThemePreset.StageDark -> stageDark(
                    displayFont = sansFamily,
                    bodyFont = sansFamily,
                    monoFont = monoFamily,
                )
                DeckThemePreset.KeynoteLight -> keynoteLight(
                    displayFont = sansFamily,
                    bodyFont = sansFamily,
                    monoFont = monoFamily,
                )
            }
        }
    }
}

val LocalDeckTheme = staticCompositionLocalOf<DeckTheme> {
    DeckThemes.stageDark()
}

@Composable
fun DeckThemeProvider(
    theme: DeckTheme,
    content: @Composable () -> Unit,
) {
    CompositionLocalProvider(
        LocalDeckTheme provides theme,
        LocalEffectiveBackgroundColor provides theme.colors.background,
    ) {
        DeckHostTheme(theme, content)
    }
}

/**
 * Provides the defaults that [theme] gives to the stage and to the Storyboard chrome: the default
 * text style for slide text, the Easel chrome colours, and the text selection colours.
 *
 * It does not change [LocalDeckTheme]; use [DeckThemeProvider] for that.
 */
@Composable
fun DeckHostTheme(
    theme: DeckTheme,
    content: @Composable () -> Unit,
) {
    val selectionColors = remember(theme) { theme.toTextSelectionColors() }
    DeckEaselTheme(theme) {
        CompositionLocalProvider(
            LocalTextSelectionColors provides selectionColors,
            LocalSelectionColorsFromStudioChrome provides false,
        ) {
            content()
        }
    }
}

/**
 * Provides the defaults that [theme] gives to the Storyboard Easel: its colours (the stage
 * pasteboard, the overview and the Easel's own chrome) and the default text style for slide text.
 * Jewel reads neither of them, so a Studio host can wrap its Jewel chrome in this.
 *
 * It does not provide the text selection colours. Text fields use those, so they belong to the deck
 * surfaces only: see [DeckHostTheme] and [DeckSurfaceSelectionColors].
 */
@Composable
fun DeckEaselTheme(
    theme: DeckTheme,
    content: @Composable () -> Unit,
) {
    val easelColors = remember(theme) { theme.toEaselColors() }
    val textStyle = remember(theme) { theme.defaultContentTextStyle() }
    CompositionLocalProvider(LocalEaselColors provides easelColors) {
        ProvideTextStyle(textStyle, content)
    }
}

/**
 * True where the text selection colours come from the Studio chrome (Jewel) and not from a deck.
 * The Studio's Jewel theme sets it, and [DeckHostTheme] clears it.
 */
val LocalSelectionColorsFromStudioChrome = staticCompositionLocalOf { false }

/**
 * Gives a deck surface (a slide stage, a thumbnail, a presenter preview) the text selection colours
 * of [theme] when it sits directly in Studio chrome, whose selection colours come from Jewel.
 *
 * Inside [DeckHostTheme] it changes nothing: that host already chose the stage's colours.
 */
@Composable
fun DeckSurfaceSelectionColors(
    theme: DeckTheme,
    content: @Composable () -> Unit,
) {
    CompositionLocalProvider(*deckSurfaceSelectionValues(theme), content = content)
}

/** The values [DeckSurfaceSelectionColors] provides, for a host that already has a provider. */
@Composable
fun deckSurfaceSelectionValues(theme: DeckTheme): Array<ProvidedValue<*>> {
    val deckColors = remember(theme) { theme.toTextSelectionColors() }
    // The same two values in both cases, so a change of host never remounts the stage.
    val selectionColors = if (LocalSelectionColorsFromStudioChrome.current) deckColors else LocalTextSelectionColors.current
    return arrayOf(
        LocalTextSelectionColors provides selectionColors,
        LocalSelectionColorsFromStudioChrome provides false,
    )
}

/**
 * Computes WCAG 2.1 relative luminance for an sRGB [Color] in `[0f, 1f]`.
 */
fun relativeLuminance(color: Color): Float {
    fun linearize(channel: Float): Float {
        val c = channel.coerceIn(0f, 1f)
        return if (c <= 0.03928f) c / 12.92f else ((c + 0.055f) / 1.055f).pow(2.4f)
    }
    return 0.2126f * linearize(color.red) +
        0.7152f * linearize(color.green) +
        0.0722f * linearize(color.blue)
}

/**
 * Computes the WCAG 2.1 contrast ratio (`1f..21f`) between [foreground] and [background].
 */
fun contrastRatio(foreground: Color, background: Color): Float {
    val l1 = relativeLuminance(foreground)
    val l2 = relativeLuminance(background)
    val lighter = maxOf(l1, l2)
    val darker = minOf(l1, l2)
    return (lighter + 0.05f) / (darker + 0.05f)
}
