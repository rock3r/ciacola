package dev.sebastiano.ciacola.studio

import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.inspector.design.DocumentThemeInspectorController
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Studio stores a deck's theme only when the author picks one. */
@OptIn(ExperimentalPathApi::class)
class StoredThemePickTest {
    private lateinit var root: Path

    @BeforeTest
    fun setUp() {
        root = Files.createTempDirectory("stored-theme-pick")
    }

    @AfterTest
    fun tearDown() {
        root.deleteRecursively()
    }

    private fun deck(defaultTheme: String) = DeckDocument(
        id = "deck",
        title = "Deck",
        slides = listOf(SlideSpec(id = "s", title = "S")),
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark"), "light" to DeckThemeSpec(preset = "keynoteLight")),
        defaultTheme = defaultTheme,
    )

    private fun themeAtOpen(document: DeckDocument, env: String? = null): String =
        resolveSelectedThemeForDeck(root, document.id, document, envTheme = env)

    /** Opens [document] as Studio does, and returns the theme controller of that session. */
    private fun open(document: DeckDocument, env: String? = null): DocumentThemeInspectorController {
        val store = DeckDocumentStore().apply { loadInitial(document) }
        return createDeckThemeController(store, root, document.id, themeAtOpen(document, env))
    }

    private fun storedThemes(): Map<String, String> = studioSessionStore(root).load().selectedThemeByDeck

    @Test
    fun aDeckWithoutAPickFollowsItsDefaultTheme() {
        assertEquals("dark", open(deck(defaultTheme = "dark")).activeThemeName)
        assertEquals(emptyMap(), storedThemes())
        assertEquals("light", open(deck(defaultTheme = "light")).activeThemeName)
    }

    @Test
    fun aPickSurvivesARestart() {
        open(deck(defaultTheme = "dark")).selectTheme("light")
        assertEquals("light", open(deck(defaultTheme = "dark")).activeThemeName)
    }

    @Test
    fun aPickOfTheDefaultThemeCountsAsAPick() {
        open(deck(defaultTheme = "dark")).selectTheme("dark")
        assertEquals("dark", open(deck(defaultTheme = "light")).activeThemeName)
    }

    @Test
    fun theLightAndDarkSwitchIsAPickToo() {
        val controller = open(deck(defaultTheme = "dark"))
        assertFalse(controller.selectPreview(light = false), "dark is shown already")
        assertEquals(mapOf("deck" to "dark"), storedThemes())
        assertTrue(controller.selectPreview(light = true))
        assertEquals(mapOf("deck" to "light"), storedThemes())
    }

    @Test
    fun theThemeOfTheEnvironmentVariableIsNotStored() {
        val controller = open(deck(defaultTheme = "dark"), env = "light")
        assertEquals("light", controller.activeThemeName)
        assertEquals(emptyMap(), storedThemes())

        controller.selectTheme("dark")
        assertEquals("light", themeAtOpen(deck(defaultTheme = "dark"), env = "light"), "the variable wins at each start")
        assertEquals("dark", themeAtOpen(deck(defaultTheme = "light")), "without it, the pick is used")
    }

    @Test
    fun aThemeThatTheDeckLostIsReplacedWithoutStoringTheReplacement() {
        val controller = open(deck(defaultTheme = "dark"))
        controller.selectTheme("light")
        val both = controller.store.document
        controller.store.edit("Remove theme") { it.copy(themes = it.themes - "light") }
        assertEquals("dark", controller.activeThemeName)
        assertEquals("light", themeAtOpen(both), "the pick is still there when the theme is back")
    }
}
