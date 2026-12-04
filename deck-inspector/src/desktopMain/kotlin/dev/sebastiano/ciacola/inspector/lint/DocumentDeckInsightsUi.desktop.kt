package dev.sebastiano.ciacola.inspector.lint

import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import dev.sebastiano.ciacola.inspector.design.humanizeTokenKey
import dev.sebastiano.ciacola.inspector.insights.SlideInsightCheckIds

/** Plain-language title for a structural or copy Insight rule ID (never shows raw `RULE_ID` codes). */
fun humanInsightRuleTitle(rule: String): String = when (rule.trim()) {
    StructuralInsightRules.TEMPLATE_REPETITION -> "Repeated slide layout"
    StructuralInsightRules.CARDITIS -> "Card styling overused"
    StructuralInsightRules.DECORATIVE_EYEBROW -> "Redundant eyebrow label"
    StructuralInsightRules.WEAK_TYPOGRAPHIC_HIERARCHY -> "Weak heading contrast"
    StructuralInsightRules.STAGE_DENSITY -> "Too much text on the slide"
    StructuralInsightRules.MARGIN_JITTER -> "Shifting left margins"
    StructuralInsightRules.THEME_TOKEN_BYPASS -> "Color bypasses the theme"
    StructuralInsightRules.EMOJI_AS_ICON -> "Emoji used as an icon"
    StructuralInsightRules.ANIMATION_SPAM -> "Too many identical animations"
    SlideInsightCheckIds.CHATBOT_CORPORATE_FILLER -> "Chatbot or corporate filler"
    SlideInsightCheckIds.FORMULAIC_ANTITHESIS -> "Formulaic contrast phrasing"
    SlideInsightCheckIds.STAGE_PROSE_WALL -> "Dense prose wall on stage"
    SlideInsightCheckIds.NOTES_VERBATIM_REDUNDANCY -> "Speaker notes repeat slide"
    SlideInsightCheckIds.MEANING_PRESERVED -> "Meaning check"
    PlaybackInsightRules.FRAME_BUDGET_DROP -> "Playback dropped below 60 fps"
    else -> humanizeTokenKey(rule.trim()).ifEmpty { "Insight rule" }
}

/**
 * Helper computing whether the modifier keys on a key event indicate Alt/Option-click.
 */
internal fun KeyEvent.isAltModifierOnly(): Boolean =
    isAltPressed && !isCtrlPressed && !isMetaPressed
