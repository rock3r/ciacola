package dev.sebastiano.ciacola.studio

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import dev.bnorm.storyboard.Storyboard
import dev.sebastiano.ciacola.DeckCatalog
import dev.sebastiano.ciacola.DeckEntry
import dev.sebastiano.ciacola.discoverEntries
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.CanonicalJson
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
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking

/**
 * A copy of a deck file keeps the deck's id. Studio must still remember the theme and the slide of each
 * file on its own, both while it runs and in `session.json`.
 */
@OptIn(ExperimentalTestApi::class, ExperimentalPathApi::class)
class CopiedDeckThemeTest {
    private val root: Path = Files.createTempDirectory("ciacola-copied-theme-")
    private val storyboardDir: Path = root.resolve(".storyboard")
    private val decksDir: Path = Files.createDirectories(root.resolve("decks"))
    private val elsewhere: Path = Files.createDirectories(root.resolve("elsewhere"))

    private val document = DeckDocument(
        id = "talk",
        title = "Talk",
        slides = listOf(
            SlideSpec(id = "one", title = "One", beats = listOf(BeatSpec())),
            SlideSpec(id = "two", title = "Two", beats = listOf(BeatSpec())),
            SlideSpec(id = "three", title = "Three", beats = listOf(BeatSpec())),
        ),
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark"), "light" to DeckThemeSpec(preset = "keynoteLight")),
        defaultTheme = "dark",
    )

    private val originalFile = write(decksDir.resolve("talk.deck.json"))
    private val copyFile = write(elsewhere.resolve("talk.deck.json"))

    @AfterTest
    fun cleanUp() = root.deleteRecursively()

    private fun write(file: Path, id: String = "talk"): Path =
        Files.writeString(file, CanonicalJson.print(document.copy(id = id)))

    private fun catalog(): List<DeckEntry> = DeckCatalog.discoverEntries(decksDir, forceRefresh = true)

    private fun original(): DeckEntry = catalog().single { it.id == "talk" }

    /** The deck of Open… on [file]. */
    private fun opened(file: Path): DeckEntry = assertNotNull(externalDeckEntryFor(file, catalog()))

    private fun keyOf(deck: DeckEntry): String = sessionKeyFor(deck, catalog(), decksDir.toString())

    private fun storedThemes(): Map<String, String> = studioSessionStore(storyboardDir).load().selectedThemeByDeck

    /** The theme that [deck] shows at the next start of Studio. */
    private fun themeAtStart(deck: DeckEntry, env: String? = null): String =
        resolveSelectedThemeForDeck(storyboardDir, keyOf(deck), document, envTheme = env)

    /** Studio's theme state. [open] switches the deck as Studio does: each open has a new store. */
    private inner class Studio(private val test: ComposeUiTest, first: DeckEntry, env: String? = null) {
        private var session by mutableStateOf(sessionOf(first))
        private lateinit var shown: StudioDeckTheme

        init {
            test.setContent {
                val (key, store) = session
                shown = rememberStudioDeckTheme(storyboardDir, key, store, envTheme = env)
            }
        }

        private fun sessionOf(deck: DeckEntry) =
            keyOf(deck) to DeckDocumentStore().also { it.loadInitial(document) }

        fun open(deck: DeckEntry) {
            val next = sessionOf(deck)
            test.runOnIdle { session = next }
        }

        fun pick(theme: String) = test.runOnIdle { shown.controller.selectTheme(theme) }

        fun changeOutside(change: (DeckDocument) -> DeckDocument) =
            test.runOnIdle { session.second.applyExternalChange(change(session.second.document)) }

        fun assertShows(theme: String, message: String? = null) = test.runOnIdle {
            assertEquals(theme, shown.name, message)
            assertEquals(theme, shown.controller.activeThemeName, message)
        }
    }

    @Test
    fun aCopyDoesNotOpenWithTheThemePickedInTheOriginal() = runComposeUiTest {
        val studio = Studio(this, original())
        studio.pick("light")
        studio.assertShows("light")

        studio.open(opened(copyFile))
        studio.assertShows("dark", "the copy has no pick, so it shows its default theme")
        assertEquals(mapOf("talk" to "light"), storedThemes(), "opening the copy stores nothing")
        assertEquals("dark", themeAtStart(opened(copyFile)))
    }

    @Test
    fun aThemePickedInACopyStaysInTheCopy() = runComposeUiTest {
        val studio = Studio(this, opened(copyFile))
        studio.pick("light")

        studio.open(original())
        studio.assertShows("dark")
        val otherCopy = opened(write(elsewhere.resolve("talk copy.deck.json")))
        studio.open(otherCopy)
        studio.assertShows("dark")
        studio.open(opened(copyFile))
        studio.assertShows("light", "the copy remembers its own pick")

        assertEquals("light", themeAtStart(opened(copyFile)))
        assertEquals("dark", themeAtStart(original()))
        assertEquals("dark", themeAtStart(otherCopy))
    }

    @Test
    fun theSameFileKeepsThePickWhenItOpensAgain() = runComposeUiTest {
        // The variable wins at a start, so only the pick of this run can bring the light theme back.
        val studio = Studio(this, opened(copyFile), env = "dark")
        studio.pick("light")
        studio.open(opened(copyFile))
        studio.assertShows("light")
    }

    @Test
    fun aReloadKeepsThePick() = runComposeUiTest {
        val studio = Studio(this, opened(copyFile), env = "dark")
        studio.pick("light")
        studio.changeOutside { it.copy(title = "Changed outside", themes = it.themes + ("extra" to DeckThemeSpec())) }
        studio.assertShows("light")
    }

    @Test
    fun aCatalogDeckKeepsThePickStoredWithItsId() = runComposeUiTest {
        persistSelectedThemeForDeck(storyboardDir, "talk", "light")
        val studio = Studio(this, original())
        studio.assertShows("light")
        studio.open(opened(copyFile))
        studio.assertShows("dark", "a pick stored with the id belongs to the catalog deck")
    }

    @Test
    fun theEnvironmentVariableStillWinsAtTheStartOfACopy() {
        persistSelectedThemeForDeck(storyboardDir, keyOf(opened(copyFile)), "dark")
        assertEquals("light", themeAtStart(opened(copyFile), env = "light"))
        assertEquals("dark", themeAtStart(opened(copyFile)))
    }

    @Test
    fun theKeyIsTheIdForACatalogDeckAndThePathForAnyOtherFile() {
        assertEquals("talk", keyOf(original()))
        assertEquals("talk", keyOf(opened(originalFile)), "Open… on the file of a catalog deck")
        assertEquals(copyFile.toString(), keyOf(opened(copyFile)))
        val detour = elsewhere.resolve("..").resolve("elsewhere").resolve(copyFile.fileName)
        assertEquals(copyFile.toString(), keyOf(DeckEntry(id = "talk", title = "Talk", externalFilePath = detour.toString())))

        val foundation = catalog().single { it.id == DeckCatalog.FOUNDATION_ID }
        assertNull(foundation.externalFilePath, "a built-in deck has no path of its own")
        assertEquals(DeckCatalog.FOUNDATION_ID, keyOf(foundation))
        val foundationFile = write(decksDir.resolve("foundation.deck.json"), id = DeckCatalog.FOUNDATION_ID)
        assertEquals(DeckCatalog.FOUNDATION_ID, keyOf(opened(foundationFile)))
    }

    @Test
    fun aCopyHasItsOwnSlidePosition() = runBlocking {
        val controller = DeckSessionNavigationController(studioSessionStore(storyboardDir))
        fun position(deck: DeckEntry, scene: Int) =
            sessionPositionAt(keyOf(deck), document.slides, Storyboard.Index(scene, 0))
        controller.persist(flowOf(position(original(), scene = 1)))
        controller.persist(flowOf(position(opened(copyFile), scene = 2)))

        val session = studioSessionStore(storyboardDir).load()
        assertEquals(Storyboard.Index(1, 0), sessionRestoreTarget(session, keyOf(original()), document.slides))
        assertEquals(Storyboard.Index(2, 0), sessionRestoreTarget(session, keyOf(opened(copyFile)), document.slides))
    }
}
