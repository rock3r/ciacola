package dev.sebastiano.ciacola.core.fonts.pairing

import dev.sebastiano.ciacola.core.fonts.FontMetrics
import dev.sebastiano.ciacola.core.fonts.FontSubStyle

/** The three typographic roles of a slide kit. */
enum class FontRole {
    /** Titles and big statements. */
    Display,

    /** Running text, bullets, and captions. */
    Body,

    /** Code samples. Always monospaced. */
    Code,
}

/** How far the engine moves away from popular default fonts. */
enum class PairingRegister {
    /** Prefers well-known, safe choices. */
    Familiar,

    /** The default. Mixes safe choices with less common ones and lowers the rank of overused defaults. */
    Balanced,

    /** Prefers less common faces and stronger contrast between Display and Body. */
    Distinct,
}

/** What a family is made for. Families other than [General] pass the Body and Code gates only on request. */
enum class FontCategory {
    General,

    /** Script, handwriting, and decorative faces, including decorative cuts such as outline or stencil. */
    Novelty,

    /** Emoji, icon, and symbol faces. */
    Utility,

    /** Faces without basic Latin coverage. */
    Regional,

    /**
     * Faces made for large sizes only: families that Google Fonts files under Display, and
     * small-caps families. They suit the Display role with no penalty, but pass the Body and Code
     * gates only on request.
     */
    DisplayOnly,
    ;

    companion object {
        /** Words in a family name that mark a decorative cut of a family. */
        private val DECORATIVE_CUT_WORDS = setOf("outline", "inline", "shadow", "stencil", "underline", "sketch", "pixel", "3d")

        /** Infers the category of a family from its metrics and its name. */
        fun infer(metrics: FontMetrics): FontCategory = when {
            metrics.subStyle == FontSubStyle.Symbol -> Utility
            metrics.hasLatinCoverage == false -> Regional
            metrics.subStyle == FontSubStyle.Script || metrics.subStyle == FontSubStyle.Decorative -> Novelty
            isDecorativeCutName(metrics.familyName) -> Novelty
            isSmallCapsName(metrics.familyName) -> DisplayOnly
            else -> General
        }

        /**
         * `true` when [familyName] names a decorative cut of a family, for example "Bungee Outline"
         * or "Montserrat Underline". The first word never counts, so "Shadows Into Light" does not match.
         */
        fun isDecorativeCutName(familyName: String?): Boolean =
            nameWords(familyName).drop(1).any { it in DECORATIVE_CUT_WORDS }

        /** `true` when [familyName] names a small-caps family, for example "Alegreya SC". Such families have no lowercase. */
        fun isSmallCapsName(familyName: String?): Boolean = nameWords(familyName).let { it.size >= 2 && it.last() == "sc" }

        private fun nameWords(familyName: String?): List<String> =
            familyName?.trim()?.lowercase()?.split(Regex("\\s+"))?.filter { it.isNotEmpty() }.orEmpty()
    }
}

/** Where a candidate family comes from. */
enum class CandidateSource {
    /** A font bundled with Ciacola. */
    Bundled,

    /** A local file the author picked. */
    Local,

    /** A font catalog, such as an offline copy of the Google Fonts metadata. */
    Catalog,
}

/**
 * One font family that the pairing engine can suggest or lock.
 *
 * The engine does not read files. Any source can build candidates: the bundled fonts, a local
 * file, or a catalog with precomputed metrics.
 *
 * @property family The family name. The engine treats two candidates with the same name as the same family.
 * @property metrics The metrics of the upright regular face (or the closest one).
 * @property weights The static weights available, for example `400` and `700`.
 * @property weightRange The weight range of a variable `wght` axis, if any.
 * @property hasItalic `true` when the family has italic faces or an italic axis.
 * @property overuse How saturated the family is as a default choice, from 0 (fresh) to 1 (seen everywhere).
 */
data class PairingCandidate(
    val family: String,
    val metrics: FontMetrics,
    val weights: Set<Int> = setOfNotNull(metrics.weightClass),
    val weightRange: IntRange? = metrics.weightAxis?.let { it.minValue.toInt()..it.maxValue.toInt() },
    val hasItalic: Boolean = metrics.isItalic == true || metrics.hasItalicAxis,
    val isVariable: Boolean = metrics.isVariable,
    val latinCoverage: Boolean = metrics.hasLatinCoverage == true,
    val category: FontCategory = FontCategory.infer(metrics),
    val overuse: Float = OverusedFontFamilies.overuseOf(family),
    val source: CandidateSource = CandidateSource.Bundled,
) {
    /** The number of the nine standard weights (100 to 900) that the family can render. */
    val weightCount: Int
        get() = (100..900 step 100).count { standard ->
            standard in weights || weightRange?.contains(standard) == true
        }

    /** A lowercase key that identifies the family. */
    val key: String
        get() = family.trim().lowercase()
}

/**
 * Asks the engine to complete a slide kit around one or two locked roles.
 *
 * @property locks The fonts the author has chosen. Must hold one or two roles. A locked font is
 *   always honored, even when it fails a legibility gate.
 * @property allowSpecialists `true` lets novelty, utility, regional, and display-only families pass the Body and Code gates.
 */
data class PairingRequest(
    val locks: Map<FontRole, PairingCandidate>,
    val register: PairingRegister = PairingRegister.Balanced,
    val allowSpecialists: Boolean = false,
) {
    init {
        require(locks.size in 1..2) { "Lock one or two roles; got ${locks.size}." }
    }

    /** The roles the engine fills in. */
    val openRoles: List<FontRole>
        get() = FontRole.entries.filter { it !in locks }
}

/**
 * The font for one role of a kit.
 *
 * @property rationale Short sentences, written for slides, that explain the choice.
 * @property legibilityWarnings The legibility gates that a locked font fails. Always empty for suggestions.
 */
data class RoleChoice(
    val role: FontRole,
    val candidate: PairingCandidate,
    val locked: Boolean,
    val score: Float,
    val rationale: List<String>,
    val legibilityWarnings: List<String> = emptyList(),
)

/** A complete Display, Body, and Code kit. */
data class PairingKit(
    val choices: Map<FontRole, RoleChoice>,
    val score: Float,
) {
    operator fun get(role: FontRole): RoleChoice = choices.getValue(role)
}

/**
 * The result of one shuffle round.
 *
 * @property kit The new kit, or `null` when a role has no unseen companion left.
 * @property exhaustedRoles The open roles that have run out of unseen companions.
 */
data class PairingRound(
    val index: Int,
    val kit: PairingKit?,
    val exhaustedRoles: Set<FontRole> = emptySet(),
)

/**
 * Families that appear in so many decks that they read as the default.
 *
 * A catalog with real popularity data can pass its own [PairingCandidate.overuse] values instead.
 */
object OverusedFontFamilies {
    private val overuse: Map<String, Float> = mapOf(
        "roboto" to 1f,
        "open sans" to 1f,
        "arial" to 1f,
        "helvetica" to 1f,
        "inter" to 0.95f,
        "montserrat" to 0.95f,
        "lato" to 0.9f,
        "poppins" to 0.9f,
        "noto sans" to 0.85f,
        "roboto mono" to 0.85f,
        "source sans 3" to 0.8f,
        "raleway" to 0.8f,
        "playfair display" to 0.8f,
        "oswald" to 0.75f,
        "nunito" to 0.75f,
        "merriweather" to 0.75f,
        "fira code" to 0.7f,
        "source code pro" to 0.7f,
        "pt sans" to 0.7f,
        "lora" to 0.65f,
        "dm sans" to 0.65f,
        "jetbrains mono" to 0.6f,
        "work sans" to 0.6f,
        "rubik" to 0.6f,
    )

    fun overuseOf(family: String): Float = overuse[family.trim().lowercase()] ?: 0f
}
