package dev.sebastiano.ciacola.inspector.sync

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import dev.sebastiano.ciacola.theme.contrastRatio
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.styling.BannerColors
import org.jetbrains.jewel.ui.component.styling.InlineBannerStyle
import org.jetbrains.jewel.ui.theme.colorPalette
import org.jetbrains.jewel.ui.theme.inlineBannerStyle

private const val MIN_WCAG_AA_TEXT_CONTRAST = 4.5f

/**
 * Theme-adaptive color and banner style tokens for document sync banners, recovery picker,
 * close-guard dialog, and load-state gate screens across `StageDark` (`isDark = true`) and
 * `KeynoteLight` (`isDark = false`).
 */
@Immutable
internal data class SyncBannerPalette(
    val warningBannerStyle: InlineBannerStyle,
    val severeWarningBannerStyle: InlineBannerStyle,
    val errorBannerStyle: InlineBannerStyle,
    val informationBannerStyle: InlineBannerStyle,
    val successBannerStyle: InlineBannerStyle,
    val windowBackground: Color,
    val dialogSurface: Color,
    val dialogBorder: Color,
    val closeGuardBorder: Color,
    val overlayScrim: Color,
    val cardSurface: Color,
    val cardBorder: Color,
    val errorContainerSurface: Color,
    val errorContainerBorder: Color,
    val textNormal: Color,
    val textSecondary: Color,
    val textInfoAccent: Color,
) {
    /** All app-chosen surfaces that render [textNormal] and [textSecondary]. */
    fun textBearingSurfaces(): List<Color> = listOf(
        windowBackground,
        dialogSurface,
        cardSurface,
        warningBannerStyle.colors.background,
        severeWarningBannerStyle.colors.background,
        errorBannerStyle.colors.background,
        informationBannerStyle.colors.background,
        successBannerStyle.colors.background,
        errorContainerSurface,
    )
}

/**
 * Resolves light/dark-aware tokens from [JewelTheme.globalColors], [JewelTheme.colorPalette], and
 * [JewelTheme.inlineBannerStyle], keyed on `(JewelTheme.instanceUuid, JewelTheme.isDark)`.
 */
@Composable
internal fun rememberSyncBannerPalette(): SyncBannerPalette {
    val instanceUuid = JewelTheme.instanceUuid
    val isDark = JewelTheme.isDark
    val globalColors = JewelTheme.globalColors
    val colorPalette = JewelTheme.colorPalette
    val inlineStyles = JewelTheme.inlineBannerStyle

    return remember(instanceUuid, isDark, globalColors, colorPalette, inlineStyles) {
        val panelBg = globalColors.panelBackground
        val warningStyle = inlineStyles.warning
        val errorStyle = inlineStyles.error
        val infoStyle = inlineStyles.information
        val successStyle = inlineStyles.success

        // Differentiate overwritten-conflict / cleanup-failed severe warnings with a warm orange
        // tint composited over panelBackground so contrast with globalColors.text.normal stays high.
        val orangeAccent = colorPalette.orangeOrNull(if (isDark) 5 else 4)
            ?: globalColors.outlines.warning
        val severeWarningBg = orangeAccent.copy(alpha = if (isDark) 0.16f else 0.12f)
            .compositeOver(panelBg)
        val severeWarningBorder = colorPalette.orangeOrNull(if (isDark) 4 else 5)
            ?: warningStyle.colors.border
        val severeWarningStyle = InlineBannerStyle(
            colors = BannerColors(
                background = severeWarningBg,
                border = severeWarningBorder,
            ),
            metrics = warningStyle.metrics,
        )

        val textNormal = globalColors.text.normal
        val surfaces = listOf(
            panelBg,
            warningStyle.colors.background,
            severeWarningBg,
            errorStyle.colors.background,
            infoStyle.colors.background,
            successStyle.colors.background,
        )

        val secondaryCandidates = if (isDark) {
            listOfNotNull(
                colorPalette.grayOrNull(9),
                colorPalette.grayOrNull(10),
                colorPalette.grayOrNull(11),
                textNormal,
            )
        } else {
            listOfNotNull(
                colorPalette.grayOrNull(6),
                colorPalette.grayOrNull(5),
                colorPalette.grayOrNull(4),
                colorPalette.grayOrNull(3),
                textNormal,
            )
        }
        val textSecondary = secondaryCandidates.firstOrNull { candidate ->
            surfaces.all { bg -> contrastRatio(candidate, bg) >= MIN_WCAG_AA_TEXT_CONTRAST }
        } ?: textNormal

        val infoAccentCandidates = if (isDark) {
            listOfNotNull(
                colorPalette.blueOrNull(8),
                colorPalette.blueOrNull(9),
                colorPalette.blueOrNull(10),
                textNormal,
            )
        } else {
            listOfNotNull(
                colorPalette.blueOrNull(4),
                colorPalette.blueOrNull(3),
                colorPalette.blueOrNull(2),
                textNormal,
            )
        }
        val infoAccent = infoAccentCandidates.firstOrNull { candidate ->
            surfaces.all { bg -> contrastRatio(candidate, bg) >= MIN_WCAG_AA_TEXT_CONTRAST }
        } ?: textNormal

        SyncBannerPalette(
            warningBannerStyle = warningStyle,
            severeWarningBannerStyle = severeWarningStyle,
            errorBannerStyle = errorStyle,
            informationBannerStyle = infoStyle,
            successBannerStyle = successStyle,
            windowBackground = panelBg,
            dialogSurface = panelBg,
            dialogBorder = globalColors.borders.normal,
            closeGuardBorder = globalColors.outlines.error,
            overlayScrim = Color.Black.copy(alpha = if (isDark) 0.62f else 0.32f),
            cardSurface = panelBg,
            cardBorder = globalColors.borders.normal,
            errorContainerSurface = errorStyle.colors.background,
            errorContainerBorder = errorStyle.colors.border,
            textNormal = textNormal,
            textSecondary = textSecondary,
            textInfoAccent = infoAccent,
        )
    }
}
