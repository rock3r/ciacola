package dev.sebastiano.ciacola.inspector.design

import dev.sebastiano.ciacola.core.fonts.BundledFontCatalog
import dev.sebastiano.ciacola.core.fonts.DeckFontDeclaration
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.CanonicalJson
import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.CopiedSlide
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentCodec
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.ImageFillSpec
import dev.sebastiano.ciacola.document.ImagePayload
import dev.sebastiano.ciacola.document.IssueSeverity
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.imageSources
import dev.sebastiano.ciacola.document.packDeck
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/** A slide that goes to another deck brings its files, and never changes a file that is already there. */
class PastedSlideFilesTest {
    private val root = Files.createTempDirectory("ciacola-paste-files-")
    private val theirs = root.resolve("theirs").createDirectories()
    private val mine = root.resolve("mine").createDirectories()

    @AfterTest
    fun cleanUp() {
        root.toFile().deleteRecursively()
    }

    private val frame = FrameSpec(0.0, 0.0, 100.0, 40.0)

    private fun image(src: String, id: String = "i", builds: List<Build> = emptyList()) =
        NodeSpec(id = id, frame = frame, image = ImagePayload(src = src), builds = builds)

    private fun deck(id: String, vararg slides: SlideSpec) = DeckDocument(
        id = id,
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
        defaultTheme = "dark",
        slides = slides.toList(),
    )

    private val target = deck("d", SlideSpec(id = "x"))

    /** Writes [content] as the file [src] of the deck [id] in [folder]. The copy only compares bytes. */
    private fun file(folder: Path, id: String, src: String, content: String): Path {
        val file = folder.resolve("$id.assets").resolve(src)
        file.parent.createDirectories()
        return file.also { it.writeText(content) }
    }

    /** The files of the first [count] slides of [source]. */
    private fun files(source: DeckDocument, into: DeckDocument = target, sourceDocument: Path? = null, count: Int = 1) = PastedSlideFiles(
        copied = source.slides.take(count).map { CopiedSlide(it, source) },
        sourceFolders = DeckFolders(theirs, null),
        target = into,
        targetFolders = DeckFolders(mine, null),
        sourceDocument = sourceDocument,
    )

    private fun PastedSlideFiles.paste(into: DeckDocument = target): DeckDocument {
        val after = prepare().pasteInto(into, afterSlideId = null).first
        assertEquals(emptyList(), DeckDocumentCodec.validate(after).filter { it.severity == IssueSeverity.LoadError })
        return after
    }

    /** Every file under [mine], by its path there. */
    private fun myFiles(): Map<String, String> =
        mine.toFile().walkTopDown().filter { it.isFile }.associate { it.relativeTo(mine.toFile()).invariantSeparatorsPath to it.readText() }

    @Test
    fun `images of the background, of nested elements and of a change come along`() {
        for (name in listOf("back.png", "a.png", "deep/b.png")) file(theirs, "other", name, name)
        val change = Build.Change(beat = 1, set = buildJsonObject { putJsonObject("image") { put("src", "deep/b.png") } })
        val slide = SlideSpec(
            id = "s",
            background = Fill.Image(ImageFillSpec(src = "back.png")),
            beats = listOf(BeatSpec(), BeatSpec()),
            nodes = listOf(
                NodeSpec(
                    id = "box",
                    frame = frame,
                    stack = ContainerPayload(children = listOf(image("a.png", builds = listOf(change)))),
                ),
            ),
        )
        val files = files(deck("other", slide))
        val after = files.paste()

        assertEquals(0, files.missingFiles)
        assertEquals(slide, after.slides.last())
        assertEquals(
            mapOf("d.assets/back.png" to "back.png", "d.assets/a.png" to "a.png", "d.assets/deep/b.png" to "deep/b.png"),
            myFiles(),
        )
    }

    @Test
    fun `a name with other bytes gets a free name, also in a change`() {
        file(theirs, "other", "logo.png", "theirs")
        file(theirs, "other", "later.png", "later theirs")
        file(mine, "d", "logo.png", "mine")
        file(mine, "d", "later.png", "later mine")
        val change = Build.Change(beat = 1, set = buildJsonObject { putJsonObject("image") { put("src", "later.png") } })
        val slide = SlideSpec(id = "s", beats = listOf(BeatSpec(), BeatSpec()), nodes = listOf(image("logo.png", builds = listOf(change))))

        val after = files(deck("other", slide)).paste()

        assertEquals(setOf("logo-2.png", "later-2.png"), after.slides.last().imageSources())
        assertEquals(
            mapOf(
                "d.assets/logo.png" to "mine",
                "d.assets/logo-2.png" to "theirs",
                "d.assets/later.png" to "later mine",
                "d.assets/later-2.png" to "later theirs",
            ),
            myFiles(),
        )
    }

    @Test
    fun `the same bytes are used as they are, also on a second paste`() {
        file(theirs, "other", "logo.png", "logo")
        file(mine, "d", "logo.png", "logo")
        val source = deck("other", SlideSpec(id = "s", nodes = listOf(image("logo.png"))))
        val once = files(source).paste()
        val twice = files(source, into = once).paste(once)

        assertEquals(listOf("logo.png", "logo.png"), twice.slides.drop(1).flatMap { it.imageSources() })
        assertEquals(mapOf("d.assets/logo.png" to "logo"), myFiles())
    }

    @Test
    fun `a missing file is counted and never shows a picture of the other deck`() {
        file(mine, "d", "logo.png", "mine")
        val files = files(deck("other", SlideSpec(id = "s", nodes = listOf(image("logo.png"), image("gone.png", id = "j")))))
        val after = files.paste()

        assertEquals(2, files.missingFiles)
        assertEquals(setOf("logo-2.png", "gone.png"), after.slides.last().imageSources())
        assertEquals(mapOf("d.assets/logo.png" to "mine"), myFiles())
    }

    @Test
    fun `a missing file never shows another picture of the same slide`() {
        file(theirs, "other", "logo-2.png", "second")
        file(mine, "d", "logo.png", "mine")
        val files = files(deck("other", SlideSpec(id = "s", nodes = listOf(image("logo.png"), image("logo-2.png", id = "j")))))
        val nodes = files.paste().slides.last().nodes

        assertEquals(1, files.missingFiles)
        assertEquals(listOf("logo-3.png", "logo-2.png"), nodes.map { it.image?.src })
        assertEquals(mapOf("d.assets/logo.png" to "mine", "d.assets/logo-2.png" to "second"), myFiles())
    }

    @Test
    fun `a copy does not fill in for a file that a return slide of the other deck misses`() {
        file(theirs, "other", "logo.png", "theirs")
        file(mine, "d", "own.png", "mine")
        val hub = SlideSpec(id = "hub", nodes = listOf(image("own.png")))
        val change = buildJsonObject { putJsonObject("image") { put("src", "logo.png") } }
        val back = SlideSpec(id = "back", reprise = "hub", overrides = mapOf("i" to change))
        val into = deck("d", hub, back)

        val after = files(deck("other", SlideSpec(id = "s", nodes = listOf(image("logo.png")))), into).paste(into)

        assertEquals(setOf("logo-2.png"), after.slides.last().imageSources())
        assertEquals(mapOf("d.assets/own.png" to "mine", "d.assets/logo-2.png" to "theirs"), myFiles())
    }

    @Test
    fun `a copy does not fill in for a missing file that the other deck spells in another way`() {
        file(theirs, "other", "logo.png", "theirs")
        for (spelling in listOf("./logo.png", "Logo.png", "deep/../logo.png", "d.assets/logo.png", "../d.assets/logo.png")) {
            val into = deck("d", SlideSpec(id = "x", nodes = listOf(image(spelling))))
            val files = files(deck("other", SlideSpec(id = "s", nodes = listOf(image("logo.png")))), into)
            val after = files.paste(into)

            assertEquals("logo-2.png", after.slides.last().imageSources().single().lowercase(), spelling)
            files.discard()
            assertEquals(emptyMap(), myFiles(), spelling)
        }
    }

    @Test
    fun `two missing files do not get the same name`() {
        file(mine, "d", "logo.png", "mine")
        val files = files(deck("other", SlideSpec(id = "s", nodes = listOf(image("logo.png"), image("logo-2.png", id = "j")))))
        val nodes = files.paste().slides.last().nodes

        assertEquals(2, files.missingFiles)
        assertEquals(listOf("logo-2.png", "logo-2-2.png"), nodes.map { it.image?.src })
    }

    @Test
    fun `a path out of the source deck lands inside the assets folder, and only for a picture`() {
        theirs.resolve("other.assets").createDirectories()
        root.resolve("shared.png").writeText("shared")
        root.resolve("secret.txt").writeText("secret")
        val slide = SlideSpec(id = "s", nodes = listOf(image("../../shared.png"), image("../../secret.txt", id = "j")))
        val files = files(deck("other", slide))
        val after = files.paste()

        assertEquals(1, files.missingFiles)
        assertTrue("shared.png" in after.slides.last().imageSources())
        assertEquals(mapOf("d.assets/shared.png" to "shared"), myFiles())
        assertEquals(setOf("mine", "theirs", "shared.png", "secret.txt"), root.toFile().list().orEmpty().toSet())
    }

    @Test
    fun `a font that the slide names comes with its declaration and its file`() {
        file(theirs, "other", "fonts/acme/Acme.ttf", "acme")
        val acme = DeckFontDeclaration(family = "Acme", src = "fonts/acme/Acme.ttf")
        val text = NodeSpec(id = "t", frame = frame, text = TextPayload(RichTextValue.Plain("A"), font = "Acme"))
        val source = deck("other", SlideSpec(id = "s", nodes = listOf(text))).copy(fonts = listOf(acme))
        val into = target.copy(fonts = BundledFontCatalog.Inter)

        val files = files(source, into)
        val after = files.paste(into)

        assertEquals(emptySet(), files.missingFonts)
        assertEquals(BundledFontCatalog.Inter + acme, after.fonts)
        assertEquals(mapOf("d.assets/fonts/acme/Acme.ttf" to "acme"), myFiles())
    }

    @Test
    fun `a font without its file is named and not declared`() {
        val acme = DeckFontDeclaration(family = "Acme", src = "fonts/acme/Acme.ttf")
        val text = NodeSpec(id = "t", frame = frame, text = TextPayload(RichTextValue.Plain("A"), font = "Acme"))
        val source = deck("other", SlideSpec(id = "s", nodes = listOf(text))).copy(fonts = listOf(acme))
        val into = target.copy(fonts = BundledFontCatalog.Inter)

        val files = files(source, into)
        val after = files.prepare().pasteInto(into, afterSlideId = null).first

        assertEquals(setOf("Acme"), files.missingFonts)
        assertEquals(BundledFontCatalog.Inter, after.fonts)
    }

    @Test
    fun `the files come from the document when its unpacked folder is gone`() {
        file(theirs, "other", "logo.png", "logo")
        val source = deck("other", SlideSpec(id = "s", nodes = listOf(image("logo.png"))))
        val deckFile = theirs.resolve("other.deck.json").also { it.writeText(CanonicalJson.print(source)) }
        val document = root.resolve("Other.ciacola")
        packDeck(deckFile, Files.readAllBytes(deckFile), source, document)
        theirs.toFile().deleteRecursively()

        val files = files(source, sourceDocument = document)
        files.paste()

        assertEquals(0, files.missingFiles)
        assertEquals(mapOf("d.assets/logo.png" to "logo"), myFiles())
    }

    @Test
    fun `slides that share files bring each one once`() {
        file(theirs, "other", "logo.png", "theirs")
        file(theirs, "other", "fonts/acme/Acme.ttf", "acme")
        file(mine, "d", "logo.png", "mine")
        val acme = DeckFontDeclaration(family = "Acme", src = "fonts/acme/Acme.ttf")
        fun slide(id: String) = SlideSpec(
            id = id,
            nodes = listOf(image("logo.png"), NodeSpec(id = "t", frame = frame, text = TextPayload(RichTextValue.Plain("A"), font = "Acme"))),
        )
        val source = deck("other", slide("s"), slide("u")).copy(fonts = listOf(acme))
        val into = target.copy(fonts = BundledFontCatalog.Inter)

        val files = files(source, into, count = 2)
        val after = files.paste(into)

        assertEquals(listOf("x", "s", "u"), after.slides.map { it.id })
        assertEquals(listOf(setOf("logo-2.png"), setOf("logo-2.png")), after.slides.drop(1).map { it.imageSources() })
        assertEquals(BundledFontCatalog.Inter + acme, after.fonts)
        assertEquals(
            mapOf("d.assets/logo.png" to "mine", "d.assets/logo-2.png" to "theirs", "d.assets/fonts/acme/Acme.ttf" to "acme"),
            myFiles(),
        )
    }

    @Test
    fun `missing files of several slides are counted once and get names of their own`() {
        file(mine, "d", "logo.png", "mine")
        val source = deck(
            "other",
            SlideSpec(id = "s", nodes = listOf(image("logo.png"))),
            SlideSpec(id = "u", nodes = listOf(image("logo.png"), image("logo-2.png", id = "j"))),
        )
        val files = files(source, count = 2)
        val after = files.paste()

        assertEquals(2, files.missingFiles, "logo.png is one file")
        assertEquals(listOf("logo-2.png", "logo-2.png", "logo-2-2.png"), after.slides.drop(1).flatMap { it.nodes }.map { it.image?.src })
        assertEquals(mapOf("d.assets/logo.png" to "mine"), myFiles())
    }

    @Test
    fun `a return slide pasted with its hub brings the image that only it shows`() {
        file(theirs, "other", "logo.png", "logo")
        file(theirs, "other", "seen.png", "theirs")
        file(mine, "d", "seen.png", "mine")
        val change = buildJsonObject { putJsonObject("image") { put("src", "seen.png") } }
        val source = deck(
            "other",
            SlideSpec(id = "hub", nodes = listOf(image("logo.png"))),
            SlideSpec(id = "back", reprise = "hub", overrides = mapOf("i" to change)),
        )
        val files = files(source, count = 2)
        val back = files.paste().slides.last()

        assertEquals(0, files.missingFiles)
        assertEquals("hub", back.reprise)
        assertEquals(buildJsonObject { putJsonObject("image") { put("src", "seen-2.png") } }, back.overrides["i"])
        assertEquals(
            mapOf("d.assets/logo.png" to "logo", "d.assets/seen.png" to "mine", "d.assets/seen-2.png" to "theirs"),
            myFiles(),
        )
    }

    @Test
    fun `discard removes the copies and leaves the files that were there`() {
        file(theirs, "other", "deep/new.png", "new")
        file(theirs, "other", "logo.png", "logo")
        val own = file(mine, "d", "logo.png", "logo")
        val files = files(deck("other", SlideSpec(id = "s", nodes = listOf(image("deep/new.png"), image("logo.png", id = "j")))))
        files.prepare()
        assertTrue(Files.exists(mine.resolve("d.assets/deep/new.png")))

        files.discard()
        assertEquals("logo", own.readText())
        assertFalse(Files.exists(mine.resolve("d.assets/deep")))
    }
}
