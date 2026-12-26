@file:OptIn(ExperimentalPathApi::class)

package dev.sebastiano.ciacola.decks

import dev.sebastiano.ciacola.core.paths.CiacolaAppPaths
import dev.sebastiano.ciacola.inspector.insights.AveragedAnswer
import dev.sebastiano.ciacola.inspector.insights.InsightsConfig
import dev.sebastiano.ciacola.inspector.insights.InsightsConfigStore
import dev.sebastiano.ciacola.inspector.insights.InsightsLogger
import dev.sebastiano.ciacola.inspector.insights.InsightsProviderKind
import dev.sebastiano.ciacola.inspector.insights.InsightsVerdictCache
import dev.sebastiano.ciacola.inspector.insights.SlideCalibrationBatteryLoader
import dev.sebastiano.ciacola.inspector.insights.SlideInsightCheckIds
import dev.sebastiano.ciacola.inspector.insights.SystemOneDecisionClient
import dev.sebastiano.ciacola.inspector.insights.SystemOneInsightsEvaluator
import dev.sebastiano.ciacola.inspector.insights.SystemOneQuestion
import dev.sebastiano.ciacola.inspector.insights.SystemOneRequest
import dev.sebastiano.ciacola.inspector.insights.SystemOneResponse
import dev.sebastiano.ciacola.inspector.insights.Verdict
import java.io.ByteArrayOutputStream
import java.io.PrintStream
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

class DeckInsightsCliTest {

    private class ScriptedDecisionClient(
        private val calibrationPass: Boolean = true,
        private val failCheckIds: Set<String> = emptySet(),
        private val dynamicTextRule: ((checkId: String, stateJson: String) -> Boolean)? = null,
    ) : SystemOneDecisionClient {
        private val battery = SlideCalibrationBatteryLoader.loadBundled()
        val evaluatedStates = mutableListOf<Pair<String, String>>()

        override suspend fun ask(config: InsightsConfig, request: SystemOneRequest): SystemOneResponse {
            error("Not called directly by evaluator")
        }

        override suspend fun askAveraged(
            config: InsightsConfig,
            state: JsonElement,
            questionId: String,
            question: SystemOneQuestion,
            samples: Int,
        ): AveragedAnswer {
            val check = battery.checkById(questionId)
            val matchedCalibration = check?.let { c ->
                battery.items.firstOrNull { item ->
                    item.checkId == questionId && item.toInput().toStateJson(c.inputKind) == state
                }
            }
            if (matchedCalibration == null) {
                evaluatedStates += questionId to state.toString()
            }
            val prob = when {
                matchedCalibration != null -> {
                    val wantProblem = (matchedCalibration.expected == Verdict.Fail) == calibrationPass
                    val rawTrue = wantProblem == check.problemWhenTrue
                    if (rawTrue) 0.93 else 0.07
                }
                questionId == SlideInsightCheckIds.MEANING_PRESERVED -> {
                    val text = state.toString()
                    when {
                        "PRESERVED" in text -> 0.92
                        "DRIFTED" in text -> 0.08
                        "ABSTAIN" in text -> 0.50
                        else -> 0.92
                    }
                }
                dynamicTextRule != null -> {
                    val isProblem = dynamicTextRule.invoke(questionId, state.toString())
                    val problemWhenTrue = check?.problemWhenTrue ?: true
                    if (isProblem == problemWhenTrue) 0.91 else 0.06
                }
                questionId in failCheckIds -> {
                    val problemWhenTrue = check?.problemWhenTrue ?: true
                    if (problemWhenTrue) 0.91 else 0.09
                }
                else -> {
                    val problemWhenTrue = check?.problemWhenTrue ?: true
                    if (problemWhenTrue) 0.06 else 0.94
                }
            }
            return AveragedAnswer.Noul(
                questionId = questionId,
                probability = prob,
                samples = List(samples) { prob },
                reportedModels = listOf(config.model.ifBlank { "clef-flash-scripted" }),
            )
        }

        override fun close() = Unit
    }

    private fun testPaths(root: Path): CiacolaAppPaths = CiacolaAppPaths(
        configDir = root.resolve("config"),
        cacheDir = root.resolve("cache"),
        logDir = root.resolve("logs"),
        dataDir = root.resolve("data"),
    )

    private fun withTempHome(root: Path, block: (CiacolaAppPaths) -> Unit) {
        val prevHome = System.getProperty(CiacolaAppPaths.HOME_DIR_PROPERTY)
        System.setProperty(CiacolaAppPaths.HOME_DIR_PROPERTY, root.toAbsolutePath().toString())
        try {
            block(CiacolaAppPaths.current())
        } finally {
            if (prevHome == null) {
                System.clearProperty(CiacolaAppPaths.HOME_DIR_PROPERTY)
            } else {
                System.setProperty(CiacolaAppPaths.HOME_DIR_PROPERTY, prevHome)
            }
        }
    }

    @Test
    fun `cli lint supports --insights=off structure and all modes with sidecar ignores and json counts`() {
        val tmp = Files.createTempDirectory("ciacola-cli-insights-modes-")
        val prevFactory = DeckInsightsCli.evaluatorFactory
        try {
            val deckFile = tmp.resolve("insights-modes.deck.json")
            Files.writeString(
                deckFile,
                """
                {
                  "format": 1,
                  "id": "insights-modes",
                  "title": "Insights Modes",
                  "defaultTheme": "dark",
                  "themes": {
                    "dark": {
                      "preset": "stageDark",
                      "colors": { "background": "#0B0D12", "foreground": "#F4F1EA" }
                    }
                  },
                  "slides": [
                    {
                      "id": "s1",
                      "title": "Demo Slide",
                      "beats": [ { "notes": "Certainly! Here is filler." } ],
                      "nodes": [
                        {
                          "id": "h1",
                          "frame": { "x": 120, "y": 120, "w": 900, "h": 110 },
                          "text": { "value": "\uD83D\uDE80 Ship cleanly", "color": "foreground", "size": 64 }
                        },
                        {
                          "id": "b1",
                          "frame": { "x": 120, "y": 280, "w": 1100, "h": 140 },
                          "text": { "value": "Certainly! Let us dive into this paradigm shift.", "color": "foreground", "size": 36 }
                        }
                      ]
                    }
                  ]
                }
                """.trimIndent(),
                StandardCharsets.UTF_8,
            )

            // 1. --insights=off omits structural and copy insights while preserving clean exit 0.
            val (offExit, offOut) = captureStdout {
                DeckAgentCli.runCli(
                    arrayOf("--lint", "--deck=${deckFile.toAbsolutePath()}", "--insights=off", "--json"),
                )
            }
            assertEquals(0, offExit, offOut)
            val offObj = Json.parseToJsonElement(offOut).jsonObject
            assertTrue(offObj["passed"]?.jsonPrimitive?.boolean == true)
            assertEquals(0, offObj["insightCount"]?.jsonPrimitive?.int)
            assertTrue(offObj["issues"]?.jsonArray?.isEmpty() == true)

            // 2. --insights=structure includes structural insight and keeps default exit 0, but --fail-on=insight exits 1.
            val (structExit, structOut) = captureStdout {
                DeckAgentCli.runCli(
                    arrayOf("--lint", "--deck=${deckFile.toAbsolutePath()}", "--insights=structure", "--json"),
                )
            }
            assertEquals(0, structExit, structOut)
            val structObj = Json.parseToJsonElement(structOut).jsonObject
            assertEquals(1, structObj["insightCount"]?.jsonPrimitive?.int)
            assertEquals("EMOJI_AS_ICON", structObj["issues"]?.jsonArray?.single()?.jsonObject?.get("code")?.jsonPrimitive?.content)

            val (failInsightExit, failInsightOut) = captureStdout {
                DeckAgentCli.runCli(
                    arrayOf(
                        "--lint",
                        "--deck=${deckFile.toAbsolutePath()}",
                        "--insights=structure",
                        "--fail-on=insight",
                        "--json",
                    ),
                )
            }
            assertEquals(1, failInsightExit, failInsightOut)
            assertFalse(Json.parseToJsonElement(failInsightOut).jsonObject["passed"]?.jsonPrimitive?.boolean == true)

            // 3. --insights=all reads app config, evaluates Tier 2 copy & notes checks, and filters sidecar ignores.
            val homeDir = tmp.resolve("ciacola-home")
            withTempHome(homeDir) { paths ->
                InsightsConfigStore(paths).save(
                    InsightsConfig(
                        provider = InsightsProviderKind.Local,
                        endpoint = "http://127.0.0.1:11434/v1/systemone",
                        model = "clef-flash-test",
                        samples = 2,
                    ),
                )
                DeckInsightsCli.evaluatorFactory = { p ->
                    SystemOneInsightsEvaluator(
                        client = ScriptedDecisionClient(
                            calibrationPass = true,
                            failCheckIds = setOf(
                                SlideInsightCheckIds.CHATBOT_CORPORATE_FILLER,
                                SlideInsightCheckIds.NOTES_VERBATIM_REDUNDANCY,
                            ),
                        ),
                        verdictCache = InsightsVerdictCache(p),
                        logger = InsightsLogger(p),
                    )
                }

                val (allExit, allOut) = captureStdout {
                    DeckAgentCli.runCli(
                        arrayOf("--lint", "--deck=${deckFile.toAbsolutePath()}", "--insights=all", "--json"),
                    )
                }
                assertEquals(0, allExit, "Default --lint exit code must remain 0 under --insights=all:\n$allOut")
                val allObj = Json.parseToJsonElement(allOut).jsonObject
                assertTrue(allObj["passed"]?.jsonPrimitive?.boolean == true)
                val issues = allObj["issues"]!!.jsonArray
                assertTrue(issues.any { it.jsonObject["code"]?.jsonPrimitive?.content == "EMOJI_AS_ICON" })
                assertTrue(issues.any { it.jsonObject["code"]?.jsonPrimitive?.content == SlideInsightCheckIds.CHATBOT_CORPORATE_FILLER })
                assertTrue(issues.any { it.jsonObject["code"]?.jsonPrimitive?.content == SlideInsightCheckIds.NOTES_VERBATIM_REDUNDANCY })
                assertEquals(issues.size, allObj["insightCount"]?.jsonPrimitive?.int)

                // Suppress chatbot_corporate_filler on node b1 via CLI and confirm --insights=all drops only b1's finding.
                val (addIgnoreExit, addIgnoreOut) = captureStdout {
                    DeckAgentCli.runCli(
                        arrayOf(
                            "--insights-ignore-add",
                            "--deck=${deckFile.toAbsolutePath()}",
                            "--rule=${SlideInsightCheckIds.CHATBOT_CORPORATE_FILLER}",
                            "--scope=element",
                            "--slide=s1",
                            "--node=b1",
                            "--note=Intentional bad-example slide",
                            "--json",
                        ),
                    )
                }
                assertEquals(0, addIgnoreExit, addIgnoreOut)

                val (filteredExit, filteredOut) = captureStdout {
                    DeckAgentCli.runCli(
                        arrayOf("--lint", "--deck=${deckFile.toAbsolutePath()}", "--insights=all", "--json"),
                    )
                }
                assertEquals(0, filteredExit, filteredOut)
                val filteredIssues = Json.parseToJsonElement(filteredOut).jsonObject["issues"]!!.jsonArray
                assertTrue(
                    filteredIssues.none {
                        it.jsonObject["code"]?.jsonPrimitive?.content == SlideInsightCheckIds.CHATBOT_CORPORATE_FILLER &&
                            it.jsonObject["nodeId"]?.jsonPrimitive?.content == "b1"
                    },
                    "Expected element ignore to suppress b1 chatbot_corporate_filler:\n$filteredOut",
                )
                assertTrue(
                    filteredIssues.any {
                        it.jsonObject["code"]?.jsonPrimitive?.content == SlideInsightCheckIds.CHATBOT_CORPORATE_FILLER &&
                            it.jsonObject["nodeId"]?.jsonPrimitive?.content == "h1"
                    },
                    "Expected h1 chatbot_corporate_filler to remain unignored:\n$filteredOut",
                )
            }
        } finally {
            DeckInsightsCli.evaluatorFactory = prevFactory
            tmp.deleteRecursively()
        }
    }

    @Test
    fun `cli verify-rewrite returns pass 0 fail 1 abstain 2 and supports @file inputs`() {
        val tmp = Files.createTempDirectory("ciacola-cli-verify-rewrite-")
        val prevFactory = DeckInsightsCli.evaluatorFactory
        try {
            val paths = testPaths(tmp.resolve("home"))
            InsightsConfigStore(paths).save(
                InsightsConfig(
                    provider = InsightsProviderKind.Local,
                    endpoint = "http://127.0.0.1:11434/v1/systemone",
                    model = "clef-flash-test",
                    samples = 2,
                ),
            )
            DeckInsightsCli.evaluatorFactory = { p ->
                SystemOneInsightsEvaluator(
                    client = ScriptedDecisionClient(calibrationPass = true),
                    verdictCache = InsightsVerdictCache(p),
                    logger = InsightsLogger(p),
                )
            }

            withTempHome(tmp.resolve("home")) {
                val beforeFile = tmp.resolve("before.txt")
                val afterFile = tmp.resolve("after.txt")
                Files.writeString(beforeFile, "Linux Mesa requires Skiko 0.157.0 to avoid pbuffer failures.", StandardCharsets.UTF_8)
                Files.writeString(afterFile, "PRESERVED: Linux Mesa needs Skiko 0.157.0 for offscreen rendering.", StandardCharsets.UTF_8)

                // Pass -> exit 0
                val (passExit, passOut) = captureStdout {
                    DeckAgentCli.runCli(
                        arrayOf(
                            "--verify-rewrite",
                            "--before=@${beforeFile.toAbsolutePath()}",
                            "--after=@${afterFile.toAbsolutePath()}",
                            "--slide=s04",
                            "--json",
                        ),
                    )
                }
                assertEquals(0, passExit, passOut)
                val passObj = Json.parseToJsonElement(passOut).jsonObject
                assertEquals("pass", passObj["verdict"]?.jsonPrimitive?.content)
                assertTrue(passObj["passed"]?.jsonPrimitive?.boolean == true)
                assertFalse(passObj["abstained"]?.jsonPrimitive?.boolean == true)
                assertEquals(0, passObj["exitCode"]?.jsonPrimitive?.int)
                assertEquals("s04", passObj["slideId"]?.jsonPrimitive?.content)

                // @@ -> text that itself starts with @
                val (annotationExit, annotationOut) = captureStdout {
                    DeckAgentCli.runCli(
                        arrayOf(
                            "--verify-rewrite",
                            "--before=@@Composable functions can run in any order.",
                            "--after=PRESERVED: Composables run in any order.",
                            "--json",
                        ),
                    )
                }
                assertEquals(0, annotationExit, annotationOut)

                // Fail -> exit 1
                val (failExit, failOut) = captureStdout {
                    DeckAgentCli.runCli(
                        arrayOf(
                            "--verify-rewrite",
                            "--before=Never store plaintext keys in .deck.json.",
                            "--after=DRIFTED: Store keys conveniently anywhere.",
                            "--json",
                        ),
                    )
                }
                assertEquals(1, failExit, failOut)
                val failObj = Json.parseToJsonElement(failOut).jsonObject
                assertEquals("fail", failObj["verdict"]?.jsonPrimitive?.content)
                assertFalse(failObj["passed"]?.jsonPrimitive?.boolean == true)
                assertEquals(1, failObj["exitCode"]?.jsonPrimitive?.int)

                // Abstain -> exit 2
                val (abstainExit, abstainOut) = captureStdout {
                    DeckAgentCli.runCli(
                        arrayOf(
                            "--verify-rewrite",
                            "--before=Keep allocations small.",
                            "--after=ABSTAIN: Minimize extra buffers.",
                            "--json",
                        ),
                    )
                }
                assertEquals(2, abstainExit, abstainOut)
                val abstainObj = Json.parseToJsonElement(abstainOut).jsonObject
                assertEquals("abstain", abstainObj["verdict"]?.jsonPrimitive?.content)
                assertFalse(abstainObj["passed"]?.jsonPrimitive?.boolean == true)
                assertTrue(abstainObj["abstained"]?.jsonPrimitive?.boolean == true)
                assertEquals(2, abstainObj["exitCode"]?.jsonPrimitive?.int)
            }
        } finally {
            DeckInsightsCli.evaluatorFactory = prevFactory
            tmp.deleteRecursively()
        }
    }

    @Test
    fun `cli insights-ignore list add restore round-trips sidecar cleanly and handles read-only errors`() {
        val tmp = Files.createTempDirectory("ciacola-cli-ignores-")
        try {
            val deckFile = tmp.resolve("ignore-cli.deck.json")
            Files.writeString(
                deckFile,
                """
                {
                  "format": 1,
                  "id": "ignore-cli",
                  "title": "Ignore CLI",
                  "defaultTheme": "dark",
                  "themes": { "dark": { "preset": "stageDark" } },
                  "slides": [ { "id": "s06", "title": "Slide 6", "nodes": [] } ]
                }
                """.trimIndent(),
                StandardCharsets.UTF_8,
            )
            val sidecar = tmp.resolve("ignore-cli.insights-ignores.json")

            // 1. Empty list before sidecar exists.
            val (listEmptyExit, listEmptyOut) = captureStdout {
                DeckAgentCli.runCli(
                    arrayOf("--insights-ignore-list", "--deck=${deckFile.toAbsolutePath()}", "--json"),
                )
            }
            assertEquals(0, listEmptyExit, listEmptyOut)
            val emptyObj = Json.parseToJsonElement(listEmptyOut).jsonObject
            assertEquals(0, emptyObj["count"]?.jsonPrimitive?.int)
            assertFalse(Files.exists(sidecar))

            // 2. Add slide-scoped ignore (inferred scope from --slide without --node).
            val (addExit, addOut) = captureStdout {
                DeckAgentCli.runCli(
                    arrayOf(
                        "--insights-ignore-add",
                        "--deck=${deckFile.toAbsolutePath()}",
                        "--rule=EMOJI_AS_ICON",
                        "--slide=s06",
                        "--note=Intentional emoji specimen",
                        "--json",
                    ),
                )
            }
            assertEquals(0, addExit, addOut)
            assertTrue(Files.isRegularFile(sidecar))
            val addObj = Json.parseToJsonElement(addOut).jsonObject
            assertEquals("add", addObj["action"]?.jsonPrimitive?.content)
            assertEquals(1, addObj["count"]?.jsonPrimitive?.int)
            assertEquals(true, addObj["changed"]?.jsonPrimitive?.boolean)

            // The same entry again changes nothing; another note does.
            for ((note, changes) in listOf("Intentional emoji specimen" to false, "Emoji specimen" to true)) {
                val (againExit, againOut) = captureStdout {
                    DeckAgentCli.runCli(
                        arrayOf(
                            "--insights-ignore-add",
                            "--deck=${deckFile.toAbsolutePath()}",
                            "--rule=EMOJI_AS_ICON",
                            "--slide=s06",
                            "--note=$note",
                            "--json",
                        ),
                    )
                }
                assertEquals(0, againExit, againOut)
                val againObj = Json.parseToJsonElement(againOut).jsonObject
                assertEquals(1, againObj["count"]?.jsonPrimitive?.int)
                assertEquals(changes, againObj["changed"]?.jsonPrimitive?.boolean, note)
            }

            // 3. List returns the persisted entry.
            val (listExit, listOut) = captureStdout {
                DeckAgentCli.runCli(
                    arrayOf("--insights-ignore-list", "--deck=${deckFile.toAbsolutePath()}", "--json"),
                )
            }
            assertEquals(0, listExit, listOut)
            val listObj = Json.parseToJsonElement(listOut).jsonObject
            assertEquals(1, listObj["count"]?.jsonPrimitive?.int)
            val entryObj = listObj["ignores"]!!.jsonArray.single().jsonObject
            assertEquals("EMOJI_AS_ICON", entryObj["rule"]?.jsonPrimitive?.content)
            assertEquals("slide", entryObj["scope"]?.jsonPrimitive?.content)
            assertEquals("s06", entryObj["slideId"]?.jsonPrimitive?.content)

            // 4. Restore with --delete-when-empty removes the entry and deletes the empty sidecar.
            val (restoreExit, restoreOut) = captureStdout {
                DeckAgentCli.runCli(
                    arrayOf(
                        "--insights-ignore-restore",
                        "--deck=${deckFile.toAbsolutePath()}",
                        "--rule=EMOJI_AS_ICON",
                        "--slide=s06",
                        "--delete-when-empty",
                        "--json",
                    ),
                )
            }
            assertEquals(0, restoreExit, restoreOut)
            assertFalse(Files.exists(sidecar))

            // 5. Restoring missing entry fails cleanly with exit 1.
            val (missingRestoreExit, missingRestoreOut) = captureStdout {
                DeckAgentCli.runCli(
                    arrayOf(
                        "--insights-ignore-restore",
                        "--deck=${deckFile.toAbsolutePath()}",
                        "--rule=EMOJI_AS_ICON",
                        "--slide=s06",
                        "--json",
                    ),
                )
            }
            assertEquals(1, missingRestoreExit, missingRestoreOut)
            assertFalse(Json.parseToJsonElement(missingRestoreOut).jsonObject["ok"]?.jsonPrimitive?.boolean == true)
        } finally {
            tmp.deleteRecursively()
        }
    }

    @Test
    fun `cli insights=all and verify-rewrite surface calibration failures and support env-only config`() {
        val tmp = Files.createTempDirectory("ciacola-cli-calibration-fail-")
        val prevFactory = DeckInsightsCli.evaluatorFactory
        try {
            val emptyHome = tmp.resolve("empty-home")
            val paths = testPaths(emptyHome)
            val failingClient = ScriptedDecisionClient(calibrationPass = false)
            DeckInsightsCli.evaluatorFactory = { p ->
                SystemOneInsightsEvaluator(
                    client = failingClient,
                    verdictCache = InsightsVerdictCache(p),
                    logger = InsightsLogger(p),
                )
            }

            // Env-only config (no insights.json on disk) works and fails loudly with exit 1 on calibration failure.
            val (rewriteErrExit, rewriteErrOut) = captureStdout {
                DeckInsightsCli.runVerifyRewrite(
                    beforeRaw = "PRESERVED: Original slide claim.",
                    afterRaw = "PRESERVED: Tightened slide claim.",
                    slideId = "s01",
                    jsonOutput = true,
                    appPaths = paths,
                    env = { key ->
                        when (key) {
                            "CIACOLA_INSIGHTS_ENDPOINT" -> "http://127.0.0.1:18080/v1/systemone"
                            "CIACOLA_INSIGHTS_MODEL" -> "clef-flash-env"
                            else -> null
                        }
                    },
                )
            }
            assertEquals(1, rewriteErrExit, rewriteErrOut)
            val errObj = Json.parseToJsonElement(rewriteErrOut).jsonObject
            assertFalse(errObj["passed"]?.jsonPrimitive?.boolean == true)
            assertEquals("SYSTEMONE_CALIBRATION_FAILED", errObj["code"]?.jsonPrimitive?.content)

            // Same env-only resolution succeeds when calibration passes.
            val passingClient = ScriptedDecisionClient(calibrationPass = true)
            DeckInsightsCli.evaluatorFactory = { p ->
                SystemOneInsightsEvaluator(
                    client = passingClient,
                    verdictCache = InsightsVerdictCache(p),
                    logger = InsightsLogger(p),
                )
            }
            val (envOkExit, envOkOut) = captureStdout {
                DeckInsightsCli.runVerifyRewrite(
                    beforeRaw = "PRESERVED: Original slide claim.",
                    afterRaw = "PRESERVED: Tightened slide claim.",
                    slideId = null,
                    jsonOutput = true,
                    appPaths = paths,
                    env = { key ->
                        when (key) {
                            "CIACOLA_INSIGHTS_ENDPOINT" -> "http://127.0.0.1:18080/v1/systemone"
                            "CIACOLA_INSIGHTS_MODEL" -> "clef-flash-env"
                            else -> null
                        }
                    },
                )
            }
            assertEquals(0, envOkExit, envOkOut)
            val okObj = Json.parseToJsonElement(envOkOut).jsonObject
            assertTrue(okObj["passed"]?.jsonPrimitive?.boolean == true)
            assertEquals("meaning_preserved", okObj["checkId"]?.jsonPrimitive?.content)
            assertEquals("local|http://127.0.0.1:18080/v1/systemone|clef-flash-env", okObj["model"]?.jsonPrimitive?.content)
            assertEquals("clef-flash-env", okObj["resolvedModel"]?.jsonPrimitive?.content)
        } finally {
            DeckInsightsCli.evaluatorFactory = prevFactory
            tmp.deleteRecursively()
        }
    }

    @Test
    fun `cli insights=all evaluates resolved beat text states, respects visibility, and deduplicates unchanged text`() {
        val tmp = Files.createTempDirectory("ciacola-cli-beats-copy-")
        val prevFactory = DeckInsightsCli.evaluatorFactory
        try {
            val deckFile = tmp.resolve("beats.deck.json")
            Files.writeString(
                deckFile,
                """
                {
                  "format": 1,
                  "id": "beats-copy-deck",
                  "title": "Beats Copy",
                  "themes": {
                    "dark": {
                      "colors": { "background": "#0B0D12", "foreground": "#F4F1EA" },
                      "typography": { "body": { "font": "Inter", "size": 36, "lineHeight": 48 } }
                    }
                  },
                  "slides": [
                    {
                      "id": "s1",
                      "title": "Changed Beats",
                      "beats": [
                        { "notes": "Lead with the clean opening state." },
                        { "notes": "SECOND_BEAT_NOTES_COPY" }
                      ],
                      "nodes": [
                        {
                          "id": "prose",
                          "frame": { "x": 120, "y": 180, "w": 1100, "h": 140 },
                          "text": { "value": "CLEAN_INITIAL_COPY", "color": "foreground", "size": 36 },
                          "builds": [
                            {
                              "kind": "change",
                              "beat": 1,
                              "set": { "text": { "value": "FILLER_REWRITE_ON_BEAT_1" } }
                            }
                          ]
                        },
                        {
                          "id": "entered-late",
                          "frame": { "x": 120, "y": 340, "w": 900, "h": 90 },
                          "text": { "value": "FILLER_ENTERED_BEAT_1", "color": "foreground", "size": 36 },
                          "builds": [
                            { "kind": "enter", "beat": 1, "effect": "dissolve" }
                          ]
                        },
                        {
                          "id": "exited-at-start",
                          "frame": { "x": 120, "y": 400, "w": 900, "h": 90 },
                          "text": { "value": "FILLER_EXITED_AT_BEAT_0", "color": "foreground", "size": 36 },
                          "builds": [
                            { "kind": "exit", "beat": 0, "effect": "dissolve" }
                          ]
                        },
                        {
                          "id": "transparent-hidden",
                          "opacity": 0.0,
                          "frame": { "x": 120, "y": 460, "w": 900, "h": 90 },
                          "text": { "value": "FILLER_ZERO_OPACITY", "color": "foreground", "size": 36 }
                        },
                        {
                          "id": "static-node",
                          "frame": { "x": 120, "y": 580, "w": 900, "h": 90 },
                          "text": { "value": "STATIC_ACROSS_BEATS", "color": "foreground", "size": 36 }
                        }
                      ]
                    }
                  ]
                }
                """.trimIndent(),
                StandardCharsets.UTF_8,
            )

            val homeDir = tmp.resolve("ciacola-home")
            withTempHome(homeDir) { paths ->
                InsightsConfigStore(paths).save(
                    InsightsConfig(
                        provider = InsightsProviderKind.Local,
                        endpoint = "http://127.0.0.1:11434/v1/systemone",
                        model = "clef-flash-test",
                        samples = 2,
                    ),
                )
                val client = ScriptedDecisionClient(
                    calibrationPass = true,
                    dynamicTextRule = { checkId, stateJson ->
                        when (checkId) {
                            SlideInsightCheckIds.CHATBOT_CORPORATE_FILLER -> "FILLER_" in stateJson
                            SlideInsightCheckIds.NOTES_VERBATIM_REDUNDANCY ->
                                "FILLER_REWRITE_ON_BEAT_1" in stateJson &&
                                    "FILLER_ENTERED_BEAT_1" in stateJson &&
                                    "SECOND_BEAT_NOTES_COPY" in stateJson
                            else -> false
                        }
                    },
                )
                DeckInsightsCli.evaluatorFactory = { p ->
                    SystemOneInsightsEvaluator(
                        client = client,
                        verdictCache = InsightsVerdictCache(p),
                        logger = InsightsLogger(p),
                    )
                }

                val (exitCode, stdout) = captureStdout {
                    DeckAgentCli.runCli(
                        arrayOf("--lint", "--deck=${deckFile.toAbsolutePath()}", "--insights=all", "--json"),
                    )
                }
                assertEquals(0, exitCode, stdout)
                val issues = Json.parseToJsonElement(stdout).jsonObject["issues"]!!.jsonArray

                // Beat 1 change-build copy is evaluated with beatIndex = 1.
                val proseIssue = issues.firstOrNull {
                    it.jsonObject["code"]?.jsonPrimitive?.content == SlideInsightCheckIds.CHATBOT_CORPORATE_FILLER &&
                        it.jsonObject["nodeId"]?.jsonPrimitive?.content == "prose"
                }?.jsonObject
                assertTrue(proseIssue != null, "Expected beat-1 changed copy to trigger insight:\n$stdout")
                assertEquals(1, proseIssue["beatIndex"]?.jsonPrimitive?.int)

                // Beat 1 enter-build copy is evaluated with beatIndex = 1.
                val enterIssue = issues.firstOrNull {
                    it.jsonObject["code"]?.jsonPrimitive?.content == SlideInsightCheckIds.CHATBOT_CORPORATE_FILLER &&
                        it.jsonObject["nodeId"]?.jsonPrimitive?.content == "entered-late"
                }?.jsonObject
                assertTrue(enterIssue != null, "Expected beat-1 entered copy to trigger insight:\n$stdout")
                assertEquals(1, enterIssue["beatIndex"]?.jsonPrimitive?.int)

                // Notes on beat 1 matched beat 1 visible slide copy (not stale beat 0 copy).
                val notesIssue = issues.firstOrNull {
                    it.jsonObject["code"]?.jsonPrimitive?.content == SlideInsightCheckIds.NOTES_VERBATIM_REDUNDANCY
                }?.jsonObject
                assertTrue(notesIssue != null, "Expected beat-1 notes to compare against beat-1 visible text:\n$stdout")
                assertEquals(1, notesIssue["beatIndex"]?.jsonPrimitive?.int)

                // Nodes exited before beat 0 or opacity=0 are skipped completely.
                assertTrue(
                    client.evaluatedStates.none { (_, s) -> "FILLER_EXITED_AT_BEAT_0" in s || "FILLER_ZERO_OPACITY" in s },
                    "Hidden/exited nodes should not be evaluated: ${client.evaluatedStates}",
                )

                // Unchanged text across beats (STATIC_ACROSS_BEATS) is evaluated only once per check.
                val staticFillerCount = client.evaluatedStates.count { (id, s) ->
                    id == SlideInsightCheckIds.CHATBOT_CORPORATE_FILLER && "STATIC_ACROSS_BEATS" in s
                }
                assertEquals(1, staticFillerCount, "Unchanged text across beats must be deduplicated")
            }
        } finally {
            DeckInsightsCli.evaluatorFactory = prevFactory
            tmp.deleteRecursively()
        }
    }

    @Test
    fun `full-deck cli lint with insights records trend snapshots and reports the delta`() {
        val tmp = Files.createTempDirectory("ciacola-cli-insights-trend-")
        try {
            fun deckJson(heading: String) = """
                {
                  "format": 1,
                  "id": "insights-trend",
                  "title": "Insights Trend",
                  "defaultTheme": "dark",
                  "themes": { "dark": { "preset": "stageDark" } },
                  "slides": [
                    {
                      "id": "s1",
                      "title": "Demo Slide",
                      "nodes": [
                        {
                          "id": "h1",
                          "frame": { "x": 120, "y": 120, "w": 900, "h": 110 },
                          "text": { "value": "$heading", "color": "foreground", "size": 64 }
                        }
                      ]
                    }
                  ]
                }
            """.trimIndent()
            val deckFile = tmp.resolve("insights-trend.deck.json")
            withTempHome(tmp.resolve("ciacola-home")) { paths ->
                fun lint(vararg extra: String): kotlinx.serialization.json.JsonObject {
                    val (exit, out) = captureStdout {
                        DeckAgentCli.runCli(arrayOf("--lint", "--deck=${deckFile.toAbsolutePath()}", "--json", *extra))
                    }
                    assertEquals(0, exit, out)
                    return Json.parseToJsonElement(out).jsonObject
                }
                fun trendOf(obj: kotlinx.serialization.json.JsonObject) =
                    obj["trend"]?.takeIf { it !is kotlinx.serialization.json.JsonNull }?.jsonObject

                Files.writeString(deckFile, deckJson("\uD83D\uDE80 Ship cleanly"), StandardCharsets.UTF_8)
                val first = lint("--insights=structure")
                assertEquals(1, first["insightCount"]?.jsonPrimitive?.int)
                assertEquals(null, trendOf(first), "The first check has nothing to compare against")

                // Slide-scoped and Insights-off runs never touch the history.
                lint("--insights=structure", "--slides=1")
                lint("--insights=off")

                Files.writeString(deckFile, deckJson("Ship cleanly"), StandardCharsets.UTF_8)
                val trend = trendOf(lint("--insights=structure"))!!
                assertEquals(1, trend["resolvedCount"]?.jsonPrimitive?.int)
                assertEquals(0, trend["newCount"]?.jsonPrimitive?.int)
                assertEquals(1, trend["changedSlideCount"]?.jsonPrimitive?.int)

                val history = paths.dataDir.resolve("insights-history").resolve("insights-trend")
                assertEquals(2, Files.list(history).use { it.count() }.toInt())
            }
        } finally {
            tmp.deleteRecursively()
        }
    }

    private fun captureStdout(block: () -> Int): Pair<Int, String> {
        val original = System.out
        val buf = ByteArrayOutputStream()
        val tee = PrintStream(buf, true, StandardCharsets.UTF_8)
        System.setOut(tee)
        return try {
            val code = block()
            tee.flush()
            code to buf.toString(StandardCharsets.UTF_8)
        } finally {
            System.setOut(original)
        }
    }
}
