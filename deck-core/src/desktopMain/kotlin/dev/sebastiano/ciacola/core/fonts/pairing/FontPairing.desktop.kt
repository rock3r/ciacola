package dev.sebastiano.ciacola.core.fonts.pairing

import dev.sebastiano.ciacola.core.fonts.catalog.GoogleFontFamily
import dev.sebastiano.ciacola.core.fonts.catalog.GoogleFontsCatalog
import dev.sebastiano.ciacola.core.fonts.catalog.GoogleFontsCatalogResource
import dev.sebastiano.ciacola.core.fonts.catalog.toPairingCandidate
import java.io.File

/** A font that an author locks for one role. */
sealed interface FontAnchor {
    /** A family of the offline Google Fonts catalog, by family name or folder name (for example `Bitter` or `bitter`). */
    data class GoogleFont(val family: String) : FontAnchor

    /**
     * A local `.ttf` or `.otf` file. The engine measures it with the OpenType metrics extractor.
     * [fallbackName] names the family when the file has no family name, as in many subset fonts.
     */
    data class LocalFile(val file: File, val fallbackName: String = file.nameWithoutExtension) : FontAnchor

    /** A candidate the caller has already built, for example from the bundled fonts. */
    data class Candidate(val candidate: PairingCandidate) : FontAnchor
}

/** Thrown when a [FontAnchor] names a family that is not in the catalog, or a file that is not a readable font. */
class UnknownFontException(val anchor: FontAnchor, message: String) : IllegalArgumentException(message)

/**
 * The settings of one pairing request.
 *
 * @property register How far the suggestions move away from popular defaults. [PairingRegister.Balanced] by default.
 * @property allowSpecialists `true` lets novelty, utility, regional, and display-only families pass the Body and Code gates.
 * @property seed Picks the order of later shuffle rounds. The same seed always gives the same rounds.
 */
data class PairingOptions(
    val register: PairingRegister = PairingRegister.Balanced,
    val allowSpecialists: Boolean = false,
    val seed: Long = 0L,
)

/**
 * The entry point for Studio and command-line tools that pair fonts.
 *
 * It resolves the locked fonts (catalog families, local files, or ready candidates), builds a
 * [FontPairingEngine] over the whole offline catalog, and returns kits or a stateful shuffle. It
 * reads no network and writes no files.
 *
 * ```
 * val pairing = FontPairing()
 * val session = pairing.session(mapOf(FontRole.Display to FontAnchor.GoogleFont("Fraunces")))
 * val kit = session.next().kit // Display: Fraunces, plus a Body and a Code suggestion
 * ```
 *
 * The result is deterministic for the same catalog, locks, options, and history. To avoid showing
 * the same kits on every run, keep [FontPairingSession.history] and pass it back later.
 *
 * @param catalog The catalog to suggest from. Defaults to the bundled catalog.
 * @param extraCandidates More families to suggest from, for example fonts bundled with a deck. A
 *   family that is also in the catalog keeps its catalog entry.
 */
class FontPairing(
    val catalog: GoogleFontsCatalog = GoogleFontsCatalogResource.catalog,
    extraCandidates: List<PairingCandidate> = emptyList(),
) {
    private val extras = extraCandidates.toList()

    /** The engine over the catalog and the extra candidates. Built on first use. */
    val engine: FontPairingEngine by lazy { FontPairingEngine(catalog.pairingCandidates() + extras) }

    /** Returns the candidate for [anchor], or `null` when the family is unknown or the file cannot be read. */
    fun resolve(anchor: FontAnchor): PairingCandidate? = when (anchor) {
        is FontAnchor.GoogleFont ->
            (catalog.family(anchor.family) ?: catalog.familyBySlug(anchor.family))?.toPairingCandidate()
        is FontAnchor.LocalFile -> PairingCandidates.local(anchor.file, anchor.fallbackName)
        is FontAnchor.Candidate -> anchor.candidate
    }

    /**
     * Builds the engine request for [locks].
     *
     * @throws UnknownFontException when an anchor cannot be resolved.
     * @throws IllegalArgumentException when [locks] does not hold one or two roles.
     */
    fun request(locks: Map<FontRole, FontAnchor>, options: PairingOptions = PairingOptions()): PairingRequest {
        val resolved = locks.mapValues { (role, anchor) ->
            resolve(anchor) ?: throw UnknownFontException(anchor, unknownMessage(role, anchor))
        }
        return PairingRequest(resolved, options.register, options.allowSpecialists)
    }

    /**
     * Returns up to [limit] kits for [locks], best first, without the companions in [history].
     *
     * @throws UnknownFontException when an anchor cannot be resolved.
     */
    fun suggest(
        locks: Map<FontRole, FontAnchor>,
        options: PairingOptions = PairingOptions(),
        limit: Int = 5,
        history: PairingHistory = PairingHistory.Empty,
    ): List<PairingKit> = engine.suggest(
        request(locks, options),
        limit = limit,
        exclude = FontRole.entries.associateWith { history.shownFor(it).toSet() },
    )

    /**
     * Starts a shuffle for [locks]. Each [FontPairingSession.next] call returns a kit whose open
     * roles hold companions that no earlier round, and no round in [history], has shown.
     *
     * @throws UnknownFontException when an anchor cannot be resolved.
     */
    fun session(
        locks: Map<FontRole, FontAnchor>,
        options: PairingOptions = PairingOptions(),
        history: PairingHistory = PairingHistory.Empty,
    ): FontPairingSession = engine.session(request(locks, options), options.seed, history)

    /** The catalog entry of [candidate], for example to find its folder and license, or `null` for a font that is not in the catalog. */
    fun catalogFamilyOf(candidate: PairingCandidate): GoogleFontFamily? =
        if (candidate.source == CandidateSource.Catalog) catalog.family(candidate.family) else null

    private fun unknownMessage(role: FontRole, anchor: FontAnchor): String = when (anchor) {
        is FontAnchor.GoogleFont -> "The $role font \"${anchor.family}\" is not in the Google Fonts catalog."
        is FontAnchor.LocalFile -> "The $role font file ${anchor.file.path} is missing or is not a readable font."
        is FontAnchor.Candidate -> "The $role font cannot be resolved."
    }
}
