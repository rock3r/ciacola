package dev.sebastiano.ciacola.document

/** A warning when [morph] asks for rolling digits, but the change from [from] to [to] cannot roll. */
internal fun digitRollWarning(
    morph: TextMorphSpec?,
    from: String?,
    to: String?,
    address: String,
    nodeId: String,
    beat: Int,
): DocumentIssue? {
    if (morph?.digits != MorphDigits.Odometer || from == null || to == null || from == to) return null
    if (DigitRoll.plan(from, to) != null) return null
    return DocumentIssue(
        severity = IssueSeverity.LintWarning,
        code = "MORPH_DIGITS_CANNOT_ROLL",
        address = address,
        message = "The digits cannot roll here. Both texts need numbers in the same places, with the same text around them. " +
            "This text changes by ${morph.by.name.lowercase()} instead.",
        nodeId = nodeId,
        beat = beat,
    )
}
