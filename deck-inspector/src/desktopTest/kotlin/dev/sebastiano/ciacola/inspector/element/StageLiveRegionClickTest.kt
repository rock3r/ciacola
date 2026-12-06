package dev.sebastiano.ciacola.inspector.element

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** A press in a live specimen region selects the element under it before the specimen gets presses. */
class StageLiveRegionClickTest {

    @Test
    fun anUnselectedElementIsSelectedFirst() {
        assertFalse(liveRegionKeepsClick(hitNodeId = "sample", selectedIds = emptySet()))
        assertFalse(liveRegionKeepsClick(hitNodeId = "sample", selectedIds = setOf("code")))
    }

    @Test
    fun aSelectedElementLetsTheSpecimenSeeThePressFirst() {
        assertTrue(liveRegionKeepsClick(hitNodeId = "sample", selectedIds = setOf("sample")))
        assertTrue(liveRegionKeepsClick(hitNodeId = "sample", selectedIds = setOf("code", "sample")))
    }

    @Test
    fun aLiveRegionWithNoElementUnderThePointerKeepsThePress() {
        assertTrue(liveRegionKeepsClick(hitNodeId = null, selectedIds = emptySet()))
    }
}
