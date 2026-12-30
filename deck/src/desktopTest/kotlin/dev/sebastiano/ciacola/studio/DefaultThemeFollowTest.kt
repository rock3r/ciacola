package dev.sebastiano.ciacola.studio

import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.SlideSpec
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

/** An open deck shows its new `defaultTheme` at once, unless the author picked a theme. */
@OptIn(ExperimentalTestApi::class, ExperimentalPathApi::class)
class DefaultThemeFollowTest {
    private val root: Path = Files.createTempDirectory("ciacola-default-theme-")

    private val document = DeckDocument(
        id = "talk",
        title = "Talk",
        slides = listOf(SlideSpec(id = "one", title = "One", beats = listOf(BeatSpec()))),
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark"), "light" to DeckThemeSpec(preset = "keynoteLight")),
        defaultTheme = "dark",
    )

    @AfterTest
    fun cleanUp() = root.deleteRecursively()

    private fun storedThemes(): Map<String, String> = studioSessionStore(root).load().selectedThemeByDeck

    private inner class Studio(private val test: ComposeUiTest, env: String? = null) {
        val store = DeckDocumentStore().also { it.loadInitial(document) }
        private lateinit var shown: StudioDeckTheme

        init {
            test.setContent { shown = rememberStudioDeckTheme(root, document.id, store, envTheme = env) }
        }

        fun pick(theme: String) = test.runOnIdle { shown.controller.selectTheme(theme) }

        fun edit(change: (DeckDocument) -> DeckDocument) = test.runOnIdle { store.edit("Change") { change(it) } }

        fun undo() = test.runOnIdle { store.undo() }

        fun changeOutside(change: (DeckDocument) -> DeckDocument) = test.runOnIdle { store.applyExternalChange(change(store.document)) }

        fun assertShows(theme: String, message: String? = null) = test.runOnIdle {
            assertEquals(theme, shown.name, message)
            assertEquals(theme, shown.controller.activeThemeName, message)
        }
    }

    @Test
    fun `a new default theme from outside shows at once, and stores no pick`() = runComposeUiTest {
        val studio = Studio(this)
        studio.assertShows("dark")
        studio.changeOutside { it.copy(defaultTheme = "light") }
        studio.assertShows("light")
        assertEquals(emptyMap<String, String>(), storedThemes())
    }

    @Test
    fun `undo of a new default theme shows the one before`() = runComposeUiTest {
        val studio = Studio(this)
        studio.edit { it.copy(defaultTheme = "light") }
        studio.assertShows("light")
        studio.undo()
        studio.assertShows("dark")
    }

    @Test
    fun `a picked theme stays when the default theme changes`() = runComposeUiTest {
        val studio = Studio(this)
        studio.pick("dark")
        studio.changeOutside { it.copy(defaultTheme = "light") }
        studio.assertShows("dark")
    }

    @Test
    fun `a theme picked before this start stays when the default theme changes`() = runComposeUiTest {
        persistSelectedThemeForDeck(root, document.id, "dark")
        val studio = Studio(this)
        studio.changeOutside { it.copy(defaultTheme = "light") }
        studio.assertShows("dark")
    }

    @Test
    fun `the environment variable stays when the default theme changes`() = runComposeUiTest {
        val studio = Studio(this, env = "dark")
        studio.changeOutside { it.copy(defaultTheme = "light") }
        studio.assertShows("dark")
    }

    @Test
    fun `the default theme stands in for a picked theme until undo brings it back`() = runComposeUiTest {
        val studio = Studio(this)
        studio.pick("light")
        studio.edit { it.copy(themes = it.themes - "light") }
        studio.assertShows("dark")
        studio.undo()
        studio.assertShows("light")
    }
}
