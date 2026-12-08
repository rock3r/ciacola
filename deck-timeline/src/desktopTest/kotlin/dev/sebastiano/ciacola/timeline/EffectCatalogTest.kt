package dev.sebastiano.ciacola.timeline

import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.BuildEffectDeclaration
import dev.sebastiano.ciacola.document.BuildEffectRegistry
import dev.sebastiano.ciacola.document.DeliveryBy
import dev.sebastiano.ciacola.document.EffectTier
import dev.sebastiano.ciacola.document.LoupeGlass
import dev.sebastiano.ciacola.document.MotionPresetDeclarations
import dev.sebastiano.ciacola.document.NodeKind
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** The effect browser lists what the effect registry declares, filtered by element and build kind. */
class EffectCatalogTest {
    private val standard = BuildEffectRegistry.Standard
    private val kinds = BuildEffectEdits.Kind.entries

    private fun ids(registry: BuildEffectRegistry, kind: BuildEffectEdits.Kind, nodeKind: NodeKind?) =
        EffectCatalog.entries(registry, kind, nodeKind).map { it.declaration.id }

    @Test
    fun `every registered effect is offered for some build kind`() {
        val offered = kinds.flatMap { ids(standard, it, nodeKind = null) }.toSet()
        assertEquals(standard.all.map { it.id }.toSet(), offered)
    }

    @Test
    fun `motion presets have their own group and the rest are grouped by tier`() {
        val entries = kinds.flatMap { EffectCatalog.entries(standard, it, nodeKind = null) }
        for (entry in entries) {
            val expected = when {
                entry.declaration.id in MotionPresetDeclarations.ids -> EffectCatalog.MotionCategory
                entry.declaration.tier == EffectTier.Text -> EffectCatalog.TextCategory
                entry.declaration.tier == EffectTier.Path -> EffectCatalog.PathCategory
                entry.declaration.tier == EffectTier.Content -> EffectCatalog.ContentCategory
                else -> EffectCatalog.LayerCategory
            }
            assertEquals(expected, entry.category, entry.declaration.id)
        }
        assertEquals("keyboard", ids(standard, BuildEffectEdits.Kind.Enter, NodeKind.Text).first { id ->
            EffectCatalog.categoryOf(standard.find(id)!!) == EffectCatalog.TextCategory
        })
    }

    @Test
    fun `a preset added to the registry shows up with a preview derived from its declaration`() {
        val registry = standard + BuildEffectRegistry(
            listOf(
                BuildEffectDeclaration(id = "glowFill", tier = EffectTier.Content, defaultDurationMs = 1200),
                BuildEffectDeclaration(id = "hairline", tier = EffectTier.Layer, isEmphasis = true, defaultDurationMs = 50),
            ),
        )
        val glow = EffectCatalog.entries(registry, BuildEffectEdits.Kind.Enter, NodeKind.Text).single { it.declaration.id == "glowFill" }
        assertEquals(EffectCatalog.ContentCategory, glow.category)
        assertEquals("Glow fill", glow.name)
        val preview = EffectCatalog.previewRequest(glow, NodeKind.Text)
        assertEquals(EffectPreviewSubject.Text(EffectCatalog.SAMPLE_WORD), preview.subject)
        assertEquals(1200, preview.sweepMs)
        assertEquals("glowFill", assertIs<Build.Enter>(preview.build).effect)
        assertEquals(1, preview.build.beat)

        val hairline = EffectCatalog.entries(registry, BuildEffectEdits.Kind.Emphasis, NodeKind.Shape).single { it.declaration.id == "hairline" }
        val hairlinePreview = EffectCatalog.previewRequest(hairline, NodeKind.Shape)
        assertEquals(EffectPreviewSubject.Shape, hairlinePreview.subject)
        assertTrue(hairlinePreview.sweepMs >= 500, "a very short effect still gets a readable sweep")
        assertFalse("hairline" in ids(registry, BuildEffectEdits.Kind.Enter, NodeKind.Shape), "emphasis only")
    }

    @Test
    fun `only effects valid for the element and the build kind are offered`() {
        val textEnter = ids(standard, BuildEffectEdits.Kind.Enter, NodeKind.Text)
        val shapeEnter = ids(standard, BuildEffectEdits.Kind.Enter, NodeKind.Shape)
        assertTrue("keyboard" in textEnter && "keyboard" !in shapeEnter)
        assertTrue("lineDraw" in shapeEnter && "lineDraw" !in textEnter)
        assertTrue("scramble" in textEnter && "scramble" !in shapeEnter)
        assertTrue("dissolve" in textEnter && "dissolve" in shapeEnter)

        val emphasis = EffectCatalog.entries(standard, BuildEffectEdits.Kind.Emphasis, NodeKind.Text)
        assertTrue(emphasis.isNotEmpty() && emphasis.all { it.declaration.isEmphasis })
        assertFalse("jiggle" in textEnter)
        assertFalse("dissolve" in emphasis.map { it.declaration.id })

        assertTrue(LoupeGlass.EMERGE in ids(standard, BuildEffectEdits.Kind.Enter, NodeKind.Loupe))
        assertFalse(LoupeGlass.MELT in ids(standard, BuildEffectEdits.Kind.Enter, NodeKind.Loupe))
        assertTrue(LoupeGlass.MELT in ids(standard, BuildEffectEdits.Kind.Exit, NodeKind.Loupe))
        assertFalse(LoupeGlass.EMERGE in ids(standard, BuildEffectEdits.Kind.Exit, NodeKind.Loupe))
    }

    @Test
    fun `search matches names, ids and groups whatever the spacing and case`() {
        fun found(query: String) = EffectCatalog.groups(standard, BuildEffectEdits.Kind.Enter, NodeKind.Text, query)
            .flatMap { group -> group.entries.map { it.declaration.id } }

        for (query in listOf("fade move", "fademove", "FADEMOVE", "  Fade  ")) {
            assertTrue("fadeMove" in found(query), query)
        }
        assertEquals(emptyList(), found("no such effect"))
        val motion = found("motion presets")
        assertTrue(motion.isNotEmpty() && motion.all { it in MotionPresetDeclarations.ids })
        assertEquals(ids(standard, BuildEffectEdits.Kind.Enter, NodeKind.Text).toSet(), found("").toSet())
    }

    @Test
    fun `groups keep a fixed order and leave out empty ones`() {
        val groups = EffectCatalog.groups(standard, BuildEffectEdits.Kind.Enter, NodeKind.Text, "")
        assertEquals(
            listOf(EffectCatalog.LayerCategory, EffectCatalog.TextCategory, EffectCatalog.ContentCategory, EffectCatalog.MotionCategory),
            groups.map { it.category },
        )
    }

    @Test
    fun `previews use fixed sample content, never the element's own text`() {
        val dissolve = EffectCatalog.entries(standard, BuildEffectEdits.Kind.Enter, NodeKind.Text).single { it.declaration.id == "dissolve" }
        assertEquals(EffectPreviewSubject.Text(EffectCatalog.SAMPLE_WORD), EffectCatalog.previewRequest(dissolve, NodeKind.Text).subject)
        // A shape or image element previews on a simple shape when the effect can play on one.
        assertEquals(EffectPreviewSubject.Shape, EffectCatalog.previewRequest(dissolve, NodeKind.Image).subject)

        val emerge = EffectCatalog.entries(standard, BuildEffectEdits.Kind.Enter, NodeKind.Loupe).single { it.declaration.id == LoupeGlass.EMERGE }
        assertEquals(EffectPreviewSubject.Loupe, EffectCatalog.previewRequest(emerge, NodeKind.Loupe).subject)
        val lineDraw = EffectCatalog.entries(standard, BuildEffectEdits.Kind.Enter, NodeKind.Connector).single { it.declaration.id == "lineDraw" }
        assertEquals(EffectPreviewSubject.Shape, EffectCatalog.previewRequest(lineDraw, NodeKind.Connector).subject)
    }

    @Test
    fun `piece delivery previews on several words or lines`() {
        val text = EffectCatalog.entries(standard, BuildEffectEdits.Kind.Enter, NodeKind.Text)
        val byPiece = text.firstOrNull { it.declaration.supportsPieceDelivery }
        if (byPiece != null) {
            assertEquals(
                EffectPreviewSubject.Text(EffectCatalog.SAMPLE_WORDS),
                EffectCatalog.previewRequest(byPiece, NodeKind.Text, DeliveryBy.Word).subject,
            )
            assertEquals(
                EffectPreviewSubject.Text(EffectCatalog.SAMPLE_LINES),
                EffectCatalog.previewRequest(byPiece, NodeKind.Text, DeliveryBy.Paragraph).subject,
            )
        }
        // Every effect in the standard registry gets a preview subject.
        val all = allEffectPreviewRequests()
        assertTrue(all.isNotEmpty())
        val missing = all.filterValues { it.subject == EffectPreviewSubject.None }.keys
        assertTrue(missing.isEmpty(), "effects without a preview: $missing")
    }
}
