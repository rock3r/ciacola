package dev.sebastiano.ciacola.document

import dev.sebastiano.ciacola.document.CiacolaDocumentException.Reason
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.nio.file.Path
import java.util.TimeZone
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonPrimitive

/** The `.ciacola` container: its version, what it keeps, what it refuses, and how it replaces a file. */
@OptIn(ExperimentalPathApi::class)
class CiacolaDocumentTest {
    private lateinit var root: Path
    private val document: Path get() = root.resolve("talk.ciacola")

    @BeforeTest
    fun setUp() {
        root = Files.createTempDirectory("ciacola-document")
    }

    @AfterTest
    fun tearDown() {
        root.deleteRecursively()
    }

    private fun text(name: String, content: String) = CiacolaDocumentEntry.ofBytes(name, content.encodeToByteArray())

    private val deck = text("deck.json", "{\"id\":\"talk\"}")

    private fun write(vararg entries: CiacolaDocumentEntry, target: Path = document, overwrite: Boolean = false) =
        CiacolaDocumentWriter().write(target, CiacolaDocumentManifest(), listOf(deck, *entries), overwrite)

    /** A zip from any other program, with a manifest of [container] unless [files] has one. */
    private fun rawZip(vararg files: Pair<String, String>, container: Int = 1): Path {
        val all = linkedMapOf("manifest.json" to "{\"container\":$container,\"deck\":\"deck.json\"}", "deck.json" to "{\"id\":\"talk\"}")
        all.putAll(files)
        ZipOutputStream(Files.newOutputStream(document)).use { zip ->
            for ((name, content) in all) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(content.encodeToByteArray())
                zip.closeEntry()
            }
        }
        return document
    }

    /** Changes the central directory record of [name]: [change] gets the zip and the position of the record. */
    private fun patchRecord(name: String, change: (ByteBuffer, Int) -> Unit) {
        val bytes = Files.readAllBytes(document)
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val at = (0..bytes.size - 46).first {
            buffer.getInt(it) == 0x02014b50 &&
                buffer.getShort(it + 28).toInt() == name.length &&
                String(bytes, it + 46, name.length, Charsets.UTF_8) == name
        }
        change(buffer, at)
        Files.write(document, bytes)
    }

    private fun failure(limits: CiacolaDocumentLimits = CiacolaDocumentLimits()): CiacolaDocumentException =
        assertFailsWith<CiacolaDocumentException> {
            CiacolaDocumentReader.open(document, limits).use { reader ->
                reader.entryNames.forEach { name -> reader.openEntry(name).use { it.readBytes() } }
            }
        }

    @Test
    fun `a document gives back what was written`() {
        write(text("assets/a.png", "picture"), text("fonts/b.woff2", "font"), text("brief.md", "# Brief"))
        CiacolaDocumentReader.open(document).use { reader ->
            assertEquals(1, reader.manifest.container)
            assertEquals("{\"id\":\"talk\"}", reader.readDeck().decodeToString())
            assertEquals(listOf("deck.json", "assets/a.png", "brief.md", "fonts/b.woff2"), reader.entryNames)
            assertEquals("picture", reader.readBytes("assets/a.png").decodeToString())
            assertEquals(emptyList(), reader.unknownEntryNames)
        }
    }

    @Test
    fun `the mimetype is first and compressed files are stored`() {
        write(text("assets/a.PNG", "picture"), text("assets/b.svg", "<svg/>"), text("fonts/c.woff2", "font"), text("fonts/d.ttf", "font"))
        val bytes = Files.readAllBytes(document)
        // A local header has 30 bytes, then the name. Without an extra field, the content follows.
        assertEquals("mimetype" + CiacolaDocumentFormat.MIME_TYPE, String(bytes, 30, 8 + CiacolaDocumentFormat.MIME_TYPE.length, Charsets.UTF_8))
        ZipFile(document.toFile()).use { zip ->
            fun isStored(name: String) = zip.getEntry(name).method == ZipEntry.STORED
            assertTrue(isStored("mimetype"))
            assertTrue(isStored("assets/a.PNG"))
            assertTrue(isStored("fonts/c.woff2"))
            assertFalse(isStored("deck.json"))
            assertFalse(isStored("assets/b.svg"))
            assertFalse(isStored("fonts/d.ttf"))
        }
    }

    @Test
    fun `the same content gives the same bytes in any order and time zone`() {
        val a = text("assets/a.png", "a")
        val b = text("notes/b.txt", "b")
        val before = TimeZone.getDefault()
        try {
            TimeZone.setDefault(TimeZone.getTimeZone("Pacific/Auckland"))
            write(a, b)
            TimeZone.setDefault(TimeZone.getTimeZone("America/Los_Angeles"))
            write(b, a, target = root.resolve("other.ciacola"))
        } finally {
            TimeZone.setDefault(before)
        }
        assertContentEquals(Files.readAllBytes(document), Files.readAllBytes(root.resolve("other.ciacola")))
    }

    @Test
    fun `a newer version is not opened and never replaced`() {
        // The version is reported even when the newer app has other rules for names.
        rawZip("../new" to "x", container = 7)
        val before = Files.readAllBytes(document)
        val error = failure()
        assertEquals(Reason.NewerVersion, error.reason)
        assertTrue("version 7" in error.message && "version 1" in error.message, error.message)
        assertTrue("Update Ciacola" in error.message, error.message)

        assertEquals(Reason.NewerVersion, assertFailsWith<CiacolaDocumentException> { write(overwrite = true) }.reason)
        assertEquals(
            Reason.NewerVersion,
            assertFailsWith<CiacolaDocumentException> { CiacolaDocumentWriter().update(document, mapOf("deck.json" to deck)) }.reason,
        )
        assertContentEquals(before, Files.readAllBytes(document))
    }

    @Test
    fun `a manifest without a valid version is damaged`() {
        for (manifest in listOf("{}", "[]", "nonsense", "{\"container\":\"1\",\"deck\":\"deck.json\"}", "{\"container\":0,\"deck\":\"deck.json\"}")) {
            rawZip("manifest.json" to manifest)
            assertEquals(Reason.Damaged, failure().reason, manifest)
        }
    }

    @Test
    fun `an update keeps entries and manifest fields that this version does not know`() {
        rawZip(
            "manifest.json" to "{\"container\":1,\"deck\":\"deck.json\",\"theme\":\"new\"}",
            "assets/a.png" to "old",
            "assets/gone.png" to "gone",
            "voice/take-1.bin" to "voice",
        )
        CiacolaDocumentWriter().update(
            document,
            mapOf("assets/a.png" to text("assets/a.png", "new"), "assets/gone.png" to null),
            writtenBy = "9.9",
        )
        CiacolaDocumentReader.open(document).use { reader ->
            assertEquals(listOf("voice/take-1.bin"), reader.unknownEntryNames)
            assertEquals("voice", reader.readBytes("voice/take-1.bin").decodeToString())
            assertEquals("new", reader.readBytes("assets/a.png").decodeToString())
            assertFalse("assets/gone.png" in reader.entryNames)
            assertEquals(mapOf("theme" to JsonPrimitive("new")), reader.manifest.unknownFields)
            assertEquals("9.9", reader.manifest.writtenBy)
        }
    }

    @Test
    fun `unsafe names are refused when reading and writing`() {
        val names = listOf(
            "../evil.txt", "assets/../../evil.txt", "assets/./a.png", "/etc/evil", "assets\\evil.txt", "C:/evil.txt", "c:evil.txt",
            "assets//a.png", "assets/a\u0000.png",
        )
        for (name in names) {
            rawZip(name to "x")
            assertEquals(Reason.UnsafeName, failure().reason, name)
            val error = assertFailsWith<CiacolaDocumentException>(name) { write(text(name, "x"), target = root.resolve("new.ciacola")) }
            assertEquals(Reason.UnsafeName, error.reason, name)
        }
    }

    @Test
    fun `names that can be one file on disk are refused`() {
        val clashes = listOf(
            "assets/a.png" to "assets/A.png",
            "assets/\u00e9.png" to "assets/e\u0301.png",
            "assets/fonts/a.ttf" to "fonts/a.ttf",
            "assets/a" to "assets/a/b.png",
        )
        for ((first, second) in clashes) {
            rawZip(first to "1", second to "2")
            assertEquals(Reason.UnsafeName, failure().reason, "$first, $second")
        }
    }

    @Test
    fun `an entry that is there twice is refused`() {
        rawZip("assets/a.png" to "1", "assets/b.png" to "2")
        patchRecord("assets/b.png") { zip, at -> zip.put(at + 46 + "assets/".length, 'a'.code.toByte()) }
        assertEquals(Reason.UnsafeName, failure().reason)
    }

    @Test
    fun `a link is refused`() {
        rawZip("assets/a.png" to "/etc/passwd")
        patchRecord("assets/a.png") { zip, at -> zip.putInt(at + 38, 0xA1FF shl 16) }
        val error = failure()
        assertEquals(Reason.UnsafeName, error.reason)
        assertTrue("link" in error.message, error.message)
    }

    @Test
    fun `folders in the zip are accepted`() {
        rawZip("assets/" to "", "assets/a.png" to "1")
        CiacolaDocumentReader.open(document).use { assertEquals(listOf("deck.json", "assets/a.png"), it.entryNames) }
    }

    @Test
    fun `the number of entries is limited`() {
        val limits = CiacolaDocumentLimits(maxEntries = 4)
        rawZip("assets/a" to "", "assets/b" to "")
        CiacolaDocumentReader.open(document, limits).close()
        rawZip("assets/a" to "", "assets/b" to "", "assets/c" to "")
        assertEquals(Reason.TooLarge, failure(limits).reason)
    }

    @Test
    fun `the unpacked size is counted and not taken from the zip`() {
        val limits = CiacolaDocumentLimits(maxUnpackedBytes = 10_000)
        rawZip("assets/a.txt" to "0".repeat(100_000))
        patchRecord("assets/a.txt") { zip, at -> zip.putInt(at + 24, 1) }
        assertEquals(Reason.TooLarge, failure(limits).reason)

        // Each file is under the limit, but not all of them together.
        rawZip("assets/a.txt" to "0".repeat(6_000), "assets/b.txt" to "0".repeat(6_000))
        assertEquals(Reason.TooLarge, failure(limits).reason)
    }

    @Test
    fun `a deck that could not be read again does not replace a document`() {
        write()
        val before = Files.readAllBytes(document)
        val limits = CiacolaDocumentLimits(maxInMemoryBytes = 1_000)
        val large = text("deck.json", "{\"id\":\"talk\",\"title\":\"${"0".repeat(1_000)}\"}")
        val error = assertFailsWith<CiacolaDocumentException> {
            CiacolaDocumentWriter(limits).write(document, CiacolaDocumentManifest(), listOf(large), overwrite = true)
        }
        assertEquals(Reason.TooLarge, error.reason)
        assertTrue("\"deck.json\" goes over the limit of 1000 bytes" in error.message, error.message)
        assertTrue(before.contentEquals(Files.readAllBytes(document)))
        assertEquals(listOf("talk.ciacola"), filesInRoot())

        // Only the deck has this limit.
        CiacolaDocumentWriter(limits).write(
            document, CiacolaDocumentManifest(), listOf(deck, text("assets/a.txt", "0".repeat(2_000))), overwrite = true,
        )
    }

    @Test
    fun `a document over the limit is not written`() {
        val writer = CiacolaDocumentWriter(CiacolaDocumentLimits(maxUnpackedBytes = 1_000))
        for (name in listOf("assets/a.txt", "assets/a.png")) {
            val error = assertFailsWith<CiacolaDocumentException> {
                writer.write(document, CiacolaDocumentManifest(), listOf(deck, text(name, "0".repeat(2_000))))
            }
            assertEquals(Reason.TooLarge, error.reason)
        }
        assertEquals(emptyList(), filesInRoot())
    }

    @Test
    fun `a cut-off file is damaged at every length`() {
        write(text("assets/a.png", "picture".repeat(50)))
        val whole = Files.readAllBytes(document)
        for (length in listOf(4, 30, whole.size / 2, whole.size - 30, whole.size - 1)) {
            Files.write(document, whole.copyOf(length))
            assertEquals(Reason.Damaged, failure().reason, "$length of ${whole.size} bytes")
        }
        Files.write(document, ByteArray(0))
        assertEquals(Reason.Damaged, failure().reason)
    }

    @Test
    fun `a changed byte in a stored file is found`() {
        write(text("assets/a.png", "picture"))
        val bytes = Files.readAllBytes(document)
        val at = String(bytes, Charsets.ISO_8859_1).indexOf("picture")
        bytes[at] = 'P'.code.toByte()
        Files.write(document, bytes)
        assertEquals(Reason.Damaged, failure().reason)
    }

    @Test
    fun `other files are not documents`() {
        Files.writeString(document, "just text")
        assertEquals(Reason.NotADocument, failure().reason)

        ZipOutputStream(Files.newOutputStream(document)).use { zip ->
            zip.putNextEntry(ZipEntry("word/document.xml"))
            zip.closeEntry()
        }
        assertEquals(Reason.NotADocument, failure().reason)

        rawZip("mimetype" to "application/epub+zip")
        assertEquals(Reason.NotADocument, failure().reason)
    }

    @Test
    fun `an existing file is replaced only when asked`() {
        write(text("brief.md", "one"))
        val before = Files.readAllBytes(document)
        val error = assertFailsWith<CiacolaDocumentException> { write(text("brief.md", "two")) }
        assertEquals(Reason.AlreadyExists, error.reason)
        assertContentEquals(before, Files.readAllBytes(document))

        write(text("brief.md", "two"), overwrite = true)
        CiacolaDocumentReader.open(document).use { assertEquals("two", it.readBytes("brief.md").decodeToString()) }
    }

    @Test
    fun `a document with a very long name is written and replaced`() {
        val long = root.resolve("a".repeat(220) + ".ciacola")
        write(text("brief.md", "one"), target = long)
        write(text("brief.md", "two"), target = long, overwrite = true)
        CiacolaDocumentReader.open(long).use { assertEquals("two", it.readBytes("brief.md").decodeToString()) }
        assertEquals(listOf(long.fileName.toString()), filesInRoot())
    }

    @Test
    fun `a failed write leaves the old document and no other file`() {
        write(text("brief.md", "one"))
        val before = Files.readAllBytes(document)

        val broken = CiacolaDocumentEntry("brief.md") { throw IOException("The disk is gone") }
        assertFailsWith<IOException> { write(broken, overwrite = true) }
        assertContentEquals(before, Files.readAllBytes(document))
        assertEquals(listOf("talk.ciacola"), filesInRoot())

        val noMove = object : AtomicFileOps by NativeAtomicFileOps {
            override fun atomicMove(from: Path, to: Path): Unit = throw IOException("No move")
        }
        assertFailsWith<IOException> { CiacolaDocumentWriter(fileOps = noMove).update(document, mapOf("brief.md" to null)) }
        assertContentEquals(before, Files.readAllBytes(document))
        assertEquals(listOf("talk.ciacola"), filesInRoot())
    }

    @Test
    fun `a file that changes while it is written stops the write`() {
        var reads = 0
        val changing = CiacolaDocumentEntry("assets/a.png") { "x".repeat(++reads).encodeToByteArray().inputStream() }
        assertFailsWith<IOException> { write(changing) }
        assertEquals(emptyList(), filesInRoot())
    }

    private fun filesInRoot(): List<String> =
        Files.list(root).use { files -> files.map { it.fileName.toString() }.sorted().toList() }
}
