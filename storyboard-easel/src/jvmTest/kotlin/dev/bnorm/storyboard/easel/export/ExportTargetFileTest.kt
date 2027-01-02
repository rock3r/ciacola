package dev.bnorm.storyboard.easel.export

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import dev.bnorm.storyboard.SceneFormat
import dev.bnorm.storyboard.Storyboard
import java.io.IOException
import java.nio.file.AccessDeniedException
import java.nio.file.FileSystemException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import kotlin.io.path.createFile
import kotlin.io.path.fileSize
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.readBytes
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest

/** What an export does to the file it writes, and to the one that was there before. */
class ExportTargetFileTest {

    private val deck = Storyboard.build(title = "Target", format = SceneFormat(IntSize(64, 36), Density(1f))) {
        scene(frames = listOf(0)) { Box(Modifier.fillMaxSize().background(Color.Red)) }
    }

    private fun withDirectory(block: suspend (Path) -> Unit) = runTest {
        val dir = Files.createTempDirectory("export-target")
        try {
            block(dir)
        } finally {
            if (isPosix(dir)) Files.setPosixFilePermissions(dir, PosixFilePermissions.fromString("rwx------"))
            dir.toFile().deleteRecursively()
        }
    }

    private fun isPosix(path: Path) = "posix" in path.fileSystem.supportedFileAttributeViews()

    /**
     * Exports over an older file that also has a second name (a hard link). An export that writes into
     * the older file changes both, so a full disk or a cancel halfway would destroy it. An export that
     * puts a finished file in its place leaves the second name with the old bytes.
     */
    private fun assertOlderExportIsReplacedNotOverwritten(name: String, export: suspend (Path) -> Unit) =
        withDirectory { dir ->
            val target = dir.resolve(name).apply { writeText("older export") }
            val older = Files.createLink(dir.resolve("older"), target)
            export(target)
            assertTrue(target.fileSize() > "older export".length, "The new export has the final name")
            assertEquals("older export", older.readText(), "The older file must not be written to")
            assertEquals(setOf("older", name), dir.listDirectoryEntries().map { it.fileName.toString() }.toSet())
        }

    @Test
    fun pdfExportNeverWritesIntoAnOlderExport() = assertOlderExportIsReplacedNotOverwritten("deck.pdf") { target ->
        val exporter = StoryboardPdfExporter()
        exporter.exportAsPdf(deck, target)
        assertNull(exporter.status)
    }

    @Test
    fun imageExportNeverWritesIntoAnOlderExport() = assertOlderExportIsReplacedNotOverwritten("slide.png") { target ->
        val exporter = StoryboardImageExporter()
        exporter.exportAsImage(deck, Storyboard.Index(0, 0), target)
        assertNull(exporter.status)
    }

    @Test
    fun aWriteThatFailsHalfwayKeepsTheOlderFileAndLeavesNothingBehind() = withDirectory { dir ->
        val target = dir.resolve("deck.pdf").apply { writeText("older export") }
        assertFailsWith<IOException> {
            writeExportFile(target, ByteArray(100)) { file, bytes ->
                Files.write(file, bytes.copyOf(50))
                throw IOException("No space left on device")
            }
        }
        assertEquals("older export", target.readText())
        assertEquals(listOf(target), dir.listDirectoryEntries())
    }

    @Test
    fun aCancelledWriteIsAnInterruptionAndKeepsTheOlderFile() = withDirectory { dir ->
        val target = dir.resolve("deck.pdf").apply { writeText("older export") }
        try {
            Thread.currentThread().interrupt()
            assertFailsWith<InterruptedException> { writeExportFile(target, ByteArray(100)) }
        } finally {
            Thread.interrupted()
        }
        assertEquals("older export", target.readText())
        assertEquals(listOf(target), dir.listDirectoryEntries())
    }

    @Test
    fun aSymbolicLinkStaysALinkAndItsFileGetsTheExport() = withDirectory { dir ->
        if (!isPosix(dir)) return@withDirectory
        val real = dir.resolve("real.pdf").apply { writeText("older export") }
        val link = Files.createSymbolicLink(dir.resolve("link.pdf"), real)
        val bytes = ByteArray(100) { it.toByte() }
        writeExportFile(link, bytes)
        assertTrue(Files.isSymbolicLink(link))
        assertContentEquals(bytes, real.readBytes())
    }

    @Test
    fun aSymbolicLinkToAFileThatDoesNotExistYetStaysALink() = withDirectory { dir ->
        if (!isPosix(dir)) return@withDirectory
        val folder = Files.createDirectory(dir.resolve("exports"))
        Files.createSymbolicLink(folder.resolve("latest.pdf"), Path.of("today.pdf"))
        val link = Files.createSymbolicLink(dir.resolve("link.pdf"), Path.of("exports/latest.pdf"))
        val bytes = ByteArray(100) { it.toByte() }
        writeExportFile(link, bytes)
        assertTrue(Files.isSymbolicLink(link))
        assertTrue(Files.isSymbolicLink(folder.resolve("latest.pdf")))
        assertContentEquals(bytes, folder.resolve("today.pdf").readBytes())
    }

    @Test
    fun linksThatPointAtEachOtherFailTheExport() = withDirectory { dir ->
        if (!isPosix(dir)) return@withDirectory
        val link = Files.createSymbolicLink(dir.resolve("a.pdf"), Path.of("b.pdf"))
        Files.createSymbolicLink(dir.resolve("b.pdf"), Path.of("a.pdf"))
        assertFailsWith<IOException> { writeExportFile(link, ByteArray(100)) }
        assertTrue(Files.isSymbolicLink(link))
    }

    @Test
    fun replacingAnExportKeepsItsPermissions() = withDirectory { dir ->
        if (!isPosix(dir)) return@withDirectory
        for (mode in listOf("rw-------", "rw-rw-rw-")) {
            val target = dir.resolve("deck.pdf").apply { writeText("older export") }
            Files.setPosixFilePermissions(target, PosixFilePermissions.fromString(mode))
            writeExportFile(target, ByteArray(100))
            assertEquals(100, target.fileSize())
            assertEquals(mode, PosixFilePermissions.toString(Files.getPosixFilePermissions(target)))
        }
    }

    @Test
    fun aWriteProtectedFileIsNotReplaced() = withDirectory { dir ->
        val target = dir.resolve("deck.pdf").apply { writeText("protected") }
        target.toFile().setWritable(false)
        if (Files.isWritable(target)) return@withDirectory // A superuser may write anything.
        assertFailsWith<AccessDeniedException> { writeExportFile(target, ByteArray(100)) }
        assertEquals("protected", target.readText())
    }

    @Test
    fun aReadOnlyFolderIsNamedAsTheReason() = withDirectory { dir ->
        if (!isPosix(dir)) return@withDirectory
        Files.setPosixFilePermissions(dir, PosixFilePermissions.fromString("r-xr-xr-x"))
        if (Files.isWritable(dir)) return@withDirectory // A superuser may write anything.
        val exporter = StoryboardPdfExporter()
        exporter.exportAsPdf(deck, dir.resolve("deck.pdf"))
        val status = assertIs<ExportStatus.Failed>(exporter.status)
        // The JDK's own message is only the path.
        assertTrue("no permission" in status.message, status.message)
    }

    @Test
    fun aPdfThatCannotBeSavedFailsBeforeAnySlideIsDrawn() = withDirectory { dir ->
        var drawn = false
        val watched = Storyboard.build(title = "Target", format = SceneFormat(IntSize(64, 36), Density(1f))) {
            scene(frames = listOf(0)) { drawn = true }
        }
        val reported = mutableListOf<String>()
        val coordinator = ExportCoordinator()
        coordinator.observer = object : ExportObserver {
            override fun onExportStarted(kind: String, target: Path, details: String) {
                reported.add("started ${target.fileName}")
            }

            override fun onExportEnded(kind: String, target: Path?, durationMs: Long, outcome: ExportOutcome, error: Throwable?) {
                reported.add("$outcome ${target?.fileName}")
            }
        }
        val exporter = StoryboardPdfExporter(coordinator)
        exporter.exportAsPdf(watched, dir.resolve("missing/deck.pdf"))
        val status = assertIs<ExportStatus.Failed>(exporter.status)
        assertTrue("the folder does not exist" in status.message, status.message)
        assertFalse(drawn)
        assertEquals(listOf("started deck.pdf", "Failed deck.pdf"), reported)

        exporter.exportAsPdf(watched, dir.resolve("deck.pdf"))
        assertTrue(drawn, "A PDF that can be saved draws the slide")
        assertEquals(listOf("deck.pdf"), dir.listDirectoryEntries().map { it.fileName.toString() })
    }

    @Test
    fun aFileThatAnotherAppHasOpenFailsBeforeTheExportStarts() = withDirectory { dir ->
        val target = dir.resolve("deck.mp4").apply { writeText("older export") }
        val failure = assertFailsWith<FileSystemException> {
            createExportTempFile(target, extension = "mp4") { throw FileSystemException(it.toString(), null, "in use") }
        }
        assertEquals("cannot write $target: it is protected, or another app has it open", exportErrorDetail(failure))
        assertEquals(listOf(target), dir.listDirectoryEntries())
        assertEquals("older export", target.readText())
    }

    @Test
    fun aFinishedExportThatCannotTakeItsNameNamesTheChosenFile() = withDirectory { dir ->
        if (!isPosix(dir)) return@withDirectory
        val target = dir.resolve("deck.pdf").apply { writeText("older export") }
        val failure = assertFailsWith<AccessDeniedException> {
            writeExportFile(target, ByteArray(100)) { file, bytes ->
                Files.write(file, bytes)
                Files.setPosixFilePermissions(dir, PosixFilePermissions.fromString("r-xr-xr-x"))
                // A superuser may write anything, so the move does not fail for them.
                if (Files.isWritable(dir)) throw AccessDeniedException(file.toString(), target.toString(), null)
            }
        }
        val detail = exportErrorDetail(failure)
        assertTrue(target.toString() in detail, detail)
        assertTrue(".storyboard-export" !in detail, "The hidden temporary file means nothing to the user: $detail")
        assertEquals("older export", target.readText())
    }

    @Test
    fun anExportHasThePermissionsOfAnyNewFile() = withDirectory { dir ->
        if (!isPosix(dir)) return@withDirectory
        val plain = dir.resolve("plain").createFile()
        val export = createExportTempFile(dir.resolve("deck.mp4"), extension = "mp4")
        assertEquals(Files.getPosixFilePermissions(plain), Files.getPosixFilePermissions(export))
    }
}
