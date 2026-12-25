package dev.sebastiano.ciacola.decks

import dev.sebastiano.ciacola.document.BuildEffectRegistry
import dev.sebastiano.ciacola.document.CanonicalJson
import dev.sebastiano.ciacola.document.DeckDecodeResult
import dev.sebastiano.ciacola.document.DeckDocumentCodec
import dev.sebastiano.ciacola.document.LegacyOverridesImporter
import java.io.File
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively
import kotlin.io.path.listDirectoryEntries
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * The legacy override import writes each deck atomically, and refuses to write when the deck file
 * changed between the read and the write.
 */
@OptIn(ExperimentalPathApi::class)
class LegacyOverridesImporterCliTest {
    private lateinit var root: Path
    private lateinit var decksDir: Path
    private lateinit var storyboardDir: Path
    private lateinit var deckFile: Path
    private lateinit var originalBytes: ByteArray

    @BeforeTest
    fun setUp() {
        root = Files.createTempDirectory("legacy-import-cli")
        decksDir = Files.createDirectories(root.resolve("decks"))
        storyboardDir = Files.createDirectories(root.resolve("storyboard"))
        originalBytes = checkNotNull(javaClass.classLoader.getResourceAsStream("decks/foundation.deck.json")) {
            "The foundation deck is not on the test classpath"
        }.use { it.readBytes() }
        deckFile = decksDir.resolve("foundation.deck.json")
        Files.write(deckFile, originalBytes)
        Files.writeString(
            storyboardDir.resolve("element-overrides.json"),
            """{"elements":{"s1:prose":{"elementId":"s1:prose","text":"Imported baseline state."}}}""",
            StandardCharsets.UTF_8,
        )
        Files.writeString(
            storyboardDir.resolve("timeline-overrides.json"),
            """{"loopPeriodsMs":{"foundation.ambientMesh/time":7500},"sceneBeats":{"0":{"injectedAfterBeats":[0]}}}""",
            StandardCharsets.UTF_8,
        )
    }

    @AfterTest
    fun tearDown() {
        root.deleteRecursively()
    }

    private fun runImport(deck: String = "foundation", beforeWrite: (Path) -> Unit = {}): Int = LegacyOverridesImporterCli.run(
        arrayOf("--dir=$decksDir", "--storyboard-dir=$storyboardDir", "--deck=$deck"),
        resolveDecksDir = { File(checkNotNull(it)) },
        beforeWrite = beforeWrite,
    )

    /** The deck the import wrote before this change: the canonical print of the imported document. */
    private fun expectedImportedText(): String {
        val inputs = Files.createDirectories(root.resolve("expected-inputs"))
        val elem = Files.copy(storyboardDir.resolve("element-overrides.json"), inputs.resolve("element-overrides.json"))
        val timeline = Files.copy(storyboardDir.resolve("timeline-overrides.json"), inputs.resolve("timeline-overrides.json"))
        val decoded = DeckDocumentCodec.decode(
            String(originalBytes, StandardCharsets.UTF_8),
            specimens = AllDocumentDecks.foundation.specimens,
            effects = BuildEffectRegistry.Standard,
        ) as DeckDecodeResult.Success
        val report = LegacyOverridesImporter.importFromFiles(
            document = decoded.document,
            specimens = AllDocumentDecks.foundation.specimens,
            elementOverridesFile = elem,
            timelineOverridesFile = timeline,
            archiveDir = root.resolve("expected-archive"),
        )
        return CanonicalJson.print(report.document)
    }

    @Test
    fun `a normal import writes the same bytes as before and archives the legacy files`() {
        val expected = expectedImportedText()

        assertEquals(0, runImport())

        val written = Files.readString(deckFile, StandardCharsets.UTF_8)
        assertNotEquals(String(originalBytes, StandardCharsets.UTF_8), written, "The import should change the deck")
        assertEquals(expected, written)
        assertFalse(Files.exists(storyboardDir.resolve("element-overrides.json")))
        assertFalse(Files.exists(storyboardDir.resolve("timeline-overrides.json")))
        val archived = storyboardDir.resolve("archived-legacy").resolve("foundation").listDirectoryEntries().map { it.fileName.toString() }
        assertEquals(setOf("element-overrides.json", "timeline-overrides.json"), archived.toSet())
        assertEquals(listOf("foundation.deck.json"), decksDir.listDirectoryEntries().map { it.fileName.toString() }, "No temporary file is left behind")
    }

    @Test
    fun `a deck name that is not in the folder is an error and imports nothing`() {
        assertEquals(1, runImport(deck = "fundation"))

        assertContentEquals(originalBytes, Files.readAllBytes(deckFile))
        assertTrue(Files.exists(storyboardDir.resolve("element-overrides.json")))
    }

    @Test
    fun `a deck that changes during the import is not overwritten`() {
        val otherSave = String(originalBytes, StandardCharsets.UTF_8).replaceFirst("{", "{ ").toByteArray(StandardCharsets.UTF_8)

        val code = runImport(beforeWrite = { file -> Files.write(file, otherSave) })

        assertEquals(1, code)
        assertContentEquals(otherSave, Files.readAllBytes(deckFile), "The other save must survive")
        assertTrue(Files.exists(storyboardDir.resolve("element-overrides.json")), "The legacy files stay for the next run")
        assertTrue(Files.exists(storyboardDir.resolve("timeline-overrides.json")))
        assertTrue(archivedNames().isEmpty(), "Staged legacy files move back out of the archive")
        assertEquals(listOf("foundation.deck.json"), decksDir.listDirectoryEntries().map { it.fileName.toString() }, "No temporary file is left behind")
    }

    @Test
    fun `a failed write moves the legacy files back so a retry imports them once`() {
        val expected = expectedImportedText()

        val code = runImport(beforeWrite = { throw IOException("disk full") })

        assertEquals(1, code)
        assertContentEquals(originalBytes, Files.readAllBytes(deckFile), "The deck is unchanged")
        assertTrue(Files.exists(storyboardDir.resolve("element-overrides.json")))
        assertTrue(Files.exists(storyboardDir.resolve("timeline-overrides.json")))
        assertTrue(archivedNames().isEmpty())

        assertEquals(0, runImport())
        assertEquals(expected, Files.readString(deckFile, StandardCharsets.UTF_8))
        assertEquals(originalFirstSlideBeats() + 1, firstSlideBeats(), "The retry injects the beat once")
    }

    @Test
    fun `an archive folder that cannot be written leaves everything as it was, and a retry imports once`() {
        val expected = expectedImportedText()
        // A plain file where the archive folder should be: the folder cannot be created.
        val blocker = Files.writeString(storyboardDir.resolve("archived-legacy"), "not a folder")

        assertEquals(1, runImport())
        assertContentEquals(originalBytes, Files.readAllBytes(deckFile), "The deck is unchanged")
        assertTrue(Files.exists(storyboardDir.resolve("element-overrides.json")), "The legacy files stay in place")
        assertTrue(Files.exists(storyboardDir.resolve("timeline-overrides.json")))

        Files.delete(blocker)
        assertEquals(0, runImport())
        val afterRetry = Files.readString(deckFile, StandardCharsets.UTF_8)
        assertEquals(expected, afterRetry)
        assertEquals(originalFirstSlideBeats() + 1, firstSlideBeats(), "The retry injects the beat once")

        // Nothing is left to import, so a third run leaves the deck as it is.
        assertEquals(0, runImport())
        assertEquals(afterRetry, Files.readString(deckFile, StandardCharsets.UTF_8))
        assertEquals(originalFirstSlideBeats() + 1, firstSlideBeats())
    }

    private fun archivedNames(): List<String> {
        val dir = storyboardDir.resolve("archived-legacy").resolve("foundation")
        return if (Files.isDirectory(dir)) dir.listDirectoryEntries().map { it.fileName.toString() } else emptyList()
    }

    private fun beatsOfFirstSlide(text: String): Int = (
        DeckDocumentCodec.decode(
            text,
            specimens = AllDocumentDecks.foundation.specimens,
            effects = BuildEffectRegistry.Standard,
        ) as DeckDecodeResult.Success
        ).document.slides[0].beats.size

    private fun originalFirstSlideBeats(): Int = beatsOfFirstSlide(String(originalBytes, StandardCharsets.UTF_8))

    private fun firstSlideBeats(): Int = beatsOfFirstSlide(Files.readString(deckFile, StandardCharsets.UTF_8))

    @Test
    fun `a damaged legacy file is an error that leaves the deck and the legacy files in place`() {
        val damaged = storyboardDir.resolve("timeline-overrides.json")
        Files.writeString(damaged, """{"loopPeriodsMs":{""", StandardCharsets.UTF_8)

        assertEquals(1, runImport())

        assertContentEquals(originalBytes, Files.readAllBytes(deckFile))
        assertTrue(Files.exists(damaged))
        assertTrue(Files.exists(storyboardDir.resolve("element-overrides.json")))
    }
}
