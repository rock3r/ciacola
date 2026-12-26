package dev.sebastiano.ciacola.document.render

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import dev.sebastiano.ciacola.core.fonts.DeckFontDeclaration
import dev.sebastiano.ciacola.core.fonts.DeckFontResolver
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.SlideSpec
import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** Which declared families need font files: system fonts, and files that are missing or broken. */
class DocumentFontFilesTest {
    private val deckDir: File = Files.createTempDirectory("ciacola-font-files").toFile()

    @AfterTest
    fun cleanUp() {
        deckDir.deleteRecursively()
    }

    private fun write(src: String, bytes: ByteArray? = null) = File(deckDir, "talk.assets/$src").run {
        parentFile.mkdirs()
        writeBytes(bytes ?: File(assertNotNull(bundledFontsDirPath()), "Fredoka-VariableFont_wdth_wght.ttf").readBytes())
    }

    private fun deck(vararg fonts: DeckFontDeclaration) =
        DeckDocument(id = "talk", title = "Talk", fonts = fonts.toList(), slides = listOf(SlideSpec(id = "s1")))

    private fun embedded(file: String, italic: Boolean = false) =
        DeckFontDeclaration(family = "Embedded Face", src = "fonts/embedded/$file.ttf", italic = italic, variable = true)

    private fun incomplete(document: DeckDocument) = documentFontFiles(document, deckDir.absolutePath).incomplete

    @Test
    fun `a family whose files load needs none`() {
        write("fonts/embedded/Upright.ttf")
        write("fonts/embedded/Copy.ttf")
        // The second file has the same weights, so the renderer never uses it. It is there all the same.
        assertEquals(emptySet(), incomplete(deck(embedded("Upright"), embedded("Copy"))))
        assertEquals(emptySet(), incomplete(deck()))
    }

    @Test
    fun `a system font needs files, also on a computer that has it`() {
        val system = DeckFontDeclaration(family = "Lobster", system = true, fallback = "Embedded Face")
        write("fonts/embedded/Upright.ttf")
        assertEquals(setOf("Lobster"), incomplete(deck(embedded("Upright"), system)))
    }

    @Test
    fun `one missing file is enough, and the other face is kept`() {
        write("fonts/embedded/Upright.ttf")
        val files = documentFontFiles(deck(embedded("Upright"), embedded("Italic", italic = true)), deckDir.absolutePath)
        assertEquals(setOf("Embedded Face"), files.incomplete)
        assertEquals(listOf(embedded("Upright")), files.withLoadingFaces("Embedded Face", emptyList(), null))
    }

    @Test
    fun `a file that is not a font does not load`() {
        write("fonts/embedded/Upright.ttf", "not a font".toByteArray())
        assertEquals(setOf("Embedded Face"), incomplete(deck(embedded("Upright"))))
    }

    /** The files of a family can come back without a change of the document. */
    @OptIn(ExperimentalTestApi::class)
    @Test
    fun `the renderer loads files that came back`() = runComposeUiTest {
        val document = deck(embedded("Upright"))
        var handle: Any? = null
        setContent { handle = rememberDocumentFontResolverHandle(document, deckDir.absolutePath) }
        waitForIdle()
        fun faces() = (handle as? DeckFontResolver)?.resolveFamily("Embedded Face")?.faces.orEmpty().filter { it.src != null }
        assertTrue(faces().isEmpty(), "the file is missing")

        write("fonts/embedded/Upright.ttf")
        runOnIdle { DocumentFontFilesRevision.filesChanged() }
        waitForIdle()
        assertTrue(faces().isNotEmpty(), "the file is back")
    }
}
