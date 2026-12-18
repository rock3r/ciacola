package dev.sebastiano.ciacola.document

/**
 * Deck-check findings for the SkSL shaders that a specimen declares (see [SpecimenBuilder.sksl]).
 * The messages name the word and its line, never the shader source.
 */
internal object DeckShaderValidation {

    const val METAL_RESERVED_NAME: String = "SKSL_METAL_RESERVED_NAME"

    /** One warning on the specimen node at [address] for each Metal reserved word its shaders declare. */
    fun validate(declaration: SpecimenDeclaration, address: String, issues: MutableList<DocumentIssue>) {
        for (name in declaration.metalReservedNames) {
            issues += DocumentIssue(
                severity = IssueSeverity.LintWarning,
                code = METAL_RESERVED_NAME,
                address = address,
                message = message(name),
            )
        }
    }

    /** Leads with the fix, so the Issues row shows it even when the row is cut short. */
    fun message(name: SkslReservedName): String =
        "Rename the shader ${name.kind.label} '${name.word}' (line ${name.line}), " +
            "for example to '${SkslMetalReservedNames.suggestedRename(name.word)}'. " +
            "It is a reserved word in Metal, so on macOS the shader can fail to draw and slow down every frame."
}
