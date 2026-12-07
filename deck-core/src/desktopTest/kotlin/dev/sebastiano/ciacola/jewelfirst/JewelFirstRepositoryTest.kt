package dev.sebastiano.ciacola.jewelfirst

import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * Fails when Studio UI code uses a raw Compose API that has a Jewel equivalent.
 *
 * Run it alone with `./gradlew :deck-core:jewelFirstCheck`; `check` runs it too.
 */
class JewelFirstRepositoryTest {
    @Test
    fun `Studio UI uses Jewel instead of raw Compose`() {
        val root = repositoryRoot()
        val checker = JewelFirstChecker()
        assertTrue(
            JewelFirstRules.scanRoots.all { File(root, it).isDirectory },
            "Missing Studio module folder under $root: ${JewelFirstRules.scanRoots}",
        )
        val report = checker.checkRepository(root, File(root, JewelFirstRules.BASELINE_PATH))
        if (!report.passed) fail(JewelFirstChecker.format(report))
    }

    private fun repositoryRoot(): File {
        var dir: File? = File(System.getProperty("user.dir")).absoluteFile
        while (dir != null) {
            if (File(dir, "settings.gradle.kts").isFile && File(dir, "deck-core").isDirectory) return dir
            dir = dir.parentFile
        }
        fail("Cannot find the repository root above ${System.getProperty("user.dir")}")
    }
}
