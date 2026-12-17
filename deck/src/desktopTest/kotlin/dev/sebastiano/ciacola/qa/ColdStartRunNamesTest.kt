package dev.sebastiano.ciacola.qa

import kotlin.test.Test
import kotlin.test.assertEquals

class ColdStartRunNamesTest {

    @Test
    fun everyRunAndModeGetsItsOwnFlightRecording() {
        val names = (0..10).flatMap { run -> ColdStartRunMode.entries.map { ColdStartRunNames.jfrFileName(run, it) } }
        assertEquals(names.size, names.toSet().size, "Two runs share a flight recording: $names")
    }

    @Test
    fun aPlainRunKeepsItsFileName() {
        assertEquals("cold-start-3.jfr", ColdStartRunNames.jfrFileName(3, ColdStartRunMode.PLAIN))
    }
}
