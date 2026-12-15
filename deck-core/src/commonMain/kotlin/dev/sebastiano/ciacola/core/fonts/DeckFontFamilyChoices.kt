package dev.sebastiano.ciacola.core.fonts

/**
 * The font families a Studio family picker offers, shared by the Deck Theme Type tab and the
 * Font cycle list of the Animate inspector.
 *
 * Only families the deck declares are explicit choices. A value that names a family the deck does
 * not declare stays listed, after the declared ones, so the picker still shows what the document
 * holds. The picker never offers an undeclared family as a new choice, except a built-in one
 * ([builtInFamilies]): picking it also adds its faces ([builtInDeclarations]) to the deck.
 */
object DeckFontFamilyChoices {
    /** [declaredFamilies] without repeats, then each of [currentFamilies] the deck does not declare. */
    fun choices(declaredFamilies: List<String>, currentFamilies: Collection<String> = emptyList()): List<String> = buildList {
        addAll(declaredFamilies.distinct())
        for (family in currentFamilies) if (family !in this) add(family)
    }

    /**
     * The families bundled with Ciacola ([BundledFontCatalog]) that [declaredFamilies] does not name
     * yet, in catalog order. The emoji fallback family is not a text face, so it is never listed.
     */
    fun builtInFamilies(declaredFamilies: List<String>): List<String> =
        BundledFontCatalog.AllBundled
            .filter { it.role != DeckFontDeclaration.ROLE_EMOJI }
            .map { it.family }
            .distinct()
            .filter { !isDeclared(it, declaredFamilies) }

    /** Every face of the bundled [family], ready to add to a deck's `fonts`; empty if it is not bundled. */
    fun builtInDeclarations(family: String): List<DeckFontDeclaration> =
        BundledFontCatalog.AllBundled.filter { it.family == family }

    /** The distinct families [fonts] declares, in declaration order. */
    fun declaredFamilies(fonts: List<DeckFontDeclaration>): List<String> = fonts.map { it.family }.distinct()

    /**
     * Whether [a] and [b] name the same family for the deck's font resolver, which ignores case,
     * spaces and punctuation: `JetBrainsMono` and `JetBrains Mono` are the same family.
     */
    fun sameFamily(a: String, b: String): Boolean = normalize(a) == normalize(b)

    /** Whether [family] names one of [declaredFamilies], as the deck's font resolver matches names. */
    fun isDeclared(family: String, declaredFamilies: List<String>): Boolean = declaredFamilies.any { sameFamily(it, family) }

    private fun normalize(name: String): String = name.lowercase().filter { it.isLetterOrDigit() }
}
