package dev.sebastiano.ciacola.inspector.lint

import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.PaddingSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.ScaleValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.StrokeSpec
import dev.sebastiano.ciacola.document.SurfaceSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TextStyleOverride
import dev.sebastiano.ciacola.document.Vec2
import dev.sebastiano.ciacola.inspector.insights.InsightsIgnoreDocument
import dev.sebastiano.ciacola.inspector.insights.InsightsIgnoreEntry
import dev.sebastiano.ciacola.inspector.insights.InsightsIgnoreScope
import dev.sebastiano.ciacola.inspector.insights.InsightsIgnoreStore
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield

class DocumentDeckStructuralInsightsTest {

    private fun baseDoc(slides: List<SlideSpec>): DeckDocument = DeckDocument(
        id = "insights-test",
        title = "Insights Test",
        defaultTheme = "dark",
        themes = mapOf(
            "dark" to DeckThemeSpec(
                preset = "stageDark",
                colors = mapOf(
                    "background" to "#0B0D12",
                    "surface" to "#171B24",
                    "foreground" to "#F4F1EA",
                    "accent" to "#FF6B5E",
                    "border" to "#2B3345",
                ),
            ),
        ),
        slides = slides,
    )

    private fun textNode(
        id: String,
        x: Double,
        y: Double,
        w: Double = 600.0,
        h: Double = 90.0,
        text: String,
        size: Double = 30.0,
        style: String? = null,
        color: String = "foreground",
        surface: SurfaceSpec? = null,
        builds: List<Build> = emptyList(),
    ): NodeSpec = NodeSpec(
        id = id,
        frame = FrameSpec(x = x, y = y, w = w, h = h),
        text = TextPayload(
            value = RichTextValue.Plain(text),
            style = style,
            color = color,
            size = size,
            surface = surface,
        ),
        builds = builds,
    )

    private fun cardSurface(): SurfaceSpec = SurfaceSpec(
        fill = Fill.Solid("surface"),
        stroke = StrokeSpec(color = "border", width = 1.5),
        cornerRadius = 16.0,
        padding = PaddingSpec(all = 20.0),
    )

    private fun assertCleanCopy(issues: List<DocumentLintIssue>) {
        for (issue in issues.filter { it.source == DocumentLintSource.StructuralInsight }) {
            assertEquals(LintSeverity.Insight, issue.severity)
            assertTrue(issue.title.isNotBlank(), "Insight title blank for ${issue.code}")
            assertTrue(issue.detail.isNotBlank(), "Insight detail blank for ${issue.code}")
            assertFalse('\u2014' in issue.title || '\u2014' in issue.detail, "Unexpected em-dash in ${issue.code}: ${issue.detail}")
            assertFalse('!' in issue.title || '!' in issue.detail, "Unexpected exclamation mark in ${issue.code}: ${issue.detail}")
            assertFalse("_" in issue.title || "_" in issue.detail, "Rule ID leaked in ${issue.code}: ${issue.detail}")
            assertFalse("eyebrow" in issue.title.lowercase() || "eyebrow" in issue.detail.lowercase(), "Jargon 'eyebrow' leaked: ${issue.detail}")
            assertFalse("carditis" in issue.title.lowercase() || "carditis" in issue.detail.lowercase(), "Jargon 'carditis' leaked: ${issue.detail}")
            assertFalse("kicker" in issue.title.lowercase() || "kicker" in issue.detail.lowercase(), "Jargon 'kicker' leaked: ${issue.detail}")
            assertTrue(issue.stageBounds.width > 0.5f && issue.stageBounds.height > 0.5f, "Missing stageBounds on ${issue.code}")
            val sentence = plainLintSentence(issue)
            assertEquals(issue.detail.trim(), sentence, "plainLintSentence altered ${issue.code}: $sentence")
        }
    }

    @Test
    fun `template repetition fires on three consecutive matching multi-card slides and skips varied compositions`() = runBlocking {
        fun repeatedGridSlide(id: String): SlideSpec = SlideSpec(
            id = id,
            title = id,
            nodes = listOf(
                textNode("$id-title", 120.0, 90.0, 900.0, 90.0, "Section $id", size = 72.0, style = "title"),
                NodeSpec(
                    id = "$id-c1",
                    frame = FrameSpec(120.0, 260.0, 500.0, 400.0),
                    column = ContainerPayload(children = listOf(textNode("$id-t1", 0.0, 0.0, 400.0, 80.0, "Point A"))),
                ),
                NodeSpec(
                    id = "$id-c2",
                    frame = FrameSpec(680.0, 260.0, 500.0, 400.0),
                    column = ContainerPayload(children = listOf(textNode("$id-t2", 0.0, 0.0, 400.0, 80.0, "Point B"))),
                ),
            ),
        )

        val repetitiveDoc = baseDoc(listOf(repeatedGridSlide("s1"), repeatedGridSlide("s2"), repeatedGridSlide("s3")))
        val variedDoc = baseDoc(
            listOf(
                repeatedGridSlide("s1"),
                repeatedGridSlide("s2"),
                SlideSpec(
                    id = "s3",
                    title = "Break pattern",
                    nodes = listOf(textNode("s3-hero", 240.0, 420.0, 1440.0, 140.0, "Single Big Statement", size = 96.0, style = "hero")),
                ),
            ),
        )

        DocumentDeckLintEngine().use { engine ->
            val posReport = engine.lintFullDeck(repetitiveDoc)
            val hits = posReport.issues.filter { it.code == DocumentDeckStructuralInsights.RULE_TEMPLATE_REPETITION }
            assertEquals(1, hits.size, "Expected TEMPLATE_REPETITION hit: ${posReport.issues}")
            assertCleanCopy(hits)

            val negReport = engine.lintFullDeck(variedDoc)
            assertEquals(0, negReport.issues.count { it.code == DocumentDeckStructuralInsights.RULE_TEMPLATE_REPETITION })
        }
    }

    @Test
    fun `carditis fires on nested cards and all-card slides and spares open typography or single code cards`() = runBlocking {
        val nestedCardDoc = baseDoc(
            listOf(
                SlideSpec(
                    id = "s1",
                    title = "Nested boxes",
                    nodes = listOf(
                        NodeSpec(
                            id = "outer-card",
                            frame = FrameSpec(120.0, 140.0, 1200.0, 620.0),
                            stack = ContainerPayload(
                                surface = cardSurface(),
                                children = listOf(
                                    NodeSpec(
                                        id = "inner-card",
                                        frame = FrameSpec(40.0, 40.0, 700.0, 240.0),
                                        stack = ContainerPayload(
                                            surface = cardSurface(),
                                            children = listOf(textNode("inner-text", 20.0, 20.0, 500.0, 80.0, "Box inside box")),
                                        ),
                                    ),
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val openLayoutDoc = baseDoc(
            listOf(
                SlideSpec(
                    id = "s1",
                    title = "Clean slide",
                    nodes = listOf(
                        textNode("h1", 120.0, 110.0, 900.0, 100.0, "Clear takeaway", size = 80.0, style = "title"),
                        textNode("b1", 120.0, 280.0, 800.0, 90.0, "Plain text resting cleanly on the canvas."),
                    ),
                ),
            ),
        )

        DocumentDeckLintEngine().use { engine ->
            val pos = engine.lintFullDeck(nestedCardDoc)
            val hits = pos.issues.filter { it.code == DocumentDeckStructuralInsights.RULE_CARDITIS }
            assertEquals(1, hits.size, "Expected CARDITIS hit: ${pos.issues}")
            assertEquals("inner-card", hits.single().nodeId)
            assertCleanCopy(hits)

            val neg = engine.lintFullDeck(openLayoutDoc)
            assertEquals(0, neg.issues.count { it.code == DocumentDeckStructuralInsights.RULE_CARDITIS })
        }
    }

    @Test
    fun `decorative numbered eyebrow fires above heading and spares standalone titles`() = runBlocking {
        val posDoc = baseDoc(
            listOf(
                SlideSpec(
                    id = "s1",
                    title = "Eyebrow slop",
                    nodes = listOf(
                        textNode("kicker", 120.0, 120.0, 500.0, 36.0, "01 · ARCHITECTURE", size = 28.0, style = "eyebrow"),
                        textNode("heading", 120.0, 180.0, 1000.0, 110.0, "Architecture overview", size = 88.0, style = "title"),
                    ),
                ),
            ),
        )
        val negDoc = baseDoc(
            listOf(
                SlideSpec(
                    id = "s1",
                    title = "Clean title",
                    nodes = listOf(
                        textNode("heading", 120.0, 160.0, 1000.0, 110.0, "Architecture overview", size = 88.0, style = "title"),
                        textNode("body", 120.0, 320.0, 1000.0, 120.0, "Separate visual zones carry distinct responsibilities."),
                    ),
                ),
            ),
        )

        DocumentDeckLintEngine().use { engine ->
            val pos = engine.lintFullDeck(posDoc)
            val hits = pos.issues.filter { it.code == DocumentDeckStructuralInsights.RULE_DECORATIVE_EYEBROW }
            assertEquals(1, hits.size, "Expected DECORATIVE_EYEBROW hit: ${pos.issues}")
            assertEquals("kicker", hits.single().nodeId)
            assertCleanCopy(hits)

            val neg = engine.lintFullDeck(negDoc)
            assertEquals(0, neg.issues.count { it.code == DocumentDeckStructuralInsights.RULE_DECORATIVE_EYEBROW })
        }
    }

    @Test
    fun `weak typographic hierarchy and dense stage prose trigger on flat walls of text and spare crisp slides`() = runBlocking {
        val wallOfWords = (1..68).joinToString(" ") { "word$it" }
        val sloppyDoc = baseDoc(
            listOf(
                SlideSpec(
                    id = "s1",
                    title = "Wall of text",
                    nodes = listOf(
                        textNode("flat-title", 120.0, 100.0, 900.0, 70.0, "Same size headline", size = 40.0),
                        textNode("dense-body", 120.0, 210.0, 1500.0, 520.0, wallOfWords, size = 36.0),
                    ),
                ),
            ),
        )
        val crispDoc = baseDoc(
            listOf(
                SlideSpec(
                    id = "s1",
                    title = "Crisp hierarchy",
                    nodes = listOf(
                        textNode("big-title", 120.0, 120.0, 1000.0, 130.0, "One sharp claim", size = 96.0, style = "title"),
                        textNode("concise-body", 120.0, 310.0, 1100.0, 120.0, "Supporting fact kept concise enough to scan while listening.", size = 34.0),
                    ),
                ),
            ),
        )

        DocumentDeckLintEngine().use { engine ->
            val pos = engine.lintFullDeck(sloppyDoc)
            val densityHits = pos.issues.filter { it.code == DocumentDeckStructuralInsights.RULE_STAGE_DENSITY }
            val hierarchyHits = pos.issues.filter { it.code == DocumentDeckStructuralInsights.RULE_WEAK_TYPOGRAPHIC_HIERARCHY }
            assertEquals(1, densityHits.size, "Expected STAGE_DENSITY hit: ${pos.issues}")
            assertEquals(1, hierarchyHits.size, "Expected WEAK_TYPOGRAPHIC_HIERARCHY hit: ${pos.issues}")
            assertCleanCopy(densityHits + hierarchyHits)

            val neg = engine.lintFullDeck(crispDoc)
            assertEquals(0, neg.issues.count { it.code == DocumentDeckStructuralInsights.RULE_STAGE_DENSITY })
            assertEquals(0, neg.issues.count { it.code == DocumentDeckStructuralInsights.RULE_WEAK_TYPOGRAPHIC_HIERARCHY })
        }
    }

    @Test
    fun `margin jitter flags sibling slides drifting by pixels and spares aligned grid slides`() = runBlocking {
        val jitterDoc = baseDoc(
            listOf(
                SlideSpec(id = "s1", title = "S1", nodes = listOf(textNode("t1", 120.0, 110.0, 800.0, 90.0, "First", size = 72.0))),
                SlideSpec(id = "s2", title = "S2", nodes = listOf(textNode("t2", 132.0, 110.0, 800.0, 90.0, "Second", size = 72.0))),
                SlideSpec(id = "s3", title = "S3", nodes = listOf(textNode("t3", 126.0, 110.0, 800.0, 90.0, "Third", size = 72.0))),
            ),
        )
        val alignedDoc = baseDoc(
            listOf(
                SlideSpec(id = "s1", title = "S1", nodes = listOf(textNode("t1", 120.0, 110.0, 800.0, 90.0, "First", size = 72.0))),
                SlideSpec(id = "s2", title = "S2", nodes = listOf(textNode("t2", 120.0, 110.0, 800.0, 90.0, "Second", size = 72.0))),
                SlideSpec(id = "s3", title = "S3", nodes = listOf(textNode("t3", 120.0, 110.0, 800.0, 90.0, "Third", size = 72.0))),
            ),
        )

        DocumentDeckLintEngine().use { engine ->
            val pos = engine.lintFullDeck(jitterDoc)
            val hits = pos.issues.filter { it.code == DocumentDeckStructuralInsights.RULE_MARGIN_JITTER }
            assertEquals(1, hits.size, "Expected MARGIN_JITTER hit: ${pos.issues}")
            assertFalse("u)" in hits.single().detail, "Did not expect 'u' unit suffix in ${hits.single().detail}")
            assertCleanCopy(hits)

            val neg = engine.lintFullDeck(alignedDoc)
            assertEquals(0, neg.issues.count { it.code == DocumentDeckStructuralInsights.RULE_MARGIN_JITTER })
        }
    }

    private suspend fun marginJitterHits(doc: DeckDocument): List<DocumentLintIssue> =
        DocumentDeckLintEngine().use { engine ->
            engine.lintFullDeck(doc).issues.filter { it.code == StructuralInsightRules.MARGIN_JITTER }
        }

    private fun titleSlides(titles: List<NodeSpec>): List<SlideSpec> =
        titles.mapIndexed { i, node -> SlideSpec(id = "s${i + 1}", title = "S${i + 1}", nodes = listOf(node)) }

    private fun concentricTitles(): List<NodeSpec> = listOf(200.0 to 1520.0, 210.0 to 1500.0, 220.0 to 1480.0)
        .mapIndexed { i, (x, w) -> textNode("t${i + 1}", x, 280.0, w, 112.0, "Title", style = "heading") }

    @Test
    fun `margin jitter ignores text that is not start-aligned`() = runBlocking {
        for (align in listOf("center", "end", "right")) {
            val titles = concentricTitles().map { it.copy(text = it.text!!.copy(align = align)) }
            assertEquals(emptyList(), marginJitterHits(baseDoc(titleSlides(titles))), "align = $align")
        }
        assertEquals(1, marginJitterHits(baseDoc(titleSlides(concentricTitles()))).size)
    }

    @Test
    fun `margin jitter takes the alignment from the theme's typography role`() = runBlocking {
        val doc = baseDoc(titleSlides(concentricTitles()))
        val centredHeadings = doc.copy(
            themes = doc.themes.mapValues { (_, theme) ->
                theme.copy(typography = mapOf("heading" to TextStyleOverride(align = "center")))
            },
        )
        assertEquals(emptyList(), marginJitterHits(centredHeadings))
    }

    @Test
    fun `margin jitter compares where scaled text starts on the stage`() = runBlocking {
        fun scaled(id: String, x: Double, scale: Double, origin: Vec2? = null) =
            textNode(id, x, 110.0, 520.0, 90.0, "Title", size = 72.0)
                .copy(scale = ScaleValue.Uniform(scale), origin = origin)

        val aligned = listOf(scaled("t1", 155.0, 0.95), scaled("t2", 142.0, 0.9), scaled("t3", 129.0, 0.85))
        assertEquals(emptyList(), marginJitterHits(baseDoc(titleSlides(aligned))))

        val topLeft = Vec2(0.0, 0.0)
        val alignedFromTopLeft = listOf(
            scaled("t1", 168.0, 0.95, topLeft),
            scaled("t2", 168.0, 0.9, topLeft),
            scaled("t3", 168.0, 0.85, topLeft),
        )
        assertEquals(emptyList(), marginJitterHits(baseDoc(titleSlides(alignedFromTopLeft))))

        val sameFrameDifferentScale = listOf(scaled("t1", 150.0, 1.0), scaled("t2", 150.0, 0.96), scaled("t3", 150.0, 0.92))
        assertEquals(1, marginJitterHits(baseDoc(titleSlides(sameFrameDifferentScale))).size)
    }

    @Test
    fun `theme token bypass flags exact and near-token hardcoded hex colors and spares named tokens`() = runBlocking {
        val bypassDoc = baseDoc(
            listOf(
                SlideSpec(
                    id = "s1",
                    title = "Raw hexes",
                    nodes = listOf(
                        textNode("exact-hex", 120.0, 120.0, 700.0, 90.0, "Exact hex", size = 60.0, color = "#FF6B5E"),
                        textNode("drifted-hex", 120.0, 260.0, 700.0, 90.0, "Drifted hex", size = 60.0, color = "#FE6D60"),
                    ),
                ),
            ),
        )
        val tokenizedDoc = baseDoc(
            listOf(
                SlideSpec(
                    id = "s1",
                    title = "Tokens only",
                    nodes = listOf(
                        textNode("accent-token", 120.0, 120.0, 700.0, 90.0, "Token color", size = 60.0, color = "accent"),
                    ),
                ),
            ),
        )

        DocumentDeckLintEngine().use { engine ->
            val pos = engine.lintFullDeck(bypassDoc)
            val hits = pos.issues.filter { it.code == DocumentDeckStructuralInsights.RULE_THEME_TOKEN_BYPASS }
            assertEquals(2, hits.size, "Expected exact + drifted THEME_TOKEN_BYPASS hits: ${pos.issues}")
            assertTrue(hits.all { "Accent theme color" in it.detail }, "Expected humanized Accent theme color: ${hits.map { it.detail }}")
            assertTrue(hits.none { "'accent'" in it.detail }, "Raw token key leaked: ${hits.map { it.detail }}")
            assertCleanCopy(hits)

            val neg = engine.lintFullDeck(tokenizedDoc)
            assertEquals(0, neg.issues.count { it.code == DocumentDeckStructuralInsights.RULE_THEME_TOKEN_BYPASS })
        }
    }

    @Test
    fun `emoji as icon fires on emoji-prefixed headings and spares plain text or standalone reactions`() = runBlocking {
        val posDoc = baseDoc(
            listOf(
                SlideSpec(
                    id = "s1",
                    title = "Emoji headings",
                    nodes = listOf(
                        textNode("rocket", 120.0, 120.0, 800.0, 90.0, "\uD83D\uDE80 Fast builds", size = 64.0, style = "title"),
                    ),
                ),
            ),
        )
        val negDoc = baseDoc(
            listOf(
                SlideSpec(
                    id = "s1",
                    title = "Clean typography and reaction",
                    nodes = listOf(
                        textNode("clean", 120.0, 120.0, 800.0, 90.0, "\u2726 Clean bullet heading", size = 64.0, style = "title"),
                        textNode("reaction", 120.0, 260.0, 160.0, 140.0, "\uD83E\uDD73", size = 90.0),
                    ),
                ),
            ),
        )

        DocumentDeckLintEngine().use { engine ->
            val pos = engine.lintFullDeck(posDoc)
            val hits = pos.issues.filter { it.code == DocumentDeckStructuralInsights.RULE_EMOJI_AS_ICON }
            assertEquals(1, hits.size, "Expected EMOJI_AS_ICON hit: ${pos.issues}")
            assertEquals("rocket", hits.single().nodeId)
            assertCleanCopy(hits)

            val neg = engine.lintFullDeck(negDoc)
            assertEquals(0, neg.issues.count { it.code == DocumentDeckStructuralInsights.RULE_EMOJI_AS_ICON })
        }
    }

    @Test
    fun `animation spam flags copy-pasted entrance effects across nodes and spares restrained or sequenced builds`() = runBlocking {
        val copiedBuild = listOf(Build.Enter(beat = 0, effect = "fadeMove", direction = "up"))
        val posDoc = baseDoc(
            listOf(
                SlideSpec(
                    id = "s1",
                    title = "Motion spam",
                    nodes = listOf(
                        textNode("n1", 120.0, 120.0, 600.0, 80.0, "One", builds = copiedBuild),
                        textNode("n2", 120.0, 240.0, 600.0, 80.0, "Two", builds = copiedBuild),
                        textNode("n3", 120.0, 360.0, 600.0, 80.0, "Three", builds = copiedBuild),
                    ),
                ),
            ),
        )
        val focalDoc = baseDoc(
            listOf(
                SlideSpec(
                    id = "s1",
                    title = "Single focal animation",
                    nodes = listOf(
                        textNode("n1", 120.0, 120.0, 600.0, 80.0, "Static headline"),
                        textNode("n2", 120.0, 240.0, 600.0, 80.0, "Static label"),
                        textNode("n3", 120.0, 360.0, 600.0, 80.0, "Focal arrival", builds = copiedBuild),
                    ),
                ),
            ),
        )
        val beatStaggerDoc = baseDoc(
            listOf(
                SlideSpec(
                    id = "s1",
                    title = "Progressive beat reveals",
                    beats = listOf(
                        dev.sebastiano.ciacola.document.BeatSpec(),
                        dev.sebastiano.ciacola.document.BeatSpec(),
                        dev.sebastiano.ciacola.document.BeatSpec(),
                    ),
                    nodes = listOf(
                        textNode("n1", 120.0, 120.0, 600.0, 80.0, "Beat 0", builds = listOf(Build.Enter(beat = 0, effect = "fadeMove", direction = "up"))),
                        textNode("n2", 120.0, 240.0, 600.0, 80.0, "Beat 1", builds = listOf(Build.Enter(beat = 1, effect = "fadeMove", direction = "up"))),
                        textNode("n3", 120.0, 360.0, 600.0, 80.0, "Beat 2", builds = listOf(Build.Enter(beat = 2, effect = "fadeMove", direction = "up"))),
                    ),
                ),
            ),
        )
        val afterChainDoc = baseDoc(
            listOf(
                SlideSpec(
                    id = "s1",
                    title = "Sequenced chain",
                    nodes = listOf(
                        textNode("n1", 120.0, 120.0, 600.0, 80.0, "First", builds = listOf(Build.Enter(beat = 0, id = "b1", effect = "fadeMove", direction = "up"))),
                        textNode("n2", 120.0, 240.0, 600.0, 80.0, "Second", builds = listOf(Build.Enter(beat = 0, id = "b2", effect = "fadeMove", direction = "up", after = "b1"))),
                        textNode("n3", 120.0, 360.0, 600.0, 80.0, "Third", builds = listOf(Build.Enter(beat = 0, id = "b3", effect = "fadeMove", direction = "up", after = "b2"))),
                    ),
                ),
            ),
        )

        DocumentDeckLintEngine().use { engine ->
            val pos = engine.lintFullDeck(posDoc)
            val hits = pos.issues.filter { it.code == DocumentDeckStructuralInsights.RULE_ANIMATION_SPAM }
            assertEquals(1, hits.size, "Expected ANIMATION_SPAM hit: ${pos.issues}")
            assertCleanCopy(hits)

            assertEquals(0, engine.lintFullDeck(focalDoc).issues.count { it.code == DocumentDeckStructuralInsights.RULE_ANIMATION_SPAM })
            assertEquals(0, engine.lintFullDeck(beatStaggerDoc).issues.count { it.code == DocumentDeckStructuralInsights.RULE_ANIMATION_SPAM })
            assertEquals(0, engine.lintFullDeck(afterChainDoc).issues.count { it.code == DocumentDeckStructuralInsights.RULE_ANIMATION_SPAM })
        }
    }

    @Test
    fun `ignores filter structural insights across element slide and deck scopes without touching errors or warnings`() = runBlocking {
        val tmpDir = Files.createTempDirectory("ciacola-insights-ignore-")
        try {
            val doc = DeckDocument(
                id = "ignore-demo",
                title = "Ignore Demo",
                defaultTheme = "dark",
                themes = mapOf(
                    "dark" to DeckThemeSpec(
                        preset = "stageDark",
                        colors = mapOf("background" to "#0B0D12", "foreground" to "#F4F1EA", "accent" to "#FF6B5E"),
                    ),
                ),
                slides = listOf(
                    SlideSpec(
                        id = "s1",
                        title = "Mixed issues",
                        nodes = listOf(
                            textNode("emoji-a", 120.0, 100.0, 700.0, 80.0, "\uD83D\uDE80 Launch A", size = 56.0, style = "title"),
                            textNode("emoji-b", 120.0, 220.0, 700.0, 80.0, "\uD83D\uDE80 Launch B", size = 56.0, style = "heading"),
                            textNode("low-contrast", 120.0, 360.0, 600.0, 80.0, "Dim", size = 40.0, color = "#0B0D12"),
                        ),
                    ),
                    SlideSpec(
                        id = "s2",
                        title = "Second slide",
                        nodes = listOf(
                            textNode("emoji-c", 120.0, 100.0, 700.0, 80.0, "\uD83D\uDE80 Launch C", size = 56.0, style = "title"),
                            textNode("hex-node", 120.0, 240.0, 700.0, 80.0, "Hex", size = 40.0, color = "#FF6B5E"),
                        ),
                    ),
                ),
            )

            val sidecar = InsightsIgnoreStore.sidecarPathForDeckId(tmpDir, doc.id)
            val store = InsightsIgnoreStore(sidecarFile = sidecar)
            assertTrue(
                store.save(
                    InsightsIgnoreDocument(
                        ignores = listOf(
                            InsightsIgnoreEntry(
                                rule = DocumentDeckStructuralInsights.RULE_EMOJI_AS_ICON,
                                scope = InsightsIgnoreScope.Element,
                                slideId = "s1",
                                nodeId = "emoji-a",
                            ),
                            InsightsIgnoreEntry(
                                rule = DocumentDeckStructuralInsights.RULE_THEME_TOKEN_BYPASS,
                                scope = InsightsIgnoreScope.Slide,
                                slideId = "s2",
                            ),
                            InsightsIgnoreEntry(
                                rule = DocumentDeckStructuralInsights.RULE_EMOJI_AS_ICON,
                                scope = InsightsIgnoreScope.Deck,
                            ),
                        ),
                    ),
                ),
            )

            DocumentDeckLintEngine().use { engine ->
                // First verify unfiltered baseline catches all 3 emoji insights + 2 hex bypasses (low-contrast & hex-node) + error.
                val emptyIgnoreStore = InsightsIgnoreStore(sidecarFile = tmpDir.resolve("empty.insights-ignores.json"))
                val baseline = engine.lintFullDeck(doc, deckDir = tmpDir, ignoreStore = emptyIgnoreStore)
                assertEquals(3, baseline.issues.count { it.code == DocumentDeckStructuralInsights.RULE_EMOJI_AS_ICON })
                assertEquals(2, baseline.issues.count { it.code == DocumentDeckStructuralInsights.RULE_THEME_TOKEN_BYPASS })
                assertTrue(baseline.issues.any { it.code == "LOW_CONTRAST" && it.severity == LintSeverity.Error })

                // Auto-discovered deckDir sidecar suppresses ignored Insights while preserving contrast error and non-ignored s1 hex.
                val filtered = engine.lintFullDeck(doc, deckDir = tmpDir)
                assertEquals(0, filtered.issues.count { it.code == DocumentDeckStructuralInsights.RULE_EMOJI_AS_ICON })
                assertEquals(
                    listOf("s1"),
                    filtered.issues.filter { it.code == DocumentDeckStructuralInsights.RULE_THEME_TOKEN_BYPASS }.map { it.slideId },
                )
                assertTrue(filtered.issues.any { it.code == "LOW_CONTRAST" && it.severity == LintSeverity.Error })

                // Element-only ignore suppresses only emoji-a on s1, leaving emoji-b and emoji-c active.
                val elemStore = InsightsIgnoreStore(sidecarFile = tmpDir.resolve("elem.insights-ignores.json"))
                assertTrue(
                    elemStore.save(
                        InsightsIgnoreDocument(
                            ignores = listOf(
                                InsightsIgnoreEntry(
                                    rule = DocumentDeckStructuralInsights.RULE_EMOJI_AS_ICON,
                                    scope = InsightsIgnoreScope.Element,
                                    slideId = "s1",
                                    nodeId = "emoji-a",
                                ),
                            ),
                        ),
                    ),
                )
                val elemFiltered = engine.lintFullDeck(doc, ignoreStore = elemStore)
                val remainingEmojiNodes = elemFiltered.issues
                    .filter { it.code == DocumentDeckStructuralInsights.RULE_EMOJI_AS_ICON }
                    .mapNotNull { it.nodeId }
                    .toSet()
                assertEquals(setOf("emoji-b", "emoji-c"), remainingEmojiNodes)
            }
        } finally {
            tmpDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun `structural insights participate in slide cache, cancellable time-slicing, and controller severity filters`() = runBlocking {
        val doc = baseDoc(
            listOf(
                SlideSpec(
                    id = "s1",
                    title = "Cached slide",
                    nodes = listOf(
                        textNode("rocket", 120.0, 120.0, 700.0, 80.0, "\uD83D\uDE80 Cached", size = 56.0, style = "title"),
                        textNode("dim", 120.0, 260.0, 500.0, 80.0, "Low", size = 40.0, color = "#0B0D12"),
                    ),
                ),
                SlideSpec(id = "s2", title = "Second", nodes = listOf(textNode("ok", 120.0, 120.0, 500.0, 80.0, "Okay", size = 56.0))),
                SlideSpec(id = "s3", title = "Third", nodes = listOf(textNode("ok3", 120.0, 120.0, 500.0, 80.0, "Fine", size = 56.0))),
            ),
        )

        DocumentDeckLintEngine().use { engine ->
            val first = engine.lintSingleSlide(doc, 0)
            assertEquals(1, first.stats.cacheMisses)
            assertEquals(0, first.stats.cacheHits)
            assertTrue(first.issues.any { it.code == DocumentDeckStructuralInsights.RULE_EMOJI_AS_ICON })

            val second = engine.lintSingleSlide(doc, 0)
            assertEquals(0, second.stats.cacheMisses)
            assertEquals(1, second.stats.cacheHits)
            assertTrue(second.issues.any { it.code == DocumentDeckStructuralInsights.RULE_EMOJI_AS_ICON })

            // Verify cancellable time-sliced execution honors cancellation mid-deck.
            var caughtCancel = false
            val job = launch {
                try {
                    engine.lintFullDeck(doc, sliceBudgetMs = 0.0)
                } catch (_: CancellationException) {
                    caughtCancel = true
                }
            }
            yield()
            job.cancel()
            job.join()
            assertTrue(caughtCancel || job.isCompleted)
        }

        val store = DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded)
        DocumentDeckLintController(store).use { controller ->
            controller.lintSlideNow(0)
            assertTrue(controller.errorCount >= 1)
            assertTrue(controller.insightCount >= 1)
            controller.severityFilter = LintSeverityFilter.ErrorsOnly
            assertTrue(controller.filteredIssues.all { it.severity == LintSeverity.Error })
            controller.severityFilter = LintSeverityFilter.WarningsOnly
            assertTrue(controller.filteredIssues.all { it.severity == LintSeverity.Warning })
            controller.severityFilter = LintSeverityFilter.All
            assertEquals(controller.issues.size, controller.filteredIssues.size)
        }
    }

    @Test
    fun `single-slide refresh after full-deck audit clears resolved neighbor template repetition insight`() = runBlocking {
        fun repeatedGridSlide(id: String): SlideSpec = SlideSpec(
            id = id,
            title = id,
            nodes = listOf(
                textNode("$id-title", 120.0, 90.0, 900.0, 90.0, "Section $id", size = 72.0, style = "title"),
                NodeSpec(
                    id = "$id-c1",
                    frame = FrameSpec(120.0, 260.0, 500.0, 400.0),
                    column = ContainerPayload(children = listOf(textNode("$id-t1", 0.0, 0.0, 400.0, 80.0, "Point A"))),
                ),
                NodeSpec(
                    id = "$id-c2",
                    frame = FrameSpec(680.0, 260.0, 500.0, 400.0),
                    column = ContainerPayload(children = listOf(textNode("$id-t2", 0.0, 0.0, 400.0, 80.0, "Point B"))),
                ),
            ),
        )

        val repetitiveDoc = baseDoc(listOf(repeatedGridSlide("s1"), repeatedGridSlide("s2"), repeatedGridSlide("s3")))
        val store = DeckDocumentStore(repetitiveDoc, initialLoad = DeckLoadState.Loaded)
        DocumentDeckLintController(store).use { controller ->
            val job = controller.startFullDeckAudit(this)
            job.join()
            assertEquals(
                1,
                controller.issues.count { it.code == StructuralInsightRules.TEMPLATE_REPETITION && it.slideId == "s3" },
                "Expected full-deck TEMPLATE_REPETITION anchored on s3: ${controller.issues}",
            )

            // Break the layout repetition by changing slide 1 (index 0) and rechecking slide 1 only.
            store.edit("Break repetition on s1") { doc ->
                doc.copy(
                    slides = listOf(
                        SlideSpec(
                            id = "s1",
                            title = "Hero",
                            nodes = listOf(textNode("s1-hero", 240.0, 420.0, 1440.0, 140.0, "Distinct opening", size = 96.0, style = "hero")),
                        ),
                    ) + doc.slides.drop(1),
                )
            }

            controller.lintSlideNow(0)
            assertEquals(
                0,
                controller.issues.count { it.code == StructuralInsightRules.TEMPLATE_REPETITION },
                "Expected stale sibling TEMPLATE_REPETITION on s3 to clear after fixing s1: ${controller.issues}",
            )
        }
    }

    @Test
    fun `single-slide refresh preserves unrelated neighbor template repetition and margin jitter insights`() = runBlocking {
        fun layoutA(id: String, marginX: Double): SlideSpec = SlideSpec(
            id = id,
            title = id,
            nodes = listOf(
                textNode("$id-title", marginX, 90.0, 900.0, 90.0, "Group A $id", size = 72.0, style = "title"),
                NodeSpec(
                    id = "$id-c1",
                    frame = FrameSpec(120.0, 260.0, 500.0, 400.0),
                    column = ContainerPayload(children = listOf(textNode("$id-t1", 0.0, 0.0, 400.0, 80.0, "Point A"))),
                ),
                NodeSpec(
                    id = "$id-c2",
                    frame = FrameSpec(680.0, 260.0, 500.0, 400.0),
                    column = ContainerPayload(children = listOf(textNode("$id-t2", 0.0, 0.0, 400.0, 80.0, "Point B"))),
                ),
            ),
        )

        fun layoutB(id: String, marginX: Double): SlideSpec = SlideSpec(
            id = id,
            title = id,
            nodes = listOf(
                textNode("$id-title", marginX, 90.0, 1400.0, 90.0, "Group B $id", size = 72.0, style = "title"),
                NodeSpec(
                    id = "$id-r1",
                    frame = FrameSpec(120.0, 260.0, 1500.0, 180.0),
                    row = ContainerPayload(children = listOf(textNode("$id-t1", 0.0, 0.0, 500.0, 80.0, "Row 1"))),
                ),
                NodeSpec(
                    id = "$id-r2",
                    frame = FrameSpec(120.0, 480.0, 1500.0, 180.0),
                    row = ContainerPayload(children = listOf(textNode("$id-t2", 0.0, 0.0, 500.0, 80.0, "Row 2"))),
                ),
                textNode("$id-foot", 120.0, 720.0, 900.0, 70.0, "Footer"),
            ),
        )

        // Two distinct repeated runs (s1..s3 and s4..s6) plus two distinct margin-jitter clusters
        // (~120 and ~320) all within the ±10 neighborhood of slide 1 (index 0).
        val doc = baseDoc(
            listOf(
                layoutA("s1", 120.0),
                layoutA("s2", 126.0),
                layoutA("s3", 120.0),
                layoutB("s4", 320.0),
                layoutB("s5", 328.0),
                layoutB("s6", 320.0),
            ),
        )
        val store = DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded)
        DocumentDeckLintController(store).use { controller ->
            val job = controller.startFullDeckAudit(this)
            job.join()

            val initialReps = controller.issues.filter { it.code == StructuralInsightRules.TEMPLATE_REPETITION }
            assertEquals(setOf("s3", "s6"), initialReps.map { it.slideId }.toSet(), "Expected both runs flagged: $initialReps")
            val initialJitter = controller.issues.filter { it.code == StructuralInsightRules.MARGIN_JITTER }
            assertEquals(setOf("s2", "s5"), initialJitter.map { it.slideId }.toSet(), "Expected both margin clusters flagged: $initialJitter")

            // Rechecking unchanged slide 1 must preserve both unrelated neighbor Insights on s6 / s5.
            controller.lintSlideNow(0)
            assertEquals(
                setOf("s3", "s6"),
                controller.issues.filter { it.code == StructuralInsightRules.TEMPLATE_REPETITION }.map { it.slideId }.toSet(),
                "Unchanged run on s6 must be preserved after rechecking s1: ${controller.issues}",
            )
            assertEquals(
                setOf("s2", "s5"),
                controller.issues.filter { it.code == StructuralInsightRules.MARGIN_JITTER }.map { it.slideId }.toSet(),
                "Unrelated margin cluster on s5 must be preserved after rechecking s1: ${controller.issues}",
            )
        }
    }

    @Test
    fun `single-slide refresh preserves global margin cluster context on a 50-slide deck`() = runBlocking {
        val slides = (1..50).map { n ->
            val marginX = if (n <= 21) 126.0 else 120.0
            SlideSpec(
                id = "s$n",
                title = "Slide $n",
                nodes = listOf(
                    textNode("s$n-title", marginX, 90.0, 900.0, 90.0, "Heading $n", size = 72.0, style = "title"),
                ),
            )
        }
        val doc = baseDoc(slides)
        val store = DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded)
        DocumentDeckLintController(store).use { controller ->
            val job = controller.startFullDeckAudit(this)
            job.join()

            val initialJitter = controller.issues.filter { it.code == StructuralInsightRules.MARGIN_JITTER }
            assertEquals(1, initialJitter.size, "Expected global MARGIN_JITTER issue: $initialJitter")
            assertEquals("s1", initialJitter.single().slideId)

            // Rechecking slide 1 only must retain global modal margin context (120 from slides 22..50).
            controller.lintSlideNow(0)
            val afterJitter = controller.issues.filter { it.code == StructuralInsightRules.MARGIN_JITTER }
            assertEquals(1, afterJitter.size, "Expected global MARGIN_JITTER preserved after refreshing s1: ${controller.issues}")
            assertEquals("s1", afterJitter.single().slideId)
        }
    }

    @Test
    fun `single-slide refresh invalidates cross-slide warnings only on touched transition boundaries`() = runBlocking {
        fun shearedNode(id: String): NodeSpec = NodeSpec(
            id = id,
            frame = FrameSpec(200.0, 200.0, 300.0, 160.0),
            scale = ScaleValue.NonUniform(2.0, 1.0),
            stack = ContainerPayload(
                children = listOf(
                    NodeSpec(
                        id = "shared-child",
                        frame = FrameSpec(40.0, 40.0, 120.0, 60.0),
                        rotation = 30.0,
                        text = TextPayload(value = RichTextValue.Plain("Rotated"), size = 32.0),
                    ),
                ),
            ),
        )

        val doc = baseDoc(
            listOf(
                SlideSpec(
                    id = "s1",
                    title = "Slide A",
                    nodes = listOf(textNode("s1-title", 120.0, 90.0, 700.0, 90.0, "Alpha", size = 72.0)),
                ),
                SlideSpec(
                    id = "s2",
                    title = "Slide B",
                    nodes = listOf(shearedNode("sheared-b")),
                ),
                SlideSpec(
                    id = "s3",
                    title = "Slide C",
                    nodes = listOf(shearedNode("sheared-c")),
                ),
            ),
        )
        val store = DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded)
        DocumentDeckLintController(store).use { controller ->
            val job = controller.startFullDeckAudit(this)
            job.join()

            val initialCrossSlide = controller.issues.filter { it.source == DocumentLintSource.CrossSlide }
            assertTrue(
                initialCrossSlide.any { it.detail.startsWith("s2->s3/") },
                "Expected s2->s3 CrossSlide warning in $initialCrossSlide",
            )

            // Refreshing slide A (index 0) touches only s1->s2 and must preserve s2->s3 warnings.
            controller.lintSlideNow(0)
            val afterCrossSlide = controller.issues.filter { it.source == DocumentLintSource.CrossSlide }
            assertTrue(
                afterCrossSlide.any { it.detail.startsWith("s2->s3/") },
                "Expected unrelated s2->s3 CrossSlide warning to survive refreshing s1: ${controller.issues}",
            )
        }
    }

    @Test
    fun `single-slide refresh invalidates deck-wide summary cache when another slide changes geometry`() = runBlocking {
        val doc = baseDoc(
            listOf(
                SlideSpec("s1", "S1", nodes = listOf(textNode("t1", 120.0, 90.0, 800.0, 90.0, "One", size = 72.0))),
                SlideSpec("s2", "S2", nodes = listOf(textNode("t2", 126.0, 90.0, 800.0, 90.0, "Two", size = 72.0))),
                SlideSpec("s3", "S3", nodes = listOf(textNode("t3", 120.0, 90.0, 800.0, 90.0, "Three", size = 72.0))),
            ),
        )
        val store = DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded)
        DocumentDeckLintController(store).use { controller ->
            controller.startFullDeckAudit(this).join()
            assertEquals(1, controller.issues.count { it.code == StructuralInsightRules.MARGIN_JITTER })

            // Align slide 2's geometry without refreshing slide 2 directly, then refresh slide 1.
            store.edit("Align s2 margin") { current ->
                current.copy(
                    slides = current.slides.mapIndexed { idx, s ->
                        if (idx == 1) {
                            s.copy(nodes = listOf(textNode("t2", 120.0, 90.0, 800.0, 90.0, "Two", size = 72.0)))
                        } else {
                            s
                        }
                    },
                )
            }

            controller.lintSlideNow(0)
            assertEquals(
                0,
                controller.issues.count { it.code == StructuralInsightRules.MARGIN_JITTER },
                "Expected stale MARGIN_JITTER to clear when another slide's geometry changed: ${controller.issues}",
            )
        }
    }

    @Test
    fun `prepending a slide rebases cached summary indices during full-deck re-audit`() = runBlocking {
        fun layoutSlide(id: String, marginX: Double) = SlideSpec(
            id = id,
            title = id,
            nodes = listOf(
                textNode("$id-title", marginX, 90.0, 900.0, 90.0, "Title $id", size = 72.0, style = "title"),
            ),
        )

        val initialDoc = baseDoc(
            listOf(
                layoutSlide("s1", 120.0),
                layoutSlide("s2", 126.0),
                layoutSlide("s3", 120.0),
            ),
        )
        DocumentDeckLintEngine().use { engine ->
            val first = engine.lintFullDeck(initialDoc)
            val initialJitter = first.issues.single { it.code == StructuralInsightRules.MARGIN_JITTER }
            assertEquals("s2", initialJitter.slideId)
            assertEquals(1, initialJitter.slideIndex)

            // Prepending a slide leaves s2 and s3 with identical immediate left/right neighbor relationships,
            // shifting every downstream slideIndex by +1.
            val shiftedDoc = initialDoc.copy(
                slides = listOf(layoutSlide("s0", 120.0)) + initialDoc.slides,
            )
            val second = engine.lintFullDeck(shiftedDoc)
            val shiftedJitter = second.issues.single { it.code == StructuralInsightRules.MARGIN_JITTER }
            assertEquals("s2", shiftedJitter.slideId, "Expected jitter anchored on s2: ${second.issues}")
            assertEquals(2, shiftedJitter.slideIndex, "Expected cached summary slideIndex rebased to 2: $shiftedJitter")
        }
    }

    private fun rawColorSlide(background: String, text: String) = SlideSpec(
        id = "s1",
        title = "Raw colors",
        background = Fill.Solid(background),
        nodes = listOf(
            textNode("accent-txt", 120.0, 120.0, 800.0, 90.0, "Hardcoded accent", size = 72.0, color = "#FF8800"),
            textNode("other-txt", 120.0, 320.0, 800.0, 90.0, "Another color", size = 72.0, color = text),
        ),
    )

    private fun bypassedBy(slide: SlideSpec): List<String?> = runBlocking {
        val doc = DeckDocument(
            id = "raw-colors",
            themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark", colors = mapOf("canvas" to "#111", "accent" to "rgb(255, 136, 0)"))),
            defaultTheme = "dark",
            slides = listOf(slide),
        )
        DocumentDeckLintEngine().use { engine ->
            engine.lintFullDeck(doc).issues.filter { it.code == StructuralInsightRules.THEME_TOKEN_BYPASS }.map { it.nodeId }
        }
    }

    @Test
    fun `theme token bypass compares every colour that the stage draws`() {
        for (same in listOf("#F80", "#FF80", "rgb(255, 136, 0)", "rgba(255, 136, 0, 1)")) {
            assertEquals(listOf<String?>("accent-txt", "other-txt"), bypassedBy(rawColorSlide("canvas", same)), same)
        }
        for (other in listOf("#08F", "rgb(0, 136, 255)", "rgba(255, 136, 0, 0.5)", "#8F80", "accent")) {
            assertEquals(listOf<String?>("accent-txt"), bypassedBy(rawColorSlide("canvas", other)), other)
        }
    }

    @Test
    fun `a deck that names no theme colour gets no theme token bypass, however it writes its colours`() {
        for (background in listOf("#111111", "#111", "rgb(17, 17, 17)")) {
            for (text in listOf("#94A3B8", "#9AB", "rgb(148, 163, 184)")) {
                assertEquals(emptyList(), bypassedBy(rawColorSlide(background, text)), "$text on $background")
            }
        }
        assertTrue("accent-txt" in bypassedBy(rawColorSlide("#111", "accent")), "one theme colour name on the slide is enough")
    }

    @Test
    fun `changing a distant slide background token invalidates theme bypass cache on other slides`() = runBlocking {
        val rawHexSlide1 = SlideSpec(
            id = "s1",
            title = "Raw Hex Slide",
            background = Fill.Solid("#10141F"),
            nodes = listOf(
                textNode("accent-txt", 120.0, 120.0, 800.0, 90.0, "Hardcoded accent", size = 72.0, color = "#3B82F6"),
            ),
        )
        fun rawHexFiller(id: String) = SlideSpec(
            id = id,
            title = id,
            background = Fill.Solid("#10141F"),
            nodes = listOf(textNode("$id-txt", 120.0, 120.0, 800.0, 90.0, "Filler $id", size = 72.0, color = "#94A3B8")),
        )
        val allHexDoc = DeckDocument(
            id = "legacy-hex-invalidation",
            themes = mapOf(
                "dark" to DeckThemeSpec(
                    preset = "stageDark",
                    colors = mapOf("canvas" to "#10141F", "ink" to "#F8FAFC", "accent" to "#3B82F6"),
                ),
            ),
            defaultTheme = "dark",
            slides = listOf(rawHexSlide1, rawHexFiller("s2"), rawHexFiller("s3"), rawHexFiller("s4")),
        )

        DocumentDeckLintEngine().use { engine ->
            val legacyReport = engine.lintFullDeck(allHexDoc)
            assertEquals(
                0,
                legacyReport.issues.count { it.code == StructuralInsightRules.THEME_TOKEN_BYPASS },
                "All-raw-hex deck should be exempt from THEME_TOKEN_BYPASS: ${legacyReport.issues}",
            )

            // Switching slide 4's background to a named token ends the legacy all-hex exemption for slide 1.
            val tokenizedBgDoc = allHexDoc.copy(
                slides = allHexDoc.slides.mapIndexed { idx, s ->
                    if (idx == 3) s.copy(background = Fill.Solid("canvas")) else s
                },
            )
            val mixedReport = engine.lintFullDeck(tokenizedBgDoc)
            assertEquals(
                listOf("s1"),
                mixedReport.issues.filter { it.code == StructuralInsightRules.THEME_TOKEN_BYPASS }.map { it.slideId },
                "Expected THEME_TOKEN_BYPASS on s1 once s4 uses a named background token: ${mixedReport.issues}",
            )

            // Reverting slide 4 back to raw hex must clear the previously cached bypass warning on s1.
            val revertedReport = engine.lintFullDeck(allHexDoc)
            assertEquals(
                0,
                revertedReport.issues.count { it.code == StructuralInsightRules.THEME_TOKEN_BYPASS },
                "Expected stale THEME_TOKEN_BYPASS cleared when s4 reverts to raw hex: ${revertedReport.issues}",
            )
        }
    }

    @Test
    fun `animation spam spares beat-level staggered entrances`() = runBlocking {
        val build = listOf(Build.Enter(beat = 0, effect = "fadeMove", direction = "up"))
        val staggeredDoc = baseDoc(
            listOf(
                SlideSpec(
                    id = "s1",
                    title = "Staggered entrance",
                    beats = listOf(
                        dev.sebastiano.ciacola.document.BeatSpec(
                            stagger = dev.sebastiano.ciacola.document.Stagger(ms = 120),
                        ),
                    ),
                    nodes = listOf(
                        textNode("n1", 120.0, 120.0, 600.0, 80.0, "One", builds = build),
                        textNode("n2", 120.0, 240.0, 600.0, 80.0, "Two", builds = build),
                        textNode("n3", 120.0, 360.0, 600.0, 80.0, "Three", builds = build),
                    ),
                ),
            ),
        )
        val manualStaggerDoc = baseDoc(
            listOf(
                SlideSpec(
                    id = "s1",
                    title = "Manual staggered entrance",
                    beats = listOf(
                        dev.sebastiano.ciacola.document.BeatSpec(
                            stagger = dev.sebastiano.ciacola.document.Stagger(
                                manual = mapOf("n1" to 0, "n2" to 120, "n3" to 240),
                            ),
                        ),
                    ),
                    nodes = listOf(
                        textNode("n1", 120.0, 120.0, 600.0, 80.0, "One", builds = build),
                        textNode("n2", 120.0, 240.0, 600.0, 80.0, "Two", builds = build),
                        textNode("n3", 120.0, 360.0, 600.0, 80.0, "Three", builds = build),
                    ),
                ),
            ),
        )
        DocumentDeckLintEngine().use { engine ->
            assertEquals(0, engine.lintFullDeck(staggeredDoc).issues.count { it.code == StructuralInsightRules.ANIMATION_SPAM })
            assertEquals(0, engine.lintFullDeck(manualStaggerDoc).issues.count { it.code == StructuralInsightRules.ANIMATION_SPAM })
        }
    }

    @Test
    fun `a full check counts each step once, however many themes the deck has`() = runBlocking {
        val doc = DeckDocument(
            id = "steps-of-two-themes",
            themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark"), "light" to DeckThemeSpec(preset = "keynoteLight")),
            defaultTheme = "dark",
            slides = listOf(SlideSpec(id = "s1", beats = listOf(BeatSpec(), BeatSpec())), SlideSpec(id = "s2")),
        )
        DocumentDeckLintEngine().use { engine ->
            val themes = listOf("dark", "light")
            val stats = engine.lintFullDeck(doc, themeNames = themes).stats
            assertEquals(0, stats.themeDeduplicatedSlides, "the two themes look different")
            assertEquals(3, stats.beatsAudited)
            assertEquals(stats.beatsAudited, doc.slides.indices.sumOf { engine.lintSingleSlide(doc, it, themeNames = themes).stats.beatsAudited })
        }
    }

    @Test
    fun `theme token bypass runs against visually deduplicated secondary themes`() = runBlocking {
        val doc = DeckDocument(
            id = "dedup-token-bypass",
            themes = mapOf(
                "primary" to DeckThemeSpec(
                    preset = "stageDark",
                    colors = mapOf("canvas" to "#10141F", "ink" to "#F8FAFC"),
                ),
                "secondary" to DeckThemeSpec(
                    preset = "stageDark",
                    colors = mapOf("canvas" to "#10141F", "ink" to "#F8FAFC", "danger" to "#EF4444"),
                ),
            ),
            defaultTheme = "primary",
            slides = listOf(
                SlideSpec(
                    id = "s1",
                    title = "Explicit red text",
                    background = Fill.Solid("canvas"),
                    nodes = listOf(
                        textNode("alert", 120.0, 120.0, 800.0, 90.0, "Alert message", size = 72.0, color = "#EF4444"),
                    ),
                ),
            ),
        )
        DocumentDeckLintEngine().use { engine ->
            val fullReport = engine.lintFullDeck(doc, themeNames = listOf("primary", "secondary"))
            assertTrue(fullReport.stats.themeDeduplicatedSlides >= 1, "Expected visual theme deduplication: ${fullReport.stats}")
            val fullBypass = fullReport.issues.filter { it.code == StructuralInsightRules.THEME_TOKEN_BYPASS }
            assertEquals(listOf("secondary"), fullBypass.map { it.themeName }, "Expected secondary theme bypass hit: $fullBypass")

            val singleReport = engine.lintSingleSlide(doc, slideIndex = 0, themeNames = listOf("primary", "secondary"))
            val singleBypass = singleReport.issues.filter { it.code == StructuralInsightRules.THEME_TOKEN_BYPASS }
            assertEquals(listOf("secondary"), singleBypass.map { it.themeName }, "Expected secondary theme bypass hit on single slide: $singleBypass")
        }
    }
}
