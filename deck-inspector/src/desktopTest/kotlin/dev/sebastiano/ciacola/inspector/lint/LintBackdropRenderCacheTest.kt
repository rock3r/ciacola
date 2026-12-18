package dev.sebastiano.ciacola.inspector.lint

import androidx.compose.ui.geometry.Rect
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.ImageFillSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.inspector.insights.InsightsIgnoreStore
import java.awt.image.BufferedImage
import java.nio.IntBuffer
import java.nio.file.Files
import java.nio.file.Path
import javax.imageio.ImageIO
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

class LintBackdropRenderCacheTest {

    private val width = 48
    private val height = 27

    private fun decoded(entry: LintBackdropRenderCache.Entry): IntArray {
        val out = IntBuffer.allocate(width * height)
        entry.decodeInto(out)
        return out.array()
    }

    @Test
    fun `stored pixels come back unchanged, with runs, single pixels and both mixed`() {
        val random = Random(7)
        val patterns = listOf(
            IntArray(width * height) { 0xFF102030.toInt() },
            IntArray(width * height) { random.nextInt() },
            IntArray(width * height) { i -> if ((i / 5) % 2 == 0) 0xFF000000.toInt() else random.nextInt() },
            IntArray(width * height) { i -> if (i % 3 == 0) 1 else 2 },
        )
        val cache = LintBackdropRenderCache(maxBytes = 1L shl 20)
        val bounds = mapOf("title" to Rect(1f, 2f, 3f, 4f))
        patterns.forEachIndexed { i, pixels ->
            cache.put(i, IntBuffer.wrap(pixels), width, height, bounds)
            val entry = assertNotNull(cache.get(i))
            assertTrue(pixels.contentEquals(decoded(entry)), "pattern $i")
            assertEquals(bounds, entry.glyphBoundsByNodeId)
        }
        assertNull(cache.get("missing"))
        assertEquals(patterns.size, cache.stats().hits)
        assertEquals(1, cache.stats().misses)
    }

    @Test
    fun `the cache drops the least recently used renders to stay within its budget`() {
        val random = Random(11)
        // Pixels without runs cost about 4 bytes each, so three renders fit and a fourth does not.
        val oneRender = width * height * 4L
        val cache = LintBackdropRenderCache(maxBytes = oneRender * 3 + oneRender / 2)
        repeat(3) { key -> cache.put(key, IntBuffer.wrap(IntArray(width * height) { random.nextInt() }), width, height, emptyMap()) }
        assertNotNull(cache.get(0)) // 0 becomes the most recently used.
        cache.put(3, IntBuffer.wrap(IntArray(width * height) { random.nextInt() }), width, height, emptyMap())
        assertNull(cache.get(1), "the least recently used render is dropped")
        assertNotNull(cache.get(0))
        assertNotNull(cache.get(3))
        assertTrue(cache.stats().bytes <= oneRender * 3 + oneRender / 2)
    }

    private fun writeSolidPng(path: Path, argb: Int) {
        val img = BufferedImage(64, 36, BufferedImage.TYPE_INT_ARGB)
        for (y in 0 until img.height) for (x in 0 until img.width) img.setRGB(x, y, argb)
        ImageIO.write(img, "png", path.toFile())
    }

    private fun deck(textColor: String) = DeckDocument(
        id = "render-cache-deck",
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
        defaultTheme = "dark",
        slides = listOf(
            SlideSpec(
                id = "photo",
                background = Fill.Image(ImageFillSpec(src = "photo.png", fit = "cover")),
                nodes = listOf(
                    NodeSpec(
                        id = "caption",
                        frame = FrameSpec(180.0, 180.0, 640.0, 120.0),
                        text = TextPayload(value = RichTextValue.Plain("Caption"), color = textColor, size = 44.0),
                    ),
                ),
            ),
        ),
    )

    private suspend fun DocumentDeckLintEngine.check(document: DeckDocument, deckDir: Path) = lintFullDeck(
        document = document,
        themeNames = listOf("dark"),
        deckDir = deckDir,
        ignoreStore = InsightsIgnoreStore.readOnly(warn = {}),
    ).issues

    private fun List<DocumentLintIssue>.lowContrast() = any { it.code == "LOW_CONTRAST" && it.nodeId == "caption" }

    @Test
    fun `a recolored text uses the kept render and finds what a new render finds`() = runBlocking {
        val deckDir = Files.createTempDirectory("ciacola-render-cache")
        val assets = Files.createDirectories(deckDir.resolve("render-cache-deck.assets"))
        writeSolidPng(assets.resolve("photo.png"), 0xFFF8F8F8.toInt())
        DocumentDeckLintEngine().use { engine ->
            assertTrue(engine.check(deck("#FFFFFF"), deckDir).lowContrast(), "white text on a bright photo")
            val rendered = engine.renderCacheStats()
            val recolored = engine.check(deck("#111111"), deckDir)
            assertEquals(rendered.hits + 1, engine.renderCacheStats().hits, "the masked backdrop did not change")
            assertEquals(rendered.misses, engine.renderCacheStats().misses)
            assertFalse(recolored.lowContrast(), "dark text on a bright photo")
            val fresh = DocumentDeckLintEngine(renderCacheMaxBytes = 0L).use { it.check(deck("#111111"), deckDir) }
            assertEquals(fresh, recolored)
        }
    }

    @Test
    fun `a changed asset file is rendered again`() = runBlocking {
        val deckDir = Files.createTempDirectory("ciacola-render-cache-asset")
        val assets = Files.createDirectories(deckDir.resolve("render-cache-deck.assets"))
        val photo = assets.resolve("photo.png")
        writeSolidPng(photo, 0xFFF8F8F8.toInt())
        DocumentDeckLintEngine().use { engine ->
            assertTrue(engine.check(deck("#FFFFFF"), deckDir).lowContrast(), "white text on a bright photo")
            writeSolidPng(photo, 0xFF0A0D14.toInt())
            Files.setLastModifiedTime(photo, java.nio.file.attribute.FileTime.fromMillis(System.currentTimeMillis() + 5_000L))
            val hits = engine.renderCacheStats().hits
            val again = engine.check(deck("#FFFFFF"), deckDir)
            assertEquals(hits, engine.renderCacheStats().hits, "a new photo is not served from the cache")
            val fresh = DocumentDeckLintEngine(renderCacheMaxBytes = 0L).use { it.check(deck("#FFFFFF"), deckDir) }
            assertEquals(fresh, again)
        }
    }
}
