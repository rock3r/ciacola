package dev.sebastiano.ciacola.document.render

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.ResolvedTextDirection
import androidx.compose.ui.unit.sp
import dev.sebastiano.ciacola.core.fonts.DeckFontDeclaration
import dev.sebastiano.ciacola.core.fonts.DeckFontResolver
import dev.sebastiano.ciacola.core.fonts.EffectiveFontFeatureConfig
import dev.sebastiano.ciacola.core.fonts.FontOrigin
import dev.sebastiano.ciacola.core.fonts.FontTableInspector
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.text.v2.MagicTextV2TestSupport
import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A font a deck embeds under `<deckId>.assets/fonts/` (#34) loads through the shared resolver that
 * Studio, the headless CLI, the linter and every export use, and a `src` cannot reach a file outside
 * the deck's folders.
 */
class DeckAssetsFontResolutionTest {
    private val deckDir: File = Files.createTempDirectory("ciacola-deck-assets-fonts").toFile()

    @AfterTest
    fun cleanUp() {
        deckDir.deleteRecursively()
    }

    /** A bundled OFL face copied into the temporary deck, under a family name nothing else declares. */
    private fun embed(relative: String): File {
        val source = File(assertNotNull(bundledFontsDirPath(), "bundled fonts folder"), "Fredoka-VariableFont_wdth_wght.ttf")
        return File(deckDir, relative).apply {
            parentFile.mkdirs()
            writeBytes(source.readBytes())
        }
    }

    private fun doc(id: String, src: String) = DeckDocument(
        id = id,
        title = "Embedded",
        fonts = listOf(DeckFontDeclaration(family = "Embedded Face", src = src, variable = true)),
        slides = listOf(SlideSpec(id = "s1")),
    )

    @Test
    fun declaredSrcResolvesInsideTheDeckAssetsFolder() {
        val file = embed("talk.assets/fonts/embedded/Embedded[wdth,wght].ttf")
        val document = doc("talk", "fonts/embedded/Embedded[wdth,wght].ttf")

        val resolver = assertNotNull(createDocumentFontResolver(document, deckDir.absolutePath))
        val family = assertNotNull(resolver.resolveFamily("Embedded Face"), "embedded family loads: ${resolver.issues}")
        assertTrue(family.faces.isNotEmpty())
        assertTrue(resolver.variationAxes("Embedded Face").any { it.tag == "wght" }, "the embedded face keeps its fvar axes")
        assertEquals(file.canonicalFile, documentFontFile(document, deckDir.absolutePath, "fonts/embedded/Embedded[wdth,wght].ttf")?.canonicalFile)
    }

    /**
     * The embedded file passes the same checks as a bundled one: [FontTableInspector] reads its
     * tables without error, the resolver loads it as a bundled face, and the Condition 1
     * character-safety certifier accepts a word set in it.
     */
    @Test
    fun embeddedFacePassesTableInspectionAndCondition1() {
        val file = embed("talk.assets/fonts/embedded-0a1b2c3d/Embedded[wdth,wght].ttf")
        val inspection = FontTableInspector.inspect(file.readBytes())
        assertTrue(inspection.validSfnt, "the embedded file is a valid font")
        assertNull(inspection.parseError)
        assertTrue(inspection.variationAxes.any { it.tag == "wght" })

        val document = doc("talk", "fonts/embedded-0a1b2c3d/Embedded[wdth,wght].ttf")
        val resolver = assertNotNull(createDocumentFontResolver(document, deckDir.absolutePath))
        val family = assertNotNull(resolver.resolveFamily("Embedded Face"))
        assertEquals(FontOrigin.Bundled, family.origin, "the embedded face loads as a bundled face, not a fallback")

        val word = "Hamburg"
        val style = resolver.resolveTextStyle("Embedded Face", TextStyle(fontSize = 28.sp, fontWeight = FontWeight.SemiBold))
        val layout = MagicTextV2TestSupport.createMeasurer().measure(AnnotatedString(word), style)
        val certifier = resolver.certifyParagraphCharacterSafety(
            paragraph = AnnotatedString(word),
            baseStyle = style,
            effectiveConfig = EffectiveFontFeatureConfig.CharacterForcedOff,
            isLayoutLtrAtOffset = { offset ->
                val at = offset.coerceIn(0, word.length - 1)
                layout.getParagraphDirection(at) == ResolvedTextDirection.Ltr && layout.getBidiRunDirection(at) == ResolvedTextDirection.Ltr
            },
        )
        assertTrue(certifier.isWordRangeSafe(0, word.length), "Condition 1 certifies text in the embedded face: ${certifier.paragraphRefusedReason}")
    }

    @Test
    fun anotherDecksAssetsFolderIsNotSearched() {
        embed("other.assets/fonts/embedded/Embedded.ttf")
        val document = doc("talk", "fonts/embedded/Embedded.ttf")

        val resolver = assertNotNull(createDocumentFontResolver(document, deckDir.absolutePath))
        assertTrue(resolver.resolveFamily("Embedded Face")?.faces.isNullOrEmpty())
    }

    /** A renamed deck passes its own assets folder; fonts that are still in the folder of its id load too. */
    @Test
    fun aRenamedDeckSearchesItsOwnFolderThenTheFolderOfItsId() {
        val src = "fonts/embedded/Embedded.ttf"
        val document = doc("talk", src)
        val ownFolder = File(deckDir, "talk-2026.assets").apply { mkdirs() }.absolutePath

        embed("other.assets/$src")
        assertNull(documentFontFile(document, ownFolder, src), "another deck's folder is not searched")

        val byId = embed("talk.assets/$src")
        assertEquals(byId.canonicalFile, documentFontFile(document, ownFolder, src)?.canonicalFile)

        val own = embed("talk-2026.assets/$src")
        assertEquals(own.canonicalFile, documentFontFile(document, ownFolder, src)?.canonicalFile)
    }

    @Test
    fun srcThatLeavesTheDeckFoldersIsRejected() {
        val outside = Files.createTempDirectory("ciacola-outside-fonts").toFile()
        try {
            File(outside, "Outside.ttf").writeBytes(File(assertNotNull(bundledFontsDirPath()), "Fredoka-VariableFont_wdth_wght.ttf").readBytes())
            Files.createDirectories(File(deckDir, "fonts").toPath())
            // Both folders sit in the same temporary folder, so without the check this path would
            // reach the outside file from the deck folder.
            val escape = "fonts/../../${outside.name}/Outside.ttf"
            assertTrue(File(deckDir, escape).isFile, "the escape path points at a real file")
            val document = doc("talk", escape)

            val resolver = assertNotNull(createDocumentFontResolver(document, deckDir.absolutePath))
            assertTrue(resolver.resolveFamily("Embedded Face")?.faces.isNullOrEmpty(), "nothing loads from outside")
            assertTrue(resolver.issues.any { it.code == "FONT_RESOURCE_NOT_FOUND" })
            assertNull(documentFontFile(document, deckDir.absolutePath, escape))
        } finally {
            outside.deleteRecursively()
        }
    }

    /** The first lookup must not hide a font file that the author adds or replaces later. */
    @Test
    fun aFontFileThatChangesIsLoadedAgain() {
        val src = "fonts/embedded/Embedded.ttf"
        val document = doc("changing", src)
        fun faces() = assertNotNull(createDocumentFontResolver(document, deckDir.absolutePath))
            .resolveFamily("Embedded Face")?.faces.orEmpty()
        assertTrue(faces().isEmpty(), "the file is missing at first")

        val file = embed("changing.assets/$src")
        val added = faces().firstOrNull()?.inspection?.contentSha256
        assertNotNull(added, "the added file loads")

        file.writeBytes(File(assertNotNull(bundledFontsDirPath()), "Assistant-VariableFont_wght.ttf").readBytes())
        val replaced = faces().firstOrNull()?.inspection?.contentSha256
        assertNotNull(replaced, "the replacement loads")
        assertNotEquals(added, replaced, "the replacement is not the old face")
    }

    /** Two decks in one folder with the same declarations each get the resolver for their own assets folder. */
    @OptIn(ExperimentalTestApi::class)
    @Test
    fun rememberedResolverFollowsTheDeckId() = runComposeUiTest {
        embed("talk.assets/fonts/embedded/Embedded.ttf")
        var document by mutableStateOf(doc("talk", "fonts/embedded/Embedded.ttf"))
        var handle: Any? = null
        setContent { handle = rememberDocumentFontResolverHandle(document, deckDir.absolutePath) }
        waitForIdle()
        val talk = assertNotNull(handle as? DeckFontResolver)
        assertTrue(talk.resolveFamily("Embedded Face")?.faces.orEmpty().isNotEmpty(), "talk loads its own file")

        document = doc("other", "fonts/embedded/Embedded.ttf")
        waitForIdle()
        val other = assertNotNull(handle as? DeckFontResolver)
        assertNotSame(talk, other, "a new deck id gets a new resolver")
        assertTrue(other.resolveFamily("Embedded Face")?.faces.isNullOrEmpty(), "other has no file in its assets folder")
    }

    /**
     * Studio builds the first deck's resolver on a background thread at launch while the UI thread
     * asks for the same one: every caller gets the one shared resolver.
     */
    @Test
    fun concurrentCallersShareOneResolver() {
        embed("race.assets/fonts/embedded/Embedded.ttf")
        val document = doc("race", "fonts/embedded/Embedded.ttf")
        val start = java.util.concurrent.CountDownLatch(1)
        val pool = java.util.concurrent.Executors.newFixedThreadPool(4)
        try {
            val results = List(4) {
                pool.submit<DeckFontResolver?> {
                    start.await()
                    createDocumentFontResolver(document, deckDir.absolutePath)
                }
            }
            start.countDown()
            val resolvers = results.map { assertNotNull(it.get(30, java.util.concurrent.TimeUnit.SECONDS)) }
            assertTrue(resolvers.all { it === resolvers.first() }, "every caller gets the same resolver")
            assertTrue(resolvers.first().resolveFamily("Embedded Face")?.faces.orEmpty().isNotEmpty())
        } finally {
            pool.shutdownNow()
        }
    }
}
