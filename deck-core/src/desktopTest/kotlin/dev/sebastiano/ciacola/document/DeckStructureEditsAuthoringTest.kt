package dev.sebastiano.ciacola.document

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

class DeckStructureEditsAuthoringTest {

    private fun sampleDocument(): DeckDocument = DeckDocument(
        id = "edits-authoring-test",
        title = "Edits Authoring Test",
        stage = StageSize(1920, 1080),
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
        defaultTheme = "dark",
        slides = listOf(
            SlideSpec(
                id = "s0",
                title = "First",
                beats = listOf(BeatSpec(), BeatSpec(), BeatSpec()),
                nodes = listOf(
                    NodeSpec(
                        id = "title",
                        frame = FrameSpec(100.0, 100.0, 600.0, 100.0),
                        text = TextPayload(value = RichTextValue.Plain("Title"), style = "title"),
                        builds = listOf(
                            Build.Enter(beat = 0, id = "in", effect = "dissolve", durationMs = 400),
                            Build.Exit(beat = 2, id = "out", effect = "dissolve", durationMs = 400),
                        ),
                    ),
                    NodeSpec(
                        id = "card",
                        match = "hero-card",
                        frame = FrameSpec(200.0, 260.0, 400.0, 200.0),
                        stack = ContainerPayload(
                            children = listOf(
                                NodeSpec(
                                    id = "card-label",
                                    text = TextPayload(value = RichTextValue.Plain("Card")),
                                    builds = listOf(
                                        Build.Enter(beat = 0, id = "lbl-in", effect = "appear", after = "title"),
                                    ),
                                ),
                            ),
                        ),
                    ),
                    NodeSpec(
                        id = "badge",
                        frame = FrameSpec(800.0, 260.0, 120.0, 120.0),
                        shape = ShapePayload(geometry = ShapeGeometry.Ellipse, fill = Fill.Solid("accent")),
                    ),
                ),
            ),
            SlideSpec(
                id = "s1",
                title = "Second",
                beats = listOf(BeatSpec()),
                nodes = emptyList(),
            ),
        ),
    )

    @Test
    fun addAndDuplicateBuildWithUndoRedo() {
        val store = DeckDocumentStore(sampleDocument(), initialLoad = DeckLoadState.Loaded)

        // addBuild inserts in beat order (beat 1 goes between beat 0 and beat 2).
        var addedIdx = -1
        assertTrue(
            store.edit("Add emphasis") { doc ->
                val (next, idx) = DeckStructureEdits.addBuildWithIndex(
                    document = doc,
                    slideId = "s0",
                    nodeId = "title",
                    build = Build.Emphasis(beat = 1, effect = "jiggle", durationMs = 500),
                )
                addedIdx = idx
                next
            },
        )
        assertEquals(1, addedIdx)
        val buildsAfterAdd = store.document.slides[0].nodes.first { it.id == "title" }.builds
        assertEquals(listOf(0, 1, 2), buildsAfterAdd.map { it.beat })
        assertTrue(buildsAfterAdd[1] is Build.Emphasis)

        // duplicateBuild copies at index + 1 with id/after cleared.
        var dupIdx = -1
        assertTrue(
            store.edit("Duplicate build") { doc ->
                val (next, idx) = DeckStructureEdits.duplicateBuildWithIndex(doc, "s0", "title", buildIndex = 0)
                dupIdx = idx
                next
            },
        )
        assertEquals(1, dupIdx)
        val buildsAfterDup = store.document.slides[0].nodes.first { it.id == "title" }.builds
        assertEquals(4, buildsAfterDup.size)
        assertNull(buildsAfterDup[1].id)
        assertNull(buildsAfterDup[1].after)
        assertEquals("dissolve", (buildsAfterDup[1] as Build.Enter).effect)

        // A move to another beat is rejected.
        assertFailsWith<IllegalArgumentException> {
            DeckStructureEdits.moveBuild(store.document, "s0", "title", fromIndex = 1, toIndex = 2)
        }

        // Undo / Redo round-trip restores exact snapshots.
        assertTrue(store.canUndo)
        store.undo()
        assertEquals(3, store.document.slides[0].nodes.first { it.id == "title" }.builds.size)
        assertTrue(store.canUndo)
        store.undo()
        assertEquals(2, store.document.slides[0].nodes.first { it.id == "title" }.builds.size)
        assertTrue(store.canRedo)
        store.redo()
        assertEquals(3, store.document.slides[0].nodes.first { it.id == "title" }.builds.size)
    }

    @Test
    fun addBuildRejectsOutOfBoundsBeat() {
        val doc = sampleDocument()
        assertFailsWith<IllegalArgumentException> {
            DeckStructureEdits.addBuild(doc, "s1", "missing", Build.Enter(beat = 3, effect = "dissolve"))
        }
    }

    @Test
    fun duplicateNodeClonesSubtreeWithFreshIdsClearsMatchAndOffsetsFrame() {
        val store = DeckDocumentStore(sampleDocument(), initialLoad = DeckLoadState.Loaded)
        var newId = ""
        assertTrue(
            store.edit("Duplicate container") { doc ->
                val (next, id) = DeckStructureEdits.duplicateNode(doc, "s0", "card", offsetX = 24.0, offsetY = 24.0)
                newId = id
                next
            },
        )
        val slide = store.document.slides[0]
        assertEquals(4, slide.nodes.size)
        assertEquals("card", slide.nodes[1].id)
        assertEquals(newId, slide.nodes[2].id)
        assertNotEquals("card", newId)
        val dup = slide.nodes[2]
        assertNull(dup.match, "Duplicate must clear Magic Move match key")
        assertEquals(FrameSpec(224.0, 284.0, 400.0, 200.0), dup.frame)
        val dupChild = dup.children.single()
        assertNotEquals("card-label", dupChild.id)
        assertEquals("title", dupChild.builds.single().after)

        val issues = DeckDocumentCodec.validate(store.document).filter { it.severity == IssueSeverity.LintError || it.severity == IssueSeverity.LoadError }
        assertTrue(issues.isEmpty(), "Duplicated node document must validate cleanly: $issues")

        // Passing both a container and its descendant must duplicate the container once (never 4 children).
        var dupIds: List<String> = emptyList()
        val dedupedDoc = DeckStructureEdits.duplicateNodes(
            store.document,
            "s0",
            listOf("card", "card-label"),
        ).also { (_, ids) -> dupIds = ids }.first
        assertEquals(1, dupIds.size)
        val slideAfterDoubleCheck = dedupedDoc.slides[0]
        assertEquals(1, slideAfterDoubleCheck.nodes.first { it.id == "card" }.children.size)
        assertEquals(1, slideAfterDoubleCheck.nodes.first { it.id == dupIds.single() }.children.size)

        assertTrue(store.canUndo)
        store.undo()
        assertEquals(3, store.document.slides[0].nodes.size)
        assertTrue(store.canRedo)
        store.redo()
        assertEquals(4, store.document.slides[0].nodes.size)
    }

    /** Inserts [count] elements of [kind] on the empty slide, at ([x], [y]) or without a point, and gives their positions. */
    private fun insertInARow(kind: InsertElementKind, count: Int, stage: StageSize, x: Double? = null, y: Double? = null): List<Vec2?> {
        val doc = (1..count).fold(sampleDocument().copy(stage = stage)) { doc, _ ->
            DeckStructureEdits.insertNode(doc, "s1", kind, centerX = x, centerY = y, imageSrc = "assets/hero.png").first
        }
        return doc.slides[1].nodes.map { it.frame.explicitPosition }
    }

    @Test
    fun elementsInsertedInARowWithoutAPointDoNotCoverEachOther() {
        val stage = StageSize(1920, 1080)
        for (kind in InsertElementKind.entries) {
            val places = insertInARow(kind, 3, stage)
            val first = checkNotNull(places.first())
            assertEquals(listOf<Vec2?>(first, Vec2(first.x + 24.0, first.y + 24.0), Vec2(first.x + 48.0, first.y + 48.0)), places, "$kind")
        }
    }

    @Test
    fun elementsInsertedInARowStayOnTheStage() {
        // A shape is 180 high, so only one shift leaves it on the stage. After that, it goes to the center again.
        val places = insertInARow(InsertElementKind.Shape, 4, StageSize(800, 260))
        assertEquals(listOf<Vec2?>(Vec2(260.0, 40.0), Vec2(284.0, 64.0), Vec2(260.0, 40.0), Vec2(260.0, 40.0)), places)
    }

    @Test
    fun anElementInsertedAtAPointStaysThereAlsoOnAnotherElement() {
        val places = insertInARow(InsertElementKind.Shape, 2, StageSize(1920, 1080), x = 500.0, y = 400.0)
        assertEquals(listOf<Vec2?>(Vec2(360.0, 310.0), Vec2(360.0, 310.0)), places)
    }

    @Test
    fun aNewImageHasTheProportionsOfItsPictureAndFitsTheStage() {
        fun frame(aspect: Double?, stage: StageSize = StageSize()): FrameSpec? {
            val (document, id) = DeckStructureEdits.insertNode(
                sampleDocument().copy(stage = stage),
                "s1",
                InsertElementKind.Image,
                imageSrc = "hero.png",
                imageAspect = aspect,
            )
            return document.slides.first { it.id == "s1" }.nodes.first { it.id == id }.frame
        }

        assertEquals(FrameSpec(720.0, 405.0, 480.0, 270.0), frame(16.0 / 9.0))
        assertEquals(FrameSpec(840.0, 300.0, 240.0, 480.0), frame(0.5))
        assertEquals(FrameSpec(720.0, 380.0, 480.0, 320.0), frame(null), "the proportions are not known")
        assertEquals(FrameSpec(720.0, 380.0, 480.0, 320.0), frame(Double.NaN))
        assertEquals(FrameSpec(200.0, 0.0, 80.0, 160.0), frame(0.5, StageSize(480, 160)))
    }

    @Test
    fun insertNodeCreatesValidTextShapeAndImageWithUniqueIds() {
        val store = DeckDocumentStore(sampleDocument(), initialLoad = DeckLoadState.Loaded)
        // Image insertion requires an explicit non-blank asset path (never hardcoded missing image.png).
        assertFailsWith<IllegalArgumentException> {
            DeckStructureEdits.insertNode(store.document, "s1", InsertElementKind.Image)
        }
        val ids = mutableListOf<String>()
        for (kind in InsertElementKind.entries) {
            assertTrue(
                store.edit("Insert $kind") { doc ->
                    val (next, id) = DeckStructureEdits.insertNode(
                        doc,
                        "s1",
                        kind,
                        imageSrc = if (kind == InsertElementKind.Image) "assets/hero.png" else null,
                    )
                    ids += id
                    next
                },
            )
        }
        assertEquals(3, ids.distinct().size)
        val s1 = store.document.slides[1]
        assertEquals(3, s1.nodes.size)
        assertTrue(s1.nodes[0].text != null)
        assertTrue(s1.nodes[1].shape != null)
        assertEquals("assets/hero.png", s1.nodes[2].image?.src)

        // Centered on 1920x1080 stage.
        assertEquals(FrameSpec(720.0, 500.0, 480.0), s1.nodes[0].frame, "a new text box stores no height")
        assertTrue(s1.nodes[0].text?.isTextBox == true, "new text is a text box")
        assertEquals(FrameSpec(820.0, 450.0, 280.0, 180.0), s1.nodes[1].frame)
        assertEquals(FrameSpec(720.0, 380.0, 480.0, 320.0), s1.nodes[2].frame)

        val issues = DeckDocumentCodec.validate(
            store.document,
            assetExists = { src -> src == "assets/hero.png" },
        ).filter { it.severity == IssueSeverity.LintError || it.severity == IssueSeverity.LoadError }
        assertTrue(issues.isEmpty(), "Inserted elements must pass validation with real assetExists: $issues")

        repeat(3) {
            assertTrue(store.canUndo)
            store.undo()
        }
        assertTrue(store.document.slides[1].nodes.isEmpty())
        repeat(3) {
            assertTrue(store.canRedo)
            store.redo()
        }
        assertEquals(3, store.document.slides[1].nodes.size)
    }

    @Test
    fun insertCopiedNodesAndInsertSlideAndZOrderRoundTrip() {
        val store = DeckDocumentStore(sampleDocument(), initialLoad = DeckLoadState.Loaded)
        val sourceNodes = listOf(store.document.slides[0].nodes[0], store.document.slides[0].nodes[2])

        // Paste onto s1 (single-beat slide clamps beat 2 exit cleanly and generates fresh IDs).
        var pastedIds: List<String> = emptyList()
        assertTrue(
            store.edit("Paste onto s1") { doc ->
                val (next, ids) = DeckStructureEdits.insertCopiedNodes(doc, "s1", sourceNodes, offsetX = 16.0, offsetY = 16.0)
                pastedIds = ids
                next
            },
        )
        assertEquals(2, pastedIds.size)
        assertEquals(2, store.document.slides[1].nodes.size)
        assertTrue(DeckDocumentCodec.validate(store.document).none { it.severity == IssueSeverity.LintError || it.severity == IssueSeverity.LoadError })

        // insertSlide after s0 places new slide at index 1.
        var newSlideId = ""
        assertTrue(
            store.edit("Insert slide") { doc ->
                val (next, id) = DeckStructureEdits.insertSlide(doc, afterSlideId = "s0")
                newSlideId = id
                next
            },
        )
        assertEquals(3, store.document.slides.size)
        assertEquals(newSlideId, store.document.slides[1].id)
        assertEquals(1, store.document.slides[1].beats.size)
        assertTrue(DeckDocumentCodec.validate(store.document).none { it.severity == IssueSeverity.LintError || it.severity == IssueSeverity.LoadError })

        // bringNodeForward / sendNodeBackward on s0.
        assertTrue(store.edit("Bring title forward") { DeckStructureEdits.bringNodeForward(it, "s0", "title") })
        assertEquals(listOf("card", "title", "badge"), store.document.slides[0].nodes.map { it.id })
        assertTrue(store.edit("Send title backward") { DeckStructureEdits.sendNodeBackward(it, "s0", "title") })
        assertEquals(listOf("title", "card", "badge"), store.document.slides[0].nodes.map { it.id })

        // deleteNode removes references cleanly.
        assertTrue(store.edit("Delete title") { DeckStructureEdits.deleteNode(it, "s0", "title", removeReferences = true) })
        assertEquals(listOf("card", "badge"), store.document.slides[0].nodes.map { it.id })
        assertNull(store.document.slides[0].nodes[0].children.single().builds.single().after)

        assertTrue(store.canUndo)
        store.undo()
        assertEquals(listOf("title", "card", "badge"), store.document.slides[0].nodes.map { it.id })
    }

    @Test
    fun duplicateNodeOffsetsChangeBuildFramesToo() {
        val doc = DeckDocument(
            id = "change-offset",
            slides = listOf(
                SlideSpec(
                    id = "s0",
                    beats = listOf(BeatSpec(), BeatSpec()),
                    nodes = listOf(
                        NodeSpec(
                            id = "box",
                            frame = FrameSpec(10.0, 20.0, 100.0, 100.0),
                            shape = ShapePayload(geometry = ShapeGeometry.Rect),
                            builds = listOf(
                                Build.Change(
                                    beat = 1,
                                    set = buildJsonObject {
                                        put("frame", buildJsonObject { put("x", 50.0); put("y", 60.0) })
                                    },
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )
        val (dupDoc, dupId) = DeckStructureEdits.duplicateNode(doc, "s0", "box", offsetX = 24.0, offsetY = 24.0)
        val dup = dupDoc.slides[0].nodes.first { it.id == dupId }
        assertEquals(FrameSpec(34.0, 44.0, 100.0, 100.0), dup.frame)
        val changeSet = (dup.builds.single() as Build.Change).set["frame"] as kotlinx.serialization.json.JsonObject
        assertEquals("74.0", changeSet["x"].toString())
        assertEquals("84.0", changeSet["y"].toString())
    }

    @Test
    fun duplicateMultiSelectionRemapsInternalAfterAndConnectorRefs() {
        val doc = DeckDocument(
            id = "dup-refs",
            themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
            defaultTheme = "dark",
            slides = listOf(
                SlideSpec(
                    id = "s0",
                    beats = listOf(BeatSpec(), BeatSpec()),
                    nodes = listOf(
                        NodeSpec(
                            id = "a",
                            frame = FrameSpec(100.0, 100.0, 100.0, 100.0),
                            shape = ShapePayload(geometry = ShapeGeometry.Rect),
                            builds = listOf(Build.Enter(beat = 1, id = "in", effect = "dissolve")),
                        ),
                        NodeSpec(
                            id = "b",
                            frame = FrameSpec(300.0, 100.0, 100.0, 100.0),
                            shape = ShapePayload(geometry = ShapeGeometry.Rect),
                            builds = listOf(Build.Enter(beat = 1, effect = "dissolve", after = "a")),
                        ),
                        NodeSpec(
                            id = "conn",
                            connector = ConnectorPayload(from = "a", to = "b"),
                        ),
                    ),
                ),
            ),
        )
        val (dup, ids) = DeckStructureEdits.duplicateNodes(doc, "s0", listOf("a", "b", "conn"))
        assertEquals(listOf("a-copy", "b-copy", "conn-copy"), ids)
        val byId = dup.slides[0].nodes.associateBy { it.id }
        assertEquals("a-copy", byId.getValue("b-copy").builds.single().after)
        val connCopy = byId.getValue("conn-copy").connector
        assertEquals("a-copy" to "b-copy", connCopy?.from to connCopy?.to)
        val errs = DeckDocumentCodec.validate(dup)
            .filter { it.severity == IssueSeverity.LintError || it.severity == IssueSeverity.LoadError }
        assertTrue(errs.isEmpty(), "Duplicated multi-selection must validate cleanly: $errs")
    }

    @Test
    fun pastingDanglingConnectorOrLoupeOntoAnotherSlideDropsUnresolvableNodesAndStaysValid() {
        val doc = DeckDocument(
            id = "paste-refs",
            themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
            defaultTheme = "dark",
            slides = listOf(
                SlideSpec(
                    id = "s0",
                    beats = listOf(BeatSpec()),
                    nodes = listOf(
                        NodeSpec(
                            id = "a",
                            frame = FrameSpec(100.0, 100.0, 120.0, 100.0),
                            shape = ShapePayload(geometry = ShapeGeometry.Rect),
                        ),
                        NodeSpec(
                            id = "b",
                            frame = FrameSpec(300.0, 100.0, 120.0, 100.0),
                            shape = ShapePayload(geometry = ShapeGeometry.Rect),
                        ),
                        NodeSpec(
                            id = "conn",
                            connector = ConnectorPayload(from = "a", to = "b"),
                        ),
                        NodeSpec(
                            id = "loupe",
                            frame = FrameSpec(140.0, 260.0, 120.0, 120.0),
                            loupe = LoupePayload(
                                target = "loupe-target",
                                zoom = 2.0,
                                children = listOf(
                                    NodeSpec(
                                        id = "loupe-target",
                                        frame = FrameSpec(0.0, 0.0, 120.0, 120.0),
                                        shape = ShapePayload(geometry = ShapeGeometry.Rect),
                                    ),
                                ),
                            ),
                        ),
                    ),
                ),
                SlideSpec(id = "s1", beats = listOf(BeatSpec()), nodes = emptyList()),
            ),
        )
        val s0Nodes = doc.slides[0].nodes.associateBy { it.id }

        // Pasting dangling connector/loupe without endpoints drops them so target slide stays schema-valid.
        val loupeNode = s0Nodes.getValue("loupe")
        val danglingLoupe = loupeNode.copy(loupe = loupeNode.loupe!!.copy(children = emptyList()))
        val (pastedOnlyRefs, onlyRefsIds) = DeckStructureEdits.insertCopiedNodes(
            doc,
            "s1",
            listOf(s0Nodes.getValue("conn"), danglingLoupe),
        )
        assertTrue(onlyRefsIds.isEmpty())
        assertTrue(pastedOnlyRefs.slides[1].nodes.isEmpty())
        val errsOnlyRefs = DeckDocumentCodec.validate(pastedOnlyRefs)
            .filter { it.severity == IssueSeverity.LintError || it.severity == IssueSeverity.LoadError }
        assertTrue(errsOnlyRefs.isEmpty(), "Expected 0 validation errors: $errsOnlyRefs")

        // Pasting endpoints together with connector & intact loupe preserves and remaps them validly.
        val (pastedWithTargets, withTargetsIds) = DeckStructureEdits.insertCopiedNodes(
            doc,
            "s1",
            listOf(s0Nodes.getValue("a"), s0Nodes.getValue("b"), s0Nodes.getValue("conn"), s0Nodes.getValue("loupe")),
        )
        assertEquals(4, withTargetsIds.size)
        val s1ById = pastedWithTargets.slides[1].nodes.associateBy { it.id }
        val connCopyId = withTargetsIds[2]
        val loupeCopyId = withTargetsIds[3]
        assertEquals(withTargetsIds[0] to withTargetsIds[1], s1ById.getValue(connCopyId).connector?.let { it.from to it.to })
        assertEquals("loupe-target-copy", s1ById.getValue(loupeCopyId).loupe?.target)
        val errsWithTargets = DeckDocumentCodec.validate(pastedWithTargets)
            .filter { it.severity == IssueSeverity.LintError || it.severity == IssueSeverity.LoadError }
        assertTrue(errsWithTargets.isEmpty(), "Expected 0 validation errors: $errsWithTargets")
    }

    @Test
    fun bringToFrontAndSendToBackMoveTheSelectionToTheEndsAndKeepItsOrder() {
        val doc = sampleDocument()
        fun order(d: DeckDocument) = d.slides.first { it.id == "s0" }.nodes.map { it.id }
        assertEquals(listOf("title", "card", "badge"), order(doc))

        assertEquals(listOf("card", "badge", "title"), order(DeckStructureEdits.bringNodesToFront(doc, "s0", setOf("title"))))
        assertEquals(listOf("badge", "title", "card"), order(DeckStructureEdits.sendNodesToBack(doc, "s0", setOf("badge"))))
        // Several nodes keep their order among themselves.
        assertEquals(listOf("card", "title", "badge"), order(DeckStructureEdits.bringNodesToFront(doc, "s0", setOf("badge", "title"))))
        assertEquals(listOf("title", "badge", "card"), order(DeckStructureEdits.sendNodesToBack(doc, "s0", setOf("badge", "title"))))
        // A node already at the end, and an unknown id, change nothing.
        assertEquals(order(doc), order(DeckStructureEdits.bringNodesToFront(doc, "s0", setOf("badge"))))
        assertEquals(order(doc), order(DeckStructureEdits.sendNodesToBack(doc, "s0", setOf("missing"))))
        // A child moves inside its own parent; the parent stays where it is.
        val nested = DeckStructureEdits.sendNodesToBack(doc, "s0", setOf("card-label"))
        assertEquals(order(doc), order(nested))
    }

    private fun textNode(id: String, builds: List<Build> = emptyList()) = NodeSpec(
        id = id,
        frame = FrameSpec(100.0, 100.0, 400.0, 80.0),
        text = TextPayload(value = RichTextValue.Plain("Words")),
        builds = builds,
    )

    private fun shapeNode(id: String, builds: List<Build> = emptyList()) = NodeSpec(
        id = id,
        frame = FrameSpec(100.0, 300.0, 100.0, 100.0),
        shape = ShapePayload(geometry = ShapeGeometry.Rect),
        builds = builds,
    )

    /** `s0` with [nodes] on [beats] build steps, then an empty `s1` with [targetBeats]. */
    private fun twoSlides(nodes: List<NodeSpec>, beats: Int = 1, targetBeats: Int = 1) = DeckDocument(
        id = "refs",
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
        defaultTheme = "dark",
        slides = listOf(
            SlideSpec(id = "s0", beats = List(beats) { BeatSpec() }, nodes = nodes),
            SlideSpec(id = "s1", beats = List(targetBeats) { BeatSpec() }),
        ),
    )

    private fun errorsOf(doc: DeckDocument) =
        DeckDocumentCodec.validate(doc).filter { it.severity == IssueSeverity.LintError || it.severity == IssueSeverity.LoadError }

    private fun particlesOn(text: String) = NodeSpec(
        id = "dust",
        frame = FrameSpec(0.0, 0.0, 800.0, 600.0),
        particles = ParticlesPayload(
            fields = listOf(ParticleFieldSpec(id = "goal", kind = ParticleFieldKinds.GOAL, target = text)),
            physics = ParticlePhysics(bodies = listOf(PhysicsBodySpec(id = "letters", shape = PhysicsBodyShapes.TEXT, text = text))),
        ),
    )

    @Test
    fun copiedParticlesFollowTheCopiedText() {
        val store = DeckDocumentStore(twoSlides(listOf(textNode("word"), particlesOn("word"))), initialLoad = DeckLoadState.Loaded)
        val clipboard = store.document.slides[0].nodes

        assertTrue(
            store.edit("Paste") { DeckStructureEdits.insertCopiedNodes(it, "s1", clipboard, sourceSlideId = "s0").first },
            "the paste was refused: ${store.lastRejectedEditErrors}",
        )
        val pasted = store.document.slides[1].nodes.first { it.particles != null }.particles!!
        assertEquals("word", pasted.fields.single().target)
        assertEquals("word", pasted.physics!!.bodies.single().text)

        val (both, _) = DeckStructureEdits.duplicateNodes(store.document, "s0", listOf("word", "dust"))
        assertEquals("word-copy", both.slides[0].nodes.first { it.id == "dust-copy" }.particles!!.fields.single().target)
        assertEquals("word", both.slides[0].nodes.first { it.id == "dust" }.particles!!.fields.single().target)

        // Particles duplicated on their own keep aiming at the same text.
        val (alone, _) = DeckStructureEdits.duplicateNodes(store.document, "s0", listOf("dust"))
        assertEquals("word", alone.slides[0].nodes.first { it.id == "dust-copy" }.particles!!.fields.single().target)
    }

    @Test
    fun copiedChangePatchesAndChildDelaysFollowTheCopiedElements() {
        val patch = buildJsonObject { put("connector", buildJsonObject { put("to", "c") }) }
        val group = NodeSpec(
            id = "group",
            frame = FrameSpec(0.0, 0.0, 400.0, 400.0),
            stack = ContainerPayload(children = listOf(textNode("child"))),
            builds = listOf(
                Build.Enter(beat = 1, effect = "dissolve", by = DeliveryBy.Child, stagger = Stagger(ms = 100, manual = mapOf("child" to 700))),
            ),
        )
        val doc = twoSlides(
            nodes = listOf(
                shapeNode("a"),
                shapeNode("b"),
                shapeNode("c"),
                NodeSpec(id = "link", connector = ConnectorPayload(from = "a", to = "b"), builds = listOf(Build.Change(beat = 1, set = patch))),
                group,
            ),
            beats = 2,
        )
        val (dup, _) = DeckStructureEdits.duplicateNodes(doc, "s0", listOf("a", "b", "c", "link", "group"))
        val byId = dup.slides[0].nodes.associateBy { it.id }
        assertEquals("c-copy", JsonMergePatch.resolveNodeAtBeat(byId.getValue("link-copy"), 1).connector!!.to)
        assertEquals("c", JsonMergePatch.resolveNodeAtBeat(byId.getValue("link"), 1).connector!!.to)
        val enter = byId.getValue("group-copy").builds.single() as Build.Enter
        assertEquals(mapOf("child-copy" to 700), enter.stagger!!.manual)
    }

    @Test
    fun deletingAGroupRemovesWhatPointsAtItsChildren() {
        val doc = twoSlides(
            nodes = listOf(
                NodeSpec(
                    id = "group",
                    frame = FrameSpec(0.0, 0.0, 400.0, 400.0),
                    stack = ContainerPayload(children = listOf(textNode("child", builds = listOf(Build.Enter(beat = 1, effect = "dissolve"))))),
                ),
                shapeNode("other", builds = listOf(Build.Enter(beat = 1, effect = "dissolve", after = "child"))),
                NodeSpec(
                    id = "link",
                    connector = ConnectorPayload(from = "child", to = "other"),
                    builds = listOf(Build.Enter(beat = 1, effect = "dissolve")),
                ),
                shapeNode("last", builds = listOf(Build.Enter(beat = 1, effect = "dissolve", after = "link"))),
            ),
            beats = 2,
        )
        assertTrue(errorsOf(doc).isEmpty(), "${errorsOf(doc)}")
        val after = DeckStructureEdits.deleteNode(doc, "s0", "group", removeReferences = true)
        assertEquals(listOf("other", "last"), after.slides[0].nodes.map { it.id })
        assertTrue(after.slides[0].nodes.all { it.builds.single().after == null }, "no build waits for a removed element")
        assertTrue(errorsOf(after).isEmpty(), "${errorsOf(after)}")
    }

    @Test
    fun deletingAnElementAConnectorMovesToOnALaterStepLeavesTheConnectorWhereItWas() {
        fun changeOn(beat: Int, vararg fields: Pair<String, String>) = Build.Change(
            beat = beat,
            set = buildJsonObject { put("connector", buildJsonObject { fields.forEach { (key, value) -> put(key, value) } }) },
        )
        val doc = twoSlides(
            nodes = listOf(
                shapeNode("a"),
                shapeNode("b"),
                shapeNode("goes"),
                NodeSpec(
                    id = "link",
                    connector = ConnectorPayload(from = "a", to = "b"),
                    builds = listOf(changeOn(1, "to" to "goes"), changeOn(2, "from" to "goes", "style" to "line"), changeOn(3, "from" to "b", "to" to "a")),
                ),
            ),
            beats = 4,
        )
        assertTrue(errorsOf(doc).isEmpty(), "${errorsOf(doc)}")
        val after = DeckStructureEdits.deleteNode(doc, "s0", "goes", removeReferences = true)
        val link = after.slides[0].nodes.single { it.id == "link" }
        val ends = (0..3).map { beat -> JsonMergePatch.resolveNodeAtBeat(link, beat).connector!!.let { it.from to it.to } }
        assertEquals(listOf("a" to "b", "a" to "b", "a" to "b", "b" to "a"), ends, "from and to on each step")
        assertEquals("line", JsonMergePatch.resolveNodeAtBeat(link, 2).connector!!.style, "the rest of the change stays")
        assertTrue(errorsOf(after).isEmpty(), "${errorsOf(after)}")
    }

    @Test
    fun deletingATextRemovesItsMarksUnlessAChangeMovesThemToAnotherText() {
        val moved = buildJsonObject { put("mark", buildJsonObject { put("anchor", "stays") }) }
        val doc = twoSlides(
            nodes = listOf(
                textNode("goes"),
                textNode("stays"),
                NodeSpec(id = "mark", mark = MarkPayload(anchor = "goes")),
                NodeSpec(id = "roaming", mark = MarkPayload(anchor = "goes"), builds = listOf(Build.Change(beat = 1, set = moved))),
                NodeSpec(id = "kept", mark = MarkPayload(anchor = "stays")),
            ),
            beats = 2,
        )
        val after = DeckStructureEdits.deleteNode(doc, "s0", "goes", removeReferences = true)
        assertEquals(listOf("stays", "roaming", "kept"), after.slides[0].nodes.map { it.id })
    }

    @Test
    fun pastingKeepsAnimationsOnTheFirstBuildStep() {
        val pulse = Build.Emphasis(beat = 0, effect = "pulse", durationMs = 300)
        val out = Build.Exit(beat = 0, effect = "dissolve", durationMs = 300)
        val source = shapeNode("box", builds = listOf(pulse, out))
        for (targetBeats in listOf(1, 3)) {
            val (after, _) = DeckStructureEdits.insertCopiedNodes(
                twoSlides(listOf(source), targetBeats = targetBeats), "s1", listOf(source), offsetX = 0.0, offsetY = 0.0,
            )
            assertEquals(listOf(pulse, out), after.slides[1].nodes.single().builds, "$targetBeats build steps")
        }
        // An emphasis on a step the slide does not have still does not move to the first one.
        val late = shapeNode("box", builds = listOf(pulse.copy(beat = 2)))
        val (single, _) = DeckStructureEdits.insertCopiedNodes(twoSlides(listOf(late), beats = 3), "s1", listOf(late), offsetX = 0.0, offsetY = 0.0)
        assertTrue(single.slides[1].nodes.single().builds.isEmpty())
    }

    @Test
    fun pastingOnASlideWithFewerStepsKeepsTheElementVisibleAfterItsBuildIn() {
        fun pasted(enter: Int?, exit: Int, targetBeats: Int): NodeSpec {
            val builds = listOfNotNull(enter?.let { Build.Enter(beat = it, effect = "dissolve") }, Build.Exit(beat = exit, effect = "dissolve"))
            val source = shapeNode("box", builds = builds)
            val doc = twoSlides(listOf(source), beats = 4, targetBeats = targetBeats)
            return DeckStructureEdits.insertCopiedNodes(doc, "s1", listOf(source), offsetX = 0.0, offsetY = 0.0).first.slides[1].nodes.single()
        }
        fun visible(node: NodeSpec, steps: Int) = List(steps) { JsonMergePatch.isNodePresentAtBeat(node, it) }

        assertEquals(listOf(false, true), visible(pasted(enter = 1, exit = 2, targetBeats = 2), 2), "the build-in keeps its step")
        assertEquals(listOf(false, true), visible(pasted(enter = 2, exit = 3, targetBeats = 2), 2), "both builds are late")
        // It still leaves on the last step when it shows before it.
        assertEquals(listOf(false, true, false), visible(pasted(enter = 1, exit = 3, targetBeats = 3), 3))
        assertEquals(listOf(true, false), visible(pasted(enter = null, exit = 3, targetBeats = 2), 2))
    }

    @Test
    fun pastingASpecimenMovesItsTracksToAStepTheSlideHas() {
        val source = NodeSpec(
            id = "demo",
            frame = FrameSpec(0.0, 0.0, 400.0, 300.0),
            specimen = SpecimenPayload(
                ref = "demo.any",
                tracks = mapOf("late" to SpecimenTrackOverride(beat = 3, delayMs = 50), "default" to SpecimenTrackOverride(durationMs = 200)),
            ),
        )
        val (after, _) = DeckStructureEdits.insertCopiedNodes(
            twoSlides(listOf(source), beats = 4, targetBeats = 2), "s1", listOf(source), offsetX = 0.0, offsetY = 0.0,
        )
        val tracks = after.slides[1].nodes.single().specimen!!.tracks
        assertEquals(SpecimenTrackOverride(beat = 1, delayMs = 50), tracks["late"])
        assertEquals(SpecimenTrackOverride(durationMs = 200), tracks["default"], "a track without its own step keeps the declared one")
    }

    private fun enterOn(beat: Int, after: String? = null) = Build.Enter(beat = beat, effect = "dissolve", after = after, durationMs = 300)

    /** This document with [starts] as the manual delays on build step [beat] of `s0`. */
    private fun DeckDocument.withStarts(beat: Int, vararg starts: Pair<String, Int>) = DeckStructureEdits.updateSlide(this, "s0") { slide ->
        slide.copy(beats = slide.beats.mapIndexed { index, spec -> if (index == beat) spec.copy(stagger = Stagger(manual = mapOf(*starts))) else spec })
    }

    /** When the first animation of [nodeId] starts on [beat], as the planner has it. */
    private fun DeckDocument.startOf(slideId: String, beat: Int, nodeId: String): Int =
        SegmentPlanner.planSegment(this, slideId, beat).tracks.first { it.nodeId == nodeId }.startMs

    /** Copies [ids] of `s0` and pastes them on [slideId], as the clipboard does. */
    private fun DeckDocument.copyAndPaste(slideId: String, vararg ids: String): DeckDocument = DeckStructureEdits.insertCopiedNodes(
        document = this,
        slideId = slideId,
        nodes = slides[0].nodes.filter { it.id in ids },
        sourceSlideId = "s0",
        settings = DeckStructureEdits.copiedNodeSettings(this, "s0", ids.toList()),
    ).first

    @Test
    fun duplicatesStartWhenTheirOriginalsDo() {
        val group = NodeSpec(
            id = "group",
            frame = FrameSpec(0.0, 0.0, 400.0, 400.0),
            stack = ContainerPayload(children = listOf(textNode("child", listOf(enterOn(1))))),
            builds = listOf(enterOn(1)),
        )
        val pulse = Build.Emphasis(beat = 2, effect = "pulse", durationMs = 200)
        val doc = twoSlides(listOf(shapeNode("box#1", listOf(enterOn(1), pulse)), group, shapeNode("other", listOf(enterOn(1)))), beats = 3)
            .withStarts(1, "box#1" to 800, "group" to 300, "child" to 500, "other" to 90)
            .withStarts(2, "box#1" to 250)
        val store = DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded)
        val before = store.document
        assertTrue(store.edit("Duplicate") { DeckStructureEdits.duplicateNodes(it, "s0", listOf("box#1", "group")).first })
        val copy = store.document
        for ((id, start) in listOf("box#1" to 800, "group" to 300, "child" to 500)) {
            assertEquals(start, copy.startOf("s0", 1, id), id)
            assertEquals(start, copy.startOf("s0", 1, "$id-copy"), "the copy of $id")
        }
        assertEquals(250, copy.startOf("s0", 2, "box#1-copy"))
        assertEquals(90, copy.startOf("s0", 1, "other"))

        // A child duplicated on its own, inside its container.
        val (child, ids) = DeckStructureEdits.duplicateNodes(doc, "s0", listOf("child"))
        assertEquals(listOf("child-copy"), ids)
        assertEquals(500, child.startOf("s0", 1, "child-copy"))

        store.undo()
        assertEquals(before, store.document)
    }

    @Test
    fun aDuplicateInAContainerKeepsTheDelayThatTheContainerGivesItsOriginal() {
        fun byChild(vararg delays: Pair<String, Int>) =
            Build.Enter(beat = 1, effect = "dissolve", by = DeliveryBy.Child, stagger = Stagger(ms = 100, manual = mapOf(*delays)))
        val group = NodeSpec(
            id = "group",
            frame = FrameSpec(0.0, 0.0, 400.0, 400.0),
            stack = ContainerPayload(children = listOf(textNode("child"), textNode("other"))),
            builds = listOf(byChild("child" to 700, "other" to 50)),
        )
        val (dup, _) = DeckStructureEdits.duplicateNodes(twoSlides(listOf(group), beats = 2), "s0", listOf("child"))
        assertEquals(listOf<Build>(byChild("child" to 700, "other" to 50, "child-copy" to 700)), dup.slides[0].nodes.single().builds)
    }

    @Test
    fun copiesKeepTheSettingsOfTheirOwnLoops() {
        val late = LoopConfigSpec(start = LoopStartSpec(after = LoopStartAnchor.Beat, beat = 2, delayMs = 40))
        // The slide `s0` has the name of a specimen, whose loop all slides share. `a/b` is not inside `a`.
        val periods = mapOf("s0/a/time" to 4000L, "s0/a/b/time" to 7000L, "s0/time" to 9000L, "s1/a/time" to 100L)
        val doc = twoSlides(listOf(shapeNode("a"), shapeNode("a/b")), beats = 3, targetBeats = 2)
            .copy(loopPeriodsMs = periods, loopConfigs = mapOf("s0/a/time" to late))

        val (duplicated, _) = DeckStructureEdits.duplicateNodes(doc, "s0", listOf("a"))
        assertEquals(periods + ("s0/a-copy/time" to 4000L), duplicated.loopPeriodsMs)
        assertEquals(mapOf("s0/a/time" to late, "s0/a-copy/time" to late), duplicated.loopConfigs)

        val pasted = doc.copyAndPaste("s1", "a")
        assertEquals(periods + ("s1/a/time" to 4000L), pasted.loopPeriodsMs)
        assertEquals(1, pasted.loopConfigs.getValue("s1/a/time").start?.beat, "the slide has no third step")
        assertEquals(40L, pasted.loopConfigs.getValue("s1/a/time").start?.delayMs)

        val both = doc.copyAndPaste("s1", "a", "a/b")
        assertEquals(7000L, both.loopPeriodsMs["s1/a/b/time"])
    }

    @Test
    fun copyingAnElementWithoutSettingsOfItsOwnAddsNone() {
        val doc = twoSlides(listOf(shapeNode("box", listOf(enterOn(1))), shapeNode("other", listOf(enterOn(1)))), beats = 2, targetBeats = 2)
            .withStarts(1, "other" to 90)
            .copy(loopPeriodsMs = mapOf("s0/other/time" to 4000L))
        val (duplicated, _) = DeckStructureEdits.duplicateNodes(doc, "s0", listOf("box"))
        for (after in listOf(duplicated, doc.copyAndPaste("s0", "box"), doc.copyAndPaste("s1", "box"))) {
            assertEquals(doc.slides.map { it.beats }, after.slides.map { it.beats })
            assertEquals(doc.loopPeriodsMs, after.loopPeriodsMs)
            assertEquals(doc.loopConfigs, after.loopConfigs)
        }
    }

    @Test
    fun aPastedStartFollowsItsAnimationToTheLastStep() {
        val pulse = Build.Emphasis(beat = 3, effect = "pulse", durationMs = 200)
        fun doc(vararg builds: Build, targetBeats: Int) = twoSlides(listOf(shapeNode("box", builds.toList())), beats = 4, targetBeats = targetBeats)
        fun DeckDocument.pastedStarts() = copyAndPaste("s1", "box").slides[1].beats.map { it.stagger }

        val two = doc(enterOn(2), pulse, targetBeats = 2).withStarts(2, "box" to 800).withStarts(3, "box" to 500)
        assertEquals(listOf(null, Stagger(manual = mapOf("box" to 800))), two.pastedStarts(), "the first animation keeps its start")
        assertEquals(800, two.copyAndPaste("s1", "box").startOf("s1", 1, "box"))

        // The second animation starts when the first one ends, so its own start says nothing about the first.
        val onlySecond = doc(enterOn(2), pulse, targetBeats = 2).withStarts(3, "box" to 500)
        assertEquals(listOf(null, null), onlySecond.pastedStarts())

        // On a slide with one step the pulse goes, and its start with it.
        val gone = doc(pulse, targetBeats = 1).withStarts(3, "box" to 500)
        assertEquals(listOf<Stagger?>(null), gone.pastedStarts())

        // With room for every step, each start stays where it was.
        val same = doc(enterOn(2), pulse, targetBeats = 4).withStarts(2, "box" to 800).withStarts(3, "box" to 500)
        assertEquals(listOf(null, null, 800, 500), same.pastedStarts().map { it?.manual?.get("box") })
    }

    @Test
    fun aStartThatDidNotCountDoesNotCountInTheCopy() {
        val doc = twoSlides(listOf(shapeNode("first", listOf(enterOn(1))), shapeNode("box", listOf(enterOn(1, after = "first")))), beats = 2, targetBeats = 2)
            .withStarts(1, "box" to 800)
        assertEquals(300, doc.startOf("s0", 1, "box"), "it starts after the other element")
        // On another slide the copy starts after nothing.
        assertEquals(0, doc.copyAndPaste("s1", "box").startOf("s1", 1, "box"))
        // On the same slide it still starts after the same element.
        assertEquals(300, doc.copyAndPaste("s0", "box").startOf("s0", 1, "box-copy"))

        // A chart that builds in over several steps waits for the other element on the first one only.
        val bars = ChartPayload(type = ChartType.Bar, categories = listOf("A", "B"), series = listOf(ChartSeries("x", listOf(1.0, 2.0))))
        val chart = NodeSpec(
            id = "chart",
            frame = FrameSpec(0.0, 0.0, 400.0, 400.0),
            chart = bars,
            builds = listOf(Build.Enter(beat = 1, effect = "dissolve", by = DeliveryBy.Set, perBeat = true, after = "first", durationMs = 300)),
        )
        val overSteps = twoSlides(listOf(shapeNode("first", listOf(enterOn(1))), chart), beats = 3, targetBeats = 3)
            .withStarts(1, "chart" to 800)
            .withStarts(2, "chart" to 350)
        assertEquals(listOf(300, 350), listOf(1, 2).map { overSteps.startOf("s0", it, "chart") })
        val pastedChart = overSteps.copyAndPaste("s1", "chart")
        assertEquals(listOf(0, 350), listOf(1, 2).map { pastedChart.startOf("s1", it, "chart") })
    }
}
