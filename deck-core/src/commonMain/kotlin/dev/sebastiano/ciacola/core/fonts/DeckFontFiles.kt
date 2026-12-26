package dev.sebastiano.ciacola.core.fonts

/** The weights that a deck draws with a variable font, next to the two ends of its range. */
internal val VARIABLE_WEIGHT_STEPS: List<Int> = listOf(100, 200, 300, 400, 500, 600, 700, 800, 900)

/** The weights that a deck draws with a variable font of [range]: its two ends, and each of [candidateSteps] in it. */
internal fun variableFontWeights(range: IntRange, candidateSteps: List<Int> = VARIABLE_WEIGHT_STEPS): Set<Int> {
    val lo = range.first.coerceIn(1, 1000)
    val hi = range.last.coerceIn(lo, 1000)
    return (candidateSteps.filter { it in lo..hi } + lo + hi).toSortedSet()
}

/**
 * The declared families that need font files: system fonts, which draw only on a computer that has them,
 * and families with a declared file that is missing or cannot be read.
 *
 * [loadingFaces] has an entry for each of these families, with the declared faces whose files still load.
 */
data class DeckFontFiles(private val loadingFaces: Map<String, List<LoadingFace>>) {
    /** A declared [face] whose file loads, with the [weights] that the deck draws with it. */
    data class LoadingFace(val face: DeckFontDeclaration, val weights: Set<Int>)

    /** The families that need files, by the name that the deck declares. */
    val incomplete: Set<String>
        get() = loadingFaces.keys

    /** Whether [family] is declared but needs files, as the deck's font resolver matches names. */
    fun needsFiles(family: String): Boolean = incomplete.any { DeckFontFamilyChoices.sameFamily(it, family) }

    /**
     * The declaration of [family] after new files for it, [added], are in the deck: [added], and after it
     * each face that still loads and draws a weight that [added] does not have. So new files never take a
     * weight away. The first face with a weight and style wins, so a variable font that stays must not come
     * before the new files: it would draw their weights too.
     *
     * [variableWeights] is the weight range of the variable fonts in [added]. A variable font does not always
     * have every weight, and the deck draws only some of them ([variableFontWeights]). When the range is not
     * known (`null`), these fonts replace no other file.
     */
    fun withLoadingFaces(
        family: String,
        added: List<DeckFontDeclaration>,
        variableWeights: IntRange?,
    ): List<DeckFontDeclaration> {
        val drawnByVariable = variableWeights?.let { variableFontWeights(it) }.orEmpty()
        fun hasWeight(weight: Int, italic: Boolean) = added.any {
            it.italic == italic && if (it.variable) weight in drawnByVariable else it.weight == weight
        }
        val loading = loadingFaces.filterKeys { DeckFontFamilyChoices.sameFamily(it, family) }.values.flatten()
        val staying = loading.filter { (face, weights) ->
            added.none { it.src == face.src } && (weights.isEmpty() || weights.any { !hasWeight(it, face.italic) })
        }
        return added + staying.map { it.face.copy(family = family) }
    }

    companion object {
        /** Every declared family loads from its files. */
        val Complete: DeckFontFiles = DeckFontFiles(emptyMap())
    }
}
