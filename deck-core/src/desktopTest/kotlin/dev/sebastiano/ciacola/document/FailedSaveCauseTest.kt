package dev.sebastiano.ciacola.document

import java.io.IOException
import java.nio.file.AccessDeniedException
import java.nio.file.FileSystemException
import kotlin.test.Test
import kotlin.test.assertEquals

/** The log gets the kind of an error and the reason of the system. Any other text could be from the deck. */
class FailedSaveCauseTest {
    @Test
    fun theReasonOfTheSystemIsKept() {
        assertEquals("IOException: No space left on device", technicalCauseOf(IOException("/decks/a.tmp: No space left on device")))
        assertEquals("IOException: errno=13", technicalCauseOf(IOException("renamex_np(RENAME_SWAP) failed with errno=13")))
        assertEquals("FileSystemException: Disk error", technicalCauseOf(FileSystemException("/decks/a", null, "Disk error")))
        assertEquals("AccessDeniedException", technicalCauseOf(AccessDeniedException("/decks/a")))
    }

    @Test
    fun otherTextIsLeftOut() {
        assertEquals("IOException", technicalCauseOf(IOException("Slide title")))
        assertEquals("IllegalStateException", technicalCauseOf(IllegalStateException("Speaker notes")))
        assertEquals("IOException", technicalCauseOf(IOException()))
        assertEquals(
            "CiacolaDocumentException: TooLarge, caused by IOException: Permission denied",
            technicalCauseOf(
                CiacolaDocumentException(CiacolaDocumentException.Reason.TooLarge, "Slide title", IOException("Slide title: Permission denied")),
            ),
        )
    }
}
