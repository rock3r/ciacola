package dev.sebastiano.ciacola.replications.smooth

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The s23 emoji halo drifts in from beyond the stage and rests clear of the block and the sentence. */
class SmoothEmojiHaloTest {

    @Test
    fun `every emoji starts fully beyond the stage edge`() {
        for (emoji in SMOOTH_EMOJI_HALO) {
            val start = haloStart(emoji)
            val half = emoji.size / 2f
            val outside = start.x + half < 0f || start.x - half > 1920f || start.y + half < 0f || start.y - half > 1080f
            assertTrue(outside, "$emoji starts on stage at $start")
        }
    }

    @Test
    fun `every emoji rests on stage, clear of the block and the faded sentence`() {
        val block = floatArrayOf(690f, 480f, 1230f, 600f)
        val sentence = floatArrayOf(300f, 310f, 1620f, 420f)
        for (emoji in SMOOTH_EMOJI_HALO) {
            val half = emoji.size / 2f
            val box = floatArrayOf(emoji.x - half, emoji.y - half, emoji.x + half, emoji.y + half)
            assertTrue(box[0] >= 0f && box[1] >= 0f && box[2] <= 1920f && box[3] <= 1080f, "$emoji leaves the stage")
            for (keepOut in listOf(block, sentence)) {
                val overlaps = box[0] < keepOut[2] && box[2] > keepOut[0] && box[1] < keepOut[3] && box[3] > keepOut[1]
                assertTrue(!overlaps, "$emoji overlaps ${keepOut.toList()}")
            }
            assertTrue(emoji.alpha in 0.2f..0.5f, "$emoji should be semi-transparent")
        }
    }

    @Test
    fun `emoji arrive one after another and all settle by the end of the track`() {
        val count = SMOOTH_EMOJI_HALO.size
        for (i in 1 until count) {
            assertTrue(haloProgress(0.3f, i, count) <= haloProgress(0.3f, i - 1, count), "emoji $i overtakes ${i - 1}")
        }
        for (i in 0 until count) {
            assertEquals(0f, haloProgress(0f, i, count))
            assertEquals(1f, haloProgress(1f, i, count), 1e-5f)
        }
    }
}
