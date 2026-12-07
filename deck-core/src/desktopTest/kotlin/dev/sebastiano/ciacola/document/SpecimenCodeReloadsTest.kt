package dev.sebastiano.ciacola.document

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class SpecimenCodeReloadsTest {

    @AfterTest
    fun reset() {
        SpecimenCodeReloads.resetForTesting()
    }

    @Test
    fun normalRunsNeverSeeStaleDeclarations() {
        val registry = deckSpecimens { specimen("demo.a") { content {} } }
        val declaration = registry.find("demo.a")!!
        assertEquals(0, declaration.codeGeneration)
        assertNull(declaration.contentSite, "the content site is recorded in hot-reload runs only")
        val resolution = SpecimenCodeReloads.resolve(registry, "demo.a", SpecimenCodeReloads.generation)
        assertSame(declaration, assertIs<SpecimenResolution.Ready>(resolution).declaration)
        assertEquals(SpecimenResolution.Missing, SpecimenCodeReloads.resolve(registry, "demo.missing", 0))
    }

    @Test
    fun aReloadSwapsStaleDeclarationsForRebuiltOnes() {
        val old = deckSpecimens { specimen("demo.a") { content {} } }
        SpecimenCodeReloads.beginReload()
        assertEquals(0, SpecimenCodeReloads.generation, "nothing is published before the registries are rebuilt")
        val rebuilt = deckSpecimens { specimen("demo.a") { content {} } }
        assertEquals(1, rebuilt.find("demo.a")!!.codeGeneration)

        SpecimenCodeReloads.publish()
        val generation = SpecimenCodeReloads.generation
        assertEquals(1, generation)
        assertEquals(SpecimenResolution.Stale("demo.a"), SpecimenCodeReloads.resolve(old, "demo.a", generation))

        SpecimenCodeReloads.installFreshLookup { id -> rebuilt.find(id) }
        val resolution = SpecimenCodeReloads.resolve(old, "demo.a", generation)
        assertSame(rebuilt.find("demo.a"), assertIs<SpecimenResolution.Ready>(resolution).declaration)
    }

    @Test
    fun hotReloadRunsMatchAnErrorToTheSpecimenThatThrewIt() {
        SpecimenCodeReloads.isHotReloadSession = true
        val registry = registerProbeSpecimen()
        val declaration = registry.find("demo.probe")!!
        val site = declaration.contentSite!!
        assertEquals(SpecimenCodeReloadsTest::class.java.name, site.className)
        assertEquals("registerProbeSpecimen", site.methodName)

        val linkage = NoSuchMethodError("'void ${site.className}.registerProbeSpecimen\$lambda\$0(int)'")
        assertTrue(site.matches(linkage), "a missing synthetic method of the specimen names its site")
        assertFalse(site.matches(IllegalStateException("elsewhere")))

        SpecimenFailures.onMounted(declaration)
        assertSame(declaration, SpecimenFailures.attribute(linkage))
        SpecimenFailures.onUnmounted(declaration)
        assertNull(SpecimenFailures.attribute(linkage), "only on-screen specimens are candidates")
    }

    @Test
    fun failuresMatchTheCodeGenerationThatFailed() {
        val registry = deckSpecimens { specimen("demo.a") { content {} } }
        val declaration = registry.find("demo.a")!!
        SpecimenFailures.markFailed(SpecimenFailure("demo.a", declaration.codeGeneration, IllegalStateException("x")))
        assertEquals("IllegalStateException", SpecimenFailures.failureFor(declaration)?.exceptionType)

        SpecimenCodeReloads.beginReload()
        val rebuilt = deckSpecimens { specimen("demo.a") { content {} } }.find("demo.a")!!
        assertNull(SpecimenFailures.failureFor(rebuilt), "new code gets a fresh chance")
        assertTrue(SpecimenFailure("demo.a", 0, NoSuchMethodError()).isLinkageError)
    }

    private fun registerProbeSpecimen(): DeckSpecimenRegistry = deckSpecimens {
        specimen("demo.probe") { content {} }
    }
}
