package dev.sebastiano.ciacola.studio.warmup

import dev.bnorm.storyboard.easel.Animatic
import dev.sebastiano.ciacola.createLoadedTestDeckStore
import dev.sebastiano.ciacola.core.fonts.DeckFontDeclaration
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.ImageFillSpec
import dev.sebastiano.ciacola.document.LoopConfigSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlidePaletteSpec
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.SurfaceSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.ZoomPayload
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

class PresentationWarmUpKeysTest {
    private val document: DeckDocument = createLoadedTestDeckStore().document
    private val themeName: String = document.defaultTheme ?: document.themes.keys.first()
    private val sceneCount = document.slides.count { !it.skipped }

    private fun keys(doc: DeckDocument, theme: String? = themeName): List<Any?> {
        val key = presentationWarmUpSceneKey(doc, theme)
        return (0 until sceneCount).map(key)
    }

    @Test
    fun `the same document gives the same keys`() {
        assertEquals(keys(document), keys(document.copy()))
    }

    @Test
    fun `editing the active theme changes every key, so the whole deck is warmed again`() {
        val edited = document.copy(
            themes = document.themes.mapValues { (name, spec) ->
                if (name == themeName) spec.copy(colors = spec.colors + ("background" to "#184E68")) else spec
            },
        )
        val before = keys(document)
        val after = keys(edited)
        assertTrue(before.indices.all { before[it] != after[it] }, "every scene key changes after a theme edit")

        val controller = PresentationWarmUpController()
        val plan = { doc: DeckDocument ->
            PresentationWarmUpPlanner.plan(states(), sceneKey = presentationWarmUpSceneKey(doc, themeName))
        }
        val first = plan(document)
        controller.schedule(first)
        first.forEach { controller.completeUnit(it, 1L) }
        assertEquals(first.size, controller.schedule(plan(edited)).queued, "a theme edit re-warms every unit")
    }

    @Test
    fun `editing another theme changes no key`() {
        val other = document.themes.keys.firstOrNull { it != themeName } ?: return
        val edited = document.copy(
            themes = document.themes.mapValues { (name, spec) ->
                if (name == other) spec.copy(colors = spec.colors + ("background" to "#184E68")) else spec
            },
        )
        assertEquals(keys(document), keys(edited))
    }

    @Test
    fun `switching theme changes every key`() {
        val other = document.themes.keys.firstOrNull { it != themeName } ?: return
        val before = keys(document)
        val after = keys(document, other)
        assertTrue(before.indices.all { before[it] != after[it] })
    }

    @Test
    fun `editing one slide changes only that slide's key`() {
        val visible = document.slides.filterNot { it.skipped }
        val target = visible[1]
        val edited = document.copy(
            slides = document.slides.map { if (it.id == target.id) it.copy(title = "${it.title} edited") else it },
        )
        val before = keys(document)
        val after = keys(edited)
        val changed = before.indices.filter { before[it] != after[it] }
        assertEquals(listOf(1), changed)
    }

    @Test
    fun `editing speaker notes changes no key, because notes are not drawn`() {
        val edited = document.copy(
            slides = document.slides.map { slide -> slide.copy(beats = slide.beats.map { it.copy(notes = "Say hello") }) },
        )
        assertNotEquals(document, edited)
        assertEquals(keys(document), keys(edited))
    }

    @Test
    fun `points stop before the next point once a hold starts, and go on from there`() = runBlocking {
        val seeks = mutableListOf<Float>()
        var frames = 0
        var allowed = 2
        val fractions = listOf(0f, 0.25f, 0.5f, 0.75f)
        val stoppedAt = drawWarmUpPoints(
            fractions = fractions,
            framesPerPoint = 2,
            canContinue = { allowed-- > 0 },
            seek = { seeks += it },
            awaitFrame = { frames++ },
        )
        assertEquals(2, stoppedAt, "the hold stops the unit before its third point")
        assertEquals(listOf(0f, 0.25f), seeks, "only the points before the hold are drawn")
        assertEquals(4, frames)

        seeks.clear()
        val finishedAt = drawWarmUpPoints(
            fractions = fractions,
            framesPerPoint = 1,
            canContinue = { true },
            seek = { seeks += it },
            awaitFrame = {},
            firstPoint = stoppedAt,
        )
        assertEquals(fractions.size, finishedAt)
        assertEquals(listOf(0.5f, 0.75f), seeks, "the unit goes on from where the hold stopped it")
    }

    /**
     * Two plain slides of the test deck: [a] has a text node and shows no other slide, [b] is any
     * other slide that does not show [a]. Neither has a specimen, so their fonts are worked out from
     * their text.
     */
    private inner class TwoSlides {
        private val visible = document.slides.filterNot { it.skipped }

        private fun plain(slide: SlideSpec) = slide.reprise == null &&
            allNodes(slide.nodes).none { it.specimen != null || it.zoom != null }

        val aIndex = visible.indexOfFirst { plain(it) && allNodes(it.nodes).any { n -> n.text != null } }
        val a = visible[aIndex]
        // Prefer a slide b with text that names no family, so it draws with the default font.
        val bIndex = visible.indices.firstOrNull { i ->
            i != aIndex && plain(visible[i]) && allNodes(visible[i].nodes).any { n -> n.text?.let { it.font == null } == true }
        } ?: visible.indices.first { it != aIndex && plain(visible[it]) }
        val b = visible[bIndex]
        val cIndex = visible.indices.first { it != aIndex && it != bIndex && plain(visible[it]) }
        val c = visible[cIndex]

        /**
         * The test deck, with [a] using palette `warmup-a`, loops under its id and the declared font
         * family [family], which [a]'s first text node names as [spelling].
         */
        fun base(family: String = FAMILY, spelling: String = family): DeckDocument {
            var textDone = false
            fun withFont(nodes: List<NodeSpec>): List<NodeSpec> = nodes.map { node ->
                val text = node.text
                if (!textDone && text != null) {
                    textDone = true
                    node.copy(text = text.copy(font = spelling))
                } else {
                    node
                }
            }
            return document.copy(
                slides = document.slides.map { if (it.id == a.id) it.copy(palette = "warmup-a", nodes = withFont(it.nodes)) else it },
                palettes = document.palettes + ("warmup-a" to SlidePaletteSpec(canvas = "#101010")),
                loopPeriodsMs = document.loopPeriodsMs + (loopKey to 1_000L),
                loopConfigs = document.loopConfigs + (loopKey to LoopConfigSpec(pauseMs = 100L)),
                fonts = document.fonts + DeckFontDeclaration(family = family, system = true),
            ).also { check(textDone) { "slide a has a top-level text node" } }
        }

        val loopKey = "${a.id}/warmup-node/spin"

        /** [doc] with the font declaration of [family] edited. */
        fun withFontEdited(doc: DeckDocument, family: String = FAMILY): DeckDocument =
            doc.copy(fonts = doc.fonts.map { if (it.family == family) it.copy(weight = 700) else it })

        /** [doc] with a shared loop of the specimen [SPECIMEN]. */
        fun withSpecimenLoop(doc: DeckDocument): DeckDocument =
            doc.copy(loopPeriodsMs = doc.loopPeriodsMs + (specimenLoopKey to 1_000L))

        val specimenLoopKey = "$SPECIMEN/spin"

        /**
         * Checks that slide [b] shows the specimen [SPECIMEN] in [doc]: its key holds every font
         * (a specimen draws text in code), and the specimen's loop is in its key and not in [c]'s.
         */
        fun assertBShowsSpecimen(doc: DeckDocument) {
            val before = keys(doc)
            val font = keys(withFontEdited(doc))
            assertNotEquals(before[bIndex], font[bIndex], "a slide that shows a specimen uses every font")
            val loop = keys(doc.copy(loopPeriodsMs = doc.loopPeriodsMs + (specimenLoopKey to 2_000L)))
            assertNotEquals(before[bIndex], loop[bIndex], "the specimen's loop is in b's key")
            assertEquals(before[cIndex], loop[cIndex], "the specimen's loop is attributed, so c's key keeps")
        }

        /** [doc] with slide [b] changed by [change]. */
        fun withB(doc: DeckDocument, change: (SlideSpec) -> SlideSpec): DeckDocument =
            doc.copy(slides = doc.slides.map { if (it.id == b.id) change(it) else it })

        fun assertOnlyAChanges(before: DeckDocument, after: DeckDocument, what: String) {
            val keysBefore = keys(before)
            val keysAfter = keys(after)
            assertNotEquals(keysBefore[aIndex], keysAfter[aIndex], "editing $what that slide a uses changes its key")
            assertEquals(keysBefore[bIndex], keysAfter[bIndex], "editing $what that slide b does not use keeps its key")
        }
    }

    private fun allNodes(nodes: List<NodeSpec>): List<NodeSpec> = nodes.flatMap { listOf(it) + allNodes(it.children) }

    @Test
    fun `editing a palette changes only the keys of the slides that use it`() {
        val slides = TwoSlides()
        val base = slides.base()
        val edited = base.copy(palettes = base.palettes + ("warmup-a" to SlidePaletteSpec(canvas = "#202020")))
        slides.assertOnlyAChanges(base, edited, "a palette")
    }

    @Test
    fun `editing a loop period or config changes only the keys of the slides that use it`() {
        val slides = TwoSlides()
        val base = slides.base()
        val period = base.copy(loopPeriodsMs = base.loopPeriodsMs + (slides.loopKey to 2_000L))
        slides.assertOnlyAChanges(base, period, "a loop period")
        val config = base.copy(loopConfigs = base.loopConfigs + (slides.loopKey to LoopConfigSpec(pauseMs = 300L)))
        slides.assertOnlyAChanges(base, config, "a loop config")
    }

    @Test
    fun `editing a font changes only the keys of the slides whose text names it`() {
        val slides = TwoSlides()
        val base = slides.base()
        val edited = base.copy(
            fonts = base.fonts.map { if (it.family == FAMILY) it.copy(weight = 700) else it },
        )
        slides.assertOnlyAChanges(base, edited, "a font")
    }

    @Test
    fun `entries whose users cannot be worked out are in every key`() {
        val base = TwoSlides().base()
        val loop = base.copy(loopPeriodsMs = base.loopPeriodsMs + ("unknown-owner/spin" to 500L))
        val before = keys(base)
        val afterLoop = keys(loop)
        assertTrue(before.indices.all { before[it] != afterLoop[it] }, "an unattributed loop is in every key")

        // Nothing names this font, so its users cannot be worked out.
        val font = base.copy(fonts = base.fonts + DeckFontDeclaration(family = "Warmup Unnamed Mono", system = true))
        val afterFont = keys(font)
        assertTrue(before.indices.all { before[it] != afterFont[it] }, "an unnamed font is in every key")
    }

    @Test
    fun `a font the theme typography names is in every key, because unnamed text reaches it by name`() {
        // Text with no family takes its style role's font from the theme, and the renderer looks
        // that name up in the declarations (resolvedFontName = payload.font ?: themeOverride.font).
        val slides = TwoSlides()
        val themeFamily = "Inter"
        val theme = assertNotNull(document.themes[themeName])
        assertTrue(theme.typography.values.any { it.font == themeFamily }, "the test theme names $themeFamily")
        val base = slides.base(family = themeFamily)
        val before = keys(base)
        val after = keys(slides.withFontEdited(base, themeFamily))
        assertTrue(before.indices.all { before[it] != after[it] }, "a theme-named font is in every key")
    }

    @Test
    fun `text that names no family cannot reach a declared font the theme does not name`() {
        // With no font in the theme typography, unnamed text keeps the theme's Compose FontFamily
        // (DefaultDeckFonts). The resolver matches that by object identity
        // (DeckFontResolver.findResolvedFamily), never by name, so a declaration that shares its
        // name with the bundled family is reached only by text that names it.
        val slides = TwoSlides()
        val themeFamily = "Inter"
        val base = slides.base(family = themeFamily).let { doc ->
            doc.copy(
                themes = doc.themes.mapValues { (name, spec) ->
                    if (name != themeName) spec else spec.copy(typography = spec.typography.mapValues { it.value.copy(font = null) })
                },
            )
        }
        val bHasDefaultText = allNodes(slides.b.nodes).any { n -> n.text?.let { it.font == null } == true }
        assertTrue(bHasDefaultText, "slide b has text that names no family")
        slides.assertOnlyAChanges(base, slides.withFontEdited(base, themeFamily), "a font named like the bundled family")
    }

    @Test
    fun `font names match the way the resolver matches them`() {
        // The resolver falls back to a name with only letters and digits, in lower case.
        val slides = TwoSlides()
        val base = slides.base(spelling = "warmup-test SANS")
        slides.assertOnlyAChanges(base, slides.withFontEdited(base), "a font spelled loosely")
    }

    @Test
    fun `editing a hub slide changes the key of the slide that reprises it`() {
        val slides = TwoSlides()
        val base = slides.withB(slides.base()) { it.copy(reprise = slides.a.id) }
        val edited = base.copy(palettes = base.palettes + ("warmup-a" to SlidePaletteSpec(canvas = "#202020")))
        assertNotEquals(keys(base)[slides.bIndex], keys(edited)[slides.bIndex], "the reprise shows the edited hub")
    }

    @Test
    fun `editing a zoom target changes the key of the slide that shows its thumbnail`() {
        val slides = TwoSlides()
        val zoom = NodeSpec(id = "warmup-zoom", zoom = ZoomPayload(target = slides.a.id))
        val base = slides.withB(slides.base()) { it.copy(nodes = it.nodes + zoom) }
        val edited = base.copy(palettes = base.palettes + ("warmup-a" to SlidePaletteSpec(canvas = "#202020")))
        assertNotEquals(keys(base)[slides.bIndex], keys(edited)[slides.bIndex], "the thumbnail shows the edited target")
    }

    @Test
    fun `editing a zoom target that a change build sets changes the key of the slide that shows it`() {
        val slides = TwoSlides()
        // The thumbnail starts on slide b itself; a change build points it at slide a.
        val retarget = Build.Change(beat = 0, set = zoomTargetPatch(slides.a.id))
        val zoom = NodeSpec(id = "warmup-zoom", zoom = ZoomPayload(target = slides.b.id), builds = listOf(retarget))
        val base = slides.withB(slides.base()) { it.copy(nodes = it.nodes + zoom) }
        val edited = base.copy(palettes = base.palettes + ("warmup-a" to SlidePaletteSpec(canvas = "#202020")))
        assertNotEquals(keys(base)[slides.bIndex], keys(edited)[slides.bIndex], "the built thumbnail shows the edited target")
    }

    @Test
    fun `editing a zoom target that a reprise override sets changes the key of the reprise`() {
        val slides = TwoSlides()
        // Slide b reprises hub c, whose thumbnail shows c itself; b's override points it at slide a.
        val c = slides.c
        val zoom = NodeSpec(id = "warmup-zoom", zoom = ZoomPayload(target = c.id))
        val base = slides.base().let { doc ->
            doc.copy(
                slides = doc.slides.map {
                    when (it.id) {
                        c.id -> it.copy(nodes = it.nodes + zoom)
                        slides.b.id -> it.copy(reprise = c.id, overrides = mapOf(zoom.id to zoomTargetPatch(slides.a.id)))
                        else -> it
                    }
                },
            )
        }
        val edited = base.copy(palettes = base.palettes + ("warmup-a" to SlidePaletteSpec(canvas = "#202020")))
        assertNotEquals(keys(base)[slides.bIndex], keys(edited)[slides.bIndex], "the overridden thumbnail shows the edited target")
    }

    @Test
    fun `editing a slide that a zoom target shows changes the key of the slide that shows the target`() {
        val slides = TwoSlides()
        // Slide b's thumbnail shows slide c, and c's thumbnail shows slide a.
        val toC = NodeSpec(id = "warmup-zoom-c", zoom = ZoomPayload(target = slides.c.id))
        val toA = NodeSpec(id = "warmup-zoom-a", zoom = ZoomPayload(target = slides.a.id))
        val base = slides.base().let { doc ->
            doc.copy(
                slides = doc.slides.map {
                    when (it.id) {
                        slides.b.id -> it.copy(nodes = it.nodes + toC)
                        slides.c.id -> it.copy(nodes = it.nodes + toA)
                        else -> it
                    }
                },
            )
        }
        val edited = base.copy(palettes = base.palettes + ("warmup-a" to SlidePaletteSpec(canvas = "#202020")))
        assertNotEquals(keys(base)[slides.bIndex], keys(edited)[slides.bIndex], "b's thumbnail of c shows the edited a")
    }

    @Test
    fun `editing the hub of a reprise that a zoom thumbnail shows changes the key of the slide that shows it`() {
        val slides = TwoSlides()
        // Slide b's thumbnail shows slide c, which reprises slide a and inherits a's palette.
        val toC = NodeSpec(id = "warmup-zoom-c", zoom = ZoomPayload(target = slides.c.id))
        val base = slides.base().let { doc ->
            doc.copy(
                slides = doc.slides.map {
                    when (it.id) {
                        slides.b.id -> it.copy(nodes = it.nodes + toC)
                        slides.c.id -> it.copy(reprise = slides.a.id, palette = null)
                        else -> it
                    }
                },
            )
        }
        val edited = base.copy(palettes = base.palettes + ("warmup-a" to SlidePaletteSpec(canvas = "#202020")))
        assertNotEquals(keys(base)[slides.bIndex], keys(edited)[slides.bIndex], "b's thumbnail of reprise c uses hub a's palette")
    }

    @Test
    fun `a specimen that a change build sets counts as shown by the slide`() {
        val slides = TwoSlides()
        val node = NodeSpec(id = "warmup-node", builds = listOf(Build.Change(beat = 0, set = specimenPatch())))
        val base = slides.withB(slides.withSpecimenLoop(slides.base())) { it.copy(nodes = it.nodes + node) }
        slides.assertBShowsSpecimen(base)
    }

    @Test
    fun `a specimen that a reprise override sets counts as shown by the reprise`() {
        val slides = TwoSlides()
        // Slide b reprises hub c; b's override turns one of c's nodes into a specimen.
        val c = slides.c
        val node = NodeSpec(id = "warmup-node")
        val base = slides.withSpecimenLoop(slides.base()).let { doc ->
            doc.copy(
                slides = doc.slides.map {
                    when (it.id) {
                        c.id -> it.copy(nodes = it.nodes + node)
                        slides.b.id -> it.copy(reprise = c.id, overrides = mapOf(node.id to specimenPatch()))
                        else -> it
                    }
                },
            )
        }
        slides.assertBShowsSpecimen(base)
    }

    private fun zoomTargetPatch(target: String): JsonObject =
        buildJsonObject { put("zoom", buildJsonObject { put("target", target) }) }

    private fun specimenPatch(): JsonObject =
        buildJsonObject { put("specimen", buildJsonObject { put("ref", SPECIMEN) }) }

    private fun states(): List<Animatic.StateDescriptor> =
        (0 until sceneCount).map { Animatic.StateDescriptor(it, it, 0, isBoundaryStart = false, isBoundaryEnd = false) }

    @Test
    fun `keys differ between scenes`() {
        val all = keys(document)
        assertNotEquals(all[0], all[1])
    }

    @Test
    fun `reloading the image behind a text or a container changes only the keys of the slides that show it`() {
        val surface = SurfaceSpec(fill = Fill.Image(ImageFillSpec(src = "photo.png")))
        val slides = listOf(
            NodeSpec(id = "text", text = TextPayload(RichTextValue.Plain("Hi"), surface = surface)),
            NodeSpec(id = "container", stack = ContainerPayload(surface = surface)),
            NodeSpec(id = "plain", text = TextPayload(RichTextValue.Plain("No image"))),
        ).map { SlideSpec(id = it.id, nodes = listOf(it)) }
        var reloads = 0
        val key = presentationWarmUpSceneKey(DeckDocument(id = "surfaces", slides = slides), themeName = null) { reloads }
        val before = slides.indices.map(key)
        reloads++
        val changed = slides.indices.filter { key(it) != before[it] }.map { slides[it].id }
        assertEquals(listOf("text", "container"), changed)
    }

    private companion object {
        const val FAMILY = "Warmup Test Sans"
        const val SPECIMEN = "warmup-specimen"
    }
}
