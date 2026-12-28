package dev.sebastiano.ciacola.studio

import dev.sebastiano.ciacola.DeckEntry
import dev.sebastiano.ciacola.core.cli.CiacolaCommand
import dev.sebastiano.ciacola.core.paths.CiacolaAppPaths.HostOs
import dev.sebastiano.ciacola.decks.AllDocumentDecks
import dev.sebastiano.ciacola.decks.DeckSource
import dev.sebastiano.ciacola.document.CanonicalJson
import dev.sebastiano.ciacola.document.CiacolaDocumentEntry
import dev.sebastiano.ciacola.document.CiacolaDocumentFormat
import dev.sebastiano.ciacola.document.CiacolaDocumentManifest
import dev.sebastiano.ciacola.document.CiacolaDocumentWriter
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.followOpenDeck
import dev.sebastiano.ciacola.resolveDeckFilePath
import dev.sebastiano.ciacola.review.ReviewCommentStore
import dev.sebastiano.ciacola.review.ReviewStoreLeakRule
import dev.sebastiano.ciacola.review.ReviewTargetHit
import dev.sebastiano.ciacola.review.SlideReviewComment
import dev.sebastiano.ciacola.review.agentSetupPrompt
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.junit.Rule

/** The prompts for an agent name a file only when an edit of that file reaches the deck that Studio has open. */
@OptIn(ExperimentalPathApi::class)
class ReviewPromptDeckSourceTest {
    @get:Rule
    val reviewStores = ReviewStoreLeakRule()

    private val root: Path = Files.createTempDirectory("review-prompt-deck-").toRealPath()
    private val talks: Path = Files.createDirectories(root.resolve("talks"))
    private val document: Path = talks.resolve("talk.ciacola")
    private val sessions = mutableListOf<ActiveDeckSession>()

    private val packaged = CiacolaCommand.of("/Applications/Ciacola.app/Contents/MacOS/ciacola", "/", HostOs.MacOs)
    private val checkout = CiacolaCommand.of("/jbr/bin/java", "/", HostOs.MacOs)
    private val deck = DeckDocument(id = "talk", title = "Talk", slides = listOf(SlideSpec(id = "slide-1", title = "One")))

    @AfterTest
    fun cleanUp() {
        reviewStores.closeAll()
        sessions.forEach { it.closeFiles() }
        root.deleteRecursively()
    }

    private fun writeDocument() {
        val entries = listOf(CiacolaDocumentEntry.ofBytes(CiacolaDocumentFormat.DECK_ENTRY, CanonicalJson.print(deck).toByteArray()))
        CiacolaDocumentWriter().write(document, CiacolaDocumentManifest(), entries, overwrite = true)
    }

    private fun open(entry: DeckEntry): ActiveDeckSession = runBlocking {
        preOpenDeckSession(
            entry,
            recoveryRootDir = root.resolve("recovery"),
            loadToken = 0,
            decksDirProperty = null,
            dataDir = root.resolve("data"),
        )
    }.also { sessions += it }

    private fun open(file: Path): ActiveDeckSession = open(assertNotNull(externalDeckEntryFor(file)))

    private fun openExample(): ActiveDeckSession =
        open(DeckEntry(id = "foundation", title = "Foundation", specimens = AllDocumentDecks.foundation.specimens))

    /** The store for [session], set up as the main window does it when Studio runs in [workspace]. */
    private fun storeFor(session: ActiveDeckSession, command: CiacolaCommand, workspace: Path = root): ReviewCommentStore {
        val store = reviewStores.track(
            ReviewCommentStore(
                storyboardDir = Files.createDirectories(root.resolve("reviews")),
                workspaceRoot = agentWorkspaceFor(workspace, resolveDeckFilePath(session.source, workspace)),
                useWatchService = false,
                command = command,
            ),
        )
        store.follow(session, workspace)
        return store
    }

    private fun ReviewCommentStore.follow(session: ActiveDeckSession, workspace: Path = root) =
        followOpenDeck(session.entry.id, session.source, resolveDeckFilePath(session.source, workspace))

    /** A comment as the review window makes it: with the file that the window has for the open deck. */
    private fun ReviewCommentStore.newComment() = SlideReviewComment(
        id = "rc-1",
        sceneIndex = 0,
        frameIndex = 0,
        sceneCount = 1,
        frameCount = 1,
        stageX = 1f,
        stageY = 1f,
        target = ReviewTargetHit(kind = "Text", label = "Title"),
        note = "Bigger",
        createdAt = "2026-12-28T10:00:00Z",
        deckId = defaultDeckId,
        deckFilePath = defaultDeckFilePath,
    )

    private fun ReviewCommentStore.reviewPrompt(): String = formatAgentMessage(listOf(newComment()))

    private fun fileOf(session: ActiveDeckSession): Path = assertIs<DeckSource.File>(session.source).file

    /** Neither prompt asks for an edit, a check or a green pin. Both have [reason] and close with the failed status. */
    private fun assertReadOnly(store: ReviewCommentStore, reason: String) {
        for (prompt in listOf(store.reviewPrompt(), store.agentSetupPrompt())) {
            assertTrue(reason in prompt, prompt)
            assertTrue("--resolution=\"<the change that you would make>\" --review-status=failed`" in prompt, prompt)
            for (wrong in listOf("Edit ", "Deck file:", " lint ", "deck/src", "pin green", "ciacola-deck-authoring", "Studio writes that document")) {
                assertFalse(wrong in prompt, "The prompt has \"$wrong\":\n$prompt")
            }
        }
    }

    @Test
    fun `an example deck has no file to edit in the app and outside a checkout`() {
        val session = openExample()
        assertIs<DeckSource.Resource>(session.source)
        for (command in listOf(packaged, checkout)) {
            val store = storeFor(session, command)
            assertReadOnly(store, "The deck `foundation` is read-only. It is an example that comes with Ciacola, and it has no file.")
            assertTrue("\"File ▸ New Deck…\"" in store.reviewPrompt())
        }
    }

    @Test
    fun `an example deck in a checkout keeps its file`() {
        val file = root.resolve("deck/src/desktopMain/resources/decks/foundation.deck.json")
        Files.createDirectories(file.parent)
        Files.writeString(file, "{}")
        val store = storeFor(openExample(), checkout)
        val prompt = store.reviewPrompt()
        assertTrue("1. Edit `$file` directly in `$root` (Studio loads the change by itself).\n" in prompt, prompt)
        assertTrue("2. Validate the updated deck via `scripts/ciacola-cli lint --deck=$file`." in prompt, prompt)
        assertTrue("--resolution=\"<what you changed>\"`, which takes the queue lock and turns the live viewer's pin green." in prompt, prompt)
        assertTrue("ciacola-deck-authoring" in store.agentSetupPrompt())
    }

    @Test
    fun `a document that another Studio has open is only described`() {
        writeDocument()
        open(document)
        val viewed = open(document)
        assertTrue(assertIs<DeckSource.File>(viewed.source).isView)
        val store = storeFor(viewed, packaged)
        assertReadOnly(store, "The deck `talk` is read-only here. Studio only shows the document `$document`")
        assertTrue("\"File ▸ Open…\"" in store.reviewPrompt())

        // The temporary file is gone when Studio closes the document, so the saved comment must not name it.
        val saved = runBlocking { store.submitComment(store.newComment(), dispatchImmediate = false) }
        assertNull(assertNotNull(saved).deckFilePath)
        assertFalse(fileOf(viewed).toString() in Files.readString(store.commentsFile))
    }

    @Test
    fun `an editable document keeps its unpacked file`() {
        writeDocument()
        val session = open(document)
        assertFalse(assertIs<DeckSource.File>(session.source).isView)
        val store = storeFor(session, packaged)
        val file = fileOf(session)
        val rule = "This file belongs to the document `$document`, and Studio writes that document itself: " +
            "do not run `pack` on it while Studio has it open."
        val prompt = store.reviewPrompt()
        assertTrue("1. Edit `$file` directly (Studio loads the change by itself). $rule\n" in prompt, prompt)
        assertTrue("turns the live viewer's pin green" in prompt, prompt)
        val setup = store.agentSetupPrompt()
        assertTrue("Edit the deck file for each request" in setup && rule in setup, setup)
        val saved = runBlocking { store.submitComment(store.newComment(), dispatchImmediate = false) }
        assertEquals(file.toString(), assertNotNull(saved).deckFilePath)
    }

    @Test
    fun `the prompt names the file again when a viewed document opens for editing`() {
        writeDocument()
        val other = open(document)
        val viewed = open(document)
        // Both sessions have the same comments, so the main window keeps the store.
        val store = storeFor(viewed, packaged)
        assertFalse("Edit `" in store.reviewPrompt())
        viewed.closeFiles()
        other.closeFiles()

        val editable = open(document)
        store.follow(editable)
        val prompt = store.reviewPrompt()
        assertTrue("1. Edit `${fileOf(editable)}` directly" in prompt, prompt)
    }

    @Test
    fun `a document that does not open is not a file to edit`() {
        Files.writeString(document, "not a document")
        val store = storeFor(open(document), packaged)
        assertReadOnly(store, "because Studio could not open the document `$document`. Do not edit the document")
    }

    @Test
    fun `a deck file keeps its prompt`() {
        val file = talks.resolve("talk.deck.json")
        Files.writeString(file, CanonicalJson.print(deck))
        val store = storeFor(open(file), packaged)
        val prompt = store.reviewPrompt()
        assertTrue("1. Edit `$file` directly (Studio loads the change by itself).\n" in prompt, prompt)
        assertTrue("lint --deck=$file`." in prompt, prompt)
        assertTrue("turns the live viewer's pin green" in prompt, prompt)
        assertTrue("Edit the deck file for each request" in store.agentSetupPrompt())
    }
}
