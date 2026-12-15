package dev.sebastiano.ciacola.tools.fonts

import dev.sebastiano.ciacola.core.fonts.catalog.GoogleFontsCatalog
import java.io.File
import java.io.IOException
import java.net.URLDecoder
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Runs the generator offline against a fake fetcher, to check that no failure shrinks the catalog. */
class GeneratorFailureTest {
    private val revision = "0123456789abcdef0123456789abcdef01234567"
    private val dir: File = Files.createTempDirectory("catalog-generator-test").toFile()
    private val output = File(dir, "catalog.tsv")

    @AfterTest
    fun cleanUp() {
        dir.deleteRecursively()
    }

    private fun fixture(name: String): ByteArray = javaClass.getResource("/metadata/$name")!!.readBytes()

    private val font: ByteArray by lazy {
        val fonts = listOf("../../deck/src/desktopMain/resources/fonts", "deck/src/desktopMain/resources/fonts")
            .map(::File).first { it.isDirectory }
        File(fonts, "Inter-Regular.ttf").readBytes()
    }

    private fun tree(truncated: String? = "false", extraPaths: List<String> = emptyList()): ByteArray {
        val paths = listOf(
            "ofl/bitter/METADATA.pb", "ofl/bitter/Bitter[wght].ttf",
            "ofl/jetbrainsmono/METADATA.pb", "ofl/jetbrainsmono/JetBrainsMono[wght].ttf",
        ) + extraPaths
        val entries = paths.joinToString(",") { """{"path":"$it","type":"blob","size":10}""" }
        val flag = truncated?.let { ""","truncated":$it""" }.orEmpty()
        return """{"sha":"$revision","tree":[$entries]$flag}""".toByteArray()
    }

    /** A fetcher that serves the fixtures; [override] can replace or fail any path. */
    private fun fetcher(override: (String) -> ByteArray? = { null }): CatalogFetcher = CatalogFetcher { url ->
        val decoded = URLDecoder.decode(url, Charsets.UTF_8)
        val path = decoded.substringAfter("/google/fonts/$revision/", missingDelimiterValue = decoded)
        override(path) ?: when {
            decoded.contains("/git/trees/") -> tree()
            decoded == GoogleFontsCatalogGenerator.POPULARITY_URL ->
                """)]}'
                {"familyMetadataList":[{"family":"Bitter","popularity":120},{"family":"JetBrains Mono","popularity":75}]}""".toByteArray()
            path == "ofl/bitter/METADATA.pb" -> fixture("bitter.pb")
            path == "ofl/jetbrainsmono/METADATA.pb" -> fixture("jetbrainsmono.pb")
            path.endsWith(".ttf") -> font
            else -> throw IOException("HTTP 404 for $url")
        }
    }

    private fun run(fetcher: CatalogFetcher, popularity: String = "live", allowPartial: Boolean = false): GenerationReport =
        GoogleFontsCatalogGenerator(
            GeneratorOptions(revision, output, popularity = popularity, parallelism = 2, allowPartial = allowPartial),
            fetcher,
            log = {},
        ).run()

    /** Writes a good catalog first and returns its bytes. */
    private fun goodCatalog(): ByteArray {
        val report = run(fetcher())
        assertTrue(report.written, report.failures.toString())
        assertEquals(2, report.familyCount)
        return output.readBytes()
    }

    private fun assertUntouched(before: ByteArray, report: GenerationReport) {
        assertFalse(report.written)
        assertTrue(report.failures.isNotEmpty())
        assertContentEquals(before, output.readBytes(), "The catalog changed")
        assertEquals(listOf("catalog.tsv"), dir.list()!!.sorted(), "A temporary file was left behind")
    }

    @Test
    fun `a clean run writes every family atomically`() {
        goodCatalog()
        val catalog = GoogleFontsCatalog.parse(output.readText())
        assertTrue(catalog.problems.isEmpty())
        assertNotNull(catalog.family("Bitter")?.xHeightRatio)
        assertEquals(listOf("catalog.tsv"), dir.list()!!.sorted())
        // The reuse default reproduces the file.
        val before = output.readBytes()
        assertTrue(run(fetcher(), popularity = "reuse").written)
        assertContentEquals(before, output.readBytes())
    }

    @Test
    fun `a failed font download aborts and keeps the catalog`() {
        val before = goodCatalog()
        val report = run(fetcher { path -> if (path.startsWith("ofl/bitter/Bitter")) throw IOException("connection reset") else null })
        assertUntouched(before, report)
        assertTrue(report.failures.any { "ofl/bitter" in it }, report.failures.toString())
    }

    @Test
    fun `a failed metadata download aborts and keeps the catalog`() {
        val before = goodCatalog()
        val report = run(fetcher { path -> if (path == "ofl/jetbrainsmono/METADATA.pb") throw IOException("HTTP 503") else null })
        assertUntouched(before, report)
        assertTrue(report.failures.any { "ofl/jetbrainsmono" in it }, report.failures.toString())
    }

    @Test
    fun `metadata that does not parse aborts and keeps the catalog`() {
        val before = goodCatalog()
        val report = run(fetcher { path -> if (path == "ofl/bitter/METADATA.pb") "name: \"Bitter".toByteArray() else null })
        assertUntouched(before, report)
    }

    @Test
    fun `allow partial keeps the previous entry of a failed family`() {
        val before = goodCatalog()
        val report = run(
            fetcher { path -> if (path.startsWith("ofl/bitter/Bitter")) throw IOException("connection reset") else null },
            allowPartial = true,
        )
        assertTrue(report.written)
        assertEquals(2, report.familyCount)
        assertContentEquals(before, output.readBytes(), "The previous Bitter entry was not kept")
    }

    @Test
    fun `a truncated or broken tree listing aborts`() {
        val before = goodCatalog()
        for (bad in listOf(tree(truncated = "true"), tree(truncated = null), "not json".toByteArray())) {
            assertUntouched(before, run(fetcher { path -> if (path.contains("/git/trees/")) bad else null }))
        }
        assertUntouched(before, run(fetcher { path -> if (path.contains("/git/trees/")) throw IOException("HTTP 500") else null }))
    }

    @Test
    fun `popularity failures abort`() {
        val before = goodCatalog()
        val popularity = GoogleFontsCatalogGenerator.POPULARITY_URL
        assertUntouched(before, run(fetcher { path -> if (path == popularity) throw IOException("HTTP 503") else null }))
        assertUntouched(before, run(fetcher { path -> if (path == popularity) """{"familyMetadataList":[]}""".toByteArray() else null }))
        assertUntouched(before, run(fetcher { path -> if (path == popularity) "<html>".toByteArray() else null }))
    }

    @Test
    fun `reusing popularity without a catalog aborts and writes nothing`() {
        val report = run(fetcher(), popularity = "reuse")
        assertFalse(report.written)
        assertFalse(output.exists())
        assertTrue(dir.list()!!.isEmpty())
    }

    @Test
    fun `an unreadable font keeps the family and records a warning`() {
        val report = run(fetcher { path -> if (path.startsWith("ofl/bitter/Bitter")) ByteArray(64) { 7 } else null })
        assertTrue(report.written)
        assertEquals(2, report.familyCount)
        assertTrue(report.warnings.single().startsWith("ofl/bitter: the metrics extractor cannot read"), report.warnings.toString())
        val bitter = assertNotNull(GoogleFontsCatalog.parse(output.readText()).family("Bitter"))
        assertNull(bitter.xHeightRatio)
        assertEquals(100f, bitter.axis("wght")?.minValue, "The METADATA.pb axes stand in for fvar")
    }

    @Test
    fun `a font missing from the tree keeps the family and records a warning`() {
        val report = run(
            fetcher { path ->
                if (path.contains("/git/trees/")) {
                    String(tree()).replace("\"ofl/bitter/Bitter[wght].ttf\"", "\"ofl/bitter/Other.ttf\"").toByteArray()
                } else {
                    null
                }
            },
        )
        assertTrue(report.written)
        assertEquals(2, report.familyCount)
        assertTrue(report.warnings.single().contains("is not in the repository"), report.warnings.toString())
    }
}
