package dev.sebastiano.ciacola.inspector

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class StageElementContractsTest {
    @Test
    fun stageInspectionRegistryRecordsAndFiltersBySlide() {
        val registry = StageInspectionRegistry()
        val s0 = StageNodeSnapshot(
            elementId = "s0-title",
            kind = "Title",
            label = "Title",
            sceneIndex = 0,
            beatIndex = 0,
            stageBounds = Rect(64f, 64f, 600f, 160f),
            resolvedText = "Hello",
            effectiveForeground = Color.White,
            effectiveBackground = Color.Black,
            effectiveFontSizeSp = 72f,
        )
        val s1 = s0.copy(elementId = "s1-body", sceneIndex = 1, beatIndex = 2)

        var dynamicAlpha = 0.5f
        registry.record(s0, alphaProvider = { dynamicAlpha })
        registry.record(s1)

        assertEquals(0.5f, registry.effectiveAlphaOf("s0-title"))
        assertEquals(listOf(s0.copy(effectiveAlpha = 0.5f)), registry.nodesForSlide(0, 0))
        assertEquals(listOf(s1), registry.nodesForSlide(1, 2))
        registry.remove("s0-title")
        assertTrue(registry.nodesForSlide(0, 0).isEmpty())
    }

    @Test
    fun boundsVersionIncrementsStrictlyWhenBoundsChange() {
        val registry = StageInspectionRegistry()
        assertEquals(0L, registry.boundsVersion)

        val snap = StageNodeSnapshot(
            elementId = "box-1",
            kind = "shape",
            label = "box-1",
            sceneIndex = 0,
            beatIndex = 0,
            stageBounds = Rect(100f, 100f, 300f, 200f),
            resolvedText = "",
            effectiveAlpha = 1f,
        )
        registry.record(snap)
        assertEquals(1L, registry.boundsVersion, "Initial record must increment boundsVersion")

        // Recording identical bounds (even with changed alpha/text) must NOT bump boundsVersion.
        registry.record(snap.copy(effectiveAlpha = 0.5f, resolvedText = "changed"))
        assertEquals(1L, registry.boundsVersion, "Unchanged stageBounds must not bump boundsVersion")

        // Recording updated bounds MUST bump boundsVersion immediately.
        registry.record(snap.copy(stageBounds = Rect(200f, 150f, 450f, 300f)))
        assertEquals(2L, registry.boundsVersion, "Changed stageBounds must bump boundsVersion")

        // Removing non-existent node is a no-op.
        registry.remove("missing")
        assertEquals(2L, registry.boundsVersion)

        // Removing existing node bumps boundsVersion.
        registry.remove("box-1")
        assertEquals(3L, registry.boundsVersion)

        // Clearing empty registry is a no-op.
        registry.clear()
        assertEquals(3L, registry.boundsVersion)
    }
}
