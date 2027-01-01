package dev.sebastiano.ciacola.studio

import java.awt.FileDialog
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class FilePickerTest {
    @Test
    fun eachPickerOffersItsOwnFiles() {
        val names = listOf("talk.ciacola", "Talk.CIACOLA", "talk.deck.json", "data.json", "a.png", "b.SVG", "s.icls", "guide.md", "ciacola", "notes.txt")
        fun offered(files: PickableFiles) = names.filter(files::accepts)

        assertEquals(listOf("talk.ciacola", "Talk.CIACOLA", "talk.deck.json"), offered(PickableFiles.Decks))
        assertEquals(listOf("a.png", "b.SVG"), offered(PickableFiles.Images))
        assertEquals(listOf("talk.deck.json", "data.json", "s.icls"), offered(PickableFiles.CodeSchemes))
        assertEquals(listOf("guide.md"), offered(PickableFiles.Markdown))
    }

    @Test
    fun theDeckPickerOffersWhatStudioOpens() {
        for (name in listOf("talk.ciacola", "talk.DECK.json", "talk.json", "talk.zip", "talk.deck")) {
            assertEquals(deckFileStem(name) != null, PickableFiles.Decks.accepts(name), name)
        }
    }

    /** Windows makes its pattern from the ending, so a dot at the start would hide every file. */
    @Test
    fun endingsHaveNoDotAtTheStart() {
        val all = listOf(PickableFiles.Decks, PickableFiles.Images, PickableFiles.CodeSchemes, PickableFiles.Markdown)
        assertFalse(all.flatMap { it.endings }.any { it.startsWith(".") || it.isBlank() })
    }

    /** The calls use reflection, so the compiler does not see when a new version of the API changes them. */
    @Test
    fun theFilterOfTheRuntimeIsThere() {
        assertEquals("com.jetbrains.JBRFileDialog", WindowsFileFilter.dialogOf.returnType.name)
        assertEquals(listOf(FileDialog::class.java), WindowsFileFilter.dialogOf.parameterTypes.toList())
        assertTrue(WindowsFileFilter.setExtensions.parameterTypes.contentEquals(arrayOf(String::class.java, Array<String>::class.java)))
    }

    /** The deck list and the menus are windows that close when the file dialog opens. */
    @Test
    fun aFileDialogBelongsToAWindowThatStays() {
        val owners = mapOf("submenu" to "menu", "menu" to "sheet", "sheet" to "story")
        fun ownerFor(active: String?) = firstLastingWindow(active, owners::get) { it == "sheet" || it == "story" }

        assertEquals("sheet", ownerFor("submenu"))
        assertEquals("sheet", ownerFor("sheet"))
        assertEquals("story", ownerFor("story"))
        assertEquals(null, ownerFor("menu of another app"))
        assertEquals(null, ownerFor(null))
    }
}
