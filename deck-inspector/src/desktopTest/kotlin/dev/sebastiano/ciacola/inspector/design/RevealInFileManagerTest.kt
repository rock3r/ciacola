package dev.sebastiano.ciacola.inspector.design

import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class RevealInFileManagerTest {
    private val file = Path.of("/talks/My talk, 2027 è.pdf").toAbsolutePath()

    @Test
    fun linuxFileManagersGetTheFileAsOneAddress() {
        val address = showItemsCommand(file).single { it.startsWith("array:string:") }.removePrefix("array:string:")

        assertTrue(address.startsWith("file:///"), address)
        assertTrue(address.endsWith("/talks/My%20talk%2C%202027%20%C3%A8.pdf"), address)
    }

    @Test
    fun linuxOpensTheFolderOnlyWhenNoFileManagerAnswers() {
        val opened = mutableListOf<Path>()

        revealOnLinux(file, run = { true }, openFolder = opened::add)
        assertEquals(emptyList(), opened)

        revealOnLinux(file, run = { false }, openFolder = opened::add)
        assertEquals(listOf(file.parent), opened)
    }

    @Test
    fun explorerGetsTheWholePathInQuotes() {
        assertEquals(listOf("C:\\Windows\\explorer.exe", "/select,", "\"$file\""), explorerCommand(file, "C:\\Windows"))
        assertEquals("explorer.exe", explorerCommand(file, null).first())
    }
}
