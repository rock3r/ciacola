package dev.sebastiano.ciacola.document

import java.io.IOException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse

/** [NativeAtomicFileOps.moveToNewFile] never replaces a file. */
@OptIn(ExperimentalPathApi::class)
class AtomicMoveToNewFileTest {
    private lateinit var root: Path
    private lateinit var from: Path
    private lateinit var to: Path

    @BeforeTest
    fun setUp() {
        root = Files.createTempDirectory("move-to-new-file")
        from = Files.writeString(root.resolve("from"), "new")
        to = root.resolve("to")
    }

    @AfterTest
    fun tearDown() {
        root.deleteRecursively()
    }

    @Test
    fun itMovesTheFileWhenThePathIsFree() {
        NativeAtomicFileOps.moveToNewFile(from, to)
        assertEquals("new", Files.readString(to))
        assertFalse(Files.exists(from))
    }

    @Test
    fun itFailsAndChangesNothingWhenThePathIsTaken() {
        Files.writeString(to, "old")
        assertFailsWith<FileAlreadyExistsException> { NativeAtomicFileOps.moveToNewFile(from, to) }
        assertEquals("old", Files.readString(to))
        assertEquals("new", Files.readString(from))
    }

    @Test
    fun aMissingFolderIsAnOrdinaryFailure() {
        assertFailsWith<IOException> { NativeAtomicFileOps.moveToNewFile(from, root.resolve("gone/to")) }
        assertEquals("new", Files.readString(from))
    }
}
