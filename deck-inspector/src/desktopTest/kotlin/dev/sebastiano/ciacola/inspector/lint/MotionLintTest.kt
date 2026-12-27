package dev.sebastiano.ciacola.inspector.lint

import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckSpecimenRegistry
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.MagicMoveElementSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.ThemeMotionDefaults
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import dev.sebastiano.ciacola.document.render.MotionFaultKind
import kotlin.coroutines.cancellation.CancellationException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** `MOTION_BREAK`: what the motion audit finds is listed where the author can fix it, and leaves after the fix. */
class MotionLintTest {

    private fun box(build: Build) = NodeSpec(
        id = "box-7f3",
        frame = FrameSpec(400.0, 300.0, 200.0, 100.0),
        shape = ShapePayload(geometry = ShapeGeometry.Rect),
        builds = listOf(build),
    )

    /** A box that comes in on the second step and grows to [endScale]. At another size than its own, it jumps to its own at the end. */
    private fun zoomingBox(endScale: Double) =
        box(Build.Enter(beat = 1, effect = "zoom", args = mapOf("toScale" to JsonPrimitive(endScale)), durationMs = 500))

    /** A box that moves 300 px to the right on the second step, along a path that is [pathLength] px long. */
    private fun movingBox(pathLength: Int) = box(
        Build.Change(
            beat = 1,
            set = buildJsonObject { put("frame", buildJsonObject { put("x", 700) }) },
            path = "M 0 0 L $pathLength 0",
            durationMs = 500,
            curve = Curve.EaseInOut,
        ),
    )

    private fun slide(id: String, vararg nodes: NodeSpec) =
        SlideSpec(id = id, beats = listOf(BeatSpec(), BeatSpec()), nodes = nodes.toList())

    private fun deck(vararg slides: SlideSpec, themes: Map<String, DeckThemeSpec> = mapOf("dark" to DeckThemeSpec(preset = "stageDark"))) =
        DeckDocument(id = "motion-lint", defaultTheme = "dark", themes = themes, slides = slides.toList())

    private fun List<DocumentLintIssue>.motion() = filter { it.source == DocumentLintSource.Motion }

    private fun checkDeck(document: DeckDocument) = runBlocking {
        DocumentDeckLintEngine().use { it.lintFullDeck(document).issues.motion() }
    }

    @Test
    fun `a zoom that ends at another size gives one issue on its slide, step and element`() {
        val document = deck(slide("first"), slide("second", zoomingBox(endScale = 1.4)))
        val single = runBlocking { DocumentDeckLintEngine().use { it.lintSingleSlide(document, 1).issues.motion() } }
        for ((check, issues) in listOf("deck" to checkDeck(document), "slide" to single)) {
            val issue = issues.single()
            assertEquals(DocumentMotionLint.CODE, issue.code, check)
            assertEquals(LintSeverity.Warning, issue.severity, check)
            assertEquals(listOf<Any?>(1, "second", 1, "box-7f3"), listOf(issue.slideIndex, issue.slideId, issue.beatIndex, issue.nodeId), check)
            assertEquals("Jumps 45 px on the last frame of Build Step 2.", issue.detail, check)
            val sentence = plainLintSentence(issue, document)
            assertTrue(sentence.endsWith(" jumps 45 px on the last frame of Build Step 2."), sentence)
            assertFalse("box-7f3" in sentence, sentence)
            assertEquals(emptyList(), lintFixOptions(issue), check)
        }
    }

    @Test
    fun `a path that ends in the wrong place is listed once, as the path's own error`() {
        val document = deck(slide("first", movingBox(pathLength = 200)))
        val checks = runBlocking {
            DocumentDeckLintEngine().use { listOf(it.lintFullDeck(document).issues, it.lintSingleSlide(document, 0).issues) }
        }
        for (issues in checks) {
            assertEquals(emptyList(), issues.motion())
            val issue = issues.single { it.code == "MOTION_PATH_ENDPOINT_MISMATCH" }
            assertEquals("box-7f3" to 1, issue.nodeId to issue.beatIndex, "a click selects the element on its step")
        }
    }

    @Test
    fun `a fault in a transition is on the slide that has the element`() {
        val still = box(Build.Emphasis(beat = 1, effect = "pulse", durationMs = 400))
        val path = MagicMoveElementSpec(path = "M 0 0 L 600 0 L 0 0 L 600 0")
        val move = TransitionSpec(type = TransitionType.MagicMove, durationMs = 50, curve = Curve.Linear, elements = mapOf(still.id to path))
        val document = deck(slide("first", still).copy(transition = move), slide("second", still))
        val issue = checkDeck(document).single()
        assertEquals(listOf<Any?>(1, "second", 0, still.id), listOf(issue.slideIndex, issue.slideId, issue.beatIndex, issue.nodeId))
        assertTrue(Regex("Shakes back and forth by 8\\d\\d px 0\\.02 s into the transition to this slide\\.").matches(issue.detail), issue.detail)
        for (index in 0..1) {
            val single = runBlocking { DocumentDeckLintEngine().use { it.lintSingleSlide(document, index).issues.motion() } }
            assertEquals(listOf(issue.id), single.map { it.id }, "a check of slide $index")
        }
    }

    @Test
    fun `a clean deck has no motion issues`() {
        val fade = TransitionSpec(type = TransitionType.MagicMove)
        val document = deck(slide("first", movingBox(pathLength = 300)).copy(transition = fade), slide("second", movingBox(pathLength = 300)))
        assertEquals(emptyList(), checkDeck(document))
    }

    @Test
    fun `a skipped slide has no motion issues`() {
        assertEquals(emptyList(), checkDeck(deck(slide("first"), slide("second", zoomingBox(endScale = 1.4)).copy(skipped = true))))
    }

    @Test
    fun `a fix of the slide takes the issue off the list and leaves the others`() = runBlocking {
        val broken = deck(slide("first", zoomingBox(endScale = 1.4)), slide("second", zoomingBox(endScale = 1.4)))
        val fixed = broken.copy(slides = listOf(broken.slides[0], slide("second", movingBox(pathLength = 300))))
        val controller = DocumentDeckLintController(DeckDocumentStore(broken, initialLoad = DeckLoadState.Loaded))
        try {
            controller.startFullDeckAudit(scope = this, themeNames = listOf("dark")).join()
            assertEquals(listOf("first", "second"), controller.allIssues.motion().map { it.slideId })
            controller.store.edit("Edit") { fixed }
            controller.lintSlideNow(slideIndex = 1, themeNames = listOf("dark"))
            assertEquals(listOf("first"), controller.allIssues.motion().map { it.slideId })
        } finally {
            controller.close()
        }
    }

    @Test
    fun `an issue about two slides leaves the list when one of them is checked again or they part`() {
        val issue = DocumentLintIssue(
            id = "${DocumentMotionLint.PAIR_ID_PREFIX}first->second/box:first:${MotionFaultKind.Jump}:0",
            code = DocumentMotionLint.CODE,
            severity = LintSeverity.Warning,
            source = DocumentLintSource.Motion,
            slideIndex = 0,
            slideId = "first",
            title = "",
            detail = "",
        )
        val step = issue.copy(id = "motion:step:first@0/box:first:${MotionFaultKind.Jump}:0")
        val together = deck(slide("first"), slide("second"), slide("third"))
        val apart = deck(slide("first"), slide("third"), slide("second"))
        assertTrue(issue.isAboutPairIn(DocumentCrossSlideLint(together).prefixesAround(1)))
        assertFalse(issue.isAboutPairIn(DocumentCrossSlideLint(together).prefixesAround(2)))
        assertFalse(step.isAboutPairIn(DocumentCrossSlideLint(together).prefixesAround(1)))
        assertEquals(listOf(issue, step), listOf(issue, step).withoutOutdated(together))
        assertEquals(listOf(step), listOf(issue, step).withoutOutdated(apart))
    }

    @Test
    fun `only what an edit changes is played again`() = runBlocking {
        val cache = MotionLintCache(DeckSpecimenRegistry.Empty, maxEntries = 16)
        suspend fun audits(document: DeckDocument): Int {
            val before = cache.auditCount
            val lint = DocumentMotionLint(document, document.themes.keys.toList(), cache)
            for (index in document.slides.indices) lint.collectFrom(index, LinkedHashMap())
            return cache.auditCount - before
        }
        val document = deck(slide("first"), slide("second"), slide("third"))
        assertEquals(5, audits(document), "three slides and two transitions")
        assertEquals(0, audits(document))

        fun edited(change: SlideSpec.() -> SlideSpec) = document.copy(slides = document.slides.map { if (it.id == "third") it.change() else it })
        assertEquals(0, audits(edited { copy(title = "New title", beats = beats.map { it.copy(notes = "Say hello") }) }), "nothing moves with these")
        assertEquals(2, audits(edited { copy(nodes = listOf(movingBox(pathLength = 300))) }), "the slide and the transition to it")

        val slow = DeckThemeSpec(preset = "stageDark", motion = ThemeMotionDefaults(durationMs = 900))
        assertEquals(5, audits(document.copy(themes = mapOf("dark" to slow))), "a theme sets times and curves")
    }

    @Test
    fun `themes that move the same are played once`() = runBlocking {
        val cache = MotionLintCache(DeckSpecimenRegistry.Empty, maxEntries = 16)
        val themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark"), "light" to DeckThemeSpec(preset = "keynoteLight"))
        val document = deck(slide("second", zoomingBox(endScale = 1.4)), themes = themes)
        val issues = LinkedHashMap<String, DocumentLintIssue>()
        DocumentMotionLint(document, listOf("dark", "light"), cache).collectFrom(0, issues)
        assertEquals(1, cache.auditCount)
        assertEquals(1, issues.size)
    }

    @Test
    fun `a cancelled check stops and keeps nothing`() = runBlocking {
        val cache = MotionLintCache(DeckSpecimenRegistry.Empty, maxEntries = 16)
        val lint = DocumentMotionLint(deck(slide("second", zoomingBox(endScale = 1.4))), listOf("dark"), cache)
        val issues = LinkedHashMap<String, DocumentLintIssue>()
        val job = Job()
        assertFailsWith<CancellationException> {
            withContext(job) {
                job.cancel()
                lint.collectFrom(0, issues)
            }
        }
        assertEquals(0, cache.auditCount)
        assertTrue(issues.isEmpty())
        lint.collectFrom(0, issues)
        assertEquals(1, issues.size)
    }
}
