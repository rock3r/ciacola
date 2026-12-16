package dev.sebastiano.ciacola.core.fonts.pairing

import dev.sebastiano.ciacola.core.fonts.FontSubStyle
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.random.Random

/**
 * Completes Display, Body, and Code slide kits around the roles an author locks.
 *
 * The engine works in both directions: lock any one or two roles and it suggests the others. It
 * scores each suggestion on:
 * - proportion harmony: close x-height ratios, so mixed sizes sit well together;
 * - deliberate contrast between Display and Body (different style, stroke contrast, or width);
 * - stage legibility gates for Body and Code (see [legibilityFailures]);
 * - a bonus for variable fonts;
 * - the [PairingRegister], which raises or lowers the rank of overused default families.
 *
 * The engine is deterministic. Randomness only comes from the optional seed passed to [suggest],
 * which adds a small, repeatable jitter to the scores.
 *
 * @param candidates The families to choose from. Duplicate family names keep the first entry.
 */
class FontPairingEngine(candidates: List<PairingCandidate>) {
    private val pool: List<PairingCandidate> = candidates.distinctBy { it.key }.sortedBy { it.key }

    /**
     * Starts a stateful shuffle for [request].
     *
     * @param history Companions that earlier sessions have shown. The new session never shows them
     *   again until [FontPairingSession.reset]. See [PairingHistory].
     */
    fun session(
        request: PairingRequest,
        seed: Long = 0L,
        history: PairingHistory = PairingHistory.Empty,
    ): FontPairingSession = FontPairingSession(this, request, seed, history)

    /**
     * Returns up to [limit] kits for [request], best first.
     *
     * @param exclude Family keys ([PairingCandidate.key]) that must not be suggested, per role.
     * @param seed When set, adds a small jitter derived from the seed so that equal-quality kits
     *   come out in a different, repeatable order.
     */
    fun suggest(
        request: PairingRequest,
        limit: Int = 5,
        exclude: Map<FontRole, Set<String>> = emptyMap(),
        seed: Long? = null,
    ): List<PairingKit> {
        val open = request.openRoles
        val eligible = open.associateWith { role -> eligibleFor(role, request, exclude[role].orEmpty()) }
        if (eligible.values.any { it.isEmpty() }) return emptyList()
        val weights = RegisterWeights.of(request.register)

        val assignments: List<Map<FontRole, PairingCandidate>> = if (open.size == 1) {
            eligible.getValue(open[0]).map { mapOf(open[0] to it) }
        } else {
            val (first, second) = open
            val firstTop = topForRole(first, eligible.getValue(first), request, weights, seed)
            val secondTop = topForRole(second, eligible.getValue(second), request, weights, seed)
            firstTop.flatMap { a -> secondTop.map { b -> mapOf(first to a, second to b) } }
        }

        return assignments
            .map { assignment -> buildKit(request, assignment, weights, seed) }
            .sortedWith(compareByDescending<PairingKit> { it.score }.thenBy { kitKey(it) })
            .take(limit)
    }

    /** Families that pass the gates of [role] and are not excluded. */
    internal fun eligibleFor(role: FontRole, request: PairingRequest, excluded: Set<String>): List<PairingCandidate> =
        pool.filter { it.key !in excluded && legibilityFailures(role, it, request.allowSpecialists).isEmpty() }

    /**
     * Returns the stage legibility gates that [candidate] fails for [role], as short sentences.
     * An empty list means the family can be suggested for the role.
     *
     * - Every role needs basic Latin coverage and cannot be a symbol font.
     * - Body needs at least two weights, italics, an open x-height, and proportional spacing.
     * - Code needs a monospaced family with at least two weights.
     * - Body and Code exclude novelty, utility, regional, and display-only families unless [allowSpecialists] is set.
     */
    fun legibilityFailures(role: FontRole, candidate: PairingCandidate, allowSpecialists: Boolean = false): List<String> {
        val metrics = candidate.metrics
        val failures = ArrayList<String>()
        if (!candidate.latinCoverage) failures += "Does not cover basic Latin letters, digits, and punctuation."
        if (metrics.subStyle == FontSubStyle.Symbol) failures += "Is a symbol or emoji font."
        val specialist = when (candidate.category) {
            FontCategory.General -> null
            FontCategory.DisplayOnly -> "Is made for large display sizes only."
            else -> "Is a novelty, utility, or regional font."
        }
        when (role) {
            FontRole.Display -> Unit
            FontRole.Body -> {
                if (specialist != null && !allowSpecialists) failures += specialist
                if (candidate.weightCount < 2) failures += "Has fewer than two weights."
                if (!candidate.hasItalic) failures += "Has no italics."
                val xHeight = metrics.xHeightRatio
                if (xHeight != null && xHeight < MIN_BODY_X_HEIGHT) failures += "Has a small x-height (${percent(xHeight)} of the cap height)."
                if (metrics.isMono == true) failures += "Is monospaced."
            }
            FontRole.Code -> {
                if (specialist != null && !allowSpecialists) failures += specialist
                if (metrics.isMono != true) failures += "Is not monospaced."
                if (candidate.weightCount < 2) failures += "Has fewer than two weights."
            }
        }
        return failures
    }

    /**
     * The compatibility of two fonts in two roles. The score is symmetric: swapping the two
     * (role, font) arguments gives the same value, so it does not matter which one is locked.
     */
    fun pairScore(
        roleA: FontRole,
        a: PairingCandidate,
        roleB: FontRole,
        b: PairingCandidate,
        register: PairingRegister = PairingRegister.Balanced,
    ): Float {
        val weights = RegisterWeights.of(register)
        val roles = setOf(roleA, roleB)
        val sameFamily = if (a.key == b.key) weights.sameFamily else 0f
        val harmony = harmony(a, b)
        return if (FontRole.Code in roles) {
            CODE_HARMONY_SHARE * weights.harmony * harmony + CODE_ECHO_SHARE * weights.harmony * echo(a, b) + sameFamily
        } else {
            weights.harmony * harmony + weights.contrast * styleDistance(a, b) + sameFamily
        }
    }

    private fun topForRole(
        role: FontRole,
        eligible: List<PairingCandidate>,
        request: PairingRequest,
        weights: RegisterWeights,
        seed: Long?,
    ): List<PairingCandidate> = eligible
        .sortedWith(
            compareByDescending<PairingCandidate> { candidate ->
                soloScore(role, candidate, request, weights, seed) +
                    request.locks.entries.sumOf { (lockedRole, locked) ->
                        pairScore(role, candidate, lockedRole, locked, request.register).toDouble()
                    }.toFloat()
            }.thenBy { it.key },
        )
        .take(PAIR_SEARCH_WIDTH)

    private fun buildKit(
        request: PairingRequest,
        assignment: Map<FontRole, PairingCandidate>,
        weights: RegisterWeights,
        seed: Long?,
    ): PairingKit {
        val fonts: Map<FontRole, PairingCandidate> = request.locks + assignment
        val roleScores = FontRole.entries.associateWith { role ->
            val font = fonts.getValue(role)
            val solo = if (role in assignment) soloScore(role, font, request, weights, seed) else 0f
            val pairs = FontRole.entries.filter { it != role }.map { other ->
                pairScore(role, font, other, fonts.getValue(other), request.register)
            }
            solo + pairs.average().toFloat()
        }
        val pairTotal = listOf(
            FontRole.Display to FontRole.Body,
            FontRole.Display to FontRole.Code,
            FontRole.Body to FontRole.Code,
        ).sumOf { (x, y) -> pairScore(x, fonts.getValue(x), y, fonts.getValue(y), request.register).toDouble() }
        val soloTotal = assignment.entries.sumOf { (role, font) -> soloScore(role, font, request, weights, seed).toDouble() }

        val choices = FontRole.entries.associateWith { role ->
            val font = fonts.getValue(role)
            val locked = role in request.locks
            RoleChoice(
                role = role,
                candidate = font,
                locked = locked,
                score = roleScores.getValue(role),
                rationale = if (locked) emptyList() else PairingRationale.forChoice(role, font, fonts, request.register),
                legibilityWarnings = if (locked) legibilityFailures(role, font, request.allowSpecialists) else emptyList(),
            )
        }
        return PairingKit(choices, (pairTotal + soloTotal).toFloat())
    }

    /** The part of a suggestion's score that does not depend on the other fonts. */
    private fun soloScore(
        role: FontRole,
        candidate: PairingCandidate,
        request: PairingRequest,
        weights: RegisterWeights,
        seed: Long?,
    ): Float {
        val metrics = candidate.metrics
        val openness = ((metrics.xHeightRatio ?: MIN_BODY_X_HEIGHT) - MIN_BODY_X_HEIGHT) / 0.1f
        val fit = when (role) {
            FontRole.Display -> {
                val heavy = candidate.weights.any { it >= 700 } || (candidate.weightRange?.last ?: 0) >= 700
                var score = if (heavy) 0.1f else 0f
                if (candidate.category == FontCategory.Novelty && !request.allowSpecialists) score -= NOVELTY_DISPLAY_PENALTY
                if (metrics.isMono == true) score -= 0.1f
                score
            }
            FontRole.Body -> {
                val narrowness = ((MIN_BODY_CAP_WIDTH - (metrics.capWidthRatio ?: MIN_BODY_CAP_WIDTH)) / 0.2f).coerceIn(0f, 1f)
                0.15f * openness.coerceIn(0f, 1f) +
                    0.1f * (1f - (metrics.contrastRatio ?: 0.3f)) +
                    0.05f * candidate.weightCount / 9f -
                    NARROW_BODY_PENALTY * narrowness
            }
            FontRole.Code ->
                0.1f * openness.coerceIn(0f, 1f) +
                    (if (candidate.hasItalic) 0.05f else 0f) +
                    0.05f * candidate.weightCount / 9f
        }
        val variable = if (candidate.isVariable) weights.variable else 0f
        val overuse = weights.overuse * candidate.overuse
        return fit + variable + overuse + jitter(seed, role, candidate)
    }

    private fun jitter(seed: Long?, role: FontRole, candidate: PairingCandidate): Float {
        if (seed == null) return 0f
        val mixed = seed * 1_000_003L + role.ordinal * 7_919L + stableHash(candidate.key)
        return Random(mixed).nextFloat() * JITTER
    }

    private fun kitKey(kit: PairingKit): String = FontRole.entries.joinToString("|") { kit[it].candidate.key }

    internal companion object {
        const val MIN_BODY_X_HEIGHT = 0.66f

        /** Body faces with narrower capitals than this lose up to [NARROW_BODY_PENALTY]: condensed text is hard to read on a slide. */
        const val MIN_BODY_CAP_WIDTH = 0.8f
        const val NARROW_BODY_PENALTY = 0.4f
        const val PAIR_SEARCH_WIDTH = 24
        const val CODE_HARMONY_SHARE = 0.6f
        const val CODE_ECHO_SHARE = 0.3f
        const val JITTER = 0.08f
        const val NOVELTY_DISPLAY_PENALTY = 0.35f

        /** 1 when the x-height ratios match, falling to 0 at a difference of 0.12. */
        fun harmony(a: PairingCandidate, b: PairingCandidate): Float {
            val x = a.metrics.xHeightRatio ?: return 0.5f
            val y = b.metrics.xHeightRatio ?: return 0.5f
            return (1f - abs(x - y) / 0.12f).coerceIn(0f, 1f)
        }

        /** 1 for different styles (for example Serif against Sans); otherwise based on contrast, width, and serifs. */
        fun styleDistance(a: PairingCandidate, b: PairingCandidate): Float {
            val styleA = a.metrics.subStyle
            val styleB = b.metrics.subStyle
            if (styleA != null && styleB != null && styleA != styleB) return 1f
            return shapeDistance(a, b)
        }

        /** How far apart two faces are in stroke contrast, capital width, and serifs, from 0 (alike) to 1. */
        fun shapeDistance(a: PairingCandidate, b: PairingCandidate): Float {
            val contrast = abs((a.metrics.contrastRatio ?: 0f) - (b.metrics.contrastRatio ?: 0f)) * 2f
            val width = abs((a.metrics.capWidthRatio ?: 0.9f) - (b.metrics.capWidthRatio ?: 0.9f)) * 1.5f
            val serif = abs((a.metrics.serifScore ?: 0f) - (b.metrics.serifScore ?: 0f))
            return (contrast + width + serif).coerceIn(0f, 1f)
        }

        /**
         * How well a code face echoes the shape of a text face: 1 when their stroke contrast, capital
         * width, and serifs match. A serif text face then gets a code face with serifs, and a wide
         * sans gets a wide mono, instead of every kit sharing the same code font.
         */
        fun echo(a: PairingCandidate, b: PairingCandidate): Float = 1f - shapeDistance(a, b)

        fun percent(value: Float): String = "${(value * 100f).roundToInt()}%"

        /** FNV-1a, so that jitter does not depend on the platform's string hash. */
        fun stableHash(value: String): Long {
            var hash = -0x340d631b7bdddcdbL
            for (char in value) {
                hash = hash xor char.code.toLong()
                hash *= 0x100000001b3L
            }
            return hash
        }
    }
}

/** Scoring weights for one [PairingRegister]. */
internal data class RegisterWeights(
    val harmony: Float,
    val contrast: Float,
    val sameFamily: Float,
    val overuse: Float,
    val variable: Float,
) {
    companion object {
        private val familiar = RegisterWeights(harmony = 0.6f, contrast = 0.1f, sameFamily = 0.1f, overuse = 0.35f, variable = 0.08f)
        private val balanced = RegisterWeights(harmony = 0.5f, contrast = 0.3f, sameFamily = -0.1f, overuse = -0.25f, variable = 0.1f)
        private val distinct = RegisterWeights(harmony = 0.35f, contrast = 0.5f, sameFamily = -0.3f, overuse = -0.5f, variable = 0.12f)

        fun of(register: PairingRegister): RegisterWeights = when (register) {
            PairingRegister.Familiar -> familiar
            PairingRegister.Balanced -> balanced
            PairingRegister.Distinct -> distinct
        }
    }
}

/**
 * A stateful shuffle over [FontPairingEngine.suggest].
 *
 * Every round suggests companions that no earlier round has shown for the same role, so a shuffle
 * never repeats itself. The first round is the best kit; later rounds add a jitter derived from
 * the seed and the round number, so the same seed always gives the same sequence. [reset] clears
 * the history and starts again from the first round.
 *
 * A session can resume from a [PairingHistory] that an earlier session left. It then skips every
 * companion in that history and continues the round numbering, so it does not open with the same
 * best kit again. Read [history] to store the state for a later session.
 */
class FontPairingSession internal constructor(
    private val engine: FontPairingEngine,
    val request: PairingRequest,
    private val seed: Long,
    initialHistory: PairingHistory = PairingHistory.Empty,
) {
    private val shown: Map<FontRole, MutableSet<String>> =
        FontRole.entries.associateWith { role -> LinkedHashSet(initialHistory.shownFor(role)) }

    /** The number of rounds served since the start (including resumed rounds) or the last [reset]. */
    var roundCount: Int = initialHistory.rounds.coerceAtLeast(0)
        private set

    /** The companions shown so far, including those of the history the session resumed from. */
    val history: PairingHistory
        get() = PairingHistory(
            shown = shown.filterValues { it.isNotEmpty() }.mapValues { it.value.toList() },
            rounds = roundCount,
        )

    /** The family keys shown so far for [role]. */
    fun shownFor(role: FontRole): Set<String> = shown.getValue(role).toSet()

    /** Returns the next kit, or a round with a `null` kit when a role has run out of new companions. */
    fun next(): PairingRound {
        val index = roundCount
        val roundSeed = if (index == 0) null else seed + index
        val kit = engine.suggest(request, limit = 1, exclude = shown, seed = roundSeed).firstOrNull()
        if (kit == null) {
            val exhausted = request.openRoles
                .filter { role -> engine.eligibleFor(role, request, shown.getValue(role)).isEmpty() }
                .toSet()
            return PairingRound(index, null, exhausted.ifEmpty { request.openRoles.toSet() })
        }
        for (role in request.openRoles) shown.getValue(role) += kit[role].candidate.key
        roundCount++
        return PairingRound(index, kit)
    }

    /** Forgets every shown companion and starts again from the first round. */
    fun reset() {
        shown.values.forEach { it.clear() }
        roundCount = 0
    }
}
