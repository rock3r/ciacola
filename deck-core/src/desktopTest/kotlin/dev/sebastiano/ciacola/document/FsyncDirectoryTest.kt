package dev.sebastiano.ciacola.document

import java.nio.file.AccessDeniedException
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** Windows cannot open a folder as a file, so writing a folder to the disk must not even try there. */
@OptIn(ExperimentalPathApi::class)
class FsyncDirectoryTest {
    private val folder = Files.createTempDirectory("fsync-directory")
    private val opened = mutableListOf<Path>()

    /** Fails as Windows does. */
    private val refuse: (Path) -> Unit = { path ->
        opened.add(path)
        throw AccessDeniedException(path.toString())
    }

    @AfterTest
    fun tearDown() {
        folder.deleteRecursively()
    }

    @Test
    fun windowsDoesNotOpenTheFolder() {
        for (osName in listOf("Windows 10", "Windows 11", "Windows Server 2025")) fsyncDirectoryOn(osName, folder, refuse)
        assertEquals(emptyList(), opened)
    }

    @Test
    fun otherSystemsOpenItAndReportAFailure() {
        for (osName in listOf("Mac OS X", "Linux", "Darwin")) {
            assertFailsWith<AccessDeniedException>(osName) { fsyncDirectoryOn(osName, folder, refuse) }
        }
        assertEquals(List(3) { folder }, opened)
    }

    @Test
    fun aFolderThatIsNotThereIsSkipped() {
        fsyncDirectoryOn("Linux", folder.resolve("gone"), refuse)
        assertEquals(emptyList(), opened)
    }
}
