package dev.sebastiano.ciacola.inspector.insights

import kotlin.test.Test
import kotlin.test.assertEquals

class VerdictCacheClearMessageTest {
    @Test
    fun aPartialClearNamesBothNumbers() {
        assertEquals("Cleared 3 cached verdicts, but 1 cached verdict is still there.", verdictCacheClearMessage(cleared = 3, left = 1))
        assertEquals("Cleared 1 cached verdict, but 2 cached verdicts are still there.", verdictCacheClearMessage(cleared = 1, left = 2))
    }

    @Test
    fun onlyACacheThatStudioCouldReadIsCalledEmpty() {
        val unknown = "Could not read the verdict cache, so some cached verdicts may still be there."
        assertEquals(unknown, verdictCacheClearMessage(cleared = null, left = null))
        assertEquals(unknown, verdictCacheClearMessage(cleared = 0, left = null))
        assertEquals(unknown, verdictCacheClearMessage(cleared = null, left = 2))
        assertEquals("Verdict cache is already empty.", verdictCacheClearMessage(cleared = 0, left = 0))
    }
}
