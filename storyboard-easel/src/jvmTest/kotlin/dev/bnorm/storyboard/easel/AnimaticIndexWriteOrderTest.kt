package dev.bnorm.storyboard.easel

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import dev.bnorm.storyboard.Storyboard
import dev.bnorm.storyboard.text.Text
import java.nio.file.Files
import java.nio.file.Paths
import java.util.UUID
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteIfExists
import kotlin.io.path.deleteRecursively
import kotlin.io.path.exists
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.readText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext

/**
 * Each navigation starts a new save of the current index. A save must never land after a newer one,
 * and a save that is superseded must never leave the file empty or half written.
 */
@OptIn(ExperimentalTestApi::class, ExperimentalPathApi::class)
class AnimaticIndexWriteOrderTest {

    private val frames = List(24) { "F$it" }
    private val deck = Storyboard.build(title = "WriteOrderDeck") {
        scene(frames = frames) { Text("Scene 0") }
    }

    @Test
    fun rapidNavigationLeavesTheLastIndexInTheSavedFile() {
        val dir = Files.createTempDirectory("animatic-write-order")
        val file = dir.resolve("animatic.json")
        try {
            runComposeUiTest {
                lateinit var animatic: Animatic
                lateinit var uiScope: CoroutineScope
                setContent {
                    uiScope = rememberCoroutineScope()
                    CompositionLocalProvider(LocalStoryboardDir provides dir) {
                        animatic = rememberAnimatic(fileName = "animatic", storyboard = { deck })
                    }
                }

                // Wait for the initial load, then for the first save of (0, 0).
                awaitCondition { file.exists() }

                // Navigate in a burst. Each step starts a save while the previous one may still run.
                val path = List(80) { step -> Storyboard.Index(0, (step * 7) % frames.size) }
                for (index in path) {
                    runOnUiThread { uiScope.launch { animatic.jumpTo(index) } }
                    waitForIdle()
                }
                val last = path.last()
                assertEquals(last, animatic.currentIndex)

                val expected = """{"sceneIndex":0,"frameIndex":${last.frameIndex}}"""
                awaitCondition { file.readText() == expected }
                // Hold, then check again: a stale save must not land after the newest one.
                withContext(Dispatchers.Default) { delay(200) }
                waitForIdle()
                assertEquals(expected, file.readText(), "A stale save landed after the newest one")
                assertEquals(
                    listOf("animatic.json"),
                    dir.listDirectoryEntries().map { it.fileName.toString() },
                    "Saves must not leave temporary files behind",
                )
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun aCancelledSaveNeverLandsAfterANewerSave() = runBlocking {
        val dir = Files.createTempDirectory("animatic-save-cancel")
        val file = dir.resolve("animatic.json")
        val older = """{"sceneIndex":1,"frameIndex":2}"""
        val newer = """{"sceneIndex":1,"frameIndex":1}"""
        try {
            // The older pattern, a cancelled interruptible write racing a newer one, left the older
            // text in the file in 193 of 3,000 trials. Each trial cancels the older save at a
            // different point.
            var wrong = 0
            repeat(500) { trial ->
                val first = launch(Dispatchers.Default) { saveStoryboardIndex(file, older) }
                val spinUntil = System.nanoTime() + (trial % 50) * 2_000L
                while (System.nanoTime() < spinUntil) Thread.onSpinWait()
                first.cancel()
                val second = launch(Dispatchers.Default) { saveStoryboardIndex(file, newer) }
                first.join()
                second.join()
                if (file.readText() != newer) wrong++
            }
            assertEquals(0, wrong, "A cancelled save landed after a newer save")
            assertEquals(listOf("animatic.json"), dir.listDirectoryEntries().map { it.fileName.toString() })
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun aRelativePathWithNoParentFolderIsSaved() = runBlocking {
        // `LocalStoryboardDir provides Paths.get("")` means the working folder. The saved file is
        // then a bare file name, and `Path.parent` is null for it.
        val name = "animatic-relative-${UUID.randomUUID()}.json"
        val file = Paths.get(name)
        assertNull(file.parent)
        val text = """{"sceneIndex":1,"frameIndex":1}"""
        try {
            saveStoryboardIndex(file, text)
            assertEquals(text, file.readText())
            val leftovers = file.toAbsolutePath().parent.listDirectoryEntries("$name.*")
            assertEquals(emptyList(), leftovers, "Saves must not leave temporary files behind")
        } finally {
            file.deleteIfExists()
        }
    }

    private suspend fun androidx.compose.ui.test.ComposeUiTest.awaitCondition(predicate: () -> Boolean) {
        val deadline = System.nanoTime() + 10_000_000_000L
        while (System.nanoTime() < deadline) {
            waitForIdle()
            if (runCatching(predicate).getOrDefault(false)) return
            withContext(Dispatchers.Default) { delay(15) }
        }
        waitForIdle()
        check(predicate()) { "Timed out waiting for the saved index condition" }
    }
}
