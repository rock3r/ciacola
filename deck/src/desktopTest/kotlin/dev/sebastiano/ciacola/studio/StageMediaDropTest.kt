@file:OptIn(ExperimentalComposeUiApi::class, ExperimentalTestApi::class, InternalComposeUiApi::class)

package dev.sebastiano.ciacola.studio

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draganddrop.DragAndDropEvent
import androidx.compose.ui.draganddrop.DragAndDropTransferAction
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.scene.ComposeSceneDragAndDropNode
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SkikoComposeUiTest
import androidx.compose.ui.test.runSkikoComposeUiTest
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.SlideSpec
import java.awt.Component
import java.awt.Point
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.Transferable
import java.awt.dnd.DnDConstants
import java.awt.dnd.DropTarget
import java.awt.dnd.DropTargetContext
import java.awt.dnd.DropTargetDragEvent
import java.awt.dnd.DropTargetDropEvent
import java.nio.file.Files
import java.nio.file.Path
import javax.swing.JPanel
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import sun.misc.Unsafe

/** Only makes the context that AWT's drag events need. */
private class ContextSource : DropTarget() {
    override fun getComponent(): Component = JPanel()

    fun newContext(): DropTargetContext = createDropTargetContext()
}

/** The constructor of [DropTarget] fails without a display, as on CI, so this does not run it. */
private fun headlessDropTargetContext(): DropTargetContext {
    val field = Unsafe::class.java.getDeclaredField("theUnsafe").apply { isAccessible = true }
    val source = (field.get(null) as Unsafe).allocateInstance(ContextSource::class.java) as ContextSource
    return source.newContext()
}

/** Drags from another app over the slide, as the window hands them to Compose. */
class StageMediaDropTest {
    private val temp: Path = Files.createTempDirectory("ciacola-media-drop")
    private val job = SupervisorJob()
    private var broughtToFront = 0
    private val context: DropTargetContext = headlessDropTargetContext()

    @AfterTest
    fun cleanUp() {
        job.cancel()
        temp.toFile().deleteRecursively()
    }

    private fun dragEvent(data: Transferable, at: Offset, actions: Int): DragAndDropEvent = event(
        object : DropTargetDragEvent(context, at.toPoint(), DnDConstants.ACTION_COPY, actions) {
            override fun getTransferable(): Transferable = data
        },
        at,
    )

    private fun dropEvent(data: Transferable, at: Offset, actions: Int): DragAndDropEvent = event(
        object : DropTargetDropEvent(context, at.toPoint(), DnDConstants.ACTION_COPY, actions) {
            override fun getTransferable(): Transferable = data
            override fun acceptDrop(dropAction: Int) = Unit
        },
        at,
    )

    private fun Offset.toPoint() = Point(x.toInt(), y.toInt())

    /** The place of an event is internal to Compose. */
    private fun event(native: Any, at: Offset): DragAndDropEvent {
        val constructor = DragAndDropEvent::class.java.declaredConstructors.first { it.parameterCount == 3 }
        constructor.isAccessible = true
        return constructor.newInstance(DragAndDropTransferAction.Copy, native, at.packedValue) as DragAndDropEvent
    }

    /** The calls that a window makes for a drag that enters it at its edge, goes to [at] and ends there. */
    private fun ComposeSceneDragAndDropNode.drag(data: Transferable, at: Offset, actions: Int = DnDConstants.ACTION_COPY): Boolean {
        val enter = dragEvent(data, Offset(1f, 1f), actions)
        if (!acceptDragAndDropTransfer(enter)) return false
        onStarted(enter)
        onEntered(enter)
        onMoved(dragEvent(data, at, actions))
        if (!hasEligibleDropTarget) return false
        val drop = dropEvent(data, at, actions)
        return onDrop(drop).also { onEnded(drop) }
    }

    private fun onStage(test: SkikoComposeUiTest.(StudioWorkspaceController, ComposeSceneDragAndDropNode) -> Unit) {
        val workspace = testWorkspace(DeckDocument(id = "talk", slides = listOf(SlideSpec(id = "s1"))))
        workspace.ioScope = CoroutineScope(job + Dispatchers.Default)
        runSkikoComposeUiTest {
            setContent { Box(Modifier.fillMaxSize().then(Modifier.stageMediaDrop(workspace.media, bringToFront = { broughtToFront++ }))) }
            waitForIdle()
            test(workspace, scene.rootDragAndDropNode)
        }
    }

    @Test
    fun theSlideTakesOneDragAfterAnother() = onStage { _, window ->
        val files = filesOf(writePng(temp.resolve("hero.png")))
        repeat(3) { drag ->
            assertTrue(runOnIdle { window.drag(files, Offset(200f, 100f)) }, "drag $drag")
            waitForIdle()
        }
    }

    @Test
    fun theWindowComesToTheFrontAfterADropOnly() = onStage { _, window ->
        val files = filesOf(writePng(temp.resolve("hero.png")))
        assertFalse(runOnIdle { window.drag(files, Offset(200f, 100f), DnDConstants.ACTION_MOVE) })
        assertEquals(0, broughtToFront)
        assertTrue(runOnIdle { window.drag(files, Offset(200f, 100f)) })
        assertEquals(1, broughtToFront)
    }

    /** Chrome on Windows offers a file in a way that Java cannot read, so trying again does not help. */
    @Test
    fun aPictureFromABrowserThatCannotBeReadSaysWhatWorks() = onStage { workspace, window ->
        fun drop(html: String): String? {
            val unreadable = FakeTransferable(mapOf(DataFlavor.javaFileListFlavor to emptyList<Any>(), DataFlavor.selectionHtmlFlavor to html))
            workspace.imageImportError = null
            assertTrue(runOnIdle { window.drag(unreadable, Offset(200f, 100f)) })
            waitUntil(timeoutMillis = 10_000) { workspace.imageImportError != null }
            return workspace.imageImportError
        }
        assertEquals(
            "Could not add the picture from the browser. Copy it there, then paste it here.",
            drop("""<html><body><!--StartFragment--><img src="https://example.com/a.png"><!--EndFragment--></body></html>"""),
        )
        assertEquals("Could not read the file or picture. Try again.", drop("""<a href="https://example.com">A link</a>"""))
    }

    @Test
    fun aDragThatCannotCopyIsRefused() = onStage { workspace, window ->
        val files = filesOf(writePng(temp.resolve("hero.png")))
        assertFalse(runOnIdle { window.drag(files, Offset(200f, 100f), DnDConstants.ACTION_MOVE) })
        assertEquals(emptyList(), workspace.store.document.slides.single().nodes)
        assertTrue(runOnIdle { window.drag(files, Offset(200f, 100f)) })
    }
}
