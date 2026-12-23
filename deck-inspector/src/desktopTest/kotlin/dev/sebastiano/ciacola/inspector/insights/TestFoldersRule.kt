package dev.sebastiano.ciacola.inspector.insights

import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively
import org.junit.rules.ExternalResource

/**
 * Deletes folders once the test has returned. A deck check also saves a trend snapshot in a job of its
 * own, and a test that deletes the folder inside `runBlocking` can do so while that job writes there.
 */
class TestFoldersRule : ExternalResource() {
    private val folders = CopyOnWriteArrayList<Path>()

    fun deleteAfterTest(folder: Path) {
        folders.add(folder)
    }

    @OptIn(ExperimentalPathApi::class)
    override fun after() = folders.forEach { it.deleteRecursively() }
}
