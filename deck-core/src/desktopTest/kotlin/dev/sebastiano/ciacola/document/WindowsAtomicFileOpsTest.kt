package dev.sebastiano.ciacola.document

import java.io.IOException
import java.nio.file.AccessDeniedException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.FileSystemException
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** Every state and every error of the exchange on Windows, with [FakeWindows] and real files. */
@OptIn(ExperimentalPathApi::class)
class WindowsAtomicFileOpsTest {
    private val folder: Path = Files.createTempDirectory("windows-exchange")
    private val new: Path = Files.writeString(folder.resolve("save.tmp"), "new")
    private val target: Path = Files.writeString(folder.resolve("Talk.deck.json"), "old")
    private val displaced: Path = WindowsAtomicFileOps.displacedPathOf(new, target)
    private val windows = FakeWindows()

    @AfterTest
    fun tearDown() {
        folder.deleteRecursively()
    }

    private fun textOf(file: Path): String? = if (Files.exists(file)) Files.readString(file) else null

    private fun assertFiles(atA: String?, atB: String?, atD: String? = null) =
        assertEquals(listOf(atA, atB, atD), listOf(textOf(new), textOf(target), textOf(displaced)), "A, B and D")

    private fun finish() = windows.ops.finishInterruptedExchanges(folder, target) { folder.resolve("kept-$it") }

    private fun stopAfter(step: ReplaceStep) {
        windows.stopAfter = step
        assertFailsWith<PowerLoss> { windows.ops.exchange(new, target) }
        windows.stopAfter = null
    }

    @Test
    fun theTwoFilesChangePlaces() {
        assertEquals(AtomicExchangeResult.Success, windows.ops.exchange(new, target))
        assertFiles(atA = "old", atB = "new")
        assertEquals(emptyList(), windows.waits)
    }

    @Test
    fun everyStopLeavesAStateThatCanBeFinished() {
        stopAfter(ReplaceStep.NotStarted)
        assertFiles(atA = "new", atB = "old")
        finish()
        assertFiles(atA = "new", atB = "old")

        stopAfter(ReplaceStep.HalfWay)
        assertFiles(atA = "new", atB = null, atD = "old")
        assertEquals(listOf(displaced), windows.ops.interruptedExchanges(folder, target))
        finish()
        assertFiles(atA = "new", atB = "old")

        stopAfter(ReplaceStep.Installed)
        assertFiles(atA = null, atB = "new", atD = "old")
        finish()
        assertFiles(atA = "old", atB = "new")

        stopAfter(ReplaceStep.Finished)
        assertFiles(atA = "new", atB = "old")
        assertEquals(emptyList(), windows.ops.interruptedExchanges(folder, target))
    }

    @Test
    fun aFileThatAppearedInTheHalfStateStaysAndNoVersionIsLost() {
        stopAfter(ReplaceStep.HalfWay)
        Files.writeString(target, "someone else")
        Files.writeString(folder.resolve("kept-0"), "taken")
        finish()
        assertFiles(atA = "new", atB = "someone else")
        assertEquals("taken", textOf(folder.resolve("kept-0")))
        assertEquals("old", textOf(folder.resolve("kept-1")))
    }

    @Test
    fun aFileThatAppearsDuringTheCallStays() {
        windows.replaceErrors.add(WindowsError.UNABLE_TO_MOVE_REPLACEMENT_2)
        windows.onHalfWay = { Files.writeString(target, "someone else") }
        assertIs<AtomicExchangeResult.Failed>(windows.ops.exchange(new, target))
        assertFiles(atA = "new", atB = "someone else", atD = "old")
    }

    @Test
    fun theUserGetsAFileAlsoWhenTheNewOneIsGone() {
        stopAfter(ReplaceStep.HalfWay)
        Files.delete(new)
        finish()
        assertFiles(atA = null, atB = "old")
    }

    @Test
    fun theNewestVersionGoesBackWhenThereAreMore() {
        stopAfter(ReplaceStep.HalfWay)
        val older = WindowsAtomicFileOps.displacedPathOf(folder.resolve("other.tmp"), target)
        Files.writeString(older, "much older")
        Files.setLastModifiedTime(older, FileTime.fromMillis(1_000L))
        finish()
        assertEquals("old", textOf(target))
        assertEquals("much older", textOf(folder.resolve("other.tmp")))
    }

    @Test
    fun theDisplacedFileIsFoundForAnotherSpellingButNotForAnotherDeck() {
        stopAfter(ReplaceStep.HalfWay)
        assertEquals(listOf(displaced), windows.ops.interruptedExchanges(folder, folder.resolve("TALK.deck.json")))
        assertEquals(emptyList(), windows.ops.interruptedExchanges(folder, folder.resolve("Other.deck.json")))
        assertEquals(emptyList(), windows.ops.interruptedExchanges(folder.resolve("gone"), target))
    }

    @Test
    fun aFileThatIsInUseForAMomentIsTriedAgain() {
        val passing = listOf(5, 32, 33, 303, 1175, 1176, 1177)
        for (error in passing) {
            windows.replaceErrors.addAll(listOf(error, error))
            Files.writeString(new, "new")
            Files.writeString(target, "old")
            windows.waits.clear()
            assertEquals(AtomicExchangeResult.Success, windows.ops.exchange(new, target), "error $error")
            assertFiles(atA = "old", atB = "new")
            assertEquals(2, windows.waits.size, "error $error")
        }
    }

    @Test
    fun aFileThatStaysInUseFailsWithinASecondAndChangesNothing() {
        for (error in listOf(5, 32, 33, 1175, 1176, 1177)) {
            windows.replaceErrors.clear()
            repeat(50) { windows.replaceErrors.add(error) }
            windows.waits.clear()
            val result = assertIs<AtomicExchangeResult.Failed>(windows.ops.exchange(new, target), "error $error")
            assertEquals(error, result.errno)
            assertFiles(atA = "new", atB = "old")
            assertTrue(windows.waits.sum() in 100L..999L, "waited ${windows.waits.sum()} ms")
        }
    }

    @Test
    fun aReadOnlyFileAndOtherErrorsAreNotTriedAgain() {
        windows.readOnly = target
        assertEquals("The file is set to read-only.", assertIs<AtomicExchangeResult.Failed>(windows.ops.exchange(new, target)).message)
        windows.readOnly = null
        for (error in listOf(87, 112)) {
            windows.replaceErrors.add(error)
            assertEquals(error, assertIs<AtomicExchangeResult.Failed>(windows.ops.exchange(new, target)).errno)
        }
        assertEquals(emptyList(), windows.waits)
        assertEquals(3, windows.replaceCalls)
        assertFiles(atA = "new", atB = "old")
    }

    @Test
    fun aDiskThatCannotDoItIsUnsupported() {
        for (error in listOf(1, 17, 50, 120)) {
            windows.replaceErrors.add(error)
            assertIs<AtomicExchangeResult.Unsupported>(windows.ops.exchange(new, target), "error $error")
        }
        assertFiles(atA = "new", atB = "old")
    }

    @Test
    fun aRefusedLastMoveIsStillASaveAndCanBeFinishedLater() {
        windows.moveError = { from, _ -> if (from == displaced) WindowsError.SHARING_VIOLATION else null }
        assertEquals(AtomicExchangeResult.Success, windows.ops.exchange(new, target))
        assertFiles(atA = null, atB = "new", atD = "old")
        assertFailsWith<IOException> { finish() }
        assertFiles(atA = null, atB = "new", atD = "old")
        windows.moveError = { _, _ -> null }
        finish()
        assertFiles(atA = "old", atB = "new")
    }

    @Test
    fun aRefusedWayBackKeepsTheOldVersionUntilItCanGoBack() {
        repeat(2) { windows.replaceErrors.add(WindowsError.UNABLE_TO_MOVE_REPLACEMENT_2) }
        windows.moveError = { from, _ -> if (from == displaced) WindowsError.SHARING_VIOLATION else null }
        assertIs<AtomicExchangeResult.Failed>(windows.ops.exchange(new, target))
        assertFiles(atA = "new", atB = null, atD = "old")
        // Another exchange with the same names must not write over the only copy.
        assertIs<AtomicExchangeResult.Failed>(windows.ops.exchange(new, target))
        assertFiles(atA = "new", atB = null, atD = "old")
        windows.moveError = { _, _ -> null }
        windows.replaceErrors.clear()
        assertEquals(AtomicExchangeResult.Success, windows.ops.exchange(new, target))
        assertFiles(atA = "old", atB = "new")
    }

    @Test
    fun theProbeLeavesNoFilesAndABusyFileDoesNotMakeTheDeckReadOnly() {
        val before = Files.list(folder).use { it.toList() }.toSet()
        assertEquals(AtomicExchangeResult.Success, windows.ops.probeExchangeSupport(folder))
        repeat(50) { windows.replaceErrors.add(WindowsError.SHARING_VIOLATION) }
        assertEquals(AtomicExchangeResult.Success, windows.ops.probeExchangeSupport(folder))
        windows.replaceErrors.clear()
        windows.replaceErrors.add(WindowsError.NOT_SUPPORTED)
        assertIs<AtomicExchangeResult.Unsupported>(windows.ops.probeExchangeSupport(folder))
        assertEquals(before, Files.list(folder).use { it.toList() }.toSet())
    }

    @Test
    fun aMoveToANewFileNeverReplaces() {
        assertFailsWith<FileAlreadyExistsException> { windows.ops.moveToNewFile(new, target) }
        for (error in listOf(80, 183)) {
            windows.moveError = { _, _ -> error }
            assertFailsWith<FileAlreadyExistsException>("error $error") { windows.ops.moveToNewFile(new, folder.resolve("free")) }
        }
        assertFiles(atA = "new", atB = "old")
        assertEquals(emptyList(), windows.waits)
    }

    @Test
    fun theErrorsOfAMoveHaveTheirOwnExceptions() {
        fun failureFor(error: Int): IOException {
            windows.moveError = { _, _ -> error }
            return assertFailsWith<IOException>("error $error") { windows.ops.atomicMove(new, target) }
        }
        assertIs<NoSuchFileException>(failureFor(2))
        assertIs<NoSuchFileException>(failureFor(3))
        assertIs<AccessDeniedException>(failureFor(5))
        assertIs<AtomicMoveNotSupportedException>(failureFor(17))
        val inUse = assertIs<FileSystemException>(failureFor(32))
        assertEquals("Another program is using the file", inUse.reason)
        assertTrue("errno=32" in technicalCauseOf(inUse), "the log has the number")
        windows.moveError = { _, _ -> null }
        windows.ops.atomicMove(new, target)
        assertFiles(atA = null, atB = "new")
    }

    @Test
    fun workWithAFileThatIsInUseRunsAgain() {
        var runs = 0
        val result = windows.ops.retryWhileBusy {
            if (++runs < 3) throw FileSystemException("talk", null, "in use")
            "done"
        }
        assertEquals("done", result)
        assertEquals(3, runs)
        runs = 0
        assertFailsWith<NoSuchFileException> {
            windows.ops.retryWhileBusy {
                runs++
                throw NoSuchFileException("talk")
            }
        }
        assertEquals(1, runs, "a missing file is not in use")
    }

    @Test
    fun aMoveThatIsRefusedForAMomentIsTriedAgain() {
        for (error in listOf(WindowsError.SHARING_VIOLATION, WindowsError.ACCESS_DENIED, WindowsError.DELETE_PENDING)) {
            val to = folder.resolve("moved-$error")
            var refusals = 2
            windows.moveError = { _, _ -> if (refusals-- > 0) error else null }
            windows.ops.moveToNewFile(new, to)
            assertEquals("new", textOf(to), "error $error")
            Files.move(to, new)
        }
    }

    @Test
    fun longAndNetworkPathsGetTheirPrefix() {
        assertEquals("""\\?\C:\decks\Vortr\u00e4ge.ciacola""", extendedWindowsPath("""C:\decks\Vortr\u00e4ge.ciacola"""))
        assertEquals("""\\?\UNC\server\share\talk""", extendedWindowsPath("""\\server\share\talk"""))
        assertEquals("""\\?\C:\talk""", extendedWindowsPath("""\\?\C:\talk"""))
        assertEquals("""\\?\C:\decks\talk""", extendedWindowsPath("C:/decks/talk"))
    }

    @Test
    fun withoutAFileKeyTheContentTellsVersionsApart() {
        val time = FileTime.fromMillis(1L)
        val later = FileTime.fromMillis(2L)
        assertTrue(FileVersion("a", null, time).isSameAs(FileVersion("a", null, later)))
        assertFalse(FileVersion("a", null, time).isSameAs(FileVersion("b", null, time)))
        assertFalse(FileVersion("a", 1, time).isSameAs(FileVersion("a", 2, time)))
        val id = WindowsFileId(volume = 1, indexHigh = 2, indexLow = 3)
        assertTrue(FileVersion("a", id, time).isSameAs(FileVersion("a", id, later)))
        assertFalse(FileVersion("b", id, time).isSameAs(FileVersion("a", id, time)))
        assertFalse(FileVersion("a", id, time).isSameAs(FileVersion("a", id.copy(indexLow = 4), time)))
        assertFalse(FileVersion("a", 1, time).isSameAs(FileVersion("a", 1, later)))
    }
}
