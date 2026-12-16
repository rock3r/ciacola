package dev.sebastiano.ciacola.core.fonts.pairing

import dev.sebastiano.ciacola.core.fonts.catalog.GoogleFontCategory
import dev.sebastiano.ciacola.core.fonts.catalog.GoogleFontsQuery
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Tests the [FontPairing] entry point, [PairingHistory], and the display-only gate on the real catalog. */
class FontPairingFacadeTest {
    private val pairing = FontPairing()

    private fun repoFile(path: String): File =
        listOf(File(path), File("../$path")).firstOrNull { it.exists() } ?: error("Could not locate $path")

    private val localInter: File by lazy { repoFile("examples/shared/src/commonMain/composeResources/font/Inter-Bold.ttf") }

    private fun assertLegibleKit(kit: PairingKit, request: PairingRequest) {
        assertEquals(FontRole.entries.toSet(), kit.choices.keys)
        for ((role, locked) in request.locks) {
            assertEquals(locked.key, kit[role].candidate.key)
            assertTrue(kit[role].locked)
        }
        for (role in request.openRoles) {
            val choice = kit[role]
            assertEquals(emptyList(), pairing.engine.legibilityFailures(role, choice.candidate, request.allowSpecialists), "$role ${choice.candidate.family}")
            assertTrue(choice.rationale.isNotEmpty(), "No rationale for ${choice.candidate.family}")
        }
    }

    @Test
    fun `any role can be locked to a catalog family, a folder name, or a local file`() {
        val anchors = listOf(
            FontAnchor.GoogleFont("Fraunces"),
            FontAnchor.GoogleFont("sourceserif4"),
            FontAnchor.GoogleFont("JetBrains Mono"),
            FontAnchor.LocalFile(localInter),
        )
        for (register in PairingRegister.entries) {
            for (role in FontRole.entries) {
                for (anchor in anchors) {
                    val locks = mapOf(role to anchor)
                    val options = PairingOptions(register)
                    val request = pairing.request(locks, options)
                    val kits = pairing.suggest(locks, options, limit = 2)
                    assertEquals(2, kits.size, "$register, $role = $anchor")
                    kits.forEach { assertLegibleKit(it, request) }
                }
            }
        }
        val local = assertNotNull(pairing.resolve(FontAnchor.LocalFile(localInter)))
        assertEquals(CandidateSource.Local, local.source)
        assertEquals("Inter", local.family)
        assertEquals("Source Serif 4", pairing.resolve(FontAnchor.GoogleFont("sourceserif4"))?.family)
    }

    @Test
    fun `two locks of different kinds fill the third role`() {
        val locks = mapOf(
            FontRole.Display to FontAnchor.GoogleFont("Bitter"),
            FontRole.Body to FontAnchor.LocalFile(localInter),
        )
        val kit = pairing.suggest(locks, limit = 1).single()
        assertLegibleKit(kit, pairing.request(locks))
        assertEquals(true, kit[FontRole.Code].candidate.metrics.isMono)
        val code = kit[FontRole.Code].candidate
        assertEquals(code.family, pairing.catalogFamilyOf(code)?.family)
        assertNull(pairing.catalogFamilyOf(kit[FontRole.Body].candidate))
    }

    @Test
    fun `unknown families and unreadable files are reported`() {
        val unknown = assertFailsWith<UnknownFontException> {
            pairing.request(mapOf(FontRole.Display to FontAnchor.GoogleFont("No Such Family")))
        }
        assertTrue("No Such Family" in unknown.message.orEmpty())
        assertFailsWith<UnknownFontException> {
            pairing.session(mapOf(FontRole.Body to FontAnchor.LocalFile(File("does-not-exist.ttf"))))
        }
        assertNull(pairing.resolve(FontAnchor.LocalFile(repoFile("README.md"))))
    }

    @Test
    fun `a resumed session never repeats an earlier session and does not open with the same kit`() {
        val locks = mapOf(FontRole.Display to FontAnchor.GoogleFont("Fraunces"))
        val options = PairingOptions(seed = 5L)
        val first = pairing.session(locks, options)
        val earlier = List(3) { assertNotNull(first.next().kit) }
        val stored = first.history.encode()

        val resumed = pairing.session(locks, options, PairingHistory.decode(stored))
        assertEquals(3, resumed.roundCount)
        val later = List(3) { assertNotNull(resumed.next().kit) }
        for (role in listOf(FontRole.Body, FontRole.Code)) {
            val before = earlier.map { it[role].candidate.key }.toSet()
            val after = later.map { it[role].candidate.key }
            assertTrue(after.none { it in before }, "$role repeated a companion: $after after $before")
            assertEquals(after.distinct(), after)
        }
        assertEquals(6, resumed.history.rounds)
        assertEquals(6, resumed.history.shownFor(FontRole.Body).size)

        // The same stored history always resumes the same way.
        val again = pairing.session(locks, options, PairingHistory.decode(stored))
        assertEquals(later, List(3) { again.next().kit })

        // Without a history, a fresh session starts from the best kit; reset returns there too.
        val fresh = pairing.session(locks, options).next().kit
        assertEquals(earlier.first(), fresh)
        resumed.reset()
        assertTrue(resumed.history.isEmpty)
        assertEquals(fresh, resumed.next().kit)
    }

    @Test
    fun `suggest skips the companions of a history`() {
        val locks = mapOf(FontRole.Code to FontAnchor.GoogleFont("JetBrains Mono"))
        val best = pairing.suggest(locks, limit = 1).single()
        val history = PairingHistory(
            mapOf(
                FontRole.Display to listOf(best[FontRole.Display].candidate.key),
                FontRole.Body to listOf(best[FontRole.Body].candidate.key),
            ),
        )
        val next = pairing.suggest(locks, limit = 10, history = history)
        assertTrue(next.isNotEmpty())
        for (kit in next) {
            assertNotEquals(best[FontRole.Display].candidate.key, kit[FontRole.Display].candidate.key)
            assertNotEquals(best[FontRole.Body].candidate.key, kit[FontRole.Body].candidate.key)
        }
    }

    @Test
    fun `history text round-trips and tolerates damage`() {
        val history = PairingHistory(
            mapOf(FontRole.Display to listOf("fraunces", "bitter"), FontRole.Code to listOf("lilex")),
            rounds = 2,
        )
        assertEquals(history, PairingHistory.decode(history.encode()))
        assertEquals(PairingHistory.Empty, PairingHistory.decode(""))
        val damaged = PairingHistory.decode("rounds\tmany\nBody\tLora\nBody\tlora\nTitle\tx\nno tabs here\nCode\t\n\u0000\u0001")
        assertEquals(PairingHistory(mapOf(FontRole.Body to listOf("lora"))), damaged)
    }

    @Test
    fun `display-only faces and decorative cuts are kept out of Body and Code`() {
        val engine = pairing.engine
        val expected = mapOf(
            "Gluten" to FontCategory.DisplayOnly,
            "Bebas Neue" to FontCategory.DisplayOnly,
            "Alegreya SC" to FontCategory.DisplayOnly,
            "Montserrat Underline" to FontCategory.Novelty,
            "Bungee Outline" to FontCategory.Novelty,
            "Alegreya" to FontCategory.General,
        )
        for ((name, category) in expected) {
            val candidate = assertNotNull(pairing.resolve(FontAnchor.GoogleFont(name)), name)
            assertEquals(category, candidate.category, name)
            if (category == FontCategory.General) continue
            assertTrue(engine.legibilityFailures(FontRole.Body, candidate).isNotEmpty(), name)
            assertTrue(engine.legibilityFailures(FontRole.Code, candidate).isNotEmpty(), name)
            assertTrue(engine.legibilityFailures(FontRole.Display, candidate).isEmpty(), name)
        }
        val bodyFaces = pairing.catalog.search(GoogleFontsQuery(role = FontRole.Body))
        assertTrue(bodyFaces.none { FontCategory.isDecorativeCutName(it.family) || FontCategory.isSmallCapsName(it.family) })
        assertTrue(bodyFaces.none { it.primaryCategory == GoogleFontCategory.Display })
    }

    @Test
    fun `decorative cuts and small caps are recognised by name`() {
        assertTrue(FontCategory.isDecorativeCutName("Big Shoulders Stencil Text"))
        assertTrue(FontCategory.isDecorativeCutName("Rock 3D"))
        assertFalse(FontCategory.isDecorativeCutName("Shadows Into Light"))
        assertFalse(FontCategory.isDecorativeCutName("Pixelify Sans"))
        assertFalse(FontCategory.isDecorativeCutName(null))
        assertTrue(FontCategory.isSmallCapsName("Cormorant SC"))
        assertFalse(FontCategory.isSmallCapsName("SC"))
        assertFalse(FontCategory.isSmallCapsName("Scada"))
    }

    @Test
    fun `condensed faces rank below normal widths for Body`() {
        val lock = mapOf(FontRole.Display to FontAnchor.GoogleFont("Fraunces"))
        for (register in PairingRegister.entries) {
            val bodies = pairing.suggest(lock, PairingOptions(register), limit = 5).map { it[FontRole.Body].candidate }
            assertTrue(bodies.all { (it.metrics.capWidthRatio ?: 1f) >= 0.7f }, "$register: ${bodies.map { it.family to it.metrics.capWidthRatio }}")
        }
    }

    @Test
    fun `different anchors get different companions instead of one default`() {
        for (role in FontRole.entries) {
            val anchors = pairing.catalog.search(GoogleFontsQuery(role = role, listedOnly = true, limit = ANCHORS))
            assertEquals(ANCHORS, anchors.size)
            for (register in listOf(PairingRegister.Balanced, PairingRegister.Distinct)) {
                val counts = HashMap<String, Int>()
                for (anchor in anchors) {
                    val kit = pairing.suggest(mapOf(role to FontAnchor.GoogleFont(anchor.family)), PairingOptions(register), limit = 1).single()
                    for (open in FontRole.entries.filter { it != role }) counts.merge("$open ${kit[open].candidate.family}", 1, Int::plus)
                }
                val (top, count) = counts.maxBy { it.value }
                assertTrue(count <= ANCHORS * 2 / 5, "$register, $role anchors: $top is the first suggestion for $count of $ANCHORS")
                assertTrue(counts.size >= ANCHORS / 2, "$register, $role anchors: only ${counts.size} different companions")
            }
        }
    }

    private companion object {
        const val ANCHORS = 30
    }
}
