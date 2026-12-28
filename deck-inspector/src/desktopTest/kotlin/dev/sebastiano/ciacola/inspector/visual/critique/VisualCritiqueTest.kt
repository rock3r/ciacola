package dev.sebastiano.ciacola.inspector.visual.critique

import dev.sebastiano.ciacola.core.paths.CiacolaAppPaths
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.DeckDecodeResult
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentCodec
import dev.sebastiano.ciacola.document.DeckSpecimenRegistry
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.inspector.document.DocumentThemeResolver
import dev.sebastiano.ciacola.inspector.insights.AveragedAnswer
import dev.sebastiano.ciacola.inspector.insights.InsightsConfig
import dev.sebastiano.ciacola.inspector.insights.InsightsLogger
import dev.sebastiano.ciacola.inspector.insights.InsightsVerdictCache
import dev.sebastiano.ciacola.inspector.insights.SystemOneAnswer
import dev.sebastiano.ciacola.inspector.insights.SystemOneCalibrationException
import dev.sebastiano.ciacola.inspector.insights.SystemOneDecisionClient
import dev.sebastiano.ciacola.inspector.insights.SystemOneQuestion
import dev.sebastiano.ciacola.inspector.insights.SystemOneRequest
import dev.sebastiano.ciacola.inspector.insights.SystemOneResponse
import dev.sebastiano.ciacola.inspector.insights.Verdict
import dev.sebastiano.ciacola.inspector.lint.DeckBriefResolver
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckVisualInsights
import dev.sebastiano.ciacola.inspector.lint.DocumentLintIssue
import dev.sebastiano.ciacola.inspector.lint.DocumentLintSource
import dev.sebastiano.ciacola.inspector.lint.LintSeverity
import dev.sebastiano.ciacola.inspector.lint.visualInsightContentFingerprint
import dev.sebastiano.ciacola.inspector.visual.CapturedStill
import dev.sebastiano.ciacola.inspector.visual.SlideStillKey
import java.nio.file.Files
import java.nio.file.Path
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive

@OptIn(ExperimentalPathApi::class)
class VisualCritiqueTest {

    private val battery = VisualCritiqueBatteryLoader.loadBundled()

    private fun paths(root: Path) = CiacolaAppPaths(
        configDir = root.resolve("config"),
        cacheDir = root.resolve("cache"),
        logDir = root.resolve("logs"),
        dataDir = root.resolve("data"),
    )

    /** Stills are fake: each PNG's bytes are just the slide ID, so the fake model can tell them apart. */
    private val fixtureStills = VisualFixtureStillSource { b, _ ->
        b.referencedSlideIds.associateWith { it.toByteArray() }
    }

    /**
     * Answers calibration items correctly (or inverted when [invertCalibration]) and deck stills by
     * [deckProblems]: `(checkId, slideId)` pairs that have the problem (middle slide for pacing).
     */
    private inner class FakeVisualClient(
        private val invertCalibration: Boolean = false,
        private val deckProblems: Set<Pair<String, String>> = emptySet(),
    ) : SystemOneDecisionClient {
        val requests = CopyOnWriteArrayList<SystemOneRequest>()

        override suspend fun ask(config: InsightsConfig, request: SystemOneRequest): SystemOneResponse {
            requests += request
            val (checkId, question) = request.questions.entries.single()
            val check = battery.checkById(checkId)!!
            val ids = request.images.orEmpty().map { url ->
                String(Base64.getDecoder().decode(url.removePrefix("data:image/png;base64,")))
            }
            // Calibration items share stills (style guide items differ only by their speaker notes).
            val item = battery.items.firstOrNull {
                it.checkId == checkId && it.slideIds == ids &&
                    check.stateJson(it.deckBrief, battery.calibrationStyleGuide, it.speakerNotes) == request.state
            }
            val hasProblem = if (item != null) {
                (item.expected == Verdict.Fail) != invertCalibration
            } else {
                val subject = if (ids.size == 3) ids[1] else ids.single()
                (checkId to subject.removePrefix("deck:")) in deckProblems
            }
            assertTrue(question is SystemOneQuestion.Noul)
            val pTrue = if (hasProblem == check.problemWhenTrue) 0.92 else 0.08
            return SystemOneResponse(
                model = "fake-clef",
                answers = mapOf(checkId to SystemOneAnswer.Noul(noul = pTrue)),
            )
        }

        override suspend fun askAveraged(
            config: InsightsConfig,
            state: JsonElement,
            questionId: String,
            question: SystemOneQuestion,
            samples: Int,
        ): AveragedAnswer = error("Visual critique must send images through ask()")

        override fun close() = Unit
    }

    private fun evaluator(root: Path, client: SystemOneDecisionClient) = VisualCritiqueEvaluator(
        client = client,
        fixtureStills = fixtureStills,
        battery = battery,
        verdictCache = InsightsVerdictCache(paths(root)),
        logger = InsightsLogger(paths(root)),
    )

    private val config = InsightsConfig(samples = 1)

    private fun slide(id: String, text: String) = SlideSpec(
        id = id,
        title = id,
        beats = listOf(BeatSpec()),
        nodes = listOf(
            NodeSpec(
                id = "t",
                frame = FrameSpec(x = 80.0, y = 80.0, w = 900.0, h = 120.0),
                text = TextPayload(value = RichTextValue.Plain(text)),
            ),
        ),
    )

    private fun deck(vararg ids: String) = DeckDocument(
        id = "visual-critique-test",
        title = "Visual critique test",
        slides = ids.map { slide(it, "Text of $it") },
    )

    private fun stillsFor(root: Path, doc: DeckDocument, theme: String): List<CapturedStill> {
        val dir = Files.createDirectories(root.resolve("stills"))
        return doc.slides.map { s ->
            val png = dir.resolve("${s.id}.png")
            Files.write(png, "deck:${s.id}".toByteArray())
            CapturedStill(
                key = SlideStillKey(slideId = s.id, beatIndex = 0, themeName = theme),
                contentHash = "hash-${s.id}",
                pngPath = png,
                freshlyCaptured = true,
            )
        }
    }

    private fun withTempDir(block: (Path) -> Unit) {
        val root = Files.createTempDirectory("visual-critique-test")
        try {
            block(root)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `bundled battery is valid and its fixture deck renders every referenced slide`() {
        assertEquals(6, battery.checks.size)
        val fixture = VisualCritiqueBatteryLoader.loadFixtureDeckJson(battery)
        val decoded = DeckDocumentCodec.decode(fixture)
        assertTrue(decoded is DeckDecodeResult.Success, "fixture deck must decode: $decoded")
        val slideIds = decoded.document.slides.map { it.id }.toSet()
        assertTrue(slideIds.containsAll(battery.referencedSlideIds), "missing ${battery.referencedSlideIds - slideIds}")
        assertTrue(battery.fixtureTheme in decoded.document.themes.keys)
    }

    @Test
    fun `validation rejects wrong still counts, missing briefs and one-sided checks`() {
        val pacing = battery.items.first { it.checkId == VisualCritiqueCheckIds.PACING }
        assertFailsWith<IllegalArgumentException> {
            VisualCritiqueBatteryLoader.validate(
                battery.copy(items = battery.items.map { if (it.id == pacing.id) it.copy(slideIds = it.slideIds.take(2)) else it }),
            )
        }
        val brief = battery.items.first { it.checkId == VisualCritiqueCheckIds.TALK_SPECIFICITY }
        assertFailsWith<IllegalArgumentException> {
            VisualCritiqueBatteryLoader.validate(
                battery.copy(items = battery.items.map { if (it.id == brief.id) it.copy(deckBrief = null) else it }),
            )
        }
        assertFailsWith<IllegalArgumentException> {
            VisualCritiqueBatteryLoader.validate(
                battery.copy(items = battery.items.filterNot { it.checkId == VisualCritiqueCheckIds.FOCAL_POINT && it.expected == Verdict.Fail }),
            )
        }
        assertFailsWith<IllegalArgumentException>("Style guide items need the calibration guide") {
            VisualCritiqueBatteryLoader.validate(battery.copy(calibrationStyleGuide = null))
        }
    }

    @Test
    fun `calibration hash covers the fixture deck and the abstain band`() {
        val fixture = VisualCritiqueBatteryLoader.loadFixtureDeckJson(battery)
        val base = VisualCritiqueBatteryLoader.calibrationHash(battery, fixture, "r1")
        assertEquals(base, VisualCritiqueBatteryLoader.calibrationHash(battery, fixture, "r1"))
        assertNotEquals(base, VisualCritiqueBatteryLoader.calibrationHash(battery, "$fixture ", "r1"))
        assertNotEquals(base, VisualCritiqueBatteryLoader.calibrationHash(battery, fixture, "r2"))
        assertNotEquals(base, VisualCritiqueBatteryLoader.calibrationHash(battery, fixture, "r1", abstainLow = 0.2))
    }

    @Test
    fun `calibration sends images, passes a correct model and gates a wrong one`() = withTempDir { root ->
        runBlocking {
            val good = FakeVisualClient()
            val result = evaluator(root, good).calibrate(config)
            assertTrue(result.passed, result.failureReason)
            assertEquals(battery.items.size, result.totalCount)
            assertTrue(good.requests.all { it.images!!.isNotEmpty() })
            val pacing = good.requests.first { it.questions.keys.single() == VisualCritiqueCheckIds.PACING }
            assertEquals(3, pacing.images!!.size)
            assertEquals(JsonPrimitive(VisualCheckDefinition.SEQUENCE_STATE), pacing.state)

            val bad = evaluator(root, FakeVisualClient(invertCalibration = true))
            assertFalse(bad.calibrate(config).passed)
            val s = stillsFor(root, deck("a"), "dark").single()
            assertFailsWith<SystemOneCalibrationException> {
                bad.verdict(config, VisualCritiqueCheckIds.FOCAL_POINT, listOf(VisualStillInput(s.contentHash) { Files.readAllBytes(s.pngPath) }))
            }
        }
    }

    @Test
    fun `a failed calibration is tried again, and a passed one is reused`() = withTempDir { root ->
        runBlocking {
            var model = FakeVisualClient(invertCalibration = true)
            val server = object : SystemOneDecisionClient {
                override suspend fun ask(config: InsightsConfig, request: SystemOneRequest) = model.ask(config, request)

                override suspend fun askAveraged(
                    config: InsightsConfig,
                    state: JsonElement,
                    questionId: String,
                    question: SystemOneQuestion,
                    samples: Int,
                ): AveragedAnswer = model.askAveraged(config, state, questionId, question, samples)

                override fun close() = Unit
            }
            val eval = evaluator(root, server)
            assertFalse(eval.calibrate(config).passed)

            // The author loads a better model behind the same endpoint and runs the critique again.
            model = FakeVisualClient()
            assertTrue(eval.calibrate(config).passed)
            val asked = model.requests.size
            assertTrue(eval.calibrate(config).passed)
            assertEquals(asked, model.requests.size)
        }
    }

    @Test
    fun `verdicts are cached by still hash and brief`() = withTempDir { root ->
        runBlocking {
            val client = FakeVisualClient(deckProblems = setOf(VisualCritiqueCheckIds.TALK_SPECIFICITY to "a"))
            val eval = evaluator(root, client)
            eval.calibrate(config)
            var reads = 0
            val input = VisualStillInput("hash-a") { reads++; "deck:a".toByteArray() }
            val first = eval.verdict(config, VisualCritiqueCheckIds.TALK_SPECIFICITY, listOf(input), VisualCritiqueContext(deckBrief = "Brief one"))
            assertEquals(Verdict.Fail, first.verdict)
            val asked = client.requests.size
            val second = eval.verdict(config, VisualCritiqueCheckIds.TALK_SPECIFICITY, listOf(input), VisualCritiqueContext(deckBrief = "Brief one"))
            assertTrue(second.fromCache)
            assertEquals(asked, client.requests.size)
            assertEquals(1, reads)
            eval.verdict(config, VisualCritiqueCheckIds.TALK_SPECIFICITY, listOf(input), VisualCritiqueContext(deckBrief = "Brief two"))
            assertEquals(asked + 1, client.requests.size)
        }
    }

    @Test
    fun `critique is unanchored, needs neighbours for pacing and drops overlapping mechanical hits`() = withTempDir { root ->
        runBlocking {
            val doc = deck("a", "b", "c")
            val theme = DocumentThemeResolver.resolveActiveThemeName(doc)
            val client = FakeVisualClient(
                deckProblems = setOf(
                    VisualCritiqueCheckIds.FOCAL_POINT to "a",
                    VisualCritiqueCheckIds.HIERARCHY to "b",
                    VisualCritiqueCheckIds.PACING to "b",
                    VisualCritiqueCheckIds.PACING to "a",
                    VisualCritiqueCheckIds.TALK_SPECIFICITY to "c",
                ),
            )
            val eval = evaluator(root, client)
            eval.calibrate(config)
            val calibrationRequests = client.requests.size
            val mechanical = listOf(
                DocumentLintIssue(
                    id = "m1",
                    code = "WEAK_TYPOGRAPHIC_HIERARCHY",
                    severity = LintSeverity.Insight,
                    source = DocumentLintSource.StructuralInsight,
                    slideIndex = 1,
                    slideId = "b",
                    title = "Weak hierarchy",
                    detail = "",
                ),
            )
            val findings = DocumentDeckVisualInsights.evaluate(
                document = doc,
                themeName = theme,
                stills = stillsFor(root, doc, theme),
                config = config,
                evaluator = eval,
                specimens = DeckSpecimenRegistry.Empty,
                deckBrief = null,
                mechanicalIssues = mechanical,
            )
            val codes = findings.map { it.slideId to it.code }.toSet()
            assertEquals(
                setOf("a" to VisualCritiqueCheckIds.FOCAL_POINT, "b" to VisualCritiqueCheckIds.PACING),
                codes,
                "hierarchy on b overlaps WEAK_TYPOGRAPHIC_HIERARCHY; pacing on a has no previous slide; " +
                    "specificity is skipped without a brief",
            )
            assertTrue(findings.all { it.source == DocumentLintSource.VisualInsight && it.severity == LintSeverity.Insight })
            assertTrue(findings.all { it.evaluatedContentFingerprint != null && it.themeName == theme })
            // The model never saw the mechanical finding.
            val deckRequests = client.requests.drop(calibrationRequests)
            assertTrue(deckRequests.isNotEmpty())
            assertTrue(deckRequests.none { "WEAK_TYPOGRAPHIC_HIERARCHY" in it.state.toString() })
            assertTrue(deckRequests.none { it.questions.keys.single() == VisualCritiqueCheckIds.TALK_SPECIFICITY })

            val withBrief = DocumentDeckVisualInsights.evaluate(
                document = doc,
                themeName = theme,
                stills = stillsFor(root, doc, theme),
                config = config,
                evaluator = eval,
                specimens = DeckSpecimenRegistry.Empty,
                deckBrief = "A talk about Compose",
                targetSlideIds = setOf("c"),
            )
            assertEquals(listOf("c" to VisualCritiqueCheckIds.TALK_SPECIFICITY), withBrief.map { it.slideId to it.code })
        }
    }

    @Test
    fun `pacing is not judged across a slide that has no still`() = withTempDir { root ->
        runBlocking {
            val doc = deck("a", "b", "c", "d")
            val theme = DocumentThemeResolver.resolveActiveThemeName(doc)
            val eval = evaluator(root, FakeVisualClient(deckProblems = setOf(VisualCritiqueCheckIds.PACING to "c")))
            eval.calibrate(config)
            suspend fun pacing(stills: List<CapturedStill>) = DocumentDeckVisualInsights.evaluate(
                document = doc,
                themeName = theme,
                stills = stills,
                config = config,
                evaluator = eval,
                specimens = DeckSpecimenRegistry.Empty,
            ).map { it.slideId to it.code }

            val stills = stillsFor(root, doc, theme)
            assertEquals(listOf("c" to VisualCritiqueCheckIds.PACING), pacing(stills))
            assertEquals(emptyList(), pacing(stills.filter { it.key.slideId != "b" }), "a and c do not follow each other")
        }
    }

    @Test
    fun `fingerprints follow the slide and its neighbours for pacing`() {
        // A slide's render key already covers its adjacent beats, so edit a slide two steps away:
        // only the pacing check, which also looks at that neighbour, must notice.
        val doc = deck("a", "b", "c", "d", "e")
        val theme = DocumentThemeResolver.resolveActiveThemeName(doc)
        fun issue(code: String) = DocumentLintIssue(
            id = "v",
            code = code,
            severity = LintSeverity.Insight,
            source = DocumentLintSource.VisualInsight,
            slideIndex = 2,
            slideId = "c",
            themeName = theme,
            title = "",
            detail = "",
        )
        val focal = issue(VisualCritiqueCheckIds.FOCAL_POINT)
        val pacing = issue(VisualCritiqueCheckIds.PACING)
        val edited = doc.copy(slides = doc.slides.map { if (it.id == "e") slide("e", "Changed") else it })
        val reg = DeckSpecimenRegistry.Empty
        assertEquals(visualInsightContentFingerprint(doc, focal, reg), visualInsightContentFingerprint(edited, focal, reg))
        assertNotEquals(visualInsightContentFingerprint(doc, pacing, reg), visualInsightContentFingerprint(edited, pacing, reg))
        assertNull(visualInsightContentFingerprint(doc.copy(slides = doc.slides.take(3)), pacing, reg))
        assertNotNull(visualInsightContentFingerprint(doc.copy(slides = doc.slides.take(3)), focal, reg))
    }

    @Test
    fun `style guide check reads the guide, brief and notes, and only runs with a guide`() = withTempDir { root ->
        runBlocking {
            val notes = "Deliberate: the parody list is the joke."
            val doc = deck("a", "b").let { d ->
                d.copy(
                    slides = d.slides.map {
                        if (it.id == "b") it.copy(beats = listOf(BeatSpec(notes = notes), BeatSpec(notes = "  "))) else it
                    },
                )
            }
            val theme = DocumentThemeResolver.resolveActiveThemeName(doc)
            val client = FakeVisualClient(deckProblems = setOf(VisualCritiqueCheckIds.STYLE_FIT to "a"))
            val eval = evaluator(root, client)
            eval.calibrate(config)
            val calibrationStyle = client.requests.filter { it.questions.keys.single() == VisualCritiqueCheckIds.STYLE_FIT }
            assertEquals(battery.items.count { it.checkId == VisualCritiqueCheckIds.STYLE_FIT }, calibrationStyle.size)
            assertTrue(calibrationStyle.all { "Calibration speaker style guide" in it.state.toString() })
            val asked = client.requests.size

            val withoutGuide = DocumentDeckVisualInsights.evaluate(
                document = doc,
                themeName = theme,
                stills = stillsFor(root, doc, theme),
                config = config,
                evaluator = eval,
                specimens = DeckSpecimenRegistry.Empty,
            )
            assertTrue(withoutGuide.none { it.code == VisualCritiqueCheckIds.STYLE_FIT })
            assertTrue(client.requests.drop(asked).none { it.questions.keys.single() == VisualCritiqueCheckIds.STYLE_FIT })
            assertEquals(
                DocumentDeckVisualInsights.plannedQuestionCount(eval, 2, hasBrief = false) + 2,
                DocumentDeckVisualInsights.plannedQuestionCount(eval, 2, hasBrief = false, hasStyleGuide = true),
            )

            val before = client.requests.size
            val findings = DocumentDeckVisualInsights.evaluate(
                document = doc,
                themeName = theme,
                stills = stillsFor(root, doc, theme),
                config = config,
                evaluator = eval,
                specimens = DeckSpecimenRegistry.Empty,
                deckBrief = "A talk about Compose",
                styleGuide = "## Anti-patterns\n- Never use bullet lists.",
            )
            assertEquals(listOf("a"), findings.filter { it.code == VisualCritiqueCheckIds.STYLE_FIT }.map { it.slideId })
            val styleRequests = client.requests.drop(before).filter { it.questions.keys.single() == VisualCritiqueCheckIds.STYLE_FIT }
            assertEquals(2, styleRequests.size)
            val stateB = styleRequests.map { it.state.toString() }.single { "Deliberate" in it }
            assertTrue("Never use bullet lists" in stateB && "A talk about Compose" in stateB, stateB)
            assertEquals(notes, DocumentDeckVisualInsights.slideNotes(doc.slides[1]))
            assertNull(DocumentDeckVisualInsights.slideNotes(doc.slides[0]))

            // Verdicts are cached per guide: another guide asks again, the same one does not.
            val input = VisualStillInput("hash-a") { "deck:a".toByteArray() }
            val guideOne = VisualCritiqueContext(styleGuide = "Guide one")
            eval.verdict(config, VisualCritiqueCheckIds.STYLE_FIT, listOf(input), guideOne)
            val afterFirst = client.requests.size
            assertTrue(eval.verdict(config, VisualCritiqueCheckIds.STYLE_FIT, listOf(input), guideOne).fromCache)
            eval.verdict(config, VisualCritiqueCheckIds.STYLE_FIT, listOf(input), VisualCritiqueContext(styleGuide = "Guide two"))
            assertEquals(afterFirst + 1, client.requests.size)
            assertFailsWith<IllegalArgumentException> {
                eval.verdict(config, VisualCritiqueCheckIds.STYLE_FIT, listOf(input), VisualCritiqueContext())
            }
        }
    }

    @Test
    fun `deck brief is read from the sibling brief file`() = withTempDir { root ->
        val deckFile = root.resolve("talk.deck.json")
        assertNull(DeckBriefResolver.resolve(deckFile, "talk"))
        Files.writeString(root.resolve("talk.brief.md"), "  \n")
        assertNull(DeckBriefResolver.resolve(deckFile, "talk"))
        Files.writeString(root.resolve("talk.brief.md"), "# Brief\nAudience: Kotlin developers\n")
        assertEquals("# Brief\nAudience: Kotlin developers", DeckBriefResolver.resolve(deckFile, "talk"))
        Files.writeString(root.resolve("talk.brief.md"), ("line\n").repeat(2_000))
        val long = assertNotNull(DeckBriefResolver.resolve(deckFile, "talk"))
        assertTrue(long.length <= DeckBriefResolver.MAX_BRIEF_CHARS)
    }

    @Test
    fun `a brief with an older deck id is only read from the unpacked files of a document`() = withTempDir { root ->
        val deckFile = Files.createDirectories(root.resolve("deck")).resolve("talk.deck.json")
        Files.writeString(deckFile.resolveSibling("talk.brief.md"), "# Brief")
        assertNull(DeckBriefResolver.resolve(deckFile, "talk-2"), "it can be the brief of another deck")

        Files.writeString(root.resolve("working-copy.json"), "{}")
        assertEquals("# Brief", DeckBriefResolver.resolve(deckFile, "talk-2"))
    }
}
