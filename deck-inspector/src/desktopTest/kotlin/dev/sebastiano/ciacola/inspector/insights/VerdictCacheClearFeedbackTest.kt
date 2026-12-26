package dev.sebastiano.ciacola.inspector.insights

import dev.sebastiano.ciacola.core.paths.CiacolaAppPaths
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintController
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import kotlin.test.Test
import kotlin.test.assertEquals
import org.junit.Assume.assumeFalse
import org.junit.Assume.assumeTrue
import org.junit.Rule

/** After **Clear verdict cache**, Studio says what really happened to the files. */
class VerdictCacheClearFeedbackTest {
    @get:Rule
    val folders = TestFoldersRule()

    private val root: Path = Files.createTempDirectory("ciacola-verdict-clear-").also(folders::deleteAfterTest)
    private val paths = CiacolaAppPaths(
        configDir = root.resolve("config"),
        cacheDir = root.resolve("cache"),
        logDir = root.resolve("logs"),
        dataDir = root.resolve("data"),
    )
    private val cacheDir: Path = InsightsVerdictCache(paths).cacheDir

    private fun addEntries(count: Int) {
        Files.createDirectories(cacheDir)
        repeat(count) { Files.writeString(cacheDir.resolve("entry-$it.json"), "{}") }
    }

    /** Clears the cache in Studio, and returns the message and the number of entries that Studio shows. */
    private fun clear(): Pair<String?, Int> {
        val lint = DocumentDeckLintController(DeckDocumentStore())
        val controller = StudioInsightsController(lintController = lint, appPaths = paths)
        try {
            controller.clearVerdictCache()
            return controller.cacheClearFeedback to controller.cacheEntryCount
        } finally {
            controller.close()
            lint.close()
        }
    }

    /** Runs [block] while the cache folder has [permissions]. Skips the test where they stop nobody (Windows, root). */
    private fun withCachePermissions(permissions: String, block: () -> Unit) {
        assumeTrue("needs POSIX permissions", "posix" in cacheDir.fileSystem.supportedFileAttributeViews())
        val before = Files.getPosixFilePermissions(cacheDir)
        try {
            Files.setPosixFilePermissions(cacheDir, PosixFilePermissions.fromString(permissions))
            assumeFalse("this user can write anyway", Files.isWritable(cacheDir))
            block()
        } finally {
            Files.setPosixFilePermissions(cacheDir, before)
        }
    }

    @Test
    fun entriesThatCannotBeDeletedAreReported() {
        addEntries(2)
        withCachePermissions("r-xr-xr-x") {
            assertEquals("Could not clear the verdict cache. 2 cached verdicts are still there." to 2, clear())
        }
        assertEquals("Cleared 2 cached verdicts." to 0, clear())
    }

    @Test
    fun aFolderThatCannotBeReadIsNotCalledEmpty() {
        addEntries(1)
        withCachePermissions("---------") {
            assertEquals("Could not read the verdict cache, so some cached verdicts may still be there.", clear().first)
        }
    }

    @Test
    fun aFolderThatOnlyListsItsNamesIsNotCalledEmpty() {
        addEntries(1)
        withCachePermissions("r--r--r--") {
            assertEquals("Could not clear the verdict cache. 1 cached verdict is still there." to 1, clear())
        }
    }

    @Test
    fun anEmptyCacheIsStillCalledEmpty() {
        assertEquals("Verdict cache is already empty." to 0, clear(), "no cache folder yet")
        addEntries(0)
        assertEquals("Verdict cache is already empty." to 0, clear(), "an empty folder")
    }

    @Test
    fun aFullClearSaysHowManyVerdictsItRemoved() {
        addEntries(1)
        assertEquals("Cleared 1 cached verdict." to 0, clear())
        addEntries(3)
        assertEquals("Cleared 3 cached verdicts." to 0, clear())
    }
}
