@file:OptIn(ExperimentalPathApi::class)

package dev.sebastiano.ciacola.decks

import dev.sebastiano.ciacola.core.paths.CiacolaAppPaths
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.inspector.insights.AveragedAnswer
import dev.sebastiano.ciacola.inspector.insights.InsightsConfig
import dev.sebastiano.ciacola.inspector.insights.InsightsConfigStore
import dev.sebastiano.ciacola.inspector.insights.InsightsLogger
import dev.sebastiano.ciacola.inspector.insights.InsightsProviderKind
import dev.sebastiano.ciacola.inspector.insights.InsightsVerdictCache
import dev.sebastiano.ciacola.inspector.insights.SlideCalibrationBatteryLoader
import dev.sebastiano.ciacola.inspector.insights.SystemOneAnswer
import dev.sebastiano.ciacola.inspector.insights.SystemOneDecisionClient
import dev.sebastiano.ciacola.inspector.insights.SystemOneInsightsEvaluator
import dev.sebastiano.ciacola.inspector.insights.SystemOneQuestion
import dev.sebastiano.ciacola.inspector.insights.SystemOneRequest
import dev.sebastiano.ciacola.inspector.insights.SystemOneResponse
import dev.sebastiano.ciacola.inspector.insights.Verdict
import dev.sebastiano.ciacola.inspector.lint.StructuralInsightRules
import dev.sebastiano.ciacola.inspector.visual.SlideStillRenderSession
import dev.sebastiano.ciacola.inspector.visual.SlideStillRendererFactory
import dev.sebastiano.ciacola.inspector.visual.critique.VisualCritiqueBatteryLoader
import dev.sebastiano.ciacola.inspector.visual.critique.VisualCritiqueCheckIds
import dev.sebastiano.ciacola.inspector.visual.critique.VisualCritiqueEvaluator
import dev.sebastiano.ciacola.inspector.visual.critique.VisualFixtureStillSource
import dev.sebastiano.ciacola.studio.visualCritiqueStatusText
import dev.sebastiano.ciacola.inspector.insights.VisualCritiqueRunState
import java.io.ByteArrayOutputStream
import java.io.PrintStream
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.util.Base64
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

class DeckVisualCritiqueCliTest {

    /** Copy checks: answers calibration correctly and reports no problems on the deck. */
    private class CleanCopyClient : SystemOneDecisionClient {
        private val battery = SlideCalibrationBatteryLoader.loadBundled()

        override suspend fun ask(config: InsightsConfig, request: SystemOneRequest): SystemOneResponse =
            error("Copy checks use askAveraged")

        override suspend fun askAveraged(
            config: InsightsConfig,
            state: JsonElement,
            questionId: String,
            question: SystemOneQuestion,
            samples: Int,
        ): AveragedAnswer {
            val check = battery.checkById(questionId)!!
            val item = battery.items.firstOrNull { it.checkId == questionId && it.toInput().toStateJson(check.inputKind) == state }
            val problem = item?.expected == Verdict.Fail
            val p = if (problem == check.problemWhenTrue) 0.93 else 0.07
            return AveragedAnswer.Noul(questionId, p, List(samples) { p })
        }

        override fun close() = Unit
    }

    /** Visual checks: calibration answered correctly; deck stills have the problems in [deckProblems]. */
    private class ScriptedVisualClient(private val deckProblems: Set<Pair<String, String>>) : SystemOneDecisionClient {
        private val battery = VisualCritiqueBatteryLoader.loadBundled()

        override suspend fun ask(config: InsightsConfig, request: SystemOneRequest): SystemOneResponse {
            val checkId = request.questions.keys.single()
            val check = battery.checkById(checkId)!!
            val ids = request.images.orEmpty().map {
                String(Base64.getDecoder().decode(it.removePrefix("data:image/png;base64,")))
            }
            // Calibration items share stills (style guide items differ only by their speaker notes).
            val item = battery.items.firstOrNull {
                it.checkId == checkId && it.slideIds == ids &&
                    check.stateJson(it.deckBrief, battery.calibrationStyleGuide, it.speakerNotes) == request.state
            }
            val problem = if (item != null) {
                item.expected == Verdict.Fail
            } else {
                (checkId to (if (ids.size == 3) ids[1] else ids.single())) in deckProblems
            }
            val p = if (problem == check.problemWhenTrue) 0.93 else 0.07
            return SystemOneResponse(answers = mapOf(checkId to SystemOneAnswer.Noul(noul = p)))
        }

        override suspend fun askAveraged(
            config: InsightsConfig,
            state: JsonElement,
            questionId: String,
            question: SystemOneQuestion,
            samples: Int,
        ): AveragedAnswer = error("Visual checks use ask with images")

        override fun close() = Unit
    }

    /** Renders each slide as the bytes of its ID, so no Compose scene is needed. */
    private class IdRenderer(private val broken: String? = null) : SlideStillRendererFactory {
        override fun open(document: DeckDocument, themeName: String, width: Int, height: Int) =
            object : SlideStillRenderSession {
                private val ids = document.slides.filterNot { it.skipped }.map { it.id }
                override fun renderPng(sceneIndex: Int, beatIndex: Int): ByteArray {
                    val id = ids[sceneIndex]
                    check(id != broken) { "$id is broken" }
                    return id.toByteArray()
                }
                override fun close() = Unit
            }
    }

    private val deckJson = """
        {
          "format": 1,
          "id": "visual-cli",
          "title": "Visual CLI",
          "defaultTheme": "dark",
          "themes": { "dark": { "preset": "stageDark" } },
          "slides": [
            { "id": "s1", "title": "One", "beats": [ {} ], "nodes": [ { "id": "t", "frame": { "x": 120, "y": 120, "w": 900 }, "text": { "value": "Measure first", "color": "foreground", "size": 64 } } ] },
            { "id": "s2", "title": "Two", "beats": [ {} ], "nodes": [ { "id": "t", "frame": { "x": 120, "y": 120, "w": 900 }, "text": { "value": "Then optimize", "color": "foreground", "size": 64 } } ] },
            { "id": "s3", "title": "Three", "beats": [ {} ], "nodes": [ { "id": "t", "frame": { "x": 120, "y": 120, "w": 900 }, "text": { "value": "Thank you", "color": "foreground", "size": 64 } } ] }
          ]
        }
    """.trimIndent()

    @Test
    fun `lint --visual-critique reports deduplicated visual insights and needs --insights=all`() {
        val tmp = Files.createTempDirectory("ciacola-cli-visual-")
        val prevHome = System.getProperty(CiacolaAppPaths.HOME_DIR_PROPERTY)
        val prevCopyFactory = DeckInsightsCli.evaluatorFactory
        try {
            val deckFile = tmp.resolve("visual-cli.deck.json")
            Files.writeString(deckFile, deckJson)
            Files.writeString(tmp.resolve("visual-cli.brief.md"), "Talk about Compose Desktop for Kotlin developers.")
            System.setProperty(CiacolaAppPaths.HOME_DIR_PROPERTY, tmp.resolve("home").toString())
            val paths = CiacolaAppPaths.current()
            InsightsConfigStore(paths).save(
                InsightsConfig(
                    provider = InsightsProviderKind.Local,
                    endpoint = "http://127.0.0.1:11434/v1/systemone",
                    model = "clef-test",
                    samples = 1,
                ),
            )
            DeckInsightsCli.evaluatorFactory = { p ->
                SystemOneInsightsEvaluator(client = CleanCopyClient(), verdictCache = InsightsVerdictCache(p), logger = InsightsLogger(p))
            }
            DeckVisualCritiqueCli.evaluatorFactory = { p ->
                VisualCritiqueEvaluator(
                    client = ScriptedVisualClient(
                        setOf(
                            VisualCritiqueCheckIds.FOCAL_POINT to "s2",
                            VisualCritiqueCheckIds.TALK_SPECIFICITY to "s3",
                            VisualCritiqueCheckIds.STYLE_FIT to "s1",
                        ),
                    ),
                    fixtureStills = VisualFixtureStillSource { b, _ -> b.referencedSlideIds.associateWith { it.toByteArray() } },
                    verdictCache = InsightsVerdictCache(p),
                    logger = InsightsLogger(p),
                )
            }

            val (needsAllExit, needsAllOut) = captureStdout {
                DeckAgentCli.runCli(arrayOf("--lint", "--deck=$deckFile", "--insights=structure", "--visual-critique", "--json"))
            }
            assertNotEquals(0, needsAllExit)
            assertTrue("VISUAL_CRITIQUE_REQUIRES_ALL" in needsAllOut, needsAllOut)

            // One slide that cannot be drawn is named, and the others are still critiqued.
            DeckVisualCritiqueCli.rendererFactoryOverride = IdRenderer(broken = "s3")
            val warnings = captureStderr {
                val (brokenExit, brokenOut) = captureStdout {
                    DeckAgentCli.runCli(arrayOf("--lint", "--deck=$deckFile", "--insights=all", "--visual-critique", "--json"))
                }
                assertEquals(0, brokenExit, brokenOut)
                assertTrue(VisualCritiqueCheckIds.FOCAL_POINT in brokenOut, brokenOut)
            }
            assertTrue("slide 3 (s3)" in warnings && "s3 is broken" in warnings, warnings)
            DeckVisualCritiqueCli.rendererFactoryOverride = IdRenderer()

            val (exit, out) = captureStdout {
                DeckAgentCli.runCli(arrayOf("--lint", "--deck=$deckFile", "--insights=all", "--visual-critique", "--json"))
            }
            assertEquals(0, exit, out)
            val visual = Json.parseToJsonElement(out).jsonObject["issues"]!!.jsonArray
                .map { it.jsonObject }
                .filter { it["source"]?.jsonPrimitive?.content == "VisualInsight" }
                .map { it["slideId"]!!.jsonPrimitive.content to it["code"]!!.jsonPrimitive.content }
                .toSet()
            assertEquals(
                setOf(
                    "s2" to VisualCritiqueCheckIds.FOCAL_POINT,
                    "s3" to VisualCritiqueCheckIds.TALK_SPECIFICITY,
                    "s1" to VisualCritiqueCheckIds.STYLE_FIT,
                ),
                visual,
                out,
            )
            assertEquals("seb", Json.parseToJsonElement(out).jsonObject["styleGuide"]!!.jsonPrimitive.content, "Default guide")

            val guide = tmp.resolve("my-style.md")
            Files.writeString(guide, "# My style\n\n## Anti-patterns\n- Never end on a thank-you slide.\n")
            val (guideExit, guideOut) = captureStdout {
                DeckAgentCli.runCli(arrayOf("--lint", "--deck=$deckFile", "--insights=all", "--visual-critique", "--style-guide=$guide"))
            }
            assertEquals(0, guideExit, guideOut)
            assertTrue("Style guide: My style (" in guideOut, guideOut)

            val (missingExit, missingOut) = captureStdout {
                DeckAgentCli.runCli(
                    arrayOf("--lint", "--deck=$deckFile", "--insights=all", "--visual-critique", "--style-guide=nope", "--json"),
                )
            }
            assertNotEquals(0, missingExit)
            assertTrue("STYLE_GUIDE_ERROR" in missingOut, missingOut)
        } finally {
            DeckInsightsCli.evaluatorFactory = prevCopyFactory
            DeckVisualCritiqueCli.resetForTests()
            if (prevHome == null) System.clearProperty(CiacolaAppPaths.HOME_DIR_PROPERTY) else System.setProperty(CiacolaAppPaths.HOME_DIR_PROPERTY, prevHome)
            tmp.deleteRecursively()
        }
    }

    @Test
    fun `a visual insight that repeats a hidden insight is left out`() {
        val tmp = Files.createTempDirectory("ciacola-cli-visual-hidden-")
        val prevHome = System.getProperty(CiacolaAppPaths.HOME_DIR_PROPERTY)
        val prevCopyFactory = DeckInsightsCli.evaluatorFactory
        try {
            val deckFile = tmp.resolve("visual-cli.deck.json")
            val manyWords = List(80) { "word" }.joinToString(" ")
            val fullSlide = """"w": 1600 }, "text": { "value": "$manyWords", "color": "foreground", "size": 40 }"""
            Files.writeString(
                deckFile,
                deckJson.replace(""""w": 900 }, "text": { "value": "Then optimize", "color": "foreground", "size": 64 }""", fullSlide),
            )
            assertTrue(manyWords in Files.readString(deckFile))
            System.setProperty(CiacolaAppPaths.HOME_DIR_PROPERTY, tmp.resolve("home").toString())
            InsightsConfigStore(CiacolaAppPaths.current()).save(
                InsightsConfig(
                    provider = InsightsProviderKind.Local,
                    endpoint = "http://127.0.0.1:11434/v1/systemone",
                    model = "clef-test",
                    samples = 1,
                ),
            )
            DeckInsightsCli.evaluatorFactory = { p ->
                SystemOneInsightsEvaluator(client = CleanCopyClient(), verdictCache = InsightsVerdictCache(p), logger = InsightsLogger(p))
            }
            DeckVisualCritiqueCli.evaluatorFactory = { p ->
                VisualCritiqueEvaluator(
                    client = ScriptedVisualClient(setOf(VisualCritiqueCheckIds.FOCAL_POINT to "s1", VisualCritiqueCheckIds.FOCAL_POINT to "s2")),
                    fixtureStills = VisualFixtureStillSource { b, _ -> b.referencedSlideIds.associateWith { it.toByteArray() } },
                    verdictCache = InsightsVerdictCache(p),
                    logger = InsightsLogger(p),
                )
            }
            DeckVisualCritiqueCli.rendererFactoryOverride = IdRenderer()

            fun findings(vararg more: String): Set<Pair<String, String>> {
                val (exit, out) = captureStdout {
                    DeckAgentCli.runCli(arrayOf("--lint", "--deck=$deckFile", "--insights=all", "--visual-critique", "--json", *more))
                }
                assertEquals(0, exit, out)
                return Json.parseToJsonElement(out).jsonObject["issues"]!!.jsonArray.map { it.jsonObject }
                    .map { it["slideId"]!!.jsonPrimitive.content to it["code"]!!.jsonPrimitive.content }
                    .filter { (_, code) -> code == StructuralInsightRules.STAGE_DENSITY || code == VisualCritiqueCheckIds.FOCAL_POINT }
                    .toSet()
            }

            val focalPoint = "s1" to VisualCritiqueCheckIds.FOCAL_POINT
            assertEquals(setOf(focalPoint, "s2" to StructuralInsightRules.STAGE_DENSITY), findings())

            val (hideExit, hideOut) = captureStdout {
                DeckAgentCli.runCli(
                    arrayOf("--insights-ignore-add", "--deck=$deckFile", "--rule=${StructuralInsightRules.STAGE_DENSITY}", "--slide=s2"),
                )
            }
            assertEquals(0, hideExit, hideOut)
            assertEquals(setOf(focalPoint), findings())
            assertEquals(emptySet(), findings("--slides=2"), "a check of that slide alone")
        } finally {
            DeckInsightsCli.evaluatorFactory = prevCopyFactory
            DeckVisualCritiqueCli.resetForTests()
            if (prevHome == null) System.clearProperty(CiacolaAppPaths.HOME_DIR_PROPERTY) else System.setProperty(CiacolaAppPaths.HOME_DIR_PROPERTY, prevHome)
            tmp.deleteRecursively()
        }
    }

    @Test
    fun `style guides lists, imports and selects the guide the critique uses`() {
        val tmp = Files.createTempDirectory("ciacola-cli-style-")
        val prevHome = System.getProperty(CiacolaAppPaths.HOME_DIR_PROPERTY)
        try {
            System.setProperty(CiacolaAppPaths.HOME_DIR_PROPERTY, tmp.resolve("home").toString())
            val (listExit, listOut) = captureStdout { DeckAgentCli.runCli(arrayOf("--style-guides", "--json")) }
            assertEquals(0, listExit, listOut)
            val listed = Json.parseToJsonElement(listOut).jsonObject
            assertEquals("seb", listed["selected"]!!.jsonPrimitive.content)
            assertEquals(listOf("seb"), listed["guides"]!!.jsonArray.map { it.jsonObject["id"]!!.jsonPrimitive.content })

            val guide = tmp.resolve("Conference Talks.md")
            Files.writeString(guide, "# Conference talks style\n")
            val (importExit, importOut) = captureStdout { DeckAgentCli.runCli(arrayOf("--style-guides", "--import=$guide")) }
            assertEquals(0, importExit, importOut)
            assertTrue("Imported 'Conference talks style' as conference-talks" in importOut, importOut)
            assertTrue("* conference-talks" in importOut, importOut)

            val (selectExit, selectOut) = captureStdout {
                DeckAgentCli.runCli(arrayOf("--style-guides", "--select=seb", "--json"))
            }
            assertEquals(0, selectExit, selectOut)
            assertEquals("seb", Json.parseToJsonElement(selectOut).jsonObject["selected"]!!.jsonPrimitive.content)

            val (badExit, badOut) = captureStdout { DeckAgentCli.runCli(arrayOf("--style-guides", "--select=nope", "--json")) }
            assertNotEquals(0, badExit)
            assertEquals(false, Json.parseToJsonElement(badOut).jsonObject["ok"]!!.jsonPrimitive.content.toBoolean())
            assertNotEquals(0, DeckAgentCli.runCli(arrayOf("--lint", "--deck=x", "--select=seb")), "--select needs --style-guides")
        } finally {
            DeckStyleGuidesCli.resetForTests()
            if (prevHome == null) System.clearProperty(CiacolaAppPaths.HOME_DIR_PROPERTY) else System.setProperty(CiacolaAppPaths.HOME_DIR_PROPERTY, prevHome)
            tmp.deleteRecursively()
        }
    }

    @Test
    fun `hector status line reads in plain English`() {
        assertNull(visualCritiqueStatusText(VisualCritiqueRunState.Idle))
        assertEquals("Rendering slides… 2/5", visualCritiqueStatusText(VisualCritiqueRunState.Capturing(2, 5)))
        assertEquals("Checking the model…", visualCritiqueStatusText(VisualCritiqueRunState.Calibrating))
        assertEquals("Critiquing slides… 3/10", visualCritiqueStatusText(VisualCritiqueRunState.Critiquing(3, 10)))
        assertEquals("1 visual finding", visualCritiqueStatusText(VisualCritiqueRunState.Completed(1, usedDeckBrief = true)))
        assertEquals(
            "No visual findings · no deck brief",
            visualCritiqueStatusText(VisualCritiqueRunState.Completed(0, usedDeckBrief = false)),
        )
        assertEquals(
            "1 visual finding · could not draw slide 3",
            visualCritiqueStatusText(VisualCritiqueRunState.Completed(1, usedDeckBrief = true, undrawnSlides = listOf(3))),
        )
        assertEquals(
            "1 visual finding · could not draw slides 3, 5",
            visualCritiqueStatusText(VisualCritiqueRunState.Completed(1, usedDeckBrief = true, undrawnSlides = listOf(3, 5))),
        )
        assertEquals("Paused while presenting", visualCritiqueStatusText(VisualCritiqueRunState.Cancelled(byPresentMode = true)))
    }

    private fun captureStderr(block: () -> Unit): String {
        val original = System.err
        val buf = ByteArrayOutputStream()
        System.setErr(PrintStream(buf, true, StandardCharsets.UTF_8))
        try {
            block()
        } finally {
            System.setErr(original)
        }
        return buf.toString(StandardCharsets.UTF_8)
    }

    private fun captureStdout(block: () -> Int): Pair<Int, String> {
        val original = System.out
        val buf = ByteArrayOutputStream()
        val tee = PrintStream(buf, true, StandardCharsets.UTF_8)
        System.setOut(tee)
        return try {
            block() to buf.toString(StandardCharsets.UTF_8)
        } finally {
            System.setOut(original)
        }
    }
}
