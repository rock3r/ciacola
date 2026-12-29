package dev.sebastiano.ciacola.document

import androidx.compose.ui.graphics.Color
import kotlinx.serialization.json.JsonElement

/**
 * The checks of an effect's `direction` and `args`, for a build and for a node's own `magicMove` motion:
 *
 * - `EFFECT_UNSUPPORTED_DIRECTION`: a direction that the effect does not have.
 * - `EFFECT_ARG_…`: an argument that the effect does not have, or a value that it cannot use.
 */
internal object EffectSettingChecks {
    private val COLOR_TOKEN: Regex = Regex("^@?[A-Za-z][A-Za-z0-9._-]*$")

    fun validate(
        effect: BuildEffectDeclaration,
        direction: String?,
        args: Map<String, JsonElement>,
        address: String,
        issues: MutableList<DocumentIssue>,
    ) {
        if (direction != null && effect.supportedDirections.isNotEmpty() && direction !in effect.supportedDirections) {
            issues += DocumentIssue(
                IssueSeverity.LintError,
                "EFFECT_UNSUPPORTED_DIRECTION",
                address,
                "Direction '$direction' is not valid for effect '${effect.id}'.",
            )
        }
        for (diag in ParamResolver.validateMap(effect.args, args, ::colorOrNull)) {
            issues += DocumentIssue(
                severity = if (diag.isWarningOnly) IssueSeverity.LintWarning else IssueSeverity.LintError,
                code = "EFFECT_ARG_${diag.kind.name.uppercase()}",
                address = "$address/args/${diag.key}",
                message = diag.message,
            )
        }
    }

    /**
     * Colour args take a hex literal or a theme/palette token (resolved when the effect plays),
     * so a token passes validation with a placeholder colour.
     */
    private fun colorOrNull(raw: String): Color? =
        ParamResolver.parseHexColorOrNull(raw) ?: Color.Unspecified.takeIf { COLOR_TOKEN.matches(raw) }
}
