package dev.bnorm.storyboard.easel.export

import dev.bnorm.storyboard.Storyboard
import dev.bnorm.storyboard.text.Text
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest

/** The file name each export suggests in its save dialog, from the deck's title. */
class ExportFileNameTest {

    private fun deck(title: String) = Storyboard.build(title = title) {
        scene(frames = listOf(0)) { Text("Scene") }
    }

    /** The name the PDF export hands the save dialog, which then cancels. */
    private suspend fun suggestedPdfName(title: String): String {
        val names = mutableListOf<String>()
        val exporter = StoryboardPdfExporter(chooseTarget = { names += it; null })
        exporter.export(deck(title))
        assertNull(exporter.status, "a cancelled dialog is not a failure")
        return names.single()
    }

    /** The name the MP4 export hands the save dialog, which then cancels. */
    private suspend fun suggestedVideoName(title: String): String {
        val names = mutableListOf<String>()
        val exporter = StoryboardVideoExporter(ffmpegChecker = { true }, chooseTarget = { names += it; null })
        exporter.export(deck(title))
        assertNull(exporter.status, "a cancelled dialog is not a failure")
        return names.single()
    }

    @Test
    fun pdfExportSuggestsANameTheFileSystemTakes() = runTest {
        assertEquals("Q3-Q4 plan", suggestedPdfName("Q3/Q4 plan"))
        assertEquals("Presentation", suggestedPdfName(""))
        assertEquals("NET for everyone", suggestedPdfName(".NET for everyone"))
    }

    @Test
    fun videoExportSuggestsANameTheFileSystemTakes() = runTest {
        assertEquals("Q3-Q4 plan", suggestedVideoName("Q3/Q4 plan"))
        assertEquals("Presentation", suggestedVideoName("  "))
        assertEquals("NET for everyone", suggestedVideoName(".NET for everyone"))
    }

    @Test
    fun ordinaryTitlesStayAsTheyAre() {
        for (title in listOf("Ciacola", "Release 1.2 (draft)", "Perché no", "発表 🎉")) {
            assertEquals(title, exportFileName(title))
        }
    }

    @Test
    fun aVeryLongTitleIsCutBetweenCharacters() {
        assertEquals("a".repeat(200), exportFileName("a".repeat(400)))
        // Each emoji is 4 bytes of UTF-8 and two Kotlin chars. After "a", 49 of them fit in 200 bytes.
        val emoji = "\uD83C\uDF89"
        assertEquals("a" + emoji.repeat(49), exportFileName("a" + emoji.repeat(100)))
        assertTrue("${exportFileName("é".repeat(400))} - Slide 100 - Build 100.jpeg".encodeToByteArray().size <= 255)
    }

    @Test
    fun aTitleOfOnlyDotsAndSpacesGivesTheFallback() {
        assertEquals("Presentation", exportFileName(" ... "))
        assertEquals("Slide", exportFileName("..", fallback = "Slide"))
    }
}
