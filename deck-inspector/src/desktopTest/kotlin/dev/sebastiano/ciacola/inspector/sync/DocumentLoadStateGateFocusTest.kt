package dev.sebastiano.ciacola.inspector.sync

import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.CanonicalJson
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckFileSync
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.inspector.element.setKeymapContent
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlinx.coroutines.runBlocking

/**
 * The load-state gate must not make the focus groups inside the loaded content focusable (#513).
 *
 * `focusProperties` applies to the nearest focus target below it, also across layout nodes. The
 * gate once set `canFocus = true` there, so a focus group in the content with no other focus target
 * above it (the Deck Theme dialog) took focus itself instead of its first control.
 */
@OptIn(ExperimentalTestApi::class)
class DocumentLoadStateGateFocusTest {

    @Test
    fun aFocusGroupInTheLoadedContentPassesFocusToItsFirstControl() = runDesktopComposeUiTest(width = 400, height = 300) {
        val tempDir = Files.createTempDirectory("ciacola-gate-focus-")
        val deckFile = tempDir.resolve("gate.deck.json")
        Files.writeString(
            deckFile,
            CanonicalJson.print(DeckDocument(id = "gate-deck", title = "Gate", slides = listOf(SlideSpec(id = "s1", title = "S1")))),
        )
        val store = DeckDocumentStore()
        val sync = DeckFileSync(deckFile, tempDir.resolve("recovery"), store)
        runBlocking { sync.open() }
        val controller = DocumentSyncController(store, sync)
        val group = FocusRequester()
        var groupItselfFocused = false
        try {
            setKeymapContent {
                CiacolaJewelTheme(isDark = true) {
                    DocumentLoadStateGate(store = store, controller = controller, onAllowClose = {}) {
                        Column(
                            Modifier
                                .onFocusChanged { groupItselfFocused = it.isFocused }
                                .focusRequester(group)
                                .focusGroup(),
                        ) {
                            Box(Modifier.size(20.dp).testTag("first-control").focusable())
                            Box(Modifier.size(20.dp).focusable())
                        }
                    }
                }
            }
            waitForIdle()
            runOnIdle { group.requestFocus() }
            waitForIdle()

            onNodeWithTag("first-control").assertIsFocused()
            assertFalse(groupItselfFocused, "the group itself must not take focus")
        } finally {
            sync.close()
            tempDir.toFile().deleteRecursively()
        }
    }
}
