package dev.sebastiano.ciacola.inspector.insights

import kotlin.test.Test
import kotlin.test.assertEquals

class VerdictCacheClearMessageTest {
    @Test
    fun aPartialClearNamesBothNumbers() {
        assertEquals("Cleared 3 saved results, but 1 saved result is still there.", verdictCacheClearMessage(cleared = 3, left = 1))
        assertEquals("Cleared 1 saved result, but 2 saved results are still there.", verdictCacheClearMessage(cleared = 1, left = 2))
    }

    @Test
    fun onlyACacheThatStudioCouldReadIsCalledEmpty() {
        val unknown = "Could not read the saved results, so some saved results may still be there."
        assertEquals(unknown, verdictCacheClearMessage(cleared = null, left = null))
        assertEquals(unknown, verdictCacheClearMessage(cleared = 0, left = null))
        assertEquals(unknown, verdictCacheClearMessage(cleared = null, left = 2))
        assertEquals("There are no saved results to clear.", verdictCacheClearMessage(cleared = 0, left = 0))
    }
}
