package dev.sebastiano.ciacola.core.fonts

/**
 * Where a family in a Studio font picker comes from. A family from any source other than [Deck]
 * is registered with the deck when the author picks it ([DeckFontFamilyChoices.declarationsFor]).
 *
 * A future source, such as an offline Google Fonts catalog, joins here with its own group in the
 * picker and its own case in [DeckFontFamilyChoices.declarationsFor].
 */
enum class FontFamilySource {
    /** A family the deck already declares. Picking it adds nothing to the deck. */
    Deck,

    /** A family bundled with Ciacola ([BundledFontCatalog]). Picking it adds its faces to the deck. */
    BuiltIn,

    /** A family installed on this computer. Picking it adds a `system` declaration with a bundled fallback. */
    Installed,
}

/**
 * The font families a Studio family picker offers, shared by the Deck Theme Type tab, the Design
 * inspector's Text section and the Font cycle list of the Animate inspector.
 *
 * Only families the deck declares are explicit choices. A value that names a family the deck does
 * not declare stays listed, after the declared ones, so the picker still shows what the document
 * holds. The picker never offers an undeclared family as a new choice, except one from another
 * [FontFamilySource]: picking it also adds its declarations ([declarationsFor]) to the deck.
 */
object DeckFontFamilyChoices {
    /** The bundled family that an installed font falls back to when the deck declares no bundled family. */
    const val DEFAULT_SYSTEM_FALLBACK: String = "Inter"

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

    /**
     * The declarations that picking [family] from [source] adds to a deck that declares [fonts],
     * without the ones the deck already has. Empty for a family the deck already declares.
     *
     * An installed family becomes a `system` declaration. Its fallback is the deck's first bundled
     * text family, or [DEFAULT_SYSTEM_FALLBACK] (whose faces are added too) when the deck has none,
     * so the deck still draws the text on a computer without the font.
     */
    fun declarationsFor(family: String, source: FontFamilySource, fonts: List<DeckFontDeclaration>): List<DeckFontDeclaration> {
        if (isDeclared(family, declaredFamilies(fonts))) return emptyList()
        val added = when (source) {
            FontFamilySource.Deck -> emptyList()
            FontFamilySource.BuiltIn -> builtInDeclarations(family)
            FontFamilySource.Installed -> {
                val bundled = fonts.firstOrNull { it.isBundled && it.role != DeckFontDeclaration.ROLE_EMOJI }?.family
                val fallback = bundled ?: DEFAULT_SYSTEM_FALLBACK
                val fallbackFaces = if (bundled == null) builtInDeclarations(fallback) else emptyList()
                listOf(DeckFontDeclaration(family = family, system = true, fallback = fallback)) + fallbackFaces
            }
        }
        return added.filter { it !in fonts }
    }

    /**
     * The families in [installed] that the picker lists under its installed group: not declared by
     * the deck, not bundled with Ciacola, and not hidden (a name that starts with `.` is a macOS
     * private face). Sorted by name, one entry per family as the resolver matches names.
     */
    fun installedFamilies(installed: Collection<String>, declaredFamilies: List<String>): List<String> {
        val bundled = BundledFontCatalog.AllBundled.map { it.family }
        return installed
            .filter { it.isNotBlank() && !it.startsWith(".") }
            .filter { !isDeclared(it, declaredFamilies) && !isDeclared(it, bundled) }
            .sortedWith(String.CASE_INSENSITIVE_ORDER)
            .distinctBy { normalize(it) }
    }

    /** The distinct families [fonts] declares, in declaration order. */
    fun declaredFamilies(fonts: List<DeckFontDeclaration>): List<String> = fonts.map { it.family }.distinct()

    /**
     * Whether [a] and [b] name the same family for the deck's font resolver, which ignores case,
     * spaces and punctuation: `JetBrainsMono` and `JetBrains Mono` are the same family.
     */
    fun sameFamily(a: String, b: String): Boolean = normalize(a) == normalize(b)

    /**
     * The exact spelling in [declaredFamilies] of [family], as the deck's font resolver matches names,
     * or `null` when the deck does not declare it. Edits must write this spelling: the deck checks
     * font names exactly when it loads.
     */
    fun declaredName(family: String, declaredFamilies: List<String>): String? = declaredFamilies.firstOrNull { sameFamily(it, family) }

    /** Whether [family] names one of [declaredFamilies], as the deck's font resolver matches names. */
    fun isDeclared(family: String, declaredFamilies: List<String>): Boolean = declaredFamilies.any { sameFamily(it, family) }

    private fun normalize(name: String): String = name.lowercase().filter { it.isLetterOrDigit() }
}
