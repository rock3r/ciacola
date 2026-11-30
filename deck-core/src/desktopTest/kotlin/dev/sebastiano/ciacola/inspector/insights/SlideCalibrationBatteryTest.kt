package dev.sebastiano.ciacola.inspector.insights

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SlideCalibrationBatteryTest {

    @Test
    fun `bundled slide insights calibration json loads cleanly with balanced two sided coverage`() {
        val battery = SlideCalibrationBatteryLoader.loadBundled()
        assertEquals(CURRENT_SLIDE_CALIBRATION_FORMAT_VERSION, battery.format)

        val expectedCheckIds = setOf(
            SlideInsightCheckIds.CHATBOT_CORPORATE_FILLER,
            SlideInsightCheckIds.FORMULAIC_ANTITHESIS,
            SlideInsightCheckIds.STAGE_PROSE_WALL,
            SlideInsightCheckIds.NOTES_VERBATIM_REDUNDANCY,
            SlideInsightCheckIds.MEANING_PRESERVED,
        )
        assertEquals(expectedCheckIds, battery.checks.map { it.id }.toSet())

        for (check in battery.checks) {
            val checkItems = battery.items.filter { it.checkId == check.id }
            val passItems = checkItems.filter { it.expected == Verdict.Pass }
            val failItems = checkItems.filter { it.expected == Verdict.Fail }
            assertTrue(passItems.size >= 3, "Check '${check.id}' should have >= 3 pass fixtures, got ${passItems.size}")
            assertTrue(failItems.size >= 3, "Check '${check.id}' should have >= 3 fail fixtures, got ${failItems.size}")
        }

        // Verify explicit slide craft coverage requested in issue #23:
        // crisp 3-5 word stage headlines and intentional talk titles must be explicit pass fixtures.
        val passCategories = battery.items.filter { it.expected == Verdict.Pass }.map { it.category }.toSet()
        assertTrue("crisp_headline" in passCategories)
        assertTrue("talk_title" in passCategories)

        // Ensure "Not Just Plain Text" is explicitly guarded as a passing talk title on formulaic_antithesis.
        val talkTitleAntithesis = battery.items.firstOrNull {
            it.checkId == SlideInsightCheckIds.FORMULAIC_ANTITHESIS &&
                it.expected == Verdict.Pass &&
                it.slideText?.contains("Not Just Plain Text") == true
        }
        assertTrue(talkTitleAntithesis != null, "Expected 'Not Just Plain Text' pass guard in formulaic_antithesis")

        val totalPasses = battery.items.count { it.expected == Verdict.Pass }
        val totalFails = battery.items.count { it.expected == Verdict.Fail }
        assertEquals(totalPasses, totalFails, "Calibration battery should be 50/50 balanced pass/fail")
    }

    @Test
    fun `calibration hash changes when battery or abstain thresholds change`() {
        val battery = SlideCalibrationBatteryLoader.loadBundled()
        val h1 = SlideCalibrationBatteryLoader.calibrationHash(battery, abstainLow = 0.30, abstainHigh = 0.70)
        val h2 = SlideCalibrationBatteryLoader.calibrationHash(battery, abstainLow = 0.25, abstainHigh = 0.75)
        assertNotEquals(h1, h2)

        val tweaked = battery.copy(
            items = battery.items.mapIndexed { idx, item ->
                if (idx == 0) item.copy(slideText = "${item.slideText} updated") else item
            },
        )
        val h3 = SlideCalibrationBatteryLoader.calibrationHash(tweaked, abstainLow = 0.30, abstainHigh = 0.70)
        assertNotEquals(h1, h3)
    }

    @Test
    fun `battery validator rejects unbalanced checks`() {
        val battery = SlideCalibrationBatteryLoader.loadBundled()
        val unbalanced = battery.copy(
            items = battery.items.filterNot {
                it.checkId == SlideInsightCheckIds.STAGE_PROSE_WALL && it.expected == Verdict.Pass
            },
        )
        assertFailsWith<IllegalArgumentException> {
            SlideCalibrationBatteryLoader.validate(unbalanced)
        }
    }

    @Test
    fun `criteria are optional but must be declared together`() {
        val battery = SlideCalibrationBatteryLoader.loadBundled()
        val withoutCriteria = battery.checks.filter { it.trueCriteria == null }.map { it.id }.toSet()
        assertEquals(
            setOf(
                SlideInsightCheckIds.CHATBOT_CORPORATE_FILLER,
                SlideInsightCheckIds.STAGE_PROSE_WALL,
                SlideInsightCheckIds.MEANING_PRESERVED,
            ),
            withoutCriteria,
        )
        for (check in battery.checks) {
            val question = check.toSystemOneQuestion()
            if (check.trueCriteria == null) {
                assertNull(question.criteria, "Check '${check.id}' should send plain instructions")
            } else {
                assertEquals(check.trueCriteria, question.criteria?.trueText)
                assertEquals(check.falseCriteria, question.criteria?.falseText)
            }
        }

        val halfDeclared = battery.copy(
            checks = battery.checks.map {
                if (it.id == SlideInsightCheckIds.STAGE_PROSE_WALL) it.copy(trueCriteria = "Long prose") else it
            },
        )
        assertFailsWith<IllegalArgumentException> { SlideCalibrationBatteryLoader.validate(halfDeclared) }

        val blank = battery.copy(
            checks = battery.checks.map {
                if (it.id == SlideInsightCheckIds.FORMULAIC_ANTITHESIS) it.copy(falseCriteria = " ") else it
            },
        )
        assertFailsWith<IllegalArgumentException> { SlideCalibrationBatteryLoader.validate(blank) }
    }
}
