package dev.sebastiano.ciacola.document

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** `motionBlur` of a deck: JSON, validation and the shutter time. */
class LiveMotionBlurTest {

    private fun doc(motionBlur: Double?) = DeckDocument(
        format = CURRENT_DECK_FORMAT_VERSION,
        id = "blur",
        motionBlur = motionBlur,
        slides = listOf(SlideSpec(id = "s0", beats = listOf(BeatSpec()))),
    )

    private fun issues(motionBlur: Double?) =
        DeckDocumentCodec.validate(doc(motionBlur)).filter { it.code.startsWith("MOTION_BLUR") }

    @Test
    fun `the option round-trips and a deck without it does not mention it`() {
        val json = CanonicalJson.print(doc(0.5))
        assertTrue("\"motionBlur\": 0.5" in json, json)
        assertTrue(json.indexOf("motionBlur") < json.indexOf("slides"), json)
        assertEquals(doc(0.5), assertIs<DeckDecodeResult.Success>(DeckDocumentCodec.decode(json)).document)
        assertEquals(json, CanonicalJson.print(DeckDocumentCodec.decode(json).let { (it as DeckDecodeResult.Success).document }))
        assertTrue("motionBlur" !in CanonicalJson.print(doc(null)))
    }

    @Test
    fun `a value that is not a number fails to load`() {
        val valid = CanonicalJson.print(doc(0.5))
        for (bad in listOf("\"fast\"", "true", "{}")) {
            assertIs<DeckDecodeResult.Failure>(DeckDocumentCodec.decode(valid.replace("\"motionBlur\": 0.5", "\"motionBlur\": $bad")), bad)
        }
    }

    @Test
    fun `a value out of range is a lint error and turns the blur off`() {
        for (bad in listOf(0.0, -0.5, 1.01, 180.0)) {
            val issue = issues(bad).single()
            assertEquals("MOTION_BLUR_INVALID" to IssueSeverity.LintError, issue.code to issue.severity, "$bad")
            assertEquals("<root>/motionBlur", issue.address)
            assertEquals(0f, LiveMotionBlur.shutterMs(doc(bad)), "$bad")
        }
        for (good in listOf(null, 0.1, 0.5, 1.0)) assertEquals(emptyList(), issues(good), "$good")
    }

    @Test
    fun `the shutter is open for a part of a 60th of a second`() {
        assertEquals(0f, LiveMotionBlur.shutterMs(doc(null)))
        assertEquals(8.333f, LiveMotionBlur.shutterMs(doc(0.5)), 0.001f)
        assertEquals(16.667f, LiveMotionBlur.shutterMs(doc(1.0)), 0.001f)
    }
}
