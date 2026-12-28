package dev.sebastiano.ciacola.review

import dev.sebastiano.ciacola.core.cli.CiacolaCommand
import dev.sebastiano.ciacola.core.paths.CiacolaAppPaths.HostOs
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Rule

/** The prompts for an agent when Studio runs from an app package: there is no repository to work in. */
@OptIn(ExperimentalPathApi::class)
class ReviewPackagedPromptTest {
    @get:Rule
    val reviewStores = ReviewStoreLeakRule()

    private lateinit var root: Path

    @BeforeTest
    fun setUp() {
        root = Files.createTempDirectory("review-packaged").toRealPath()
    }

    @AfterTest
    fun tearDown() {
        reviewStores.closeAll()
        root.deleteRecursively()
    }

    private val mac = CiacolaCommand.of("/Applications/My Apps/Ciacola.app/Contents/MacOS/ciacola", "/", HostOs.MacOs)
    private val macProgram = "'/Applications/My Apps/Ciacola.app/Contents/MacOS/ciacola'"
    private val windows = CiacolaCommand.of("""C:\Ciacola\ciacola.exe""", "", HostOs.Windows)

    private fun deckFile(name: String): String {
        val file = root.resolve(name)
        Files.createDirectories(file.parent)
        Files.writeString(file, "{}")
        return file.toString()
    }

    /** The unpacked deck of [document], laid out the way Studio keeps it while the document is open. */
    private fun workingFileOf(document: Path): String {
        val file = deckFile("documents/talk-0123/deck/talk.deck.json")
        val state = buildJsonObject {
            put("document", document.toString())
            put("deckFile", "talk.deck.json")
        }
        Files.writeString(root.resolve("documents/talk-0123/working-copy.json"), state.toString())
        return file
    }

    private fun store(command: CiacolaCommand, deckFile: String?) = reviewStores.track(
        ReviewCommentStore(
            storyboardDir = Files.createDirectories(root.resolve("reviews")),
            workspaceRoot = root,
            defaultDeckId = "talk",
            defaultDeckFilePath = deckFile,
            useWatchService = false,
            command = command,
        ),
    )

    private fun comment(id: String, deckFile: String?, deckId: String = "talk") = SlideReviewComment(
        id = id,
        sceneIndex = 0,
        frameIndex = 0,
        sceneCount = 1,
        frameCount = 1,
        stageX = 1f,
        stageY = 1f,
        target = ReviewTargetHit(kind = "Text", label = "Title"),
        note = "Bigger",
        createdAt = "2026-12-28T10:00:00Z",
        deckId = deckId,
        deckFilePath = deckFile,
    )

    private fun assertNeedsNoCheckout(prompt: String) {
        for (word in listOf("gradlew", ":deck:", "scripts/", "deck/src", "-Pciacola", "ciacola-deck-authoring", "in `$root`")) {
            assertFalse(word in prompt, "The prompt names $word:\n$prompt")
        }
    }

    @Test
    fun `the review prompt runs the program of the package`() {
        val deck = deckFile("my-talk.deck.json")
        val store = store(mac, deck)
        val prompt = store.formatAgentMessage(listOf(comment("rc-1", deck)))
        assertNeedsNoCheckout(prompt)
        assertEquals(
            """
            Please:
            1. Edit `$deck` directly (Studio loads the change by itself).
            2. Validate the updated deck via `$macProgram lint --deck=$deck`.
            3. Close each comment with `$macProgram review-resolve <commentId> --deck=$deck --resolution="<what you changed>"`, which takes the queue lock and turns the live viewer's pin green. Do not edit `${store.commentsFile}` by hand: that bypasses the lock and can erase a comment queued at the same moment.

            """.trimIndent(),
            prompt.substring(prompt.indexOf("Please:")),
        )
    }

    @Test
    fun `the setup prompt runs the program of the package`() {
        val deck = deckFile("my-talk.deck.json")
        val prompt = store(mac, deck).agentSetupPrompt()
        assertNeedsNoCheckout(prompt)
        assertEquals(
            """
            Please watch for my slide requests from Ciacola Studio for the deck `talk`.

            Run `$macProgram review-wait --deck=$deck --timeout=30m`.
            It waits until I send a request, prints it and marks it as yours.
            Edit the deck file for each request, and check it with `$macProgram lint --deck=$deck`.
            The ciacola-basics skill of the Ciacola plugin explains the deck format, if you have it.
            Close each request with `$macProgram review-resolve <commentId> --deck=$deck --resolution="<what you changed>"`, then run the first command again to keep listening.
            If the wait times out (exit code 3), run it again. While it runs, Studio shows you as listening.
            """.trimIndent(),
            prompt,
        )
    }

    @Test
    fun `on Windows the prompts are for PowerShell and say so`() {
        val store = store(windows, null)
        val setup = store.agentSetupPrompt()
        assertTrue("""`& 'C:\Ciacola\ciacola.exe' review-wait --deck=talk --timeout=30m | Out-Host`""" in setup, setup)
        assertTrue(setup.endsWith("The commands are for PowerShell."), setup)

        val review = store.formatAgentMessage(listOf(comment("rc-1", deckFile("talk.deck.json"))))
        assertTrue("""review-resolve <commentId> --deck=""" in review || """review-resolve <commentId> '--deck=""" in review, review)
        assertTrue(""""--resolution=<what you changed>" | Out-Host`""" in review, review)
        assertTrue(review.trimEnd().endsWith("The commands are for PowerShell."), review)
    }

    @Test
    fun `the deck of an open document must not be packed by the agent`() {
        val document = root.resolve("talk.ciacola")
        val working = workingFileOf(document)
        for (command in listOf(mac, CiacolaCommand.of("/jbr/bin/java", "/", HostOs.MacOs))) {
            val store = store(command, working)
            val rule = "This file belongs to the document `$document`, and Studio writes that document itself: " +
                "do not run `pack` on it while Studio has it open."
            val review = store.formatAgentMessage(listOf(comment("rc-1", working)))
            assertTrue("Edit `$working` directly" in review && rule in review, review)
            val setup = store.agentSetupPrompt()
            assertTrue("--deck=$working " in setup && rule in setup, setup)
        }
    }

    @Test
    fun `a deck file of its own says nothing about documents`() {
        val deck = deckFile("deck/talk.deck.json")
        val store = store(mac, deck)
        assertFalse("`pack`" in store.formatAgentMessage(listOf(comment("rc-1", deck))).substringAfter("Please:"))
        assertFalse("`pack`" in store.agentSetupPrompt())
    }

    @Test
    fun `an example inside the app has no file, so the prompt does not invent one`() {
        val prompt = store(mac, null).formatAgentMessage(listOf(comment("rc-1", null, deckId = "foundation")))
        assertNeedsNoCheckout(prompt)
        assertTrue("1. The deck `foundation` is read-only. It is an example that comes with Ciacola, and it has no file." in prompt, prompt)
        assertTrue("\n2. Close each comment with" in prompt, prompt)
        assertFalse(" lint " in prompt, prompt)
    }

    @Test
    fun `a deck file that is gone is not a file to edit`() {
        val gone = deckFile("talk.deck.json").also { Files.delete(Path.of(it)) }
        for (command in listOf(mac, CiacolaCommand.of("/jbr/bin/java", "/", HostOs.MacOs))) {
            val store = store(command, gone)
            for (prompt in listOf(store.formatAgentMessage(listOf(comment("rc-1", gone))), store.agentSetupPrompt())) {
                assertTrue("Studio cannot find the file of the deck `talk`: `$gone`. Do not create a file." in prompt, prompt)
                assertFalse(" lint " in prompt, prompt)
                assertFalse("Edit " in prompt, prompt)
            }
        }
    }

    @Test
    fun `a prompt about two decks says which one is read-only`() {
        val other = deckFile("other.deck.json")
        val prompt = store(mac, null).formatAgentMessage(listOf(comment("rc-1", null), comment("rc-2", other, deckId = "other")))
        assertTrue("1. Edit `$other` directly" in prompt, prompt)
        assertTrue("2. The deck `talk` is read-only." in prompt, prompt)
        assertTrue("Add `--review-status=failed` when you close its comments." in prompt, prompt)
        assertTrue("3. Validate the updated deck via `$macProgram lint --deck=$other`." in prompt, prompt)
    }

    @Test
    fun `several decks are checked with one command`() {
        val one = deckFile("one.deck.json")
        val two = deckFile("two words.deck.json")
        val prompt = store(mac, one).formatAgentMessage(listOf(comment("rc-1", one), comment("rc-2", two, deckId = "other")))
        assertTrue("decks via `$macProgram lint --deck=$one --then lint --deck='$two'`." in prompt, prompt)
    }
}
