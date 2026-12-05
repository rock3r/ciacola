package dev.sebastiano.ciacola.inspector

import androidx.compose.ui.geometry.Rect
import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.LoupePayload
import dev.sebastiano.ciacola.document.NodeSpec
import kotlin.test.Test
import kotlin.test.assertEquals

/** Outlines of nodes that show nothing at the playhead use the "not visible now" style. */
class StageOutlineVisibilityTest {

    private fun snapshot(id: String) = StageNodeSnapshot(
        elementId = id,
        kind = "text",
        label = id,
        sceneIndex = 0,
        beatIndex = 0,
        stageBounds = Rect(0f, 0f, 100f, 50f),
        resolvedText = "",
    )

    @Test
    fun `a node that has not entered or has fully exited is not visible now`() {
        assertEquals(StageOutlineStyle.NotVisibleNow, stageOutlineStyleFor(0f))
        assertEquals(StageOutlineStyle.NotVisibleNow, stageOutlineStyleFor(0.005f))
        assertEquals(StageOutlineStyle.Visible, stageOutlineStyleFor(0.2f), "a node mid-fade still shows")
        assertEquals(StageOutlineStyle.Visible, stageOutlineStyleFor(1f))
    }

    @Test
    fun `the live alpha drives the style as the playhead moves`() {
        val registry = StageInspectionRegistry()
        var alpha = 0f
        registry.record(snapshot("heading"), alphaProvider = { alpha })

        assertEquals(StageOutlineStyle.NotVisibleNow, stageOutlineStyleFor(registry.visibleAlphaOf("heading")), "not entered yet")
        alpha = 0.5f
        assertEquals(StageOutlineStyle.Visible, stageOutlineStyleFor(registry.visibleAlphaOf("heading")), "mid-enter")
        alpha = 0f
        assertEquals(StageOutlineStyle.NotVisibleNow, stageOutlineStyleFor(registry.visibleAlphaOf("heading")), "fully exited")
    }

    @Test
    fun `a child of a hidden container is not visible now`() {
        val registry = StageInspectionRegistry()
        var groupAlpha = 0f
        registry.record(snapshot("group"), alphaProvider = { groupAlpha })
        registry.record(snapshot("label"), alphaProvider = { 1f })
        val nodes = listOf(NodeSpec(id = "group", stack = ContainerPayload(children = listOf(NodeSpec(id = "label")))))
        val ancestors = stageAncestorIdsOf(nodes, "label")

        assertEquals(listOf("group"), ancestors)
        assertEquals(0f, registry.visibleAlphaOf("label", ancestors))
        groupAlpha = 1f
        assertEquals(1f, registry.visibleAlphaOf("label", ancestors))
    }

    /** A group holding a loupe that wraps a label. The loupe registers its lens alpha and its content alpha. */
    private fun loupeFixture(
        registry: StageInspectionRegistry,
        groupAlpha: () -> Float,
        lensAlpha: () -> Float,
        loupeOpacity: () -> Float,
    ): List<NodeSpec> {
        registry.record(snapshot("group"), alphaProvider = groupAlpha)
        registry.record(snapshot("lens"), alphaProvider = { loupeOpacity() * lensAlpha() }, contentAlphaProvider = loupeOpacity)
        registry.record(snapshot("label"), alphaProvider = { 1f })
        val loupe = NodeSpec(id = "lens", loupe = LoupePayload(target = "label", children = listOf(NodeSpec(id = "label"))))
        return listOf(NodeSpec(id = "group", stack = ContainerPayload(children = listOf(loupe))))
    }

    @Test
    fun `a child of a loupe whose lens has not entered keeps its outline`() {
        val registry = StageInspectionRegistry()
        var groupAlpha = 1f
        // The lens has not entered: the stage never applies the lens alpha to the loupe's children.
        val nodes = loupeFixture(registry, groupAlpha = { groupAlpha }, lensAlpha = { 0f }, loupeOpacity = { 1f })
        val ancestors = stageAncestorIdsOf(nodes, "label")

        assertEquals(listOf("group", "lens"), ancestors)
        assertEquals(StageOutlineStyle.Visible, stageOutlineStyleFor(registry.visibleAlphaOf("label", ancestors)))
        groupAlpha = 0f
        assertEquals(
            StageOutlineStyle.NotVisibleNow,
            stageOutlineStyleFor(registry.visibleAlphaOf("label", ancestors)),
            "a container around the loupe still fades its content",
        )
        assertEquals(StageOutlineStyle.NotVisibleNow, stageOutlineStyleFor(registry.visibleAlphaOf("lens", stageAncestorIdsOf(nodes, "lens"))))
    }

    @Test
    fun `a child of a loupe at opacity 0 is not visible now`() {
        val registry = StageInspectionRegistry()
        var opacity = 0f
        // The stage applies the loupe's opacity to its children, whatever its lens does.
        val nodes = loupeFixture(registry, groupAlpha = { 1f }, lensAlpha = { 1f }, loupeOpacity = { opacity })
        val ancestors = stageAncestorIdsOf(nodes, "label")

        assertEquals(StageOutlineStyle.NotVisibleNow, stageOutlineStyleFor(registry.visibleAlphaOf("label", ancestors)))
        opacity = 1f
        assertEquals(StageOutlineStyle.Visible, stageOutlineStyleFor(registry.visibleAlphaOf("label", ancestors)))
    }

    @Test
    fun `nodes the registry does not know count as visible`() {
        val registry = StageInspectionRegistry()
        assertEquals(StageOutlineStyle.Visible, stageOutlineStyleFor(registry.visibleAlphaOf("missing")))
        assertEquals(emptyList(), stageAncestorIdsOf(emptyList(), "missing"))
    }
}
