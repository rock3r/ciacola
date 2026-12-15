package dev.sebastiano.ciacola.studio

import dev.sebastiano.ciacola.core.paths.CiacolaAppPaths
import dev.sebastiano.ciacola.core.paths.storyboardStateDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Verifies that Studio reads and writes `session.json` in the app config folder, migrates the
 * workspace copy of earlier releases, and that test runs stay inside the test app folder.
 */
class SessionStoreAppPathsTest {

    @Test
    fun sessionFileStaysInsideTheTestAppHome() {
        val dir = Files.createTempDirectory("ciacola-session-app-paths-")
        try {
            val configured = System.getProperty(CiacolaAppPaths.HOME_DIR_PROPERTY)
            assertTrue(!configured.isNullOrBlank(), "Tests must run with -D${CiacolaAppPaths.HOME_DIR_PROPERTY}")
            val home = Path.of(configured).toAbsolutePath().normalize()

            val store = studioSessionStore(dir)
            assertTrue(store.sessionFile.startsWith(home), "Session ${store.sessionFile} must stay under $home")
            assertEquals(
                CiacolaAppPaths.current().storyboardStateDir(dir).resolve(SESSION_FILE_NAME),
                store.sessionFile,
            )
            assertEquals(dir.resolve(SESSION_FILE_NAME), store.legacySessionFile)
        } finally {
            dir.toFile().deleteRecursively()
        }
    }

    @Test
    fun layoutPreferencesMigrateFromTheWorkspaceAndSaveToTheAppFolder() {
        val dir = Files.createTempDirectory("ciacola-session-app-paths-")
        val appPaths = CiacolaAppPaths.resolve(
            property = mapOf(CiacolaAppPaths.HOME_DIR_PROPERTY to dir.resolve("home").toString())::get,
            env = { null },
            hostOs = CiacolaAppPaths.HostOs.MacOs,
        )
        try {
            val storyboardDir = Files.createDirectories(dir.resolve("workspace/.storyboard"))
            val legacy = storyboardDir.resolve(SESSION_FILE_NAME)
            val legacyText = """{"workspaceLayout":{"inspectorWidthDp":400.0,"presentationWarmUp":false}}"""
            Files.writeString(legacy, legacyText)

            val store = studioSessionStore(storyboardDir, appPaths)
            assertTrue(store.hasSavedSession(), "A legacy file counts as a saved session")
            assertEquals(400f, store.load().workspaceLayout.inspectorWidthDp)
            assertFalse(store.load().workspaceLayout.presentationWarmUp)
            assertTrue(Files.isRegularFile(store.sessionFile))

            store.update { it.copy(workspaceLayout = it.workspaceLayout.copy(inspectorWidthDp = 440f)) }
            assertEquals(440f, studioSessionStore(storyboardDir, appPaths).load().workspaceLayout.inspectorWidthDp)
            assertEquals(legacyText, Files.readString(legacy), "The legacy file must stay as it was")
        } finally {
            dir.toFile().deleteRecursively()
        }
    }
}
