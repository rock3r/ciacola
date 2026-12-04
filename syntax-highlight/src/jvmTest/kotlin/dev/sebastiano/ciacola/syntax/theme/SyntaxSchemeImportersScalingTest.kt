package dev.sebastiano.ciacola.syntax.theme

import dev.sebastiano.ciacola.syntax.SyntaxTokenKind
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.DurationUnit
import kotlin.time.TimeSource

/**
 * Guards the scheme importers against super-linear blow-ups by timing inputs of N, 4N and 8N entries.
 * It runs on the JVM only: the importers are common code, so their complexity is the same on every
 * target, while wall-clock times on Kotlin/JS under a busy CI runner are too noisy to compare (#382).
 */
class SyntaxSchemeImportersScalingTest {
    @Test
    fun parsersScaleLinearlyOnLargeInputs() {
        // Warm up bundled scheme lazy initialization before exercising parsers
        assertTrue(SyntaxColorSchemes.intelliJ.isNotEmpty())
        assertTrue(SyntaxColorSchemes.gitHub.isNotEmpty())

        fun buildXml(count: Int): String = buildString {
            append("<scheme name=\"Large\" parent_scheme=\"Darcula\"><attributes>")
            repeat(count) { i ->
                append("<option name=\"OPT_$i\"><value><option name=\"FOREGROUND\" value=\"abcdef\"/></value></option>")
            }
            append("</attributes></scheme>")
        }

        fun buildJsonc(count: Int): String = buildString {
            append("{\n\"name\":\"LargeVS\",\n\"type\":\"dark\",\n\"colors\":{\"editor.background\":\"#000000\",\"editor.foreground\":\"#FFFFFF\"},\n\"tokenColors\":[\n")
            repeat(count) { i ->
                append("/* comment $i */ {\"scope\":\"meta.custom.$i\",\"settings\":{\"foreground\":\"#abcdef\"}},\n")
            }
            append("{\"scope\":\"keyword\",\"settings\":{\"foreground\":\"#ff7b72\"}}\n]}")
        }

        val xmlN = buildXml(500)
        val xml4N = buildXml(2_000)
        val xml8N = buildXml(4_000)
        val jsonN = buildJsonc(500)
        val json4N = buildJsonc(2_000)
        val json8N = buildJsonc(4_000)
        val manyEntities = "<scheme name=\"" + "&amp;".repeat(20_000) + "\" parent_scheme=\"Darcula\"/>"
        val manyDoctypeComments = buildString {
            append("<!DOCTYPE scheme [")
            repeat(2_000) { i -> append("<!-- comment $i -->") }
            append("]><scheme name=\"ManyComments\" parent_scheme=\"Darcula\"/>")
        }

        // Warm up XML/JSONC parsers, TextMate indexer, entity decoder, and DOCTYPE scanner so
        // classloading and JIT tier-up happen outside the timed scaling measurements.
        repeat(6) {
            assertNotNull(SyntaxSchemeImporters.importIntelliJXml(xmlN))
            assertEquals("#FF7B72", SyntaxSchemeImporters.importVsCodeJson(jsonN).foregroundFor(SyntaxTokenKind.Keyword).toHexRgb())
        }
        repeat(2) {
            assertNotNull(SyntaxSchemeImporters.importIntelliJXml(xml4N))
            assertNotNull(SyntaxSchemeImporters.importIntelliJXml(xml8N))
            assertEquals("#FF7B72", SyntaxSchemeImporters.importVsCodeJson(json4N).foregroundFor(SyntaxTokenKind.Keyword).toHexRgb())
            assertEquals("#FF7B72", SyntaxSchemeImporters.importVsCodeJson(json8N).foregroundFor(SyntaxTokenKind.Keyword).toHexRgb())
            assertEquals(20_000, SyntaxSchemeImporters.importIntelliJXml(manyEntities).name.length)
            assertEquals("#CC7832", SyntaxSchemeImporters.importIntelliJXml(manyDoctypeComments).foregroundFor(SyntaxTokenKind.Keyword).toHexRgb())
        }

        val sampleCount = 7
        val xmlNSamples = ArrayList<Duration>(sampleCount)
        val xml4NSamples = ArrayList<Duration>(sampleCount)
        val xml8NSamples = ArrayList<Duration>(sampleCount)
        val jsonNSamples = ArrayList<Duration>(sampleCount)
        val json4NSamples = ArrayList<Duration>(sampleCount)
        val json8NSamples = ArrayList<Duration>(sampleCount)
        val entitySamples = ArrayList<Duration>(sampleCount)
        val doctypeSamples = ArrayList<Duration>(sampleCount)

        repeat(sampleCount) {
            var start = TimeSource.Monotonic.markNow()
            assertNotNull(SyntaxSchemeImporters.importIntelliJXml(xmlN))
            xmlNSamples += start.elapsedNow()

            start = TimeSource.Monotonic.markNow()
            assertNotNull(SyntaxSchemeImporters.importIntelliJXml(xml4N))
            xml4NSamples += start.elapsedNow()

            start = TimeSource.Monotonic.markNow()
            assertNotNull(SyntaxSchemeImporters.importIntelliJXml(xml8N))
            xml8NSamples += start.elapsedNow()

            start = TimeSource.Monotonic.markNow()
            assertEquals("#FF7B72", SyntaxSchemeImporters.importVsCodeJson(jsonN).foregroundFor(SyntaxTokenKind.Keyword).toHexRgb())
            jsonNSamples += start.elapsedNow()

            start = TimeSource.Monotonic.markNow()
            assertEquals("#FF7B72", SyntaxSchemeImporters.importVsCodeJson(json4N).foregroundFor(SyntaxTokenKind.Keyword).toHexRgb())
            json4NSamples += start.elapsedNow()

            start = TimeSource.Monotonic.markNow()
            assertEquals("#FF7B72", SyntaxSchemeImporters.importVsCodeJson(json8N).foregroundFor(SyntaxTokenKind.Keyword).toHexRgb())
            json8NSamples += start.elapsedNow()

            start = TimeSource.Monotonic.markNow()
            assertEquals(20_000, SyntaxSchemeImporters.importIntelliJXml(manyEntities).name.length)
            entitySamples += start.elapsedNow()

            start = TimeSource.Monotonic.markNow()
            assertEquals("#CC7832", SyntaxSchemeImporters.importIntelliJXml(manyDoctypeComments).foregroundFor(SyntaxTokenKind.Keyword).toHexRgb())
            doctypeSamples += start.elapsedNow()
        }

        fun List<Duration>.stats(): Triple<Duration, Duration, Duration> {
            val sorted = sorted()
            return Triple(sorted.first(), sorted[sorted.size / 2], sorted.last())
        }

        val xmlNStats = xmlNSamples.stats()
        val xml4NStats = xml4NSamples.stats()
        val xml8NStats = xml8NSamples.stats()
        val jsonNStats = jsonNSamples.stats()
        val json4NStats = json4NSamples.stats()
        val json8NStats = json8NSamples.stats()
        val entityStats = entitySamples.stats()
        val doctypeStats = doctypeSamples.stats()

        val summary = buildString {
            append("xml500=(${xmlNStats.first}/${xmlNStats.second}/${xmlNStats.third}), ")
            append("xml2000=(${xml4NStats.first}/${xml4NStats.second}/${xml4NStats.third}), ")
            append("xml4000=(${xml8NStats.first}/${xml8NStats.second}/${xml8NStats.third}), ")
            append("json500=(${jsonNStats.first}/${jsonNStats.second}/${jsonNStats.third}), ")
            append("json2000=(${json4NStats.first}/${json4NStats.second}/${json4NStats.third}), ")
            append("json4000=(${json8NStats.first}/${json8NStats.second}/${json8NStats.third}), ")
            append("entities20k=(${entityStats.first}/${entityStats.second}/${entityStats.third}), ")
            append("doctype2k=(${doctypeStats.first}/${doctypeStats.second}/${doctypeStats.third})")
        }

        val singleBudgetMs = 500.0
        val xmlNMinMs = xmlNStats.first.toDouble(DurationUnit.MILLISECONDS)
        val xml4NMinMs = xml4NStats.first.toDouble(DurationUnit.MILLISECONDS)
        val xml8NMinMs = xml8NStats.first.toDouble(DurationUnit.MILLISECONDS)
        val xml4NMedMs = xml4NStats.second.toDouble(DurationUnit.MILLISECONDS)
        val xml8NMedMs = xml8NStats.second.toDouble(DurationUnit.MILLISECONDS)
        assertTrue(xml4NMedMs < singleBudgetMs, "4N XML import median ${xml4NMedMs}ms exceeded ${singleBudgetMs}ms ($summary)")
        assertTrue(xml8NMedMs < singleBudgetMs, "8N XML import median ${xml8NMedMs}ms exceeded ${singleBudgetMs}ms ($summary)")
        assertTrue(
            xml4NMinMs <= maxOf(xmlNMinMs * 8.0, 15.0),
            "XML 4N scaling super-linear: N=${xmlNMinMs}ms, 4N=${xml4NMinMs}ms ($summary)",
        )
        assertTrue(
            xml8NMinMs <= maxOf(xmlNMinMs * 16.0, 20.0),
            "XML 8N scaling super-linear: N=${xmlNMinMs}ms, 8N=${xml8NMinMs}ms ($summary)",
        )

        val jsonNMinMs = jsonNStats.first.toDouble(DurationUnit.MILLISECONDS)
        val json4NMinMs = json4NStats.first.toDouble(DurationUnit.MILLISECONDS)
        val json8NMinMs = json8NStats.first.toDouble(DurationUnit.MILLISECONDS)
        val json4NMedMs = json4NStats.second.toDouble(DurationUnit.MILLISECONDS)
        val json8NMedMs = json8NStats.second.toDouble(DurationUnit.MILLISECONDS)
        assertTrue(json4NMedMs < singleBudgetMs, "4N JSONC import median ${json4NMedMs}ms exceeded ${singleBudgetMs}ms ($summary)")
        assertTrue(json8NMedMs < singleBudgetMs, "8N JSONC import median ${json8NMedMs}ms exceeded ${singleBudgetMs}ms ($summary)")
        assertTrue(
            json4NMinMs <= maxOf(jsonNMinMs * 8.0, 15.0),
            "JSONC 4N scaling super-linear: N=${jsonNMinMs}ms, 4N=${json4NMinMs}ms ($summary)",
        )
        assertTrue(
            json8NMinMs <= maxOf(jsonNMinMs * 16.0, 20.0),
            "JSONC 8N scaling super-linear: N=${jsonNMinMs}ms, 8N=${json8NMinMs}ms ($summary)",
        )

        val entMedMs = entityStats.second.toDouble(DurationUnit.MILLISECONDS)
        assertTrue(entMedMs < singleBudgetMs, "20k XML entities median ${entMedMs}ms exceeded ${singleBudgetMs}ms ($summary)")

        val docMedMs = doctypeStats.second.toDouble(DurationUnit.MILLISECONDS)
        assertTrue(docMedMs < singleBudgetMs, "2k DOCTYPE comments median ${docMedMs}ms exceeded ${singleBudgetMs}ms ($summary)")
    }
}
