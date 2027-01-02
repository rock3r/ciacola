package dev.sebastiano.ciacola.document

import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class CopyFileContentsTest {
    private val folder: Path = Files.createTempDirectory("ciacola-copy")
    private val source = folder.resolve("source.bin")
    private val target = folder.resolve("target.bin")

    @AfterTest
    fun tearDown() {
        source.toFile().setWritable(true)
        folder.toFile().deleteRecursively()
    }

    @Test
    fun `the copy of a read-only file can be changed and deleted`() {
        val bytes = ByteArray(100_000) { it.toByte() }
        Files.write(source, bytes)
        assertTrue(source.toFile().setReadOnly())

        copyFileContents(source, target)

        assertContentEquals(bytes, Files.readAllBytes(target))
        assertTrue(Files.isWritable(target))
        Files.delete(target)
    }

    @Test
    fun `it never replaces a file, and leaves nothing without a source`() {
        assertFailsWith<NoSuchFileException> { copyFileContents(source, target) }
        assertTrue(Files.notExists(target))

        Files.writeString(source, "new")
        Files.writeString(target, "old")
        assertFailsWith<FileAlreadyExistsException> { copyFileContents(source, target) }
        assertEquals("old", Files.readString(target))
    }
}
