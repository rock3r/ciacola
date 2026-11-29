package dev.sebastiano.ciacola.decks

import dev.sebastiano.ciacola.document.BuildEffectRegistry
import dev.sebastiano.ciacola.document.DeckDecodeResult
import dev.sebastiano.ciacola.document.DeckDocumentCodec
import dev.sebastiano.ciacola.inspector.document.DocumentThemeResolver
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintEngine
import dev.sebastiano.ciacola.inspector.lint.DocumentLintSource
import dev.sebastiano.ciacola.inspector.lint.LintSeverity
import dev.sebastiano.ciacola.inspector.lint.StructuralInsightRules
import dev.sebastiano.ciacola.inspector.lint.plainLintSentence
import java.nio.charset.StandardCharsets
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

class AllFourCanonicalDecksStructuralInsightsTest {

    @Test
    fun `canonical bundled decks yield clean user-facing insights with low false positives`() = runBlocking {
        val summary = mutableListOf<String>()
        for (reg in AllDocumentDecks.entries) {
            val raw = checkNotNull(
                Thread.currentThread().contextClassLoader.getResourceAsStream(reg.resourcePath),
            ) { "Missing ${reg.resourcePath}" }.use { String(it.readAllBytes(), StandardCharsets.UTF_8) }
            val decoded = DeckDocumentCodec.decode(
                rawText = raw,
                specimens = reg.specimens,
                effects = BuildEffectRegistry.Standard,
            ) as DeckDecodeResult.Success

            val report = DocumentDeckLintEngine(
                specimens = reg.specimens,
                effects = BuildEffectRegistry.Standard,
            ).use { engine ->
                engine.lintFullDeck(
                    document = decoded.document,
                    themeNames = listOf(DocumentThemeResolver.resolveActiveThemeName(decoded.document)),
                )
            }

            val insights = report.issues.filter { it.source == DocumentLintSource.StructuralInsight }
            for (insight in insights) {
                assertEquals(LintSeverity.Insight, insight.severity)
                assertFalse("_" in insight.title || "_" in insight.detail, "Rule ID in copy: ${insight.detail}")
                assertFalse('\u2014' in insight.detail, "Em-dash in copy: ${insight.detail}")
                assertFalse('!' in insight.detail, "Exclamation in copy: ${insight.detail}")
                val rendered = plainLintSentence(insight, decoded.document)
                assertEquals(insight.detail.trim(), rendered)
            }

            val byRule = insights.groupingBy { it.code }.eachCount()
            summary += "${reg.id} (${decoded.document.slides.size} slides): total=${insights.size} $byRule"

            // Foundation must stay completely clean (zero structural Insights on the showcase deck).
            if (reg.id == "foundation") {
                assertEquals(emptyList(), insights, "Foundation should produce zero structural Insights: $insights")
            }

            // Real human-crafted talks must have low non-emoji structural Insight density per slide.
            val nonEmojiDensity = insights.count { it.code != StructuralInsightRules.EMOJI_AS_ICON }
            assertTrue(
                nonEmojiDensity <= (decoded.document.slides.size / 15) + 4,
                "Unexpectedly high non-emoji structural Insight count on ${reg.id}: $byRule -> $insights",
            )
            // Never flag stage density or decorative eyebrow false positives on canonical decks.
            assertEquals(
                0,
                insights.count { it.code == StructuralInsightRules.STAGE_DENSITY },
                "Unexpected STAGE_DENSITY on ${reg.id}: $insights",
            )
            assertEquals(
                0,
                insights.count { it.code == StructuralInsightRules.DECORATIVE_EYEBROW },
                "Unexpected DECORATIVE_EYEBROW on ${reg.id}: $insights",
            )
        }
        println("Canonical Insights calibration summary:\n" + summary.joinToString("\n"))
    }
}
