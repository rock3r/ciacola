package dev.sebastiano.ciacola.inspector.sync

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import dev.sebastiano.ciacola.inspector.design.revealInFileManagerLabel
import dev.sebastiano.ciacola.inspector.element.setKeymapContent
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.Test
import kotlin.test.assertEquals

/** A notice about a saved copy offers to show that copy, and does not put its long path in the line. */
@OptIn(ExperimentalTestApi::class)
class SavedCopyNoticeTest {
    private val shown = CopyOnWriteArrayList<Path>()
    private val label = revealInFileManagerLabel()

    @Test
    fun theLinkShowsTheCopyOfTheCurrentNotice() = runComposeUiTest {
        val first = Path.of("recovery", "first.ciacola")
        val second = Path.of("recovery", "second.ciacola")
        var notice by mutableStateOf(SyncStatusNotice("Saved a copy.", SyncStatusSeverity.Success, first))
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) { SyncStatusNoticeBanner(notice, Modifier, dismiss = {}, onShowFile = shown::add) }
        }
        onNodeWithText("Saved a copy.").assertIsDisplayed()
        onNodeWithText(label).performClick()
        waitUntil { shown == listOf(first) }

        notice = notice.copy(savedCopy = second)
        waitForIdle()
        onNodeWithText(label).performClick()
        waitUntil { shown == listOf(first, second) }

        notice = notice.copy(savedCopy = null)
        waitForIdle()
        onNodeWithText(label).assertDoesNotExist()
        assertEquals(2, shown.size)
    }
}
