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
        assertEquals(SpecimenCodeReloadsTest::class.java.name.substringBefore('$'), site.className.substringBefore('$'))
        assertTrue(site.methodName.startsWith("registerProbeSpecimen"), site.methodName)

        val linkage = NoSuchMethodError("'void ${site.className}.${site.methodName}\$0(int)'")
        assertTrue(site.namedBy(linkage), "a missing synthetic method of the specimen names its site")
        assertFalse(site.namedBy(IllegalStateException("elsewhere")))

        SpecimenFailures.onMounted(declaration)
        assertSame(declaration, SpecimenFailures.attribute(linkage))
        SpecimenFailures.onUnmounted(declaration)
        assertNull(SpecimenFailures.attribute(linkage), "only on-screen specimens are candidates")
    }

    @Test
    fun twoSpecimensFromOneBuilderAreToldApartByTheirLambdaNames() {
        val first = declarationAt("demo.first", method = "buildDemoSpecimens\$lambda\$0", line = 20)
        val second = declarationAt("demo.second", method = "buildDemoSpecimens\$lambda\$1", line = 40)
        SpecimenFailures.onMounted(first)
        SpecimenFailures.onMounted(second)

        val fromSecond = errorAt(frame(DEMO_CLASS, "buildDemoSpecimens\$lambda\$1\$0", 44))
        assertSame(second, SpecimenFailures.attribute(fromSecond))
        val fromFirst = errorAt(frame(DEMO_CLASS, "buildDemoSpecimens\$lambda\$0\$0\$2", 23))
        assertSame(first, SpecimenFailures.attribute(fromFirst))

        // `$lambda$1` must not claim `$lambda$10`.
        val tenth = declarationAt("demo.tenth", method = "buildDemoSpecimens\$lambda\$10", line = 200)
        SpecimenFailures.onMounted(tenth)
        assertSame(tenth, SpecimenFailures.attribute(errorAt(frame(DEMO_CLASS, "buildDemoSpecimens\$lambda\$10\$0", 204))))
    }

    @Test
    fun hoistedContentLambdasAreMatchedByFileAndLine() {
        val first = declarationAt("demo.first", method = "buildDemoSpecimens\$lambda\$0", line = 20)
        val second = declarationAt("demo.second", method = "buildDemoSpecimens\$lambda\$1", line = 40)
        SpecimenFailures.onMounted(first)
        SpecimenFailures.onMounted(second)
        val singletons = "dev.demo.ComposableSingletons\$DemoSpecimensKt"
        assertSame(second, SpecimenFailures.attribute(errorAt(frame(singletons, "lambda_12\$lambda\$0", 42))))
        assertSame(first, SpecimenFailures.attribute(errorAt(frame(singletons, "lambda_11\$lambda\$0", 22))))
    }

    @Test
    fun anErrorThatPointsAtTwoSpecimensMarksNeither() {
        val first = declarationAt("demo.first", method = "buildDemoSpecimens\$lambda\$0", line = 20)
        val second = declarationAt("demo.second", method = "buildDemoSpecimens\$lambda\$1", line = 40)
        SpecimenFailures.onMounted(first)
        SpecimenFailures.onMounted(second)
        val both = errorAt(
            frame(DEMO_CLASS, "buildDemoSpecimens\$lambda\$1\$0", 44),
            frame(DEMO_CLASS, "buildDemoSpecimens\$lambda\$0\$0", 22),
        )
        assertNull(SpecimenFailures.attribute(both))
        assertNull(SpecimenFailures.attribute(errorAt(frame("dev.demo.OtherKt", "helper", 3))), "no match, no card")
        // JVM lambda wrapper classes are shared by every lambda of a file and match nothing.
        assertNull(SpecimenFailures.attribute(errorAt(frame("$DEMO_CLASS\$\$Lambda/0x01", "invoke", -1))))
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

    @Test
    fun retryForgetsFailuresButKeepsTrackingSpecimensThatAreStillOnScreen() {
        val declaration = declarationAt("demo.kept", "build\$lambda\$1", 10)
        SpecimenFailures.onMounted(declaration)
        SpecimenFailures.markFailed(SpecimenFailure("demo.kept", declaration.codeGeneration, IllegalStateException("x")))

        SpecimenFailures.clear() // What Retry does.

        assertNull(SpecimenFailures.failureFor(declaration))
        assertEquals(listOf(declaration), SpecimenFailures.mounted, "the view is still on screen")
        val error = errorAt(frame(DEMO_CLASS, "build\$lambda\$1\$0", 12))
        assertSame(declaration, SpecimenFailures.attribute(error), "a failure after Retry still finds its specimen")

        SpecimenFailures.onUnmounted(declaration)
        assertTrue(SpecimenFailures.mounted.isEmpty())
    }

    private fun registerProbeSpecimen(): DeckSpecimenRegistry = deckSpecimens {
        specimen("demo.probe") { content {} }
    }

    private fun declarationAt(id: String, method: String, line: Int): SpecimenDeclaration =
        deckSpecimens { specimen(id) { content {} } }.find(id)!!
            .copy(contentSite = SpecimenContentSite(DEMO_CLASS, method, "DemoSpecimens.kt", line))

    private fun frame(className: String, method: String, line: Int) =
        StackTraceElement(className, method, "DemoSpecimens.kt", line)

    private fun errorAt(vararg frames: StackTraceElement) =
        IllegalStateException("boom").apply { stackTrace = arrayOf(*frames) }

    private companion object {
        const val DEMO_CLASS = "dev.demo.DemoSpecimensKt"
    }
}
