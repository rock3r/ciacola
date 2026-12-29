package dev.sebastiano.ciacola.core.fonts.google

import dev.sebastiano.ciacola.core.fonts.catalog.GoogleFontFamily
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively
import kotlin.io.path.exists
import kotlin.io.path.name
import kotlin.io.path.walk
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

@OptIn(ExperimentalPathApi::class)
class GoogleFontPreviewsTest {
    private val temp: Path = Files.createTempDirectory("google-font-previews")
    private val cacheDir: Path = temp.resolve("cache")
    private val transport = FakeTransport()
    private var now = 0L

    private val inter = catalogFamily("Inter Test", "ofl/intertest")
    private val mono = catalogFamily("Mono Test", "ofl/monotest")
    private val third = catalogFamily("Third Test", "ofl/thirdtest")

    @AfterTest
    fun cleanUp() {
        temp.deleteRecursively()
    }

    private fun previews(memoryBudgetBytes: Long = GoogleFontPreviews.DEFAULT_MEMORY_BUDGET_BYTES) = GoogleFontPreviews(
        subsets = GoogleFontPreviewSubsetSource(transport),
        cacheDir = cacheDir,
        memoryBudgetBytes = memoryBudgetBytes,
        retryAfter = Duration.ofMinutes(2),
        nanoTime = { now },
    )

    /** Serves a CSS2 answer and a subset for [family], as Google Fonts does. */
    private fun serve(family: GoogleFontFamily, font: ByteArray = bundledFont("Inter-Regular.ttf")) {
        val source = GoogleFontPreviewSubsetSource(transport)
        val fontUrl = "https://fonts.gstatic.com/l/font?kit=${family.slug}&skey=0&v=v1"
        transport.files[source.cssUrl(family, GoogleFontPreviews.previewText(family))] = """
            @font-face {
              font-family: '${family.family}';
              font-style: normal;
              font-weight: 400;
              src: url($fontUrl) format('truetype');
            }
        """.trimIndent().toByteArray()
        transport.files[fontUrl] = font
    }

    @Test
    fun `a disk miss downloads, draws and keeps only the PNG`() {
        serve(inter)
        val store = previews()

        assertNull(store.cached(inter), "Nothing is cached yet.")
        val preview = assertNotNull(store.load(inter))

        assertEquals(2, transport.requests.size, "One stylesheet and one subset.")
        assertEquals(
            listOf(GoogleFontPreviewSubsetSource.FONT_HOST_URL),
            transport.preconnects.toList(),
            "The font host's connection opens while the stylesheet loads.",
        )
        assertEquals(GoogleFontPreviewRasterizer.SCALE, preview.scale)
        val file = assertNotNull(store.previewFile(inter))
        assertTrue(file.exists())
        assertEquals(cacheDir.resolve("font-previews/v2/intertest.png"), file)
        val kept = cacheDir.walk().filter { Files.isRegularFile(it) }.map { it.name }.toList()
        assertEquals(listOf("intertest.png"), kept, "Only the PNG stays on disk, never the subset font.")
    }

    @Test
    fun `warm up prepares the transport once and sends no request`() {
        val store = previews()

        repeat(3) { store.warmUp() }

        assertEquals(1, transport.warmUps.get(), "Only the first warm-up reaches the transport.")
        assertTrue(transport.requests.isEmpty(), "A warm-up made a request: ${transport.requests}")
        assertFalse(cacheDir.exists(), "A warm-up writes nothing to the cache.")
    }

    @Test
    fun `a failed warm-up is quiet and later loads still work`() {
        serve(inter)
        val failing = object : GoogleFontsTransport by transport {
            override fun warmUp() = throw IllegalStateException("No TLS provider")
        }
        val store = GoogleFontPreviews(GoogleFontPreviewSubsetSource(failing), cacheDir)

        store.warmUp()

        assertNotNull(store.load(inter))
    }

    @Test
    fun `a disk hit on a later launch needs no network`() {
        serve(inter)
        assertNotNull(previews().load(inter))
        transport.requests.clear()
        transport.files.clear()

        val nextLaunch = previews()
        assertNull(nextLaunch.memoryCached(inter), "A new launch starts with an empty memory cache.")
        val preview = assertNotNull(nextLaunch.load(inter))
        assertTrue(transport.requests.isEmpty(), "A cached preview made a request: ${transport.requests}")
        assertSame(preview, nextLaunch.memoryCached(inter), "The decoded image stays in memory.")
        assertSame(preview, nextLaunch.cached(inter))
    }

    @Test
    fun `the memory cache evicts the least recently used image`() {
        listOf(inter, mono, third).forEach { serve(it) }
        val probe = previews()
        val total = listOf(inter, mono, third).sumOf { family ->
            val bitmap = assertNotNull(probe.load(family)).bitmap
            bitmap.width.toLong() * bitmap.height * 4
        }
        // Room for any two of the three previews, not for all three.
        val store = previews(memoryBudgetBytes = total - 1)

        assertNotNull(store.load(inter))
        assertNotNull(store.load(mono))
        assertNotNull(store.memoryCached(inter)) // Touch Inter Test, so Mono Test is now the eldest.
        assertNotNull(store.load(third))

        assertNotNull(store.memoryCached(inter))
        assertNull(store.memoryCached(mono), "The least recently used preview stays in memory.")
        assertNotNull(store.memoryCached(third))
        transport.requests.clear()
        assertNotNull(store.load(mono), "An evicted preview comes back from disk.")
        assertTrue(transport.requests.isEmpty())
    }

    @Test
    fun `offline, an uncached family falls back quietly and is not asked for again soon`() {
        val store = previews()
        transport.failing += GoogleFontPreviewSubsetSource(transport).cssUrl(inter, GoogleFontPreviews.previewText(inter))

        assertNull(store.load(inter))
        assertNull(store.load(inter))
        assertEquals(1, transport.requests.size, "The second call within the retry delay went to the network.")
        assertFalse(cacheDir.resolve("font-previews/v2/intertest.png").exists())

        // Back online after the delay: the next call downloads it.
        transport.failing.clear()
        serve(inter)
        now += Duration.ofMinutes(3).toNanos()
        assertNotNull(store.load(inter))
    }

    @Test
    fun `a family that cannot show its name falls back to plain text without retrying`() {
        serve(inter, font = ByteArray(32))
        val store = previews()

        assertNull(store.load(inter))
        now += Duration.ofHours(1).toNanos()
        assertNull(store.load(inter))
        assertEquals(2, transport.requests.size, "A family that cannot be previewed was fetched again.")
    }

    @Test
    fun `a family that Google Fonts does not serve falls back to plain text`() {
        transport.statuses[GoogleFontPreviewSubsetSource(transport).cssUrl(inter, GoogleFontPreviews.previewText(inter))] = 400
        assertNull(previews().load(inter))
    }

    @Test
    fun `a family without weight 400 shows a preview in its closest weight`() {
        // Google Fonts answers 400 for Sunflower with no weight, because it has no weight 400.
        val sunflower = catalogFamily("Sunflower", "ofl/sunflower").copy(weights = listOf(300, 500, 700))
        val buda = catalogFamily("Buda", "ofl/buda").copy(weights = listOf(300))
        val endpoint = "https://fonts.googleapis.com/css2"
        val fontUrl = "https://fonts.gstatic.com/l/font?kit=light"
        val css = "@font-face { src: url($fontUrl) format('truetype'); }".toByteArray()
        transport.statuses["$endpoint?family=Sunflower&text=Sunflower"] = 400
        transport.statuses["$endpoint?family=Buda&text=Buda"] = 400
        transport.files["$endpoint?family=Sunflower:wght@300&text=Sunflower"] = css
        transport.files["$endpoint?family=Buda:wght@300&text=Buda"] = css
        transport.files[fontUrl] = bundledFont("Inter-Regular.ttf")
        val store = previews()

        assertNotNull(store.load(sunflower))
        assertNotNull(store.load(buda))
    }

    @Test
    fun `a login page in place of the stylesheet or the font is asked for again later`() {
        val loginPage = "\n<!DOCTYPE html><html><body>Sign in to the network</body></html>".toByteArray()
        serve(inter)
        val stylesheet = GoogleFontPreviewSubsetSource(transport).cssUrl(inter, GoogleFontPreviews.previewText(inter))
        val fontUrl = transport.files.keys.single { it != stylesheet }
        for (address in listOf(stylesheet, fontUrl)) {
            serve(inter)
            transport.files[address] = loginPage
            cacheDir.deleteRecursively()
            val store = previews()

            assertNull(store.load(inter))

            // Signed in: the next call after the retry delay downloads it.
            serve(inter)
            now += Duration.ofMinutes(3).toNanos()
            assertNotNull(store.load(inter), "No preview after a login page at $address.")
        }
    }

    @Test
    fun `a damaged PNG on disk is replaced`() {
        serve(inter)
        Files.createDirectories(cacheDir.resolve("font-previews/v2"))
        Files.write(cacheDir.resolve("font-previews/v2/intertest.png"), "not a png".toByteArray())
        val store = previews()

        assertNull(store.cached(inter))
        assertNotNull(store.load(inter))
        assertNotNull(GoogleFontPreviews.decode(Files.readAllBytes(cacheDir.resolve("font-previews/v2/intertest.png"))))
    }

    @Test
    fun `a PNG from an older drawing format is not used`() {
        serve(inter)
        val old = cacheDir.resolve("font-previews/intertest.png")
        Files.createDirectories(old.parent)
        Files.write(old, GoogleFontPreviewRasterizer.rasterize(bundledFont("Inter-Regular.ttf"), "Old")!!)

        assertNull(previews().cached(inter), "A PNG outside the current format folder was used.")
    }

    @Test
    fun `the stylesheet address asks for the family name only`() {
        val source = GoogleFontPreviewSubsetSource(transport)
        assertEquals(
            "https://fonts.googleapis.com/css2?family=Roboto+Slab&text=Roboto%20Slab",
            source.cssUrl(catalogFamily("Roboto Slab", "apache/robotoslab"), "Roboto Slab"),
        )
        val italicOnly = catalogFamily("Only Italic", "ofl/onlyitalic").copy(hasUpright = false)
        assertEquals(
            "https://fonts.googleapis.com/css2?family=Only+Italic:ital@1&text=A%26B",
            source.cssUrl(italicOnly, "A&B"),
        )
    }

    @Test
    fun `only a TrueType file on fonts gstatic com is downloaded`() {
        val css = """
            @font-face { src: url(https://evil.example/font.ttf) format('truetype'); }
            @font-face { src: url(https://fonts.gstatic.com/s/x.woff2) format('woff2'); }
            @font-face { src: url(http://fonts.gstatic.com/l/font?kit=a) format('truetype'); }
            @font-face { src: url(https://fonts.gstatic.com/l/font?kit=b&v=1) format('truetype'); }
        """.trimIndent()
        assertEquals("https://fonts.gstatic.com/l/font?kit=b&v=1", GoogleFontPreviewSubsetSource.fontUrlIn(css))
        assertNull(GoogleFontPreviewSubsetSource.fontUrlIn("@font-face { src: url(https://evil.example/a.ttf) format('truetype'); }"))
    }

    @Test
    fun `scrolling many families adds nothing to Compose's typeface cache`() {
        val families = (1..8).map { catalogFamily("Family $it", "ofl/family$it") }
        families.forEach { serve(it) }
        val before = globalTypefaceCacheKeys()
        val store = previews()
        families.forEach { assertNotNull(store.load(it)) }
        assertEquals(before, globalTypefaceCacheKeys())
    }
}
