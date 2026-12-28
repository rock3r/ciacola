package dev.sebastiano.ciacola.studio

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.WindowState
import dev.bnorm.storyboard.easel.rememberWindowState
import dev.sebastiano.ciacola.core.paths.CiacolaAppPaths
import dev.sebastiano.ciacola.core.paths.reviewsDir
import dev.sebastiano.ciacola.core.paths.storyboardStateDir
import dev.sebastiano.ciacola.core.paths.windowStateDir
import dev.sebastiano.ciacola.decks.reviewDirFor
import dev.sebastiano.ciacola.review.ReviewClaim
import dev.sebastiano.ciacola.review.ReviewClaims
import dev.sebastiano.ciacola.review.ReviewCommentStatus
import dev.sebastiano.ciacola.review.ReviewCommentStore
import dev.sebastiano.ciacola.review.ReviewTargetHit
import dev.sebastiano.ciacola.review.SlideReviewComment
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive

/** Ciacola keeps its state in the app folders, and brings over what earlier releases kept in `.storyboard`. */
@OptIn(ExperimentalTestApi::class)
class StudioStateDirsTest {
    private val root: Path = Files.createTempDirectory("ciacola-state-dirs-").toRealPath()
    private val home: Path = root.resolve("home")
    private val appPaths: CiacolaAppPaths = CiacolaAppPaths.resolve(
        property = mapOf(CiacolaAppPaths.HOME_DIR_PROPERTY to home.toString())::get,
        env = { null },
        hostOs = CiacolaAppPaths.HostOs.MacOs,
    )
    private val checkout: Path = checkout("checkout")
    private val oldDir: Path = checkout.resolve(".storyboard")
    private val oldFolder: Path = oldDir.resolve("decks/$ID")
    private val talk: Path = deck(checkout.resolve("talks/talk.deck.json"))

    @AfterTest
    fun cleanUp() {
        root.toFile().deleteRecursively()
    }

    private fun checkout(name: String): Path {
        val dir = Files.createDirectories(root.resolve(name))
        Files.writeString(dir.resolve("settings.gradle.kts"), "")
        Files.createDirectories(dir.resolve(".git"))
        return dir
    }

    private fun deck(file: Path): Path {
        Files.createDirectories(file.parent)
        return Files.writeString(file, """{"format":1,"id":"$ID","title":"Talk","slides":[{"id":"s1"}]}""")
    }

    /** The folder that Studio uses for [file] when it starts in [launchDir]. */
    private fun studio(file: Path = talk, launchDir: Path = checkout): Path =
        reviewDirForDeckFile(appPaths.reviewsDir, ID, file, appPaths = appPaths, launchDir = launchDir) { null }

    private fun comment(id: String, file: Path = talk, resolution: String = "", capture: Path? = null) = SlideReviewComment(
        id = id,
        sceneIndex = 0,
        frameIndex = 0,
        sceneCount = 1,
        frameCount = 1,
        stageX = 0f,
        stageY = 0f,
        target = ReviewTargetHit(kind = "Text", label = "Title"),
        note = "Note",
        status = ReviewCommentStatus.Queued,
        resolution = resolution,
        screenshotPath = capture?.toString(),
        createdAt = "2026-01-01T00:00:00Z",
        deckFilePath = file.toString(),
    )

    private fun write(folder: Path, vararg comments: SlideReviewComment) {
        Files.createDirectories(folder)
        Files.writeString(folder.resolve(COMMENTS), Json.encodeToString(comments.toList()))
    }

    private fun read(folder: Path): List<SlideReviewComment> =
        Json.decodeFromString<List<SlideReviewComment>>(Files.readString(folder.resolve(COMMENTS)))

    private fun ids(folder: Path): List<String> = read(folder).map { it.id }

    /** Every file under [dir] with its content. */
    private fun contentsOf(dir: Path): Map<String, String> = Files.walk(dir).use { files ->
        files.filter { Files.isRegularFile(it) }.toList().associate { dir.relativize(it).toString() to Files.readString(it) }
    }

    private fun <T> withProperties(vararg values: Pair<String, String>, block: () -> T): T {
        val before = values.map { (name, _) -> name to System.getProperty(name) }
        try {
            values.forEach { (name, value) -> System.setProperty(name, value) }
            return block()
        } finally {
            before.forEach { (name, value) -> if (value == null) System.clearProperty(name) else System.setProperty(name, value) }
        }
    }

    @Test
    fun `an app that starts in a folder it cannot write to keeps all its state in the app folders`() {
        val launchDir = Files.createDirectories(root.resolve("read-only"))
        val deck = deck(root.resolve("documents/talk.deck.json"))
        assertTrue(launchDir.toFile().setWritable(false))
        try {
            val storageRoot = prepareStudioState(appPaths, launchDir)
            val folder = studio(deck, launchDir)
            appSessionStore(appPaths, launchDir).update { it.copy(activeDeckId = ID) }

            assertEquals(home.resolve("data/reviews"), storageRoot)
            assertEquals(home.resolve("data/reviews/decks/$ID"), folder)
            assertTrue(Files.isRegularFile(folder.resolve(REVIEW_OWNER_FILE_NAME)))
            assertTrue(Files.isRegularFile(home.resolve("config/session.json")))
            assertEquals(emptyList(), Files.list(launchDir).use { it.toList() })
            assertEquals(deck.parent, agentWorkspaceFor(launchDir, deck.toString()))
        } finally {
            launchDir.toFile().setWritable(true)
        }
    }

    @Test
    fun `a checkout uses the app folders too and gets no storyboard folder`() {
        val folder = studio()

        assertEquals(appPaths.reviewsDir.resolve("decks/$ID"), folder)
        assertFalse(Files.exists(oldDir))
        val owner = Json.parseToJsonElement(Files.readString(folder.resolve(REVIEW_OWNER_FILE_NAME))) as JsonObject
        assertEquals(talk.toString(), owner.getValue("deckFile").jsonPrimitive.content)
    }

    @Test
    fun `Studio and the commands use the same folder from different launch folders`() {
        withProperties(CiacolaAppPaths.HOME_DIR_PROPERTY to home.toString(), "user.dir" to checkout.toString()) {
            val studioFolder = reviewDirForDeckFile(prepareStudioState(), ID, talk)
            assertTrue(studioFolder.startsWith(home), "$studioFolder")
            assertEquals(studioFolder, reviewDirFor(null, talk.toString()))

            System.setProperty("user.dir", root.toString())
            assertEquals(studioFolder, reviewDirFor(null, talk.toString()))
            assertEquals(
                root.resolve("own/decks/$ID"),
                reviewDirFor(root.resolve("own").toString(), talk.toString()),
                "An explicit folder still wins",
            )
        }
    }

    @Test
    fun `the same deck in two worktrees has its own comments in each`() {
        val worktree = checkout("worktree")
        val sameTalk = deck(worktree.resolve("talks/talk.deck.json"))
        write(studio(), comment("rc-main"))

        val folder = studio(sameTalk, worktree)
        assertNotEquals(studio(), folder)
        assertFalse(Files.exists(folder.resolve(COMMENTS)))
    }

    @Test
    fun `a new worktree does not get the comments of a deleted one`() {
        val folder = studio()
        write(folder, comment("rc-main"))
        val worktree = checkout("worktree")
        val sameTalk = deck(worktree.resolve("talks/talk.deck.json"))
        checkout.toFile().deleteRecursively()

        assertNotEquals(folder, studio(sameTalk, worktree))
        assertEquals(listOf("rc-main"), ids(folder))
    }

    @Test
    fun `old comments come over once with their claims, captures and settings`() {
        val capture = oldFolder.resolve("review-captures/rc-1.png")
        Files.createDirectories(capture.parent)
        Files.writeString(capture, "image")
        write(oldFolder, comment("rc-1", capture = capture), comment("rc-2"))
        ReviewClaims.write(oldFolder.resolve(ReviewClaims.FILE_NAME), listOf(ReviewClaim("rc-1")))
        val oldConfig = appPaths.storyboardStateDir(oldFolder).resolve(ReviewCommentStore.CONFIG_FILE_NAME)
        Files.createDirectories(oldConfig.parent)
        Files.writeString(oldConfig, """{"conversationId":"conversation"}""")
        val before = contentsOf(oldDir)

        val folder = studio()

        assertEquals(listOf("rc-1", "rc-2"), ids(folder))
        val newCapture = folder.resolve("review-captures/rc-1.png")
        assertEquals(newCapture.toString(), read(folder).first().screenshotPath)
        assertEquals("image", Files.readString(newCapture))
        assertEquals(setOf("rc-1"), ReviewClaims.readIds(folder.resolve(ReviewClaims.FILE_NAME)))
        val newConfig = appPaths.storyboardStateDir(folder).resolve(ReviewCommentStore.CONFIG_FILE_NAME)
        assertEquals(Files.readString(oldConfig), Files.readString(newConfig))
        assertEquals(before, contentsOf(oldDir), "The old files must stay as they were")

        // A comment that the author deletes must not come back at the next start.
        write(folder, comment("rc-2"))
        assertEquals(folder, studio())
        assertEquals(listOf("rc-2"), ids(folder))
    }

    @Test
    fun `settings that could not be copied come over later, without the deleted comments`() {
        write(oldFolder, comment("rc-1"), comment("rc-2"))
        val settings = """{"conversationId":"conversation"}"""
        Files.writeString(oldFolder.resolve(ReviewCommentStore.CONFIG_FILE_NAME), settings)
        // A file where the config folder should be: nothing can be created in it.
        Files.createDirectories(home)
        Files.writeString(appPaths.configDir, "")
        val folder = studio()
        assertEquals(listOf("rc-1", "rc-2"), ids(folder))
        write(folder, comment("rc-2"))

        Files.delete(appPaths.configDir)
        assertEquals(folder, studio())
        val newConfig = appPaths.storyboardStateDir(folder).resolve(ReviewCommentStore.CONFIG_FILE_NAME)
        assertEquals(settings, Files.readString(newConfig))
        assertEquals(listOf("rc-2"), ids(folder))

        // Settings that Studio changed later stay.
        Files.writeString(newConfig, """{"conversationId":"other"}""")
        studio()
        assertEquals("""{"conversationId":"other"}""", Files.readString(newConfig))
    }

    @Test
    fun `old comments never replace newer ones`() {
        val folder = studio()
        write(folder, comment("rc-1", resolution = "Done"), comment("rc-new"))
        write(oldFolder, comment("rc-1"), comment("rc-old"))

        assertEquals(folder, studio())
        assertEquals(listOf("rc-1", "rc-new", "rc-old"), ids(folder))
        assertEquals("Done", read(folder).first().resolution)
    }

    @Test
    fun `two Studios that start together copy the old comments once`() {
        write(oldFolder, comment("rc-1"), comment("rc-2"))
        val pool = Executors.newFixedThreadPool(8)
        try {
            val folders = pool.invokeAll(List(8) { Callable { studio() } }).map { it.get() }
            assertEquals(1, folders.toSet().size, "$folders")
            assertEquals(listOf("rc-1", "rc-2"), ids(folders.first()))
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `a damaged old file does not stop the deck and comes over after it is repaired`() {
        Files.createDirectories(oldFolder)
        Files.writeString(oldFolder.resolve(COMMENTS), "[{")

        val folder = studio()
        assertFalse(Files.exists(folder.resolve(COMMENTS)))
        assertEquals("[{", Files.readString(oldFolder.resolve(COMMENTS)))

        write(oldFolder, comment("rc-1"))
        assertEquals(folder, studio())
        assertEquals(listOf("rc-1"), ids(folder))
    }

    @Test
    fun `old comments of another file do not come over`() {
        write(oldFolder, comment("rc-1"))
        val copy = deck(checkout.resolve("talks/talk copy.deck.json"))

        assertFalse(Files.exists(studio(copy).resolve(COMMENTS)))
        assertEquals(listOf("rc-1"), ids(studio()))
    }

    @Test
    fun `comments in the launch folder of an installed app come over`() {
        val launchDir = Files.createDirectories(root.resolve("documents"))
        val deck = deck(launchDir.resolve("talk.deck.json"))
        write(launchDir.resolve(".storyboard/decks/$ID"), comment("rc-1", deck))

        assertEquals(listOf("rc-1"), ids(studio(deck, launchDir)))
    }

    @Test
    fun `an app folder that cannot be written does not stop the deck`() {
        write(oldFolder, comment("rc-1"))
        // A file where the data folder should be: nothing can be created in it.
        Files.createDirectories(home)
        Files.writeString(home.resolve("data"), "")

        assertEquals(appPaths.reviewsDir.resolve("decks/$ID"), studio())
        assertEquals(listOf("rc-1"), ids(oldFolder))
    }

    @Test
    fun `the session of this workspace comes over, and a newer one stays`() {
        val other = appPaths.storyboardStateDir(root.resolve("other/.storyboard")).resolve(SESSION_FILE_NAME)
        val own = appPaths.storyboardStateDir(oldDir).resolve(SESSION_FILE_NAME)
        writeSession(own, "own", modified = 1_000)
        writeSession(other, "other", modified = 2_000)

        assertEquals("own", appSessionStore(appPaths, checkout).load().activeDeckId)
        appSessionStore(appPaths, checkout).update { it.copy(activeDeckId = "new") }
        assertEquals("new", appSessionStore(appPaths, checkout).load().activeDeckId)
        assertEquals("new", appSessionStore(appPaths, root).load().activeDeckId, "One session for every launch folder")
        assertEquals("""{"activeDeckId":"own"}""", Files.readString(own))
    }

    @Test
    fun `without a session of this workspace the last saved readable one comes over`() {
        listOf("first" to 1_000L, "last" to 2_000L).forEach { (name, time) ->
            writeSession(appPaths.storyboardStateDir(root.resolve("$name/.storyboard")).resolve(SESSION_FILE_NAME), name, time)
        }
        Files.createDirectories(oldDir)
        Files.writeString(oldDir.resolve(SESSION_FILE_NAME), "{")

        assertEquals("last", appSessionStore(appPaths, checkout).load().activeDeckId)
    }

    private fun writeSession(file: Path, deckId: String, modified: Long) {
        Files.createDirectories(file.parent)
        Files.writeString(file, """{"activeDeckId":"$deckId"}""")
        Files.setLastModifiedTime(file, FileTime.fromMillis(modified))
    }

    @Test
    fun `window places come over once and nothing else does`() {
        Files.createDirectories(oldDir)
        Files.writeString(oldDir.resolve("story.json"), WINDOW)
        Files.writeString(oldDir.resolve("animatic.json"), """{"sceneIndex":1,"frameIndex":0}""")
        Files.writeString(oldDir.resolve("timeline.json"), "{")

        prepareStudioState(appPaths, checkout)
        assertEquals(mapOf("story.json" to WINDOW), contentsOf(appPaths.windowStateDir))

        val moved = WINDOW.replace("900.0", "700.0")
        Files.writeString(appPaths.windowStateDir.resolve("story.json"), moved)
        prepareStudioState(appPaths, checkout)
        assertEquals(moved, Files.readString(appPaths.windowStateDir.resolve("story.json")))
        assertEquals(WINDOW, Files.readString(oldDir.resolve("story.json")))
    }

    @Test
    fun `a window opens at its old size and saves the new one in the app folder`() {
        Files.createDirectories(oldDir)
        Files.writeString(oldDir.resolve("story.json"), WINDOW)
        withProperties(CiacolaAppPaths.HOME_DIR_PROPERTY to home.toString(), "user.dir" to checkout.toString()) {
            prepareStudioState()
            runComposeUiTest {
                var state: WindowState? = null
                setContent {
                    CompositionLocalProvider(provideWindowStateDir()) { state = rememberWindowState(fileName = "Story") }
                }
                settle()
                assertEquals(DpSize(900.dp, 500.dp), state?.size)
                state!!.size = DpSize(1000.dp, 600.dp)
                settle()
            }
        }
        assertTrue("1000.0" in Files.readString(home.resolve("config/windows/story.json")))
        assertEquals(WINDOW, Files.readString(oldDir.resolve("story.json")))
    }

    private suspend fun ComposeUiTest.settle() {
        repeat(20) {
            waitForIdle()
            withContext(Dispatchers.Default) { delay(15) }
        }
        waitForIdle()
    }

    private companion object {
        const val ID = "state-dirs-talk"
        const val COMMENTS = "review-comments.json"
        const val WINDOW = """{"placement":"Floating","isMinimized":false,"size":{"width":900.0,"height":500.0}}"""
    }
}
