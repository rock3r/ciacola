package dev.sebastiano.ciacola.inspector.visual

import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.withFrameNanos
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckSpecimenRegistry
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.ImagePayload
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.SpecimenPayload
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.deckSpecimens
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

class SlideStillCaptureTest {

    private val themes = mapOf(
        "dark" to DeckThemeSpec(preset = "stageDark"),
        "light" to DeckThemeSpec(preset = "keynoteLight"),
    )

    private fun slide(id: String, text: String, beats: Int = 1, skipped: Boolean = false) = SlideSpec(
        id = id,
        title = id,
        skipped = skipped,
        background = Fill.Solid("#111827"),
        beats = List(beats) { BeatSpec() },
        nodes = listOf(
            NodeSpec(
                id = "$id:title",
                frame = FrameSpec(x = 128.0, y = 200.0, w = 800.0, h = 80.0),
                text = TextPayload(value = RichTextValue.Plain(text), size = 48.0),
            ),
        ),
    )

    private fun deck(vararg slides: SlideSpec) = DeckDocument(
        id = "visual-capture-doc",
        title = "Visual capture",
        defaultTheme = "dark",
        themes = themes,
        slides = slides.toList(),
    )

    private fun sixSlides(changedText: String = "Two") = deck(
        slide("s1", "One"),
        slide("s2", changedText),
        slide("s3", "Three"),
        slide("s4", "Four"),
        slide("s5", "Five"),
        slide("s6", "Six"),
    )

    /** Fake renderer recording every render and returning a tiny deterministic payload. */
    private class FakeRendererFactory(
        private val onRender: (count: Int) -> Unit = {},
    ) : SlideStillRendererFactory {
        val rendered: MutableList<Triple<String, Int, Int>> = java.util.Collections.synchronizedList(ArrayList())

        override fun open(document: DeckDocument, themeName: String, width: Int, height: Int) =
            object : SlideStillRenderSession {
                override fun renderPng(sceneIndex: Int, beatIndex: Int): ByteArray {
                    rendered += Triple(themeName, sceneIndex, beatIndex)
                    onRender(rendered.size)
                    return "png:$themeName:$sceneIndex:$beatIndex".toByteArray()
                }

                override fun close() = Unit
            }
    }

    private fun tempStore(): VisualCaptureStore = VisualCaptureStore(Files.createTempDirectory("visual-capture-test"))

    private val darkOnly = VisualCaptureRequest(themeNames = listOf("dark"))

    @Test
    fun `an edit on a hub slide changes the still of its return slide`() {
        fun hashes(hubText: String) = VisualCapturePlanner.computeContentHashes(
            deck(slide("hub", hubText), slide("a", "A"), slide("b", "B"), slide("c", "C"), SlideSpec(id = "back", reprise = "hub")),
            darkOnly,
        ).entries.associate { (key, target) -> key.slideId to target.contentHash }

        val before = hashes("Agenda")
        val after = hashes("Plan")
        assertNotEquals(before["back"], after["back"], "the return slide shows the new text")
        assertEquals(before["b"], after["b"], "a slide that is not next to either keeps its still")
    }

    @Test
    fun `a return slide is captured at the one step it plays`() {
        val back = SlideSpec(id = "back", reprise = "hub", beats = List(3) { BeatSpec() })
        val document = deck(slide("hub", "Agenda", beats = 2), slide("a", "A"), back)
        for (beats in VisualCaptureBeats.entries) {
            val stills = VisualCapturePlanner.computeContentHashes(document, darkOnly.copy(beats = beats)).keys
            assertEquals(listOf(0), stills.filter { it.slideId == "back" }.map { it.beatIndex }, "$beats")
        }
    }

    @Test
    fun `a step the deck does not have gives an error and not the picture of another slide`() {
        val factory = ComposeSlideStillRendererFactory(DeckSpecimenRegistry.Empty, assetsRootDir = null, fontsDir = null)
        factory.open(deck(slide("s1", "One"), slide("s2", "Two")), "dark", 320, 180).use { session ->
            session.renderPng(0, 0)
            assertFailsWith<IllegalStateException> { session.renderPng(1, 5) }
        }
    }

    @Test
    fun firstRunCapturesEverySlideAndSecondRunCapturesNothing() = runBlocking {
        val store = tempStore()
        val renderer = FakeRendererFactory()
        val coordinator = SlideStillCaptureCoordinator(store, renderer)
        val doc = sixSlides()

        val first = coordinator.capture(doc, darkOnly)
        assertEquals(6, first.capturedCount)
        assertEquals(0, first.reusedCount)
        assertEquals(listOf("s1", "s2", "s3", "s4", "s5", "s6"), first.plan.critiqueSlideIds)
        assertEquals(6, first.critiqueStills.size)
        assertTrue(first.critiqueStills.all { Files.isRegularFile(it.pngPath) && it.freshlyCaptured })

        val second = coordinator.capture(doc, darkOnly)
        assertEquals(0, second.capturedCount)
        assertEquals(6, second.reusedCount)
        assertTrue(second.plan.toCapture.isEmpty())
        assertTrue(second.plan.critiqueSlideIds.isEmpty(), "Nothing changed, so nothing needs critique")
        assertEquals(6, renderer.rendered.size)
    }

    @Test
    fun editingOneSlideRecapturesOnlyItAndHashNeighboursAndCritiquesImmediateNeighbours() = runBlocking {
        val store = tempStore()
        val renderer = FakeRendererFactory()
        val coordinator = SlideStillCaptureCoordinator(store, renderer)
        coordinator.capture(sixSlides(), darkOnly)
        renderer.rendered.clear()

        val edited = sixSlides(changedText = "Two, edited")
        val result = coordinator.capture(edited, darkOnly)
        val recaptured = result.plan.toCapture.map { it.key.slideId }.toSet()
        assertTrue("s2" in recaptured)
        // The lint cache key covers each slide's immediate neighbour beats, nothing further away.
        assertTrue(recaptured.all { it in setOf("s1", "s2", "s3") }, "Unexpected recapture: $recaptured")
        assertFalse("s5" in recaptured || "s6" in recaptured)
        assertEquals(recaptured.size, renderer.rendered.size)

        val critique = result.plan.critiqueSlideIds
        assertTrue(critique.containsAll(listOf("s1", "s2", "s3")))
        assertFalse("s6" in critique)
        // Every critique slide has a still, reused or fresh, matching the current content.
        assertEquals(critique, result.critiqueStills.map { it.key.slideId })
    }

    @Test
    fun neighboursAreLeftOutOfCritiqueWhenDisabled() {
        val doc = sixSlides()
        val request = darkOnly.copy(includeNeighbors = false)
        val previousTargets = VisualCapturePlanner.computeContentHashes(doc, request)
        val previous = VisualCaptureManifest(
            deckId = doc.id,
            width = request.width,
            height = request.height,
            entries = previousTargets.values
                .filter { it.key.slideId != "s4" }
                .map { VisualCaptureEntry(it.key, it.contentHash, "x.png", 0L) },
        )
        val plan = VisualCapturePlanner.plan(doc, request, previousTargets, previous) { true }
        assertEquals(listOf("s4"), plan.changedSlideIds)
        assertEquals(listOf("s4"), plan.critiqueSlideIds)

        val withNeighbours = VisualCapturePlanner.plan(doc, darkOnly, previousTargets, previous) { true }
        assertEquals(listOf("s3", "s4", "s5"), withNeighbours.critiqueSlideIds)
    }

    @Test
    fun missingPngOrNewSizeForcesRecapture() = runBlocking {
        val store = tempStore()
        val renderer = FakeRendererFactory()
        val coordinator = SlideStillCaptureCoordinator(store, renderer)
        val doc = sixSlides()
        val first = coordinator.capture(doc, darkOnly)

        Files.delete(first.critiqueStills.first { it.key.slideId == "s4" }.pngPath)
        val afterDelete = coordinator.plan(doc, darkOnly)
        assertEquals(listOf("s4"), afterDelete.toCapture.map { it.key.slideId })

        val bigger = coordinator.plan(doc, darkOnly.copy(width = 1920, height = 1080))
        assertEquals(6, bigger.toCapture.size)
    }

    @Test
    fun replacedImageContentsChangeTheStillHash() {
        val base = slide("pic", "Picture")
        val doc = deck(base.copy(nodes = base.nodes + NodeSpec(id = "pic:photo", image = ImagePayload(src = "photo.png"))))
        fun hashWith(fingerprint: String) = VisualCapturePlanner.computeContentHashes(doc, darkOnly) { d, index ->
            assertEquals(doc, d)
            assertEquals(0, index)
            mapOf("photo.png" to fingerprint)
        }.values.single().contentHash
        assertEquals(hashWith("1:1:aa"), hashWith("1:1:aa"))
        assertNotEquals(hashWith("1:1:aa"), hashWith("1:2:bb"))
    }

    @Test
    fun captureFreezesTheAssetFingerprintsItPlannedWith() = runBlocking {
        val doc = sixSlides()
        var version = 1
        val coordinator = SlideStillCaptureCoordinator(tempStore(), FakeRendererFactory(), assetFingerprints = { _, index ->
            mapOf("photo.png" to "v$version:$index")
        })
        val result = coordinator.capture(doc, darkOnly)
        version = 2
        assertEquals(mapOf("photo.png" to "v1:0"), result.assetFingerprints[0])
        assertEquals(doc.slides.indices.toSet(), result.assetFingerprints.keys)
    }

    @Test
    fun skippedSlidesAreNeverCapturedAndSceneIndicesSkipThem() {
        val doc = deck(slide("a", "A"), slide("hidden", "H", skipped = true), slide("b", "B", beats = 3))
        val targets = VisualCapturePlanner.computeContentHashes(doc, darkOnly)
        assertEquals(listOf("a", "b"), targets.keys.map { it.slideId })
        val b = targets.values.single { it.key.slideId == "b" }
        assertEquals(1, b.sceneIndex)
        assertEquals(2, b.documentSlideIndex)
        assertEquals(2, b.key.beatIndex, "Final beat by default")

        val all = VisualCapturePlanner.computeContentHashes(doc, darkOnly.copy(beats = VisualCaptureBeats.AllBeats))
        assertEquals(listOf(0, 1, 2), all.keys.filter { it.slideId == "b" }.map { it.beatIndex })
    }

    @Test
    fun darkAndLightCapturesAreKeyedSeparatelyAndBothCached() = runBlocking {
        val doc = sixSlides()
        assertEquals(listOf("dark", "light"), VisualCapturePlanner.darkAndLightThemes(doc))

        val store = tempStore()
        val renderer = FakeRendererFactory()
        val coordinator = SlideStillCaptureCoordinator(store, renderer)
        val both = VisualCaptureRequest(themeNames = VisualCapturePlanner.darkAndLightThemes(doc))
        val result = coordinator.capture(doc, both)
        assertEquals(12, result.capturedCount)
        assertEquals(setOf("dark", "light"), renderer.rendered.map { it.first }.toSet())

        // A dark-only request afterwards reuses the dark stills and keeps the light ones cached.
        val darkAgain = coordinator.capture(doc, darkOnly)
        assertEquals(0, darkAgain.capturedCount)
        val lightAgain = coordinator.plan(doc, VisualCaptureRequest(themeNames = listOf("light")))
        assertTrue(lightAgain.toCapture.isEmpty())
    }

    @Test
    fun cancellationKeepsCompletedStillsAndNextRunResumes() = runBlocking {
        val store = tempStore()
        lateinit var job: Job
        val renderer = FakeRendererFactory(onRender = { count -> if (count == 3) job.cancel() })
        val coordinator = SlideStillCaptureCoordinator(store, renderer)
        val doc = sixSlides()

        job = launch {
            coordinator.capture(doc, darkOnly)
        }
        job.join()
        assertTrue(job.isCancelled)

        val manifest = store.load()!!
        // The third render was cancelled mid-flight, so only the first two stills were recorded.
        assertEquals(2, manifest.entries.size)
        assertTrue(manifest.entries.all { Files.isRegularFile(store.pngPath(it.png)) })
        assertFalse(Files.list(store.deckDir).use { s -> s.anyMatch { it.fileName.toString().endsWith(".tmp") } })

        val resumed = SlideStillCaptureCoordinator(store, FakeRendererFactory()).capture(doc, darkOnly)
        assertEquals(4, resumed.capturedCount)
        assertEquals(2, resumed.reusedCount)
    }

    @Test
    fun concurrentCapturesOnOneDeckAreSerializedAndLeaveAConsistentCache() = runBlocking {
        val store = tempStore()
        val inFlight = java.util.concurrent.atomic.AtomicInteger(0)
        val maxInFlight = java.util.concurrent.atomic.AtomicInteger(0)
        val renderer = FakeRendererFactory(onRender = {
            maxInFlight.accumulateAndGet(inFlight.incrementAndGet(), ::maxOf)
            Thread.sleep(5)
            inFlight.decrementAndGet()
        })
        val first = SlideStillCaptureCoordinator(store, renderer)
        // Same instrumented renderer for both, so any overlap between the two runs is counted.
        val second = SlideStillCaptureCoordinator(store, renderer)
        val a = async(Dispatchers.Default) { first.capture(sixSlides(), darkOnly) }
        val b = async(Dispatchers.Default) {
            second.capture(sixSlides(changedText = "Two, edited"), darkOnly)
        }
        a.await()
        b.await()
        assertEquals(1, maxInFlight.get())
        val manifest = store.load()!!
        assertTrue(manifest.entries.all { Files.isRegularFile(store.pngPath(it.png)) })
        val pngs = Files.list(store.deckDir).use { s -> s.filter { it.fileName.toString().endsWith(".png") }.count() }
        assertEquals(manifest.entries.size.toLong(), pngs)
    }

    @Test
    fun removedSlidesArePrunedFromManifestAndDisk() = runBlocking {
        val store = tempStore()
        val coordinator = SlideStillCaptureCoordinator(store, FakeRendererFactory())
        coordinator.capture(sixSlides(), darkOnly)
        val shorter = deck(slide("s1", "One"), slide("s2", "Two"), slide("s3", "Three"))
        coordinator.capture(shorter, darkOnly)
        val manifest = store.load()!!
        assertTrue(manifest.entries.none { it.key.slideId in setOf("s4", "s5", "s6") })
        val pngs = Files.list(store.deckDir).use { s -> s.filter { it.fileName.toString().endsWith(".png") }.count() }
        assertEquals(manifest.entries.size.toLong(), pngs)
    }

    @Test
    fun jobControllerCancelsSilentlyOnPresentModeAndIgnoresStartsWhilePresenting() = runBlocking {
        val store = tempStore()
        lateinit var controller: VisualCaptureJobController
        val renderer = FakeRendererFactory(onRender = { count -> if (count == 2) controller.onPresentingChanged(true) })
        controller = VisualCaptureJobController(
            scope = this,
            coordinator = SlideStillCaptureCoordinator(store, renderer),
            dispatcher = kotlinx.coroutines.Dispatchers.Unconfined,
        )
        controller.start(sixSlides(), darkOnly)
        while (controller.isRunning) kotlinx.coroutines.yield()
        val state = controller.state
        assertTrue(state is VisualCaptureState.Cancelled && state.byPresentMode, "Got $state")

        controller.start(sixSlides(), darkOnly, isPresenting = true)
        assertFalse(controller.isRunning)
        assertEquals(state, controller.state)
    }

    @Test
    fun manifestRoundTripsAndRejectsOtherFormats() {
        val dir: Path = Files.createTempDirectory("visual-capture-manifest")
        val store = VisualCaptureStore(dir)
        val key = SlideStillKey("s1", 0, "dark")
        val manifest = VisualCaptureManifest(
            deckId = "d",
            width = 1280,
            height = 720,
            entries = listOf(VisualCaptureEntry(key, "abc", "s1.png", 42L)),
        )
        store.save(manifest)
        assertEquals(manifest, store.load())

        Files.writeString(dir.resolve(VisualCaptureStore.MANIFEST_FILE_NAME), """{"format":99,"deckId":"d","width":1,"height":1}""")
        assertEquals(null, store.load())
    }

    @Test
    fun composeRendererProducesDeterministicPngs() {
        val doc = deck(slide("s1", "Hello"), slide("s2", "World", beats = 2))
        val factory = ComposeSlideStillRendererFactory(
            specimens = dev.sebastiano.ciacola.document.DeckSpecimenRegistry.Empty,
            assetsRootDir = null,
            fontsDir = null,
        )
        val first = factory.open(doc, "dark", 320, 180).use { it.renderPng(1, 1) }
        val second = factory.open(doc, "dark", 320, 180).use { it.renderPng(1, 1) }
        val pngSignature = byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte())
        assertContentEquals(pngSignature, first.copyOfRange(0, 4))
        assertContentEquals(first, second, "Same deck, theme and size must render identical bytes")
        val light = factory.open(doc, "light", 320, 180).use { it.renderPng(1, 1) }
        assertFalse(first.contentEquals(light), "Dark and light renders must differ")
    }

    @Test
    fun aSlideThatCrashesAsItAppearsIsNamedAndTheOthersAreCaptured() = runBlocking {
        val specimens = deckSpecimens {
            specimen("test.broken") { content { error("broken slide") } }
        }
        val result = captureWithBrokenSlides(specimens, broken = setOf("s1", "s3"))

        assertEquals(listOf("s2", "s4"), result.allStills.map { it.key.slideId })
        assertEquals(listOf("s1", "s3"), result.failed.keys.map { it.slideId })
        assertTrue(result.failed.values.all { "broken slide" in it }, "${result.failed}")
    }

    @Test
    fun aSlideThatCrashesAfterItAppearedDoesNotGiveItsPictureToTheNextSlide() = runBlocking {
        val specimens = deckSpecimens {
            specimen("test.broken") {
                content {
                    LaunchedEffect(Unit) {
                        withFrameNanos { }
                        error("broken animation")
                    }
                }
            }
        }
        val result = captureWithBrokenSlides(specimens, broken = setOf("s2"))
        val whole = captureWithBrokenSlides(specimens, broken = emptySet())

        fun VisualCaptureResult.picture(id: String) = Files.readAllBytes(allStills.single { it.key.slideId == id }.pngPath)
        assertEquals(listOf("s2"), result.failed.keys.map { it.slideId })
        assertContentEquals(whole.picture("s3"), result.picture("s3"))
    }

    @Test
    fun aDeckWithNoSlideThatCanBeDrawnFailsTheCaptureAndSaysWhy() = runBlocking {
        val specimens = deckSpecimens {
            specimen("test.broken") { content { error("broken slide") } }
        }
        val error = assertFailsWith<Exception> { captureWithBrokenSlides(specimens, broken = setOf("s1", "s2", "s3", "s4")) }
        assertTrue("broken slide" in error.message.orEmpty(), error.message)
    }

    /** Captures four slides. Those in [broken] have the specimen `test.broken`. */
    private suspend fun captureWithBrokenSlides(specimens: DeckSpecimenRegistry, broken: Set<String>): VisualCaptureResult {
        val slides = listOf("s1", "s2", "s3", "s4").map { id ->
            val spec = slide(id, "Text of $id")
            if (id !in broken) return@map spec
            spec.copy(
                nodes = spec.nodes + NodeSpec(
                    id = "$id:broken",
                    frame = FrameSpec(x = 0.0, y = 0.0, w = 100.0, h = 100.0),
                    specimen = SpecimenPayload(ref = "test.broken"),
                ),
            )
        }
        return SlideStillCaptureCoordinator(
            store = VisualCaptureStore(Files.createTempDirectory("visual-capture-crash")),
            rendererFactory = ComposeSlideStillRendererFactory(specimens = specimens, assetsRootDir = null, fontsDir = null),
            specimens = specimens,
        ).capture(deck(*slides.toTypedArray()), VisualCaptureRequest(themeNames = listOf("dark"), width = 320, height = 180))
    }
}
