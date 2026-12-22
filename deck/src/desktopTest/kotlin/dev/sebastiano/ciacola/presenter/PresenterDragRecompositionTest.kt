package dev.sebastiano.ciacola.presenter

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.bnorm.storyboard.easel.rememberAnimatic
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RenderSession
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.Stagger
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.render.DocumentRenderConfig
import dev.sebastiano.ciacola.document.render.rememberDocumentStoryboard
import dev.sebastiano.ciacola.studio.DocumentSpeakerNotesMemo
import dev.sebastiano.ciacola.studio.saveSpeakerNote
import dev.sebastiano.ciacola.studio.shortcutTestHost
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * A drag on a Timeline bar edits the document on every pointer move. The Presenter window shows none
 * of the timing around its previews, so its panes must not recompose for it, and must still follow
 * the notes, the titles and the next step.
 */
@OptIn(ExperimentalTestApi::class)
class PresenterDragRecompositionTest {

    private fun slide(id: String, title: String, beats: Int, builds: List<Build> = emptyList()) = SlideSpec(
        id = id,
        title = title,
        beats = List(beats) { BeatSpec(notes = "Notes of $id, build ${it + 1}") },
        nodes = listOf(NodeSpec(id = "$id-text", text = TextPayload(value = RichTextValue.Plain("Text of $id")), builds = builds)),
    )

    private val store = DeckDocumentStore(
        DeckDocument(
            id = "presenter-drag",
            title = "Presenter drag",
            slides = listOf(
                slide("first", "First", beats = 1),
                slide("second", "Second", beats = 2, builds = listOf(Build.Enter(beat = 1, effect = "dissolve", durationMs = 300))),
                slide("third", "Third", beats = 1),
            ),
        ),
        initialLoad = DeckLoadState.Loaded,
    )
    private val counts = HashMap<String, Int>()

    private object StaticDisplays : DisplayRoutingAdapter {
        private val none = emptyList<DisplayScreenInfo>()
        override fun screens(): List<DisplayScreenInfo> = none
        override fun presentStoryOn(screen: DisplayScreenInfo): Boolean = false
        override fun swapAudienceAndPresenter(): Boolean = false
    }

    private fun ComposeUiTest.showPresenter() {
        setContent {
            val storyboard = rememberDocumentStoryboard(
                session = remember { RenderSession.forPresent(store = store) },
                config = remember { DocumentRenderConfig() },
            )
            val animatic = rememberAnimatic(storyboard = { storyboard })
            val notes = remember { DocumentSpeakerNotesMemo() }
            // As the app does: one controller for as long as the window lives.
            val window = rememberPresenterWindow(
                animatic = animatic,
                speakerNotesProvider = { notes.notesFor(store.document) },
                documentProvider = { store.document },
                onSaveSpeakerNote = { id, beat, note -> saveSpeakerNote(store, id, beat, note) },
                displayRouter = StaticDisplays,
            )
            PresenterContent(window)
        }
        waitForIdle()
    }

    /**
     * The window's content in a scope of its own, as in the app, where it is a window apart: the code
     * around it reads the document and recomposes on every edit.
     */
    @Composable
    private fun PresenterContent(window: PresenterWindow) {
        CompositionLocalProvider(
            LocalPresenterCompositionProbe provides { site -> counts[site] = (counts[site] ?: 0) + 1 },
        ) {
            Box(Modifier.size(1_100.dp, 720.dp).shortcutTestHost()) { window.Content() }
        }
    }

    private fun DeckDocument.withSlide(id: String, change: (SlideSpec) -> SlideSpec): DeckDocument =
        copy(slides = slides.map { if (it.id == id) change(it) else it })

    @Test
    fun `dragging a build's bar recomposes no pane of the Presenter window`() = runComposeUiTest {
        showPresenter()
        val before = HashMap(counts)

        val drag = checkNotNull(store.begin("Move build start"))
        repeat(MOVES) { move ->
            runOnIdle {
                drag.update { d ->
                    d.withSlide("second") { s ->
                        s.copy(beats = listOf(s.beats[0], s.beats[1].copy(stagger = Stagger(manual = mapOf("second-text" to 20 * (move + 1))))))
                    }
                }
            }
            waitForIdle()
        }
        runOnIdle { drag.commit() }
        waitForIdle()

        val panes = listOf(
            PresenterCompositionSites.DASHBOARD,
            PresenterCompositionSites.TOP_BAR,
            PresenterCompositionSites.PREVIEW_COLUMN,
            PresenterCompositionSites.NOTES_PANE,
        )
        val during = panes.associateWith { (counts[it] ?: 0) - (before[it] ?: 0) }
        println("Presenter panes over $MOVES moves of a build's bar and a commit: $during")
        assertEquals(panes.associateWith { 0 }, during, "panes recomposed during the drag")
    }

    @Test
    fun `the Presenter window follows edits to the notes, the titles and the next step`() = runComposeUiTest {
        showPresenter()
        onNodeWithTag(NEXT_HEADER, useUnmergedTree = true).assertTextContains("Second", substring = true)

        runOnIdle { saveSpeakerNote(store, "first", 0, "Say hello") }
        onNodeWithText("Say hello", substring = true, useUnmergedTree = true).assertExists()

        runOnIdle { store.edit("Rename") { d -> d.withSlide("first") { it.copy(title = "Opening") } } }
        onNodeWithText("Opening", substring = true, useUnmergedTree = true).assertExists()

        runOnIdle { store.edit("Rename") { d -> d.withSlide("second") { it.copy(title = "Middle") } } }
        onNodeWithTag(NEXT_HEADER, useUnmergedTree = true).assertTextContains("Middle", substring = true)

        runOnIdle { store.edit("Reorder") { d -> d.copy(slides = listOf(d.slides[0], d.slides[2], d.slides[1])) } }
        onNodeWithTag(NEXT_HEADER, useUnmergedTree = true).assertTextContains("Third", substring = true)
        runOnIdle { store.undo() }
        onNodeWithTag(NEXT_HEADER, useUnmergedTree = true).assertTextContains("Middle", substring = true)

        // Builds that advance by themselves at once are not steps to show, so the next step is the last slide.
        runOnIdle {
            store.edit("Skip ahead") { d ->
                d.withSlide("second") { s -> s.copy(beats = s.beats.map { it.copy(autoAdvanceMs = 0) }) }
            }
        }
        onNodeWithTag(NEXT_HEADER, useUnmergedTree = true).assertTextContains("Third", substring = true)
    }

    private companion object {
        const val MOVES = 8
        const val NEXT_HEADER = "ciacola-presenter-next-header"
    }
}
