package dev.sebastiano.ciacola.review

import java.io.IOException
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler

/** When the system refuses a file watcher, the fallback poll still picks up what agents write. */
@OptIn(ExperimentalCoroutinesApi::class)
class ReviewWatcherWithoutWatchServiceTest {

    @Test
    fun pollingGoesOnWhenTheSystemRefusesAWatchService() {
        val scheduler = TestCoroutineScheduler()
        var reconciles = 0
        val watcher = ReviewStoryboardWatcher(
            targetDir = Path.of("unused-storyboard-folder"),
            watchedFileNames = setOf("review-comments.json"),
            ioDispatcher = StandardTestDispatcher(scheduler),
            fallbackPollIntervalMs = 100L,
            newWatchService = { throw IOException("User limit of inotify instances reached") },
            onReconcile = { reconciles++ },
        )
        try {
            watcher.start()
            scheduler.runCurrent()
            assertEquals(1, reconciles, "the first read happens")
            scheduler.advanceTimeBy(350L)
            scheduler.runCurrent()
            assertEquals(4, reconciles, "each poll reads again")
        } finally {
            watcher.close()
            scheduler.runCurrent()
        }
    }
}
