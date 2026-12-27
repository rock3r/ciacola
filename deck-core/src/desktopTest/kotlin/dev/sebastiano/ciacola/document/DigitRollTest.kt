package dev.sebastiano.ciacola.document

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/** Numbers that roll like an odometer: `morph.digits` and the wheels that it makes. */
class DigitRollTest {

    /** The text that a reader sees at eased progress [e]: each wheel shows the digit nearest to its front. */
    private fun shown(from: String, to: String, plan: DigitRollPlan, e: Float): String {
        val pose = DigitPose()
        fun written(part: DigitRollPart): String =
            part.from?.let { from.substring(it.start, it.end) } ?: part.to!!.let { to.substring(it.start, it.end) }
        return plan.parts.joinToString("") { part ->
            when (part) {
                is DigitRollPart.Still -> written(part)
                is DigitRollPart.Mark -> if (part.visibilityAt(e, pose) > 0.5f) written(part) else ""
                is DigitRollPart.Wheel -> {
                    part.motion.poseAt(e, pose)
                    val digit = if (pose.turn < 0.5f) pose.low else pose.high
                    if (digit == DigitPose.BLANK) "" else digit.toString()
                }
            }
        }
    }

    private fun assertCounts(values: List<String>) {
        val steps = values.size - 1
        val plan = assertNotNull(DigitRoll.plan(values.first(), values.last(), steps))
        for (i in 0 until steps) {
            assertEquals(values[i], shown(values.first(), values.last(), plan, (i + 0.25f) / steps), "a quarter after step $i")
        }
        assertEquals(values.last(), shown(values.first(), values.last(), plan, 1f))
    }

    @Test
    fun `the roll starts and ends on the two texts`() {
        val pairs = listOf(
            "99" to "100", "$99" to "$1,000", "9.5" to "10.25", "0" to "123456", "-12" to "15", "5" to "007",
            "3 of 10 done" to "7 of 10 done", "1.234,5 €" to "99,75 €", "+8%" to "-8%", "12:09" to "13:00", "1000" to "1,000",
        )
        for ((a, b) in pairs) {
            for ((from, to) in listOf(a to b, b to a)) {
                for (maxSteps in listOf(1, 3, 6, 25, Int.MAX_VALUE)) {
                    val plan = assertNotNull(DigitRoll.plan(from, to, maxSteps), "$from to $to")
                    assertEquals(from, shown(from, to, plan, 0f), "$from to $to, start, $maxSteps steps")
                    assertEquals(to, shown(from, to, plan, 1f), "$from to $to, end, $maxSteps steps")
                }
            }
        }
    }

    @Test
    fun `a wheel carries to the next one`() {
        assertCounts((95..105).map { "$it" })
        assertCounts((95..105).reversed().map { "$it" })
        assertCounts(listOf("998", "999", "1,000", "1,001"))
        assertCounts(listOf("1,001", "1,000", "999", "998"))
        assertCounts(listOf("9.8", "9.9", "10.0", "10.1"))
    }

    @Test
    fun `a count goes through zero`() {
        assertCounts(listOf("-2", "-1", "0", "1", "2", "3"))
        // A quarter of a step below zero, the 0 still shows and the sign is already there.
        assertCounts(listOf("3", "2", "1", "-0", "-1", "-2"))
    }

    @Test
    fun `fast decimals do not keep the ones from going through zero`() {
        // The ones turn 15 digits, which is only a little below the limit.
        val plan = assertNotNull(DigitRoll.plan("-3.5", "12.25", maxSteps = 20))
        val ones = plan.parts.filterIsInstance<DigitRollPart.Wheel>()[1].motion
        val pose = DigitPose()
        val seen = (0..6).map { step ->
            ones.poseAt(step / 15f, pose)
            if (pose.turn < 0.5f) pose.low else pose.high
        }
        assertEquals(listOf(3, 2, 1, 0, 1, 2, 3), seen)
    }

    @Test
    fun `a carry turns all its wheels together`() {
        val plan = assertNotNull(DigitRoll.plan("1999", "2000"))
        val pose = DigitPose()
        for (wheel in plan.parts.filterIsInstance<DigitRollPart.Wheel>()) {
            wheel.motion.poseAt(0.5f, pose)
            assertEquals(0.5f, pose.turn, 1e-4f)
        }
    }

    @Test
    fun `no wheel turns faster than the limit`() {
        assertEquals(6, DigitRoll.maxSteps(durationMs = 500f, peakSlope = 2f))
        assertEquals(0, DigitRoll.maxSteps(durationMs = 20f, peakSlope = 1f))

        val pose = DigitPose()
        for ((from, to) in listOf("0" to "987,654", "987,654" to "1", "-500" to "500", "1.25" to "99.5")) {
            for (maxSteps in listOf(1, 7, 24)) {
                val plan = assertNotNull(DigitRoll.plan(from, to, maxSteps))
                for (wheel in plan.parts.filterIsInstance<DigitRollPart.Wheel>()) {
                    for (i in 0..1000) {
                        wheel.motion.poseAt(i / 1000f, pose)
                        assertTrue(pose.rate <= maxSteps, "$from to $to turns ${pose.rate} digits")
                    }
                    val turned = digitsTurned(wheel.motion)
                    assertTrue(turned <= maxSteps + 0.1f, "$from to $to turned $turned digits, and may turn $maxSteps")
                }
            }
        }
    }

    /** How many digits pass the front of a wheel from start to end. */
    private fun digitsTurned(motion: WheelMotion): Float {
        val samples = 20_000
        val pose = DigitPose()
        var turned = 0f
        var turn = 0f
        for (i in 0..samples) {
            motion.poseAt(i / samples.toFloat(), pose)
            // The shorter way around, so the step from one digit to the next counts as a small one.
            val moved = (pose.turn - turn).mod(1f)
            turned += minOf(moved, 1f - moved)
            turn = pose.turn
        }
        return turned
    }

    @Test
    fun `fast wheels do not show the same digits together`() {
        // A change of 1.5 seconds on a linear curve, and on one that is faster in the middle.
        for (peakSlope in listOf(1f, 1.7f)) {
            val maxSteps = DigitRoll.maxSteps(durationMs = 1500f, peakSlope = peakSlope)
            val plan = assertNotNull(DigitRoll.plan("99", "1250", maxSteps))
            val wheels = plan.parts.filterIsInstance<DigitRollPart.Wheel>().map { it.motion }
            val (hundreds, tens, ones) = wheels.takeLast(3)
            assertEquals(12f, digitsTurned(hundreds), 0.1f, "the hundreds still count from 0 to 12")
            assertTrue(digitsTurned(hundreds) + 1f < digitsTurned(tens), "the tens turn more than the hundreds")
            assertTrue(digitsTurned(tens) + 1f < digitsTurned(ones), "the ones turn more than the tens")

            val pose = DigitPose()
            fun digitAt(motion: WheelMotion, e: Float): Int {
                motion.poseAt(e, pose)
                return if (pose.turn < 0.5f) pose.low else pose.high
            }
            val same = (0..1000).count { digitAt(tens, it / 1000f) == digitAt(ones, it / 1000f) }
            assertTrue(same < 250, "the tens and the ones show the same digit in $same of 1001 moments")
        }
    }

    @Test
    fun `a wheel never turns less than the one to its left`() {
        val pairs = listOf("99" to "1250", "1250" to "99", "0" to "987654", "999999" to "0", "199000" to "201000", "0" to "240")
        for ((from, to) in pairs) {
            for (maxSteps in listOf(1, 3, 7, 25, 36)) {
                val plan = assertNotNull(DigitRoll.plan(from, to, maxSteps))
                val turned = plan.parts.filterIsInstance<DigitRollPart.Wheel>().map { digitsTurned(it.motion) }
                assertTrue(turned.zipWithNext().all { (left, right) -> left <= right + 0.1f }, "$from to $to, $maxSteps steps: $turned")
            }
        }
    }

    @Test
    fun `texts that do not match do not roll`() {
        val pairs = listOf(
            "one" to "two", "10" to "ten", "10 cats" to "11 dogs", "1 of 2" to "3", "7" to "7", "$5" to "5 €",
            "12.05.2024" to "13.05.2024", "1,2,3" to "1,2,4", "12345678901234567890" to "1",
        )
        for ((from, to) in pairs) assertNull(DigitRoll.plan(from, to), "$from to $to")
        assertNull(DigitRoll.plan("1", "2", maxSteps = 0), "there is no time to turn")
    }

    @Test
    fun `a dash inside a word or a range is not a sign`() {
        val plan = assertNotNull(DigitRoll.plan("COVID-19", "COVID-20"))
        assertTrue(plan.parts.none { it is DigitRollPart.Mark })
        // With a sign, this count would go down from -19.
        assertEquals("COVID-19", shown("COVID-19", "COVID-20", plan, 0.25f))
        assertEquals(RollSpan(0, 6), plan.parts.first().from)
    }

    private fun deck(from: String, to: String, morph: TextMorphSpec?) = DeckDocument(
        id = "digits",
        defaultTheme = "dark",
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
        slides = listOf(
            SlideSpec(
                id = "s1",
                beats = listOf(BeatSpec(), BeatSpec()),
                nodes = listOf(
                    NodeSpec(
                        id = "t",
                        frame = FrameSpec(x = 100.0, y = 100.0, w = 600.0, h = 200.0),
                        text = TextPayload(RichTextValue.Plain(from)),
                        builds = listOf(
                            Build.Change(
                                beat = 1,
                                set = buildJsonObject { putJsonObject("text") { put("value", to) } },
                                morph = morph,
                                durationMs = 1200,
                            ),
                        ),
                    ),
                ),
            ),
        ),
    )

    @Test
    fun `digits survive a save and load`() {
        val doc = deck("99", "100", TextMorphSpec(digits = MorphDigits.Odometer))
        val printed = CanonicalJson.print(doc)
        assertTrue("\"odometer\"" in printed, printed)
        val decoded = assertIs<DeckDecodeResult.Success>(DeckDocumentCodec.decode(printed), printed)
        assertEquals(doc, decoded.document)
        assertEquals(printed, CanonicalJson.print(decoded.document))

        assertFalse("\"digits\":" in CanonicalJson.print(deck("99", "100", TextMorphSpec())), "a deck without the option prints no new key")
    }

    @Test
    fun `lint warns when the digits cannot roll`() {
        fun warnings(from: String, to: String, morph: TextMorphSpec?) =
            DeckDocumentCodec.validate(deck(from, to, morph)).filter { it.code == "MORPH_DIGITS_CANNOT_ROLL" }

        val rolling = TextMorphSpec(digits = MorphDigits.Odometer)
        val warning = warnings("10 cats", "11 dogs", rolling).single()
        assertEquals(IssueSeverity.LintWarning, warning.severity)
        assertEquals("t", warning.nodeId)
        assertEquals(1, warning.beat)
        assertTrue(warnings("10 cats", "11 cats", rolling).isEmpty())
        assertTrue(warnings("10 cats", "11 dogs", TextMorphSpec()).isEmpty())
        assertTrue(warnings("10 cats", "11 dogs", null).isEmpty())
    }
}
