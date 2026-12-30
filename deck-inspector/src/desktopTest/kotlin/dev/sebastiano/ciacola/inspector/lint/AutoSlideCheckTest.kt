package dev.sebastiano.ciacola.inspector.lint

import androidx.compose.runtime.snapshots.Snapshot
import dev.bnorm.storyboard.easel.export.OffscreenSceneThread
import dev.sebastiano.ciacola.core.fonts.DeckFontDeclaration
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.ImageFillSpec
import dev.sebastiano.ciacola.document.ImagePayload
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.render.DocumentAssetReloader
import dev.sebastiano.ciacola.document.render.DocumentFontFilesRevision
import java.awt.image.BufferedImage
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/**
 * The automatic check of the current slide ([DocumentDeckLintController.followSlide]): it runs off the
 * caller's thread, waits for gestures to end and edits to settle, and never lets an older result
 * replace a newer one.
 */
class AutoSlideCheckTest {

    // Dark text on the dark stage background: a low-contrast finding the edits below fix and undo.
    private fun deck(): DeckDocument = DeckDocument(
        id = "auto-slide-check",
        defaultTheme = "dark",
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
        slides = (0 until 3).map { s ->
            SlideSpec(
                id = "s$s",
                title = "Slide $s",
                nodes = listOf(
                    NodeSpec(
                        id = "s$s-dim",
                        frame = FrameSpec(x = 120.0, y = 120.0, w = 1200.0, h = 90.0),
                        text = TextPayload(RichTextValue.Plain("Dim line on slide $s"), color = "#121212"),
                    ),
                ),
            )
        },
    )

    private fun DeckDocument.withColor(nodeId: String, color: String): DeckDocument = copy(
        slides = slides.map { s ->
            s.copy(nodes = s.nodes.map { n -> if (n.id == nodeId) n.copy(text = n.text!!.copy(color = color)) else n })
        },
    )

    private fun DocumentDeckLintController.flagged(nodeId: String): Boolean = allIssues.any { it.nodeId == nodeId }

    /** On the UI thread, as in Studio: a check may be drawing a slide there. */
    private fun sendStateChanges() = OffscreenSceneThread.invokeAndWait { Snapshot.sendApplyNotifications() }

    private suspend fun awaitThat(what: String, timeoutMs: Long = 5_000, condition: () -> Boolean) {
        try {
            withTimeout(timeoutMs) {
                while (!condition()) {
                    sendStateChanges()
                    delay(5)
                }
            }
        } catch (_: CancellationException) {
            fail("Timed out waiting until $what")
        }
    }

    private fun edit(store: DeckDocumentStore, label: String, transform: (DeckDocument) -> DeckDocument) {
        assertTrue(OffscreenSceneThread.invokeAndWait { store.edit(label, transform) }, "edit '$label' applies")
        sendStateChanges()
    }

    private fun withFollowedSlide(
        slideIndex: Int = 0,
        settleMs: Long = 40,
        block: suspend CoroutineScope.(DeckDocumentStore, DocumentDeckLintController, AtomicInteger) -> Unit,
    ) = runBlocking {
        val store = DeckDocumentStore(deck(), initialLoad = DeckLoadState.Loaded)
        val controller = DocumentDeckLintController(store)
        controller.autoCheckSettleMs = settleMs
        val checks = AtomicInteger()
        controller.beforeSingleSlideCheck = { checks.incrementAndGet() }
        val follow = launch(Dispatchers.Default) { controller.followSlide(slideIndex, enabled = true) { listOf("dark") } }
        try {
            awaitThat("the first check lands") { controller.auditScope == LintAuditScope.Slide }
            block(store, controller, checks)
        } finally {
            follow.cancelAndJoin()
            controller.close()
        }
    }

    @Test
    fun checkingAMovedSlideKeepsTheIssuesOfTheOthers() = runBlocking {
        val store = DeckDocumentStore(deck(), initialLoad = DeckLoadState.Loaded)
        val controller = DocumentDeckLintController(store)
        try {
            controller.startFullDeckAudit(this, themeNames = listOf("dark"))
            awaitThat("the whole deck is checked") { controller.auditScope == LintAuditScope.Deck && !controller.isAuditing }
            assertTrue((0 until 3).all { controller.flagged("s$it-dim") }, "${controller.allIssues}")

            // The first slide goes last, to the position where the last one was.
            assertTrue(store.edit("Move slide") { it.copy(slides = it.slides.drop(1) + it.slides.first()) })
            controller.lintSlideNow(2, listOf("dark"))

            val positions = controller.allIssues.filter { it.nodeId?.endsWith("-dim") == true }.associate { it.nodeId to it.slideIndex }
            assertEquals(mapOf<String?, Int>("s1-dim" to 0, "s2-dim" to 1, "s0-dim" to 2), positions)
        } finally {
            controller.close()
        }
    }

    @Test
    fun theCheckRunsOffTheCallersThread() = runBlocking {
        val store = DeckDocumentStore(deck(), initialLoad = DeckLoadState.Loaded)
        val controller = DocumentDeckLintController(store)
        val caller = Thread.currentThread()
        var checkThread: Thread? = null
        controller.beforeSingleSlideCheck = { checkThread = Thread.currentThread() }
        controller.lintSlideNow(0, listOf("dark"))
        assertNotEquals(caller, checkThread, "the engine work does not run on the caller's thread")
        assertTrue(controller.flagged("s0-dim"), "the result is still published: ${controller.allIssues}")
        controller.close()
    }

    @Test
    fun aReloadedImageIsCheckedAgainEvenAfterACheckOfTheOldOne() = runBlocking {
        val folder = Files.createTempDirectory("auto-slide-check-image")
        fun photo(rgb: Int) {
            val image = BufferedImage(64, 36, BufferedImage.TYPE_INT_RGB)
            for (y in 0 until image.height) for (x in 0 until image.width) image.setRGB(x, y, rgb)
            ImageIO.write(image, "png", folder.resolve("photo.png").toFile())
        }
        photo(0x0A0D14)
        val dark = deck().run { copy(slides = slides.map { it.copy(background = Fill.Image(ImageFillSpec("photo.png", fit = "cover"))) }) }
        val store = DeckDocumentStore(dark, initialLoad = DeckLoadState.Loaded)
        val controller = DocumentDeckLintController(store, deckDir = folder, assetsDir = folder)
        controller.autoCheckSettleMs = 40
        val follow = launch(Dispatchers.Default) { controller.followSlide(0, enabled = true) { listOf("dark") } }
        try {
            awaitThat("the dark text on the dark photo is flagged") { controller.flagged("s0-dim") }

            photo(0xF8F8F8)
            // The new file is there, but this check still draws the old photo.
            controller.lintSlideNow(0, listOf("dark"))
            val reloader = DocumentAssetReloader({ store.document }, folder.toString()) { true }
            repeat(2) { reloader.check() }

            awaitThat("the dark text on the reloaded bright photo is no longer flagged") { !controller.flagged("s0-dim") }
        } finally {
            follow.cancelAndJoin()
            controller.close()
            folder.toFile().deleteRecursively()
        }
        Unit
    }

    @Test
    fun aReplacedImageThatABuildSwapsInIsCheckedAgain() = runBlocking {
        val folder = Files.createTempDirectory("auto-slide-check-swap")
        fun photo(name: String, rgb: Int) {
            val image = BufferedImage(64, 36, BufferedImage.TYPE_INT_RGB)
            for (y in 0 until image.height) for (x in 0 until image.width) image.setRGB(x, y, rgb)
            ImageIO.write(image, "png", folder.resolve(name).toFile())
        }
        photo("first.png", 0xF8F8F8)
        photo("second.png", 0x0A0D14)
        val swap = Build.Change(beat = 1, set = buildJsonObject { putJsonObject("image") { put("src", "second.png") } })
        val picture = NodeSpec(
            id = "picture",
            frame = FrameSpec(x = 0.0, y = 0.0, w = 1920.0, h = 1080.0),
            image = ImagePayload("first.png", fit = "fill"),
            builds = listOf(swap),
        )
        val swapping = deck().run {
            copy(slides = slides.map { it.copy(beats = listOf(BeatSpec(), BeatSpec()), nodes = listOf(picture) + it.nodes) })
        }
        val store = DeckDocumentStore(swapping, initialLoad = DeckLoadState.Loaded)
        val controller = DocumentDeckLintController(store, deckDir = folder, assetsDir = folder)
        fun flaggedBeats() = controller.allIssues.filter { it.nodeId == "s0-dim" && it.code == "LOW_CONTRAST" }.map { it.beatIndex }
        try {
            controller.lintSlideNow(0, listOf("dark"))
            assertEquals(listOf(1), flaggedBeats(), "dark text on the dark photo that the build shows")

            photo("second.png", 0xF0F0F0)
            val reloader = DocumentAssetReloader({ store.document }, folder.toString()) { true }
            repeat(2) { reloader.check() }
            controller.lintSlideNow(0, listOf("dark"))
            assertEquals(emptyList(), flaggedBeats(), "the photo that the build shows is bright now")
        } finally {
            controller.close()
            folder.toFile().deleteRecursively()
        }
    }

    /** Add Font can put back the files that the deck names already, so the document stays the same. */
    @Test
    fun aFontFileThatComesBackIsCheckedAgain() = runBlocking {
        val folder = Files.createTempDirectory("auto-slide-check-font")
        val named = deck().copy(fonts = listOf(DeckFontDeclaration(family = "Own Mono", src = "fonts/own/OwnMono.ttf")))
        val store = DeckDocumentStore(named, initialLoad = DeckLoadState.Loaded)
        val controller = DocumentDeckLintController(store, deckDir = folder, assetsDir = folder)
        controller.autoCheckSettleMs = 40
        fun isMissing() = controller.allIssues.any { it.code == "FONT_FILE_NOT_FOUND" }
        val follow = launch(Dispatchers.Default) { controller.followSlide(0, enabled = true) { listOf("dark") } }
        try {
            awaitThat("the missing font file is found") { isMissing() }

            Files.createDirectories(folder.resolve("fonts/own"))
            Files.write(folder.resolve("fonts/own/OwnMono.ttf"), jetBrainsMonoBytes())
            OffscreenSceneThread.invokeAndWait { DocumentFontFilesRevision.filesChanged() }

            awaitThat("the font file that came back is no longer missing") { !isMissing() }
        } finally {
            follow.cancelAndJoin()
            controller.close()
            folder.toFile().deleteRecursively()
        }
        Unit
    }

    @Test
    fun issuesUpdateAfterAGestureEndsNotDuringIt() = withFollowedSlide { store, controller, checks ->
        assertTrue(controller.flagged("s0-dim"), "the first check flags the dim line")
        val before = checks.get()

        // A drag or a live text edit keeps a gesture open: the preview changes but nothing is checked.
        val tx = store.begin("Recolor")!!
        repeat(10) { i ->
            tx.update { it.withColor("s0-dim", if (i % 2 == 0) "#FFFFFF" else "#FAFAFA") }
            sendStateChanges()
            delay(15)
        }
        delay(100)
        assertEquals(before, checks.get(), "no check runs while the gesture is open")
        assertTrue(controller.flagged("s0-dim"), "the list keeps the last settled result during the gesture")

        val endedAt = System.nanoTime()
        assertTrue(tx.commit())
        sendStateChanges()
        awaitThat("the fix is checked") { !controller.flagged("s0-dim") }
        val latencyMs = (System.nanoTime() - endedAt) / 1_000_000
        assertEquals(before + 1, checks.get(), "one check after the gesture")
        assertTrue(latencyMs >= 30, "the check waits for the edit to settle ($latencyMs ms)")
        assertTrue(latencyMs < 1_500, "the check lands soon after the gesture ends ($latencyMs ms)")
    }

    @Test
    fun aBurstOfEditsCostsOneCheckAtItsEnd() = withFollowedSlide(settleMs = 80) { store, controller, checks ->
        val before = checks.get()
        repeat(20) { i ->
            edit(store, "Nudge $i") { it.withColor("s0-dim", if (i % 2 == 0) "#202020" else "#FFFFFF") }
            delay(10)
        }
        awaitThat("the burst is checked") { !controller.flagged("s0-dim") }
        delay(120)
        assertEquals(before + 1, checks.get(), "20 edits 10 ms apart cost one check")
    }

    @Test
    fun undoAndRedoAreCheckedAgain() = withFollowedSlide { store, controller, _ ->
        edit(store, "Fix") { it.withColor("s0-dim", "#FFFFFF") }
        awaitThat("the fix is checked") { !controller.flagged("s0-dim") }

        store.undo()
        sendStateChanges()
        awaitThat("Undo brings the finding back") { controller.flagged("s0-dim") }

        store.redo()
        sendStateChanges()
        awaitThat("Redo removes it again") { !controller.flagged("s0-dim") }
    }

    @Test
    fun aSlideChangeShowsThatSlidesIssues() = runBlocking {
        val store = DeckDocumentStore(deck(), initialLoad = DeckLoadState.Loaded)
        val controller = DocumentDeckLintController(store)
        controller.autoCheckSettleMs = 40
        var follow: Job = launch(Dispatchers.Default) { controller.followSlide(0, enabled = true) { listOf("dark") } }
        awaitThat("slide 1 is checked") { controller.flagged("s0-dim") }
        // A slide change restarts the follow, the way the Issues panel's effect is keyed on the slide.
        follow.cancelAndJoin()
        follow = launch(Dispatchers.Default) { controller.followSlide(2, enabled = true) { listOf("dark") } }
        awaitThat("slide 3 is checked") { controller.flagged("s2-dim") }
        assertFalse(controller.flagged("s0-dim"), "the earlier slide's findings are gone: ${controller.allIssues}")
        assertEquals(2, controller.lastAuditedSlideIndex)
        follow.cancelAndJoin()
        controller.close()
    }

    @Test
    fun anOlderCheckNeverReplacesANewerResult() = runBlocking {
        val store = DeckDocumentStore(deck(), initialLoad = DeckLoadState.Loaded)
        val controller = DocumentDeckLintController(store)
        val release = CompletableDeferred<Unit>()
        val heldTicket = AtomicInteger(-1)
        controller.beforeSingleSlideCheck = { ticket ->
            if (heldTicket.compareAndSet(-1, ticket.toInt())) release.await()
        }
        // The older check reads the document with the dim line, then stalls before the engine.
        val older = async(Dispatchers.Default) { controller.lintSlideNow(0, listOf("dark")) }
        awaitThat("the older check has started") { heldTicket.get() != -1 }

        edit(store, "Fix") { it.withColor("s0-dim", "#FFFFFF") }
        controller.lintSlideNow(0, listOf("dark"))
        assertFalse(controller.flagged("s0-dim"), "the newer check publishes the fixed slide")

        release.complete(Unit)
        val olderReport = older.await()
        assertTrue(olderReport.issues.any { it.nodeId == "s0-dim" }, "the older check did see the old document")
        assertFalse(controller.flagged("s0-dim"), "its older result is dropped, not published")
        controller.close()
    }

    /** Starts a slide check that stalls before the engine until the returned release completes. */
    private suspend fun CoroutineScope.stalledSlideCheck(
        controller: DocumentDeckLintController,
    ): Pair<Deferred<DocumentLintReport>, CompletableDeferred<Unit>> {
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        controller.beforeSingleSlideCheck = { _ ->
            started.complete(Unit)
            release.await()
        }
        val check = async(Dispatchers.Default) { controller.lintSlideNow(0, listOf("dark")) }
        withTimeout(5_000) { started.await() }
        controller.beforeSingleSlideCheck = null
        return check to release
    }

    @Test
    fun aSlideCheckOlderThanADeckAuditIsDroppedAfterTheDeckWasAudited() = runBlocking {
        val store = DeckDocumentStore(deck(), initialLoad = DeckLoadState.Loaded)
        val controller = DocumentDeckLintController(store)
        controller.startFullDeckAudit(this, listOf("dark")).join()
        assertEquals(LintAuditScope.Deck, controller.auditScope)

        // The slide check reads the dim document, then stalls. The scope stays Deck throughout.
        val (older, release) = stalledSlideCheck(controller)
        edit(store, "Fix") { it.withColor("s0-dim", "#FFFFFF") }
        controller.startFullDeckAudit(this, listOf("dark")).join()
        assertFalse(controller.flagged("s0-dim"), "the newer deck audit publishes the fixed slide")

        release.complete(Unit)
        assertTrue(older.await().issues.any { it.nodeId == "s0-dim" }, "the older check did see the old document")
        assertFalse(controller.flagged("s0-dim"), "its older result is dropped: ${controller.allIssues}")
        assertTrue(controller.flagged("s1-dim") && controller.flagged("s2-dim"), "the deck findings stay")
        controller.close()
    }

    @Test
    fun aSlideCheckOlderThanTheFirstDeckAuditIsDropped() = runBlocking {
        val store = DeckDocumentStore(deck(), initialLoad = DeckLoadState.Loaded)
        val controller = DocumentDeckLintController(store)

        // Before any deck audit, a slide check result would replace the whole list.
        val (older, release) = stalledSlideCheck(controller)
        edit(store, "Fix") { it.withColor("s0-dim", "#FFFFFF") }
        controller.startFullDeckAudit(this, listOf("dark")).join()

        release.complete(Unit)
        older.await()
        assertFalse(controller.flagged("s0-dim"), "the older slide result is dropped: ${controller.allIssues}")
        assertTrue(controller.flagged("s1-dim") && controller.flagged("s2-dim"), "it does not replace the deck findings")
        assertEquals(LintAuditScope.Deck, controller.auditScope)
        controller.close()
    }

    @Test
    fun aNewerEditCancelsAPendingCheck() = withFollowedSlide(settleMs = 40) { store, controller, checks ->
        val stalled = CompletableDeferred<Unit>()
        val cancelled = CompletableDeferred<Unit>()
        controller.beforeSingleSlideCheck = { _ ->
            checks.incrementAndGet()
            if (!stalled.isCompleted) {
                stalled.complete(Unit)
                try {
                    CompletableDeferred<Unit>().await() // Stalls until the next edit cancels it.
                } catch (c: CancellationException) {
                    cancelled.complete(Unit)
                    throw c
                }
            }
        }
        val initialDetail = controller.allIssues.first { it.nodeId == "s0-dim" }.detail
        val before = checks.get()
        edit(store, "Brighten") { it.withColor("s0-dim", "#FFFFFF") }
        withTimeout(5_000) { stalled.await() }
        edit(store, "Dim again") { it.withColor("s0-dim", "#303030") }
        withTimeout(5_000) { cancelled.await() }
        awaitThat("the newer edit is checked") {
            controller.allIssues.firstOrNull { it.nodeId == "s0-dim" }?.detail.let { it != null && it != initialDetail }
        }
        delay(80)
        assertEquals(before + 2, checks.get(), "the stalled check and the one after the newer edit")
        assertTrue(controller.flagged("s0-dim"), "the cancelled check published nothing: ${controller.allIssues}")
    }
}
