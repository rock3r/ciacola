package dev.sebastiano.ciacola.inspector.insights

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

class SystemOneModelsAndVerdictTest {

    @Test
    fun `systemone request serializes noul choice and score with expected discriminator`() {
        val request = SystemOneRequest.forText(
            stateText = "Zero per-token composables",
            model = "clef-flash",
            questions = linkedMapOf(
                "filler" to SystemOneQuestion.Noul(
                    instructions = "Contains filler?",
                    trueCriteria = "Filler",
                    falseCriteria = "Direct",
                ),
                "kind" to SystemOneQuestion.Choice(
                    instructions = "Pick kind",
                    criteria = mapOf("headline" to "Short headline", "prose" to null),
                ),
                "clarity" to SystemOneQuestion.Score(
                    instructions = "Rate clarity",
                    criteria = listOf("Unclear", "Clear"),
                ),
            ),
        )
        val json = Json { encodeDefaults = false; explicitNulls = false }
        val encoded = json.encodeToJsonElement(SystemOneRequest.serializer(), request).jsonObject
        assertEquals("clef-flash", encoded["model"]?.jsonPrimitive?.content)
        val questions = encoded["questions"]!!.jsonObject
        assertEquals("noul", questions["filler"]!!.jsonObject["type"]?.jsonPrimitive?.content)
        assertEquals("choice", questions["kind"]!!.jsonObject["type"]?.jsonPrimitive?.content)
        assertEquals("score", questions["clarity"]!!.jsonObject["type"]?.jsonPrimitive?.content)
    }

    @Test
    fun `verdict classifier applies polarity and abstain band accurately`() {
        val defectPass = VerdictClassifier.classify(rawTrueProbability = 0.12, problemWhenTrue = true)
        assertEquals(Verdict.Pass, defectPass.verdict)
        assertEquals(0.12, defectPass.defectScore, 1e-9)

        val defectFail = VerdictClassifier.classify(rawTrueProbability = 0.86, problemWhenTrue = true)
        assertEquals(Verdict.Fail, defectFail.verdict)
        assertEquals(0.86, defectFail.defectScore, 1e-9)

        val defectAbstain = VerdictClassifier.classify(rawTrueProbability = 0.50, problemWhenTrue = true)
        assertEquals(Verdict.Abstain, defectAbstain.verdict)

        val preservedPass = VerdictClassifier.classify(rawTrueProbability = 0.91, problemWhenTrue = false)
        assertEquals(Verdict.Pass, preservedPass.verdict)
        assertEquals(0.09, preservedPass.defectScore, 1e-9)

        val preservedFail = VerdictClassifier.classify(rawTrueProbability = 0.14, problemWhenTrue = false)
        assertEquals(Verdict.Fail, preservedFail.verdict)
        assertEquals(0.86, preservedFail.defectScore, 1e-9)

        val preservedAbstain = VerdictClassifier.classify(rawTrueProbability = 0.55, problemWhenTrue = false)
        assertEquals(Verdict.Abstain, preservedAbstain.verdict)
    }

    @Test
    fun `verdict classifier rejects non finite or out of range probabilities`() {
        assertFailsWith<IllegalArgumentException> {
            VerdictClassifier.classify(Double.NaN, problemWhenTrue = true)
        }
        assertFailsWith<IllegalArgumentException> {
            VerdictClassifier.classify(1.25, problemWhenTrue = true)
        }
        assertFailsWith<IllegalArgumentException> {
            VerdictClassifier.classify(-0.2, problemWhenTrue = true)
        }
    }

    @Test
    fun `insights config redacts apiKey in toString and resolves endpoints cleanly`() {
        val secret = "ts_live_super_secret_token_999"
        val cfg = InsightsConfig(
            provider = InsightsProviderKind.TypeSafeJev,
            endpoint = "https://api.typesafe.ai",
            model = "",
            apiKey = secret,
        )
        assertFalse(secret in cfg.toString())
        assertTrue("<redacted>" in cfg.toString())
        assertEquals("https://api.typesafe.ai/v1/systemone", cfg.resolvedEndpointUrl())

        val cf = InsightsConfig(
            provider = InsightsProviderKind.CloudflareWorkersAi,
            endpoint = "https://api.cloudflare.com/client/v4/accounts/abc/ai/run",
            model = "@cf/cloudflare/clef-flash",
        )
        assertEquals(
            "https://api.cloudflare.com/client/v4/accounts/abc/ai/run/@cf/cloudflare/clef-flash",
            cf.resolvedEndpointUrl(),
        )
        assertEquals("clef-flash", cf.resolvedRequestModel())

        // An unset Cloudflare model falls back to clef-omni in both the URL path and the selector.
        val cfDefault = InsightsConfig(
            provider = InsightsProviderKind.CloudflareWorkersAi,
            endpoint = "https://api.cloudflare.com/client/v4/accounts/abc/ai/run",
            model = "",
        )
        assertEquals(
            "https://api.cloudflare.com/client/v4/accounts/abc/ai/run/@cf/cloudflare/clef-omni",
            cfDefault.resolvedEndpointUrl(),
        )
        assertEquals("clef-omni", cfDefault.resolvedRequestModel())
        assertEquals("@cf/cloudflare/clef-omni", InsightsProviderKind.CloudflareWorkersAi.defaultModel)

        val encodedCustom = InsightsConfig(
            provider = InsightsProviderKind.Custom,
            endpoint = "https://example.org/v1/my%20path/systemone?tenant=team%20one",
        )
        assertEquals(
            "https://example.org/v1/my%20path/systemone?tenant=team%20one",
            encodedCustom.resolvedEndpointUrl(),
        )

        assertTrue(InsightsConfig.isLoopbackEndpoint("http://127.0.0.1:11434/v1/systemone"))
        assertTrue(InsightsConfig.isLoopbackEndpoint("http://localhost:8000/v1/systemone"))
        assertTrue(InsightsConfig.isLoopbackEndpoint("http://[::1]:30000/v1/systemone"))
        assertFalse(InsightsConfig.isLoopbackEndpoint("https://api.typesafe.ai/v1/systemone"))
    }

    @Test
    fun `calibrated verdict hides abstain from user UI`() {
        val abstain = CalibratedVerdict(
            checkId = SlideInsightCheckIds.STAGE_PROSE_WALL,
            verdict = Verdict.Abstain,
            meanTrueProbability = 0.52,
            defectScore = 0.52,
            sampleProbabilities = listOf(0.49, 0.55, 0.52),
            model = "clef-flash",
            contentHash = "abc",
            calibrationHash = "cal",
        )
        assertFalse(abstain.isVisibleToUser)

        val fail = abstain.copy(verdict = Verdict.Fail, meanTrueProbability = 0.9, defectScore = 0.9)
        assertTrue(fail.isVisibleToUser)
    }

    @Test
    fun `slide insights input builds expected json shapes`() {
        val text = SlideInsightsInput(slideText = "  Hello stage  ").toStateJson(SlideCheckInputKind.SlideText)
        assertEquals(JsonPrimitive("Hello stage"), text)

        val notes = SlideInsightsInput(slideText = "Title", notesText = "Extra cue")
            .toStateJson(SlideCheckInputKind.SlideAndNotes)
        assertTrue(notes is JsonObject)
        assertEquals("Title", notes["slide"]?.jsonPrimitive?.content)
        assertEquals("Extra cue", notes["speaker_notes"]?.jsonPrimitive?.content)

        val pair = SlideInsightsInput(beforeText = "Old claim", afterText = "New claim")
            .toStateJson(SlideCheckInputKind.RewritePair)
        assertTrue(pair is JsonObject)
        assertEquals("Old claim", pair["original"]?.jsonPrimitive?.content)
        assertEquals("New claim", pair["rewrite"]?.jsonPrimitive?.content)
    }
}
