package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.core.fonts.FontAxisCatalog
import dev.sebastiano.ciacola.core.fonts.VariationAxisRange
import dev.sebastiano.ciacola.document.AxisEffects
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.BuildEffectRegistry
import dev.sebastiano.ciacola.document.DeckStructureEdits
import dev.sebastiano.ciacola.document.InsertElementKind
import dev.sebastiano.ciacola.document.NodeKind
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The effect browser adds and swaps effects in one undo step each, and previews only what is looked at. */
@OptIn(ExperimentalTestApi::class)
class EffectBrowserTest {

    /** Records what each preview was asked to do instead of drawing it. */
    private class RecordingRenderer : EffectPreviewRenderer {
        val playing = mutableMapOf<String, Boolean>()

        @Composable
        override fun Preview(request: EffectPreviewRequest, playing: Boolean, modifier: Modifier) {
            val id = (request.build as? Build.Enter)?.effect ?: (request.build as? Build.Emphasis)?.effect ?: (request.build as? Build.Exit)?.effect
            SideEffect { this.playing[id.orEmpty()] = playing }
        }

        @Composable
        override fun TransitionPreview(request: TransitionPreviewRequest, playing: Boolean, modifier: Modifier) {
            SideEffect { this.playing["transition-${request.transition.type}"] = playing }
        }
    }

    private fun DocumentTimelineController.buildsOf(nodeId: String): List<Build> =
        store.document.slides.first { it.id == "s001" }.nodes.first { it.id == nodeId }.builds

    @Test
    fun `add animation opens the browser, and picking an effect adds it with default args in one undo step`() = runComposeUiTest {
        val controller = TimelineFixtures.controller()
        controller.updatePresentedLocation("s001", sceneIndex = 0, beatIndex = 1)
        controller.selectTracksForNode("s001", "s1:prose")
        val before = controller.buildsOf("s1:prose")
        controller.requestOpenAddAnimationMenu()
        setContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(420.dp, 1000.dp)) { DocumentTimelineMotionInspector(controller = controller) }
            }
        }
        waitForIdle()
        onNodeWithTag("ciacola-animate-add-menu", useUnmergedTree = true).assertIsDisplayed()

        onNodeWithTag("ciacola-add-anim-group-emphasis", useUnmergedTree = true).performClick()
        onNodeWithTag("ciacola-add-anim-search", useUnmergedTree = true).performTextInput("pulse")
        waitForIdle()
        onNodeWithTag("ciacola-add-anim-emphasis-pulse", useUnmergedTree = true).performClick()
        waitForIdle()

        val after = controller.buildsOf("s1:prose")
        assertEquals(before.size + 1, after.size)
        val added = assertIs<Build.Emphasis>(after.last())
        assertEquals("pulse", added.effect)
        assertEquals(emptyMap(), added.args, "default args")
        assertTrue(onAllNodesWithTag("ciacola-animate-add-menu", useUnmergedTree = true).fetchSemanticsNodes().isEmpty())
        val played = assertIs<StageEffectPreview>(controller.stagePreview)
        assertTrue(played.once, "the added animation plays once on stage")
        assertEquals(added, played.build)

        runOnIdle { controller.store.undo() }
        assertEquals(before, controller.buildsOf("s1:prose"))
    }

    @Test
    fun `an added Keyboard animation types the text at its typing speed`() = runComposeUiTest {
        val controller = TimelineFixtures.controller()
        controller.updatePresentedLocation("s001", sceneIndex = 0, beatIndex = 1)
        controller.selectTracksForNode("s001", "s1:prose")
        controller.requestOpenAddAnimationMenu()
        setContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(420.dp, 1000.dp)) { DocumentTimelineMotionInspector(controller = controller) }
            }
        }
        waitForIdle()
        onNodeWithTag("ciacola-add-anim-group-exit", useUnmergedTree = true).performClick()
        onNodeWithTag("ciacola-add-anim-search", useUnmergedTree = true).performTextInput("keyboard")
        waitForIdle()
        onNodeWithTag("ciacola-add-anim-exit-keyboard", useUnmergedTree = true).performClick()
        waitForIdle()

        val index = controller.buildsOf("s1:prose").indexOfFirst { it is Build.Exit && it.effect == "keyboard" }
        val track = controller.snapshot.trackRefsByTrackId.values.filterIsInstance<DocumentTimelineTrackRef.SlideBuildTrack>()
            .single { it.nodeId == "s1:prose" && it.buildIndex == index }
        val slots = assertNotNull(track.trackPlan.pieces).slots
        assertTrue(slots.size > 1)
        assertEquals(slots.size, slots.map { it.startMs }.distinct().size, "one letter after the other: $slots")
        val request = EffectCatalog.previewRequest(
            EffectCatalog.entries(BuildEffectRegistry.Standard, BuildEffectEdits.Kind.Exit, nodeKind = null).single { it.declaration.id == "keyboard" },
            nodeKind = null,
        )
        assertNull(request.build.durationMs, "the preview types too")
    }

    @Test
    fun `a Color Pulse added to a new shape has a color that shows on it`() = runComposeUiTest {
        val (doc, shapeId) = DeckStructureEdits.insertNode(TimelineFixtures.deck(), "s001", InsertElementKind.Shape)
        val controller = TimelineFixtures.controller(doc)
        controller.updatePresentedLocation("s001", sceneIndex = 0, beatIndex = 1)
        controller.selectTracksForNode("s001", shapeId)
        controller.requestOpenAddAnimationMenu()
        setContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(420.dp, 1000.dp)) { DocumentTimelineMotionInspector(controller = controller) }
            }
        }
        waitForIdle()
        onNodeWithTag("ciacola-add-anim-group-emphasis", useUnmergedTree = true).performClick()
        onNodeWithTag("ciacola-add-anim-search", useUnmergedTree = true).performTextInput("color pulse")
        waitForIdle()
        onNodeWithTag("ciacola-add-anim-emphasis-colorPulse", useUnmergedTree = true).performClick()
        waitForIdle()

        val added = assertIs<Build.Emphasis>(controller.buildsOf(shapeId).single())
        assertEquals(mapOf("color" to JsonPrimitive("foreground")), added.args)
    }

    @Test
    fun `a Color Pulse that replaces a Change starts from the color the element has then`() = runComposeUiTest {
        val (doc, shapeId) = DeckStructureEdits.insertNode(TimelineFixtures.deck(), "s001", InsertElementKind.Shape)
        fun change(json: String) = Build.Change(beat = 1, set = Json.parseToJsonElement(json).jsonObject)
        val changed = DocumentTimelineMutationSupport.updateNodeOnSlide(doc, "s001", shapeId) {
            it.copy(builds = listOf(change("""{"shape":{"fill":"foreground"}}"""), change("""{"opacity":0.5}""")))
        }
        val controller = TimelineFixtures.controller(changed)
        controller.updatePresentedLocation("s001", sceneIndex = 0, beatIndex = 1)
        val track = controller.snapshot.trackRefsByTrackId.values
            .filterIsInstance<DocumentTimelineTrackRef.SlideBuildTrack>()
            .single { it.nodeId == shapeId && it.buildIndex == 1 }
        controller.selectTrack(track.trackId)
        setContent {
            CiacolaJewelTheme(isDark = false) {
                Box(Modifier.size(420.dp, 1200.dp)) { DocumentTimelineMotionInspector(controller = controller) }
            }
        }
        waitForIdle()
        onNodeWithTag("ciacola-track-effect", useUnmergedTree = true).performClick()
        waitForIdle()
        onNodeWithTag("ciacola-effect-browser-group-emphasis", useUnmergedTree = true).performClick()
        onNodeWithTag("ciacola-effect-browser-search", useUnmergedTree = true).performTextInput("color pulse")
        waitForIdle()
        onNodeWithTag("ciacola-effect-browser-emphasis-colorPulse", useUnmergedTree = true).performClick()
        waitForIdle()

        val pulse = assertIs<Build.Emphasis>(controller.buildsOf(shapeId)[1])
        assertEquals("colorPulse", pulse.effect)
        assertEquals(emptyMap(), pulse.args, "the accent shows on the foreground color")
    }

    @Test
    fun `an effect added before a later animation is the one that plays`() = runComposeUiTest {
        val controller = TimelineFixtures.controller()
        assertTrue(controller.addBuild("s001", "s1:prose", Build.Exit(beat = 2, effect = "dissolve", durationMs = 200), insertBeatIfNeeded = true))
        controller.updatePresentedLocation("s001", sceneIndex = 0, beatIndex = 1)
        controller.selectTracksForNode("s001", "s1:prose")
        controller.requestOpenAddAnimationMenu()
        setContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(420.dp, 1000.dp)) { DocumentTimelineMotionInspector(controller = controller) }
            }
        }
        waitForIdle()
        onNodeWithTag("ciacola-add-anim-group-emphasis", useUnmergedTree = true).performClick()
        onNodeWithTag("ciacola-add-anim-search", useUnmergedTree = true).performTextInput("pulse")
        waitForIdle()
        onNodeWithTag("ciacola-add-anim-emphasis-pulse", useUnmergedTree = true).performClick()
        waitForIdle()

        val builds = controller.buildsOf("s1:prose")
        assertIs<Build.Exit>(builds.last(), "the new animation is not the last one")
        val played = assertIs<StageEffectPreview>(controller.stagePreview)
        assertEquals("pulse", assertIs<Build.Emphasis>(played.build).effect)
        assertEquals(played.build, builds[assertNotNull(played.buildIndex)])
    }

    @Test
    fun `the effect picker swaps the build's effect in one undo step and resets its arguments`() = runComposeUiTest {
        val controller = TimelineFixtures.controller()
        controller.updatePresentedLocation("s001", sceneIndex = 0, beatIndex = 1)
        val track = controller.snapshot.trackRefsByTrackId.values
            .filterIsInstance<DocumentTimelineTrackRef.SlideBuildTrack>()
            .single { it.slideId == "s001" && it.nodeId == "s1:prose" }
        controller.selectTrack(track.trackId)
        setContent {
            CiacolaJewelTheme(isDark = false) {
                Box(Modifier.size(420.dp, 1200.dp)) { DocumentTimelineMotionInspector(controller = controller) }
            }
        }
        waitForIdle()

        onNodeWithTag("ciacola-track-effect", useUnmergedTree = true).performClick()
        waitForIdle()
        onNodeWithTag("ciacola-effect-browser", useUnmergedTree = true).assertIsDisplayed()
        onNodeWithTag("ciacola-effect-browser-search", useUnmergedTree = true).performTextInput("zoom")
        waitForIdle()
        onNodeWithTag("ciacola-effect-browser-enter-zoom", useUnmergedTree = true).performClick()
        waitForIdle()

        val zoom = assertIs<Build.Enter>(controller.buildsOf("s1:prose").single())
        assertEquals("zoom", zoom.effect)
        assertEquals(emptyMap(), zoom.args)
        assertEquals(300, zoom.durationMs, "timing stays")

        runOnIdle { controller.store.undo() }
        assertEquals("fadeMove", assertIs<Build.Enter>(controller.buildsOf("s1:prose").single()).effect)
    }

    @Test
    fun `enter takes the highlighted choice, else the first search match, else keeps the current choice`() {
        fun item(key: String, isCurrent: Boolean = false) =
            PreviewBrowserItem(value = key, key = key, name = key, caption = "", tag = key, isCurrent = isCurrent)
        val first = item("first")
        val current = item("current", isCurrent = true)
        val items = listOf(first, current)

        assertNull(previewBrowserEnterChoice(items, highlighted = null, query = ""), "no search, no highlight")
        assertNull(previewBrowserEnterChoice(items, highlighted = null, query = "  "), "a blank search is no search")
        assertEquals(first, previewBrowserEnterChoice(items, highlighted = null, query = "fi"))
        assertEquals(current, previewBrowserEnterChoice(items, highlighted = current, query = ""))
        assertNull(previewBrowserEnterChoice(emptyList<PreviewBrowserItem<String>>(), highlighted = null, query = "zzz"))
    }

    @Test
    fun `Enter as the effect picker opens applies the current effect, so the effect stays`() = runComposeUiTest {
        val controller = TimelineFixtures.controller()
        controller.updatePresentedLocation("s001", sceneIndex = 0, beatIndex = 1)
        val track = controller.snapshot.trackRefsByTrackId.values
            .filterIsInstance<DocumentTimelineTrackRef.SlideBuildTrack>()
            .single { it.slideId == "s001" && it.nodeId == "s1:prose" }
        controller.selectTrack(track.trackId)
        val before = controller.buildsOf("s1:prose")
        setContent {
            CiacolaJewelTheme(isDark = false) {
                Box(Modifier.size(420.dp, 1200.dp)) { DocumentTimelineMotionInspector(controller = controller) }
            }
        }
        waitForIdle()

        onNodeWithTag("ciacola-track-effect", useUnmergedTree = true).performClick()
        waitForIdle()
        onNodeWithTag("ciacola-effect-browser-search", useUnmergedTree = true).requestFocus().performKeyInput { pressKey(Key.Enter) }
        waitForIdle()

        assertTrue(onAllNodesWithTag("ciacola-effect-browser", useUnmergedTree = true).fetchSemanticsNodes().isEmpty(), "Enter closes")
        assertEquals(before, controller.buildsOf("s1:prose"), "the current effect stays")
    }

    @Test
    fun `search shows only matching effects valid for the element, with a way back`() = runComposeUiTest {
        val controller = TimelineFixtures.controller()
        controller.updatePresentedLocation("s001", sceneIndex = 0, beatIndex = 1)
        controller.selectTracksForNode("s001", "s1:prose")
        controller.requestOpenAddAnimationMenu()
        setContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(420.dp, 1000.dp)) { DocumentTimelineMotionInspector(controller = controller) }
            }
        }
        waitForIdle()
        onNodeWithTag("ciacola-add-anim-search", useUnmergedTree = true).performTextInput("line draw")
        waitForIdle()
        // A text element cannot use the path effect, but its own outline trace matches.
        onNodeWithTag("ciacola-add-anim-enter-outlineDraw", useUnmergedTree = true).assertIsDisplayed()
        assertTrue(onAllNodesWithTag("ciacola-add-anim-enter-lineDraw", useUnmergedTree = true).fetchSemanticsNodes().isEmpty())
        onNodeWithTag("ciacola-add-anim-search", useUnmergedTree = true).performTextInput("zzz")
        waitForIdle()
        onNodeWithTag("ciacola-add-anim-no-results", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun `another kind of effect shows its first match of the search`() = runComposeUiTest {
        val controller = TimelineFixtures.controller()
        controller.updatePresentedLocation("s001", sceneIndex = 0, beatIndex = 1)
        controller.selectTracksForNode("s001", "s1:prose")
        controller.requestOpenAddAnimationMenu()
        setContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(420.dp, 1000.dp)) { DocumentTimelineMotionInspector(controller = controller) }
            }
        }
        waitForIdle()
        val search = onNodeWithTag("ciacola-add-anim-search", useUnmergedTree = true)
        search.performTextInput("e")
        search.performKeyInput { repeat(60) { pressKey(Key.DirectionDown) } }
        waitForIdle()
        fun firstMatch(kind: BuildEffectEdits.Kind) =
            "ciacola-add-anim-${kind.name.lowercase()}-" +
                EffectCatalog.groups(controller.effects, kind, NodeKind.Text, "e").first().entries.first().declaration.id
        onNodeWithTag(firstMatch(BuildEffectEdits.Kind.Enter), useUnmergedTree = true).assertDoesNotExist()

        onNodeWithTag("ciacola-add-anim-group-exit", useUnmergedTree = true).performClick()
        waitForIdle()
        onNodeWithTag(firstMatch(BuildEffectEdits.Kind.Exit), useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun `previews rest until their entry is hovered`() = runComposeUiTest {
        val controller = TimelineFixtures.controller()
        val renderer = RecordingRenderer()
        controller.effectPreviewRenderer = renderer
        controller.updatePresentedLocation("s001", sceneIndex = 0, beatIndex = 1)
        controller.selectTracksForNode("s001", "s1:prose")
        controller.requestOpenAddAnimationMenu()
        setContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(420.dp, 1000.dp)) { DocumentTimelineMotionInspector(controller = controller) }
            }
        }
        waitForIdle()
        assertTrue(renderer.playing.isNotEmpty(), "previews are drawn")
        assertTrue(renderer.playing.values.none { it }, "nothing plays at rest: ${renderer.playing}")

        onNodeWithTag("ciacola-add-anim-enter-dissolve", useUnmergedTree = true).performMouseInput { moveTo(center) }
        waitForIdle()
        assertEquals(true, renderer.playing["dissolve"])
        assertEquals(listOf("dissolve"), renderer.playing.filterValues { it }.keys.toList())
    }

    @Test
    fun `enter never picks a disabled choice`() {
        fun item(key: String, disabledReason: String? = null) =
            PreviewBrowserItem(value = key, key = key, name = key, caption = "", tag = key, isCurrent = false, disabledReason = disabledReason)
        val disabled = item("axisWave", disabledReason = AxisEffects.UNAVAILABLE_REASON)
        val enabled = item("wave")
        assertEquals(enabled, previewBrowserEnterChoice(listOf(disabled, enabled), highlighted = null, query = "wa"))
        assertNull(previewBrowserEnterChoice(listOf(disabled), highlighted = disabled, query = ""))
        assertNull(previewBrowserEnterChoice(listOf(disabled), highlighted = null, query = "axis"))
    }

    @Test
    fun `axis effects are disabled with a reason on a static font, and cannot be picked or previewed`() = runComposeUiTest {
        val controller = TimelineFixtures.controller()
        // The fixture text uses no variable font, so no face has a `wght` axis.
        controller.fontAxisCatalog = FontAxisCatalog.Empty
        val renderer = RecordingRenderer()
        controller.effectPreviewRenderer = renderer
        controller.updatePresentedLocation("s001", sceneIndex = 0, beatIndex = 1)
        controller.selectTracksForNode("s001", "s1:prose")
        val before = controller.buildsOf("s1:prose")
        controller.requestOpenAddAnimationMenu()
        setContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(420.dp, 1000.dp)) { DocumentTimelineMotionInspector(controller = controller) }
            }
        }
        waitForIdle()
        onNodeWithTag("ciacola-add-anim-group-emphasis", useUnmergedTree = true).performClick()
        onNodeWithTag("ciacola-add-anim-search", useUnmergedTree = true).performTextInput("weight")
        waitForIdle()

        // Listed, not hidden, with the reason as its secondary line.
        val row = onNodeWithTag("ciacola-add-anim-emphasis-weightPulse", useUnmergedTree = true)
        row.assertIsDisplayed()
        row.assertIsNotEnabled()
        onNodeWithText(AxisEffects.UNAVAILABLE_REASON, useUnmergedTree = true).assertIsDisplayed()

        row.performMouseInput { moveTo(center) }
        waitForIdle()
        assertTrue(renderer.playing.values.none { it }, "a disabled entry does not play: ${renderer.playing}")
        row.performClick()
        waitForIdle()
        assertEquals(before, controller.buildsOf("s1:prose"), "a click adds nothing")
        onNodeWithTag("ciacola-animate-add-menu", useUnmergedTree = true).assertIsDisplayed()
        // Enter has no choice to take, so it closes the browser as with no match.
        onNodeWithTag("ciacola-add-anim-search", useUnmergedTree = true).performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        assertEquals(before, controller.buildsOf("s1:prose"), "Enter adds nothing")
        assertNull(controller.stagePreview)
    }

    @Test
    fun `axis effects are enabled when the text's font has the axis`() = runComposeUiTest {
        val controller = TimelineFixtures.controller()
        val wght = VariationAxisRange(tag = "wght", minValue = 100f, defaultValue = 400f, maxValue = 900f)
        controller.fontAxisCatalog = FontAxisCatalog { _, _ -> listOf(wght) }
        controller.updatePresentedLocation("s001", sceneIndex = 0, beatIndex = 1)
        controller.selectTracksForNode("s001", "s1:prose")
        controller.requestOpenAddAnimationMenu()
        setContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(420.dp, 1000.dp)) { DocumentTimelineMotionInspector(controller = controller) }
            }
        }
        waitForIdle()
        onNodeWithTag("ciacola-add-anim-group-emphasis", useUnmergedTree = true).performClick()
        onNodeWithTag("ciacola-add-anim-search", useUnmergedTree = true).performTextInput("weight")
        waitForIdle()
        onNodeWithTag("ciacola-add-anim-emphasis-weightPulse", useUnmergedTree = true).assertIsEnabled().performClick()
        waitForIdle()
        assertEquals("weightPulse", assertIs<Build.Emphasis>(controller.buildsOf("s1:prose").last()).effect)
    }

    @Test
    fun `axis effects follow the font an earlier change sets before the new animation's beat`() = runComposeUiTest {
        val controller = TimelineFixtures.controller()
        val wght = VariationAxisRange(tag = "wght", minValue = 100f, defaultValue = 400f, maxValue = 900f)
        // Only the font the change switches to is variable; the text's own font is static.
        controller.fontAxisCatalog = FontAxisCatalog { family, _ -> if (family == "Variable Sans") listOf(wght) else emptyList() }
        val toVariable = Build.Change(beat = 1, set = buildJsonObject { put("text", buildJsonObject { put("font", JsonPrimitive("Variable Sans")) }) })
        assertTrue(controller.addBuild("s001", "s1:prose", toVariable))
        controller.updatePresentedLocation("s001", sceneIndex = 0, beatIndex = 1)
        controller.selectTracksForNode("s001", "s1:prose")
        controller.requestOpenAddAnimationMenu()
        setContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(420.dp, 1000.dp)) { DocumentTimelineMotionInspector(controller = controller) }
            }
        }
        waitForIdle()
        onNodeWithTag("ciacola-add-anim-group-emphasis", useUnmergedTree = true).performClick()
        onNodeWithTag("ciacola-add-anim-search", useUnmergedTree = true).performTextInput("weight")
        waitForIdle()
        // The new emphasis goes on beat 1 after the change, so it plays in the variable font.
        onNodeWithTag("ciacola-add-anim-emphasis-weightPulse", useUnmergedTree = true).assertIsEnabled()
    }
}
