package dev.sebastiano.ciacola.core.fonts.pairing

import dev.sebastiano.ciacola.core.fonts.catalog.GoogleFontsCatalogResource
import dev.sebastiano.ciacola.core.fonts.catalog.toPairingCandidate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** Runs the pairing engine on the whole bundled Google Fonts catalog. */
class FontPairingCatalogTest {
    private val catalog = GoogleFontsCatalogResource.catalog
    private val candidates = catalog.pairingCandidates()
    private val engine = FontPairingEngine(candidates)

    private fun google(name: String): PairingCandidate =
        assertNotNull(catalog.family(name), "$name is not in the catalog").toPairingCandidate()

    private fun rankOf(candidate: PairingCandidate): Int? = catalog.family(candidate.family)?.popularityRank

    private val locksByRole = mapOf(
        FontRole.Display to google("Fraunces"),
        FontRole.Body to google("Source Serif 4"),
        FontRole.Code to google("JetBrains Mono"),
    )

    private fun assertLegibleKit(kit: PairingKit, request: PairingRequest) {
        assertEquals(FontRole.entries.toSet(), kit.choices.keys)
        for ((role, locked) in request.locks) {
            assertEquals(locked.key, kit[role].candidate.key)
            assertTrue(kit[role].locked)
        }
        for (role in request.openRoles) {
            val choice = kit[role]
            assertEquals(CandidateSource.Catalog, choice.candidate.source)
            assertTrue(
                engine.legibilityFailures(role, choice.candidate).isEmpty(),
                "${choice.candidate.family} fails the $role gates",
            )
            assertTrue(choice.rationale.isNotEmpty(), "No rationale for ${choice.candidate.family}")
        }
        assertEquals(true, kit[FontRole.Code].candidate.metrics.isMono, kit[FontRole.Code].candidate.family)
        assertTrue(kit[FontRole.Body].candidate.metrics.isMono != true)
    }

    @Test
    fun `locking a Google Font in any role returns complete legible kits`() {
        for (register in PairingRegister.entries) {
            for ((role, locked) in locksByRole) {
                val request = PairingRequest(mapOf(role to locked), register)
                val kits = engine.suggest(request, limit = 3)
                assertEquals(3, kits.size, "$register, $role locked")
                kits.forEach { assertLegibleKit(it, request) }
            }
            for ((first, second) in listOf(FontRole.Display to FontRole.Body, FontRole.Body to FontRole.Code)) {
                val request = PairingRequest(mapOf(first to locksByRole.getValue(first), second to locksByRole.getValue(second)), register)
                val kit = engine.suggest(request, limit = 1).single()
                assertLegibleKit(kit, request)
            }
        }
    }

    @Test
    fun `a locked Google Font pairs with a locked local file`() {
        val inter = candidates.first { it.key == "inter" }.copy(source = CandidateSource.Local)
        val request = PairingRequest(mapOf(FontRole.Body to inter, FontRole.Display to locksByRole.getValue(FontRole.Display)))
        assertLegibleKit(engine.suggest(request, limit = 1).single(), request)
    }

    @Test
    fun `Balanced and Distinct surface mid-catalog and variable faces instead of the top defaults`() {
        val top10 = candidates.filter { (rankOf(it) ?: Int.MAX_VALUE) <= 10 }.map { it.key }.toSet()
        // Some top-ranked site entries (icon fonts, for example) are not repository folders, so fewer than ten remain.
        assertTrue(top10.size >= 6, top10.toString())
        val medianRanks = HashMap<PairingRegister, Int>()

        for (register in PairingRegister.entries) {
            val suggestions = ArrayList<PairingCandidate>()
            for (locked in locksByRole) {
                val session = engine.session(PairingRequest(mapOf(locked.key to locked.value), register), seed = 11L)
                repeat(ROUNDS) {
                    val kit = assertNotNull(session.next().kit, "$register ran out of kits")
                    suggestions += session.request.openRoles.map { role -> kit[role].candidate }
                }
            }
            val ranks = suggestions.map { rankOf(it) ?: catalog.size }.sorted()
            medianRanks[register] = ranks[ranks.size / 2]
            if (register == PairingRegister.Familiar) continue

            val repeated = suggestions.filter { it.key in top10 }.map { it.family }
            assertTrue(repeated.isEmpty(), "$register suggested top-10 defaults: $repeated")
            val variableShare = suggestions.count { it.isVariable }.toFloat() / suggestions.size
            assertTrue(variableShare >= 0.5f, "$register: only ${(variableShare * 100).toInt()}% variable faces")
            val distinct = suggestions.map { it.key }.toSet().size
            assertTrue(distinct >= suggestions.size / 2, "$register: only $distinct different families in ${suggestions.size}")
        }
        val familiar = medianRanks.getValue(PairingRegister.Familiar)
        val balanced = medianRanks.getValue(PairingRegister.Balanced)
        val distinct = medianRanks.getValue(PairingRegister.Distinct)
        assertTrue(familiar < balanced && balanced <= distinct, "Median ranks: $medianRanks")
    }

    private companion object {
        const val ROUNDS = 6
    }
}
