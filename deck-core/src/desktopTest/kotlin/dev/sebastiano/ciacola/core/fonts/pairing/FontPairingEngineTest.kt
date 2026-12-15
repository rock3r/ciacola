package dev.sebastiano.ciacola.core.fonts.pairing

import dev.sebastiano.ciacola.core.fonts.FontMetrics
import dev.sebastiano.ciacola.core.fonts.FontSubStyle
import dev.sebastiano.ciacola.core.fonts.VariationAxisRange
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FontPairingEngineTest {

    private fun repoDir(path: String): File =
        listOf(File(path), File("../$path")).firstOrNull { it.isDirectory } ?: error("Could not locate $path")

    private val bundled: List<PairingCandidate> by lazy {
        PairingCandidates.fromDirectory(repoDir("deck/src/desktopMain/resources/fonts"))
    }
    private val engine by lazy { FontPairingEngine(bundled) }

    private fun family(name: String): PairingCandidate = bundled.single { it.family == name }

    private fun assertValidKit(kit: PairingKit, request: PairingRequest) {
        assertEquals(FontRole.entries.toSet(), kit.choices.keys)
        for ((role, locked) in request.locks) {
            assertEquals(locked.key, kit[role].candidate.key, "Locked $role was replaced")
            assertTrue(kit[role].locked)
            assertTrue(kit[role].rationale.isEmpty())
        }
        for (role in request.openRoles) {
            val choice = kit[role]
            assertTrue(!choice.locked)
            assertEquals(emptyList(), engine.legibilityFailures(role, choice.candidate, request.allowSpecialists), "$role ${choice.candidate.family}")
            assertTrue(choice.rationale.isNotEmpty(), "$role has no rationale")
            assertTrue(choice.rationale.all { it.isNotBlank() && it.length <= 100 }, choice.rationale.toString())
        }
        assertEquals(true, kit[FontRole.Code].candidate.metrics.isMono)
    }

    @Test
    fun `bundled fonts load as one candidate per family`() {
        val families = bundled.map { it.family }
        assertEquals(families.distinct(), families)
        assertTrue(listOf("Inter", "JetBrains Mono", "Hanken Grotesk", "Montserrat", "Roboto").all { it in families }, families.toString())

        val jetBrainsMono = family("JetBrains Mono")
        assertEquals(8, jetBrainsMono.weightCount)
        assertTrue(jetBrainsMono.hasItalic)
        val hanken = family("Hanken Grotesk")
        assertTrue(hanken.isVariable)
        assertTrue(hanken.hasItalic)
        assertEquals(9, hanken.weightCount)
        assertEquals(false, family("Inter").metrics.isItalic)
    }

    @Test
    fun `locking any one role returns complete kits with valid stage legibility`() {
        val locks = mapOf(
            FontRole.Display to family("Inter"),
            FontRole.Body to family("Hanken Grotesk"),
            FontRole.Code to family("JetBrains Mono"),
        )
        for (register in PairingRegister.entries) {
            for ((role, font) in locks) {
                val request = PairingRequest(mapOf(role to font), register)
                val kits = engine.suggest(request, limit = 3)
                assertTrue(kits.isNotEmpty(), "No kit for $role=${font.family} in $register")
                kits.forEach { assertValidKit(it, request) }
            }
        }
    }

    @Test
    fun `locking any two roles fills the remaining one`() {
        val fonts = mapOf(
            FontRole.Display to family("Montserrat"),
            FontRole.Body to family("Plus Jakarta Sans"),
            FontRole.Code to family("JetBrains Mono"),
        )
        for (open in FontRole.entries) {
            val request = PairingRequest(fonts - open)
            val kit = assertNotNull(engine.suggest(request).firstOrNull(), "No kit with $open open")
            assertValidKit(kit, request)
        }
    }

    @Test
    fun `locking the suggested companions keeps the rest of the kit`() {
        for (role in FontRole.entries) {
            val anchor = when (role) {
                FontRole.Display -> family("Roboto")
                FontRole.Body -> family("Google Sans")
                FontRole.Code -> family("JetBrains Mono")
            }
            val first = engine.suggest(PairingRequest(mapOf(role to anchor))).first()
            val open = FontRole.entries.filter { it != role }
            for (relock in open) {
                val remaining = open.single { it != relock }
                val request = PairingRequest(mapOf(role to anchor, relock to first[relock].candidate))
                val second = engine.suggest(request).first()
                assertEquals(first[remaining].candidate.key, second[remaining].candidate.key, "Anchor $role, relocked $relock")
            }
        }
    }

    @Test
    fun `pair scores are symmetric so it does not matter which role is locked`() {
        for (register in PairingRegister.entries) {
            for (a in bundled) for (b in bundled) {
                for (roleA in FontRole.entries) for (roleB in FontRole.entries) {
                    if (roleA == roleB) continue
                    assertEquals(
                        engine.pairScore(roleA, a, roleB, b, register),
                        engine.pairScore(roleB, b, roleA, a, register),
                        "${a.family}/${b.family} $roleA/$roleB $register",
                    )
                }
            }
        }
    }

    @Test
    fun `a local file can be locked and a locked font is honored even when it fails a gate`() {
        val local = assertNotNull(PairingCandidates.local(File(repoDir("examples/shared/src/commonMain/composeResources/font"), "Inter-Bold.ttf")))
        assertEquals(CandidateSource.Local, local.source)
        assertEquals("Inter", local.family)
        val localRequest = PairingRequest(mapOf(FontRole.Display to local))
        assertValidKit(engine.suggest(localRequest).first(), localRequest)

        val handwriting = family("Nanum Pen")
        val request = PairingRequest(mapOf(FontRole.Body to handwriting))
        val kit = engine.suggest(request).first()
        assertEquals(handwriting.key, kit[FontRole.Body].candidate.key)
        assertTrue(kit[FontRole.Body].legibilityWarnings.isNotEmpty())
        assertValidKit(kit, request)
    }

    @Test
    fun `specialist and symbol families are never suggested for body or code`() {
        for (register in PairingRegister.entries) {
            for (kit in engine.suggest(PairingRequest(mapOf(FontRole.Display to family("Inter")), register), limit = 20)) {
                for (role in listOf(FontRole.Body, FontRole.Code)) {
                    assertEquals(FontCategory.General, kit[role].candidate.category)
                }
                assertNotEquals(FontSubStyle.Symbol, kit[FontRole.Display].candidate.metrics.subStyle)
            }
        }
        assertTrue(engine.legibilityFailures(FontRole.Display, family("Noto Emoji")).isNotEmpty())
    }

    @Test
    fun `registers differ and distinct avoids overused defaults`() {
        val lockCode = mapOf(FontRole.Code to family("JetBrains Mono"))
        val kits = PairingRegister.entries.associateWith { engine.suggest(PairingRequest(lockCode, it)).first() }
        fun suggested(register: PairingRegister) = listOf(FontRole.Display, FontRole.Body).map { kits.getValue(register)[it].candidate }

        val familiar = suggested(PairingRegister.Familiar)
        val balanced = suggested(PairingRegister.Balanced)
        val distinct = suggested(PairingRegister.Distinct)
        assertNotEquals(familiar.map { it.key }, balanced.map { it.key })
        assertNotEquals(familiar.map { it.key }, distinct.map { it.key })
        assertTrue(familiar.any { it.overuse >= 0.5f }, "Familiar should keep a well-known default: $familiar")
        assertTrue(distinct.all { it.overuse < 0.5f }, "Distinct should avoid overused defaults: ${distinct.map { it.family }}")
        assertTrue(balanced.sumOf { it.overuse.toDouble() } < familiar.sumOf { it.overuse.toDouble() })
        assertTrue(distinct.all { it.isVariable })
    }

    @Test
    fun `an explicitly locked overused font is honored in every register`() {
        for (register in PairingRegister.entries) {
            val kit = engine.suggest(PairingRequest(mapOf(FontRole.Display to family("Roboto")), register)).first()
            assertEquals("Roboto", kit[FontRole.Display].candidate.family)
        }
    }

    @Test
    fun `variable fonts are preferred over otherwise identical static fonts`() {
        val metrics = FontMetrics(
            familyName = "Body",
            weightClass = 400,
            xHeightRatio = 0.72f,
            capWidthRatio = 0.9f,
            contrastRatio = 0.1f,
            serifScore = 0f,
            isMono = false,
            subStyle = FontSubStyle.Sans,
            hasLatinCoverage = true,
        )
        val staticBody = PairingCandidate("Static Body", metrics, weights = setOf(400, 500, 600, 700), hasItalic = true)
        val variableBody = PairingCandidate(
            "Variable Body",
            metrics.copy(variationAxes = listOf(VariationAxisRange("wght", 400f, 400f, 700f))),
            weights = emptySet(),
            hasItalic = true,
        )
        assertEquals(staticBody.weightCount, variableBody.weightCount)
        val mono = PairingCandidate(
            "Mono",
            metrics.copy(isMono = true, subStyle = FontSubStyle.Mono),
            weights = setOf(400, 700),
            hasItalic = true,
        )
        val engine = FontPairingEngine(listOf(staticBody, variableBody, mono))
        for (register in PairingRegister.entries) {
            val kit = engine.suggest(PairingRequest(mapOf(FontRole.Code to mono), register), limit = 1).first()
            assertEquals("Variable Body", kit[FontRole.Body].candidate.family, register.name)
        }
    }

    @Test
    fun `shuffle never repeats a companion and reset starts over`() {
        val request = PairingRequest(mapOf(FontRole.Code to family("JetBrains Mono")))
        val session = engine.session(request, seed = 42L)
        val rounds = generateSequence { session.next().takeIf { it.kit != null } }.take(50).toList()
        assertTrue(rounds.size >= 3, "Expected at least three rounds, got ${rounds.size}")
        for (role in request.openRoles) {
            val shown = rounds.map { it.kit!![role].candidate.key }
            assertEquals(shown.distinct(), shown, "$role repeated a companion")
        }
        rounds.forEach { assertValidKit(it.kit!!, request) }
        assertEquals(rounds.indices.toList(), rounds.map { it.index })

        val exhausted = session.next()
        assertNull(exhausted.kit)
        assertTrue(exhausted.exhaustedRoles.isNotEmpty())

        session.reset()
        assertEquals(0, session.roundCount)
        assertEquals(rounds.first().kit, session.next().kit)
    }

    @Test
    fun `shuffles with the same seed are identical`() {
        val request = PairingRequest(mapOf(FontRole.Body to family("Hanken Grotesk")), PairingRegister.Distinct)
        fun sequence(seed: Long): List<PairingKit?> {
            val session = engine.session(request, seed)
            return List(6) { session.next().kit }
        }
        assertEquals(sequence(7L), sequence(7L))
        val first = engine.suggest(request, limit = 1).first()
        assertEquals(first, engine.session(request, seed = 99L).next().kit)
    }

    @Test
    fun `a request must lock one or two roles`() {
        assertFailsWith<IllegalArgumentException> { PairingRequest(emptyMap()) }
        assertFailsWith<IllegalArgumentException> {
            PairingRequest(FontRole.entries.associateWith { family("JetBrains Mono") })
        }
    }
}
