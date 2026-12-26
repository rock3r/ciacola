package dev.sebastiano.ciacola.inspector.lint

const val STAGE_WIDTH_PX = 1920f
const val STAGE_HEIGHT_PX = 1080f
const val SAFE_AREA_MARGIN_PX = 28f
const val TINY_TEXT_MIN_SP = 14f
const val INVISIBLE_ALPHA_THRESHOLD = 0.01f
const val OVERLAP_THRESHOLD_FRACTION = 0.25f
const val WCAG_NORMAL_TEXT_RATIO = 4.5f
const val WCAG_LARGE_TEXT_RATIO = 3.0f
const val WCAG_LARGE_TEXT_SP = 24f
const val WCAG_LARGE_BOLD_TEXT_SP = 18.66f

enum class LintSeverity {
    Error,
    Warning,
    Insight,
}

enum class LintSeverityFilter {
    All,
    ErrorsOnly,
    WarningsOnly,
    InsightsOnly,
    ;

    /** Returns `true` when this filter lets findings of [severity] through. */
    fun accepts(severity: LintSeverity): Boolean = when (this) {
        All -> true
        ErrorsOnly -> severity == LintSeverity.Error
        WarningsOnly -> severity == LintSeverity.Warning
        InsightsOnly -> severity == LintSeverity.Insight
    }
}
