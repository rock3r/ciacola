package dev.sebastiano.ciacola.inspector.sync

import dev.sebastiano.ciacola.document.CloseFlushResult
import dev.sebastiano.ciacola.document.ConflictInfo
import dev.sebastiano.ciacola.document.ConflictKind
import dev.sebastiano.ciacola.document.DocumentIssue
import dev.sebastiano.ciacola.document.IssueSeverity
import dev.sebastiano.ciacola.document.WriteFailure
import java.io.IOException
import java.nio.file.AccessDeniedException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Every problem with saving reads as plain sentences. The technical words of the file code stay out. */
class SyncProblemWordsTest {
    private val jargon = Regex("quarantin|exchange|baseline|hash|sync|journal|errno|exception|persist|flush", RegexOption.IGNORE_CASE)

    private fun assertPlain(text: String, from: String) {
        assertTrue(!jargon.containsMatchIn(text), "“$text” is technical (from “$from”)")
        assertTrue(text.endsWith("."), "“$text” is not a sentence (from “$from”)")
        assertTrue("Retry" !in text, "“$text” asks for Retry (from “$from”)")
    }

    @Test
    fun everyFailureBeforeTheSaveIsPlain() {
        val messages = listOf(
            "Another Studio has this deck open.",
            "Could not create the sync folder: /decks/.sync",
            "Could not create the deck file: /decks/talk.deck.json",
            "The deck file is on disk, but directory sync failed: Input/output error",
            "Cannot save unsaved edits while read-only: Another Studio instance holds lock on talk.",
            "Unsaved edits remain in memory after close flush.",
            "Refused to persist document with load errors: DUPLICATE_NODE_ID",
            "Quarantine sweep failed before write: null",
            "Sync baseline hash is not initialized.",
            "Failed to read target: /decks/talk.deck.json",
            "Failed preparing save files: /decks/.sync/tmp",
            "Atomic exchange failed: java.lang.IllegalStateException",
            "renamex_np(RENAME_SWAP) failed with errno=13",
            "talk.ciacola does not have all edits yet.",
        )
        for (message in messages) {
            val text = saveFailureText(WriteFailure.BeforeExchange(message))
            assertPlain(text, message)
            assertTrue(text.startsWith("Studio could not save the deck file."), text)
        }
    }

    @Test
    fun everyFailureAfterTheSaveSaysThatTheDeckIsSaved() {
        val messages = listOf(
            "Studio's version is installed on disk, but directory sync failed: null",
            "Studio's version is installed on disk, but hashing displaced file failed: null",
            "Studio's version is installed on disk, but quarantining displaced file failed: null",
            "Studio's version is installed and quarantined, but removing journal failed: null",
        )
        for (message in messages) {
            val text = saveFailureText(WriteFailure.AfterExchange(displacedAt = "/decks/old", message = message))
            assertPlain(text, message)
            assertTrue(text.startsWith("Studio saved the deck file"), text)
        }
    }

    @Test
    fun theDialogDoesNotSayUnsavedWhenTheEditsAreInTheFile() {
        val unsaved = "Unsaved changes couldn\u2019t be saved"
        fun conflict(kind: ConflictKind) = CloseFlushResult.HeldConflict(
            ConflictInfo(kind = kind, targetPath = "/decks/talk", theirsPath = "/decks/old", theirsHash = "h", reason = "r"),
        )
        assertEquals(unsaved, heldCloseTitle(CloseFlushResult.HeldWriteFailed(WriteFailure.BeforeExchange("m"))))
        assertEquals(unsaved, heldCloseTitle(conflict(ConflictKind.Unwritten)))
        val finished = heldCloseTitle(CloseFlushResult.HeldWriteFailed(WriteFailure.AfterExchange(displacedAt = "/decks/old", message = "m")))
        assertEquals("The last save didn\u2019t finish", finished)
        assertEquals("You haven\u2019t chosen a version yet", heldCloseTitle(conflict(ConflictKind.Overwrote)))
    }

    @Test
    fun aMissingFileOrFolderIsPlain() {
        for (folderMissing in listOf(true, false)) {
            val failure = WriteFailure.FileMissing(folderMissing)
            assertPlain(saveFailureText(failure), failure.message)
        }
        assertPlain(SyncBannerLabels.FILE_MISSING_TEXT, "banner")
        assertPlain(SyncBannerLabels.FOLDER_MISSING_TEXT, "banner")
        assertTrue(SyncBannerLabels.SAVE_AS_NEW_FILE in SyncBannerLabels.FILE_MISSING_TEXT)
        assertFalse(SyncBannerLabels.SAVE_AS_NEW_FILE in SyncBannerLabels.FOLDER_MISSING_TEXT, "that link is not there")
    }

    @Test
    fun theBannerSaysThatStudioKeepsTryingOnlyWhenItDoes() {
        fun keepsTrying(failure: WriteFailure): Boolean {
            val text = failedSaveBannerText(failure)
            assertPlain(text, failure.message)
            return SyncBannerLabels.KEEPS_TRYING_TEXT in text
        }
        val message = "Failed preparing save files: No space left on device"
        assertTrue(keepsTrying(WriteFailure.BeforeExchange(message)))
        assertTrue(keepsTrying(WriteFailure.AfterExchange("/decks/old", "removing journal failed: null")))

        assertFalse(keepsTrying(WriteFailure.BeforeExchange("Refused to persist document with load errors: X", waitsForChange = true)))
        assertFalse(keepsTrying(WriteFailure.AfterExchange("/decks/old", "moved", isFileMissing = true)))
        assertFalse(keepsTrying(WriteFailure.FileMissing(folderMissing = false)))
        assertFalse(keepsTrying(WriteFailure.FileMissing(folderMissing = true)))

        assertEquals(
            "Studio could not save the deck file. The disk is full. Free some space. Studio keeps trying. Your edits are still in Studio.",
            failedSaveBannerText(WriteFailure.BeforeExchange(message)),
        )
    }

    @Test
    fun theCauseSaysWhatToDoWhenTheDiskIsFullOrLocked() {
        assertEquals(
            "The disk is full. Free some space.",
            saveFailureReason(WriteFailure.BeforeExchange("Failed preparing save files: No space left on device")),
        )
        assertEquals(
            "Ciacola has no permission to use the file or its folder.",
            saveFailureReason(WriteFailure.BeforeExchange("Atomic exchange failed: Permission denied")),
        )
        assertNull(saveFailureReason(WriteFailure.BeforeExchange("Sync baseline hash is not initialized.")))
    }

    @Test
    fun conflictsArePlain() {
        val reasons = listOf(
            "Target file changed externally before save.",
            "Save displaced an external version not yet seen by Studio.",
            "Recovered save displaced an external version; see quarantine.",
            "A tool with an open file handle modified a displaced file after save.",
            "talk.ciacola was changed outside Studio.",
        )
        for (kind in ConflictKind.entries) {
            for (reason in reasons) {
                val info = ConflictInfo(kind = kind, targetPath = "/t", theirsPath = "/o", theirsHash = "x", reason = reason)
                assertPlain(conflictText(info), reason)
                assertPlain(heldCloseText(CloseFlushResult.HeldConflict(info)).orEmpty(), reason)
            }
        }
    }

    @Test
    fun theNumberOfErrorsHasTheRightForm() {
        val issue = DocumentIssue(code = "X", severity = IssueSeverity.LoadError, address = "<root>", message = "m")
        assertEquals(
            "The deck file on disk has 1 error, so Studio did not overwrite it.",
            heldCloseText(CloseFlushResult.HeldExternalInvalid(listOf(issue))),
        )
        assertEquals(
            "The deck file on disk has 2 errors, so Studio did not overwrite it.",
            heldCloseText(CloseFlushResult.HeldExternalInvalid(listOf(issue, issue))),
        )
    }

    @Test
    fun readOnlyReasonsAndNewerDecksArePlain() {
        val newer = "Deck format version 3 is newer than supported version 2; opened read-only without modifying the file."
        val reasons = listOf(
            "Another Studio instance holds lock on talk.deck.json.",
            "Opened from packaged classpath resource (decks/talk); set -Dciacola.decks.dir to edit.",
            "Read-only file: /decks/talk.deck.json",
            "renamex_np(RENAME_SWAP) unsupported on filesystem (errno=45)",
            newer,
        )
        for (reason in reasons) assertPlain(readOnlyReasonText(reason), reason)
        assertTrue(readOnlyReasonText(newer).startsWith(NEWER_FORMAT_TITLE))
        assertEquals("Studio did not change the file.", newerFormatDetail(newer))
    }

    @Test
    fun aSystemThatCannotSaveIsNotCalledADiskProblem() {
        val system = "Atomic file exchange is not supported on OS 'FreeBSD'"
        assertPlain(readOnlyReasonText(system), system)
        assertEquals(
            "Studio cannot edit decks on this system. Open the deck on macOS, Windows or Linux to edit it.",
            readOnlyReasonText(system),
        )
        val disk = "renameat2(RENAME_EXCHANGE) unsupported on filesystem (errno=22)"
        assertEquals(
            "Studio cannot save safely on this disk. Copy the deck to another disk to edit it.",
            readOnlyReasonText(disk),
        )
        assertEquals(
            readOnlyReasonText(disk),
            readOnlyReasonText("ReplaceFileW unsupported on filesystem (errno=50)"),
        )
    }

    @Test
    fun aFileThatAnotherProgramUsesOnWindowsIsNamedAsTheCause() {
        val texts = listOf(
            "Another program is using the file.",
            "Another program is using the file, or Ciacola has no permission to change it.",
            "The file is set to read-only.",
            "Windows could not replace the file.",
            "Another program is using the last saved version, so Studio could not put it back in its place yet.",
        )
        for (text in texts) {
            assertEquals(text, saveFailureReason(WriteFailure.BeforeExchange(text)))
            assertPlain(failedSaveBannerText(WriteFailure.BeforeExchange(text)), text)
        }
        assertEquals(
            "The disk is full. Free some space.",
            saveFailureReason(WriteFailure.BeforeExchange("There is not enough space on the disk.")),
        )
    }

    @Test
    fun aFailedActionGivesTheReasonWithoutClassNamesOrPaths() {
        val errors = listOf(
            IllegalStateException("No active conflict to resolve."),
            IllegalStateException("Quarantined .theirs file is not a valid deck."),
            IllegalStateException("Not in ExternalInvalid state."),
            IllegalStateException(),
            IOException("Target file is not a valid deck."),
            IOException(),
            AccessDeniedException("/decks/.sync/journal"),
        )
        for (error in errors) assertPlain(fileActionFailureReason(error), error.toString())
        assertEquals(
            "The deck changed at the same time. Try again.",
            fileActionFailureReason(IOException("The deck changed at the same time. Try again.")),
        )
    }
}
