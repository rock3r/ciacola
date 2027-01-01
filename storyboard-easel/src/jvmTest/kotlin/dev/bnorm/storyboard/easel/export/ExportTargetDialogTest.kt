package dev.bnorm.storyboard.easel.export

import java.awt.Dialog
import java.awt.Frame
import java.awt.GraphicsEnvironment
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame

class ExportTargetDialogTest {
    @Test
    fun theDialogBelongsToTheMainWindowAndNotToAMenu() {
        // Java creates no windows without a display. This test never shows one.
        if (GraphicsEnvironment.isHeadless()) return
        val studio = Frame()
        val menu = Dialog(studio)
        val submenu = Dialog(menu)

        assertSame(studio, mainWindowOf(studio))
        assertSame(studio, mainWindowOf(submenu))
        assertNull(mainWindowOf(null))

        studio.dispose()
    }

    private val folder: Path = Files.createTempDirectory("export-target-")

    @AfterTest
    fun deleteFolder() {
        folder.toFile().deleteRecursively()
    }

    private fun ask(vararg answers: String?, suggestions: MutableList<Path> = mutableListOf()): Path? {
        val next = answers.iterator()
        return askForExportTarget("Talk", "png", setOf("png", "jpg")) { suggested ->
            suggestions.add(suggested)
            next.next()?.let(folder::resolve)
        }
    }

    @Test
    fun cancelGivesNoFile() = assertNull(ask(null))

    @Test
    fun aKnownExtensionStaysAndAnotherNameGetsOne() {
        assertEquals(folder.resolve("a.JPG"), ask("a.JPG"))
        assertEquals(folder.resolve("a.png"), ask("a"))
        assertEquals(folder.resolve("v1.2.png"), ask("v1.2"))
    }

    @Test
    fun theDialogAsksAgainBeforeAnAddedExtensionReplacesAFile() {
        Files.createFile(folder.resolve("a.png"))
        val suggestions = mutableListOf<Path>()

        assertNull(ask("a", null, suggestions = suggestions))

        assertEquals(listOf(Path.of("Talk.png"), folder.resolve("a.png")), suggestions)
        // The dialog itself asks about a name that it shows in full.
        assertEquals(folder.resolve("a.png"), ask("a.png"))
    }
}
