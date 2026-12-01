package dev.sebastiano.ciacola.timeline

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.v2.runComposeUiTest
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.SpecimenPayload
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals

/** Timeline labels and Animate headers name slides without leaking their content (#174). */
@OptIn(ExperimentalTestApi::class)
class TimelineSlideNamesTest {

    private val codeTitled = SlideSpec(id = "s44", title = "float d = vec3 color = vec3(step(d, 0.)); return vec4(color,...")
    private val specimenTitled = SlideSpec(
        id = "s125",
        title = "njpt.jewelMarkdownSplitDemo",
        nodes = listOf(NodeSpec(id = "sp", specimen = SpecimenPayload(ref = "njpt.jewelMarkdownSplitDemo"))),
    )

    @Test
    fun `header band, group header and transition labels skip code and raw ids`() {
        assertEquals("Slide 44", TimelineDisplayNames.slideSegmentLabel(codeTitled, sceneIndex = 43))
        assertEquals("Slide 44", TimelineDisplayNames.slideTitle(codeTitled, sceneIndex = 43))
        assertEquals("125 · Jewel Markdown Split Demo", TimelineDisplayNames.slideSegmentLabel(specimenTitled, sceneIndex = 124))
        assertEquals("Slide 125 · Jewel Markdown Split Demo", timelineSlideGroupLabel(specimenTitled, sceneIndex = 124))
    }

    @Test
    fun `an Animate header never repeats its title as the caption`() = runComposeUiTest {
        setContent {
            CiacolaJewelTheme(isDark = true) {
                AnimateInspectorHeader(title = "→ Slide 48 · Iris", caption = "→ Slide 48 · Iris", rawId = "id", tag = "h")
            }
        }
        waitForIdle()
        onNodeWithTag("h-caption", useUnmergedTree = true).assertDoesNotExist()
    }
}
