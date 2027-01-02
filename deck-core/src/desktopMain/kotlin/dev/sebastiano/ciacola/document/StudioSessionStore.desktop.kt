package dev.sebastiano.ciacola.document

import dev.sebastiano.ciacola.core.logging.CiacolaLoggers
import dev.sebastiano.ciacola.core.paths.copyDamagedStateFile
import dev.sebastiano.ciacola.core.paths.migrateLegacyStateFile
import java.nio.charset.StandardCharsets
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.concurrent.ConcurrentHashMap
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Non-authored Studio session preferences persisted in `session.json` (see [StudioSessionStore]).
 *
 * Strictly holds session selection and workspace layout only (active deck, last slide & beat per
 * deck, selected theme per deck, workspace panel layout). Never stores authored slide content,
 * styles, or motion overrides.
 */
@Serializable
data class StudioSessionState(
    val activeDeckId: String? = null,
    /** The file of the active deck when it is not in the deck catalog. Its id can equal a catalog id. */
    val activeDeckFile: String? = null,
    /** In this map and the next two, the key is the deck's id, or the file path of a deck outside the catalog. */
    val lastSlideIdByDeck: Map<String, String> = emptyMap(),
    val lastBeatByDeck: Map<String, Int> = emptyMap(),
    val selectedThemeByDeck: Map<String, String> = emptyMap(),
    val workspaceLayout: WorkspaceLayoutState = WorkspaceLayoutState(),
)

/** The width of the right panel until the user changes it. */
const val DEFAULT_INSPECTOR_WIDTH_DP = 388f

@Serializable
data class WorkspaceLayoutState(
    val inspectorOpen: Boolean = false,
    val timelineOpen: Boolean = false,
    val inspectorWidthDp: Float = DEFAULT_INSPECTOR_WIDTH_DP,
    /** The share of the inspector's height, under the tab row, above the Speaker Notes divider. */
    val speakerNotesSplitFraction: Float = 0.7f,
    val timelineHeightDp: Float = 260f,
    val activeInspectorTab: String = "element",
    val presenterNotesFontSizeSp: Float = 20f,
    /** Ids of the inspector sections the author collapsed. */
    val collapsedInspectorSections: List<String> = emptyList(),
    /** For each set of connected screens, the id of the screen that shows the slides when presenting. */
    val presentScreenChoices: Map<String, String> = emptyMap(),
    /** For each set of connected screens, the id of the screen that shows the presenter view when presenting. */
    val presenterScreenChoices: Map<String, String> = emptyMap(),
    /** Whether presenting starts with a warm-up that draws every beat and transition once. */
    val presentationWarmUp: Boolean = true,
    /**
     * Where the presentation warm-up notice sits over the stage: the share of the free width to its
     * left and of the free height above it. `1, 1` is the bottom-right corner.
     */
    val warmUpNoticeX: Float = 1f,
    val warmUpNoticeY: Float = 1f,
)

/**
 * Persistence store for [StudioSessionState] in [sessionFile].
 *
 * When [sessionFile] does not exist yet and [legacySessionFile] (the `.storyboard/session.json` of
 * earlier releases) does, the first read copies it to [sessionFile]. Writes only ever go to
 * [sessionFile], and the legacy file is never deleted. An unreadable legacy file is not copied: the
 * first readable one of [otherLegacySessionFiles] is copied then. Without one, the store starts from
 * defaults. The first write after an unreadable [sessionFile] keeps it as `session.corrupt.json`.
 */
class StudioSessionStore(
    val sessionFile: Path,
    val legacySessionFile: Path? = null,
    val otherLegacySessionFiles: List<Path> = emptyList(),
) {
    private val legacyFiles: List<Path> = listOfNotNull(legacySessionFile) + otherLegacySessionFiles

    private val json = Json {
        prettyPrint = true
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun load(): StudioSessionState = synchronized(lockFor(sessionFile)) {
        loadUnlocked()
    }

    fun save(state: StudioSessionState) = synchronized(lockFor(sessionFile)) {
        saveUnlocked(state)
    }

    fun update(transform: (StudioSessionState) -> StudioSessionState): StudioSessionState =
        synchronized(lockFor(sessionFile)) {
            val next = transform(loadUnlocked())
            saveUnlocked(next)
            next
        }

    /** Whether a saved session exists, in [sessionFile] or in a legacy file. */
    fun hasSavedSession(): Boolean = Files.isRegularFile(sessionFile) || legacyFiles.any { Files.isRegularFile(it) }

    private fun loadUnlocked(): StudioSessionState {
        if (!Files.exists(sessionFile)) {
            legacyFiles.any { legacyFile ->
                migrateLegacyStateFile(legacyFile, sessionFile, CiacolaLoggers.Deck) { raw ->
                    json.decodeFromString(StudioSessionState.serializer(), raw)
                    true
                }
            }
        }
        if (!Files.exists(sessionFile)) return StudioSessionState()
        return readSessionFile().getOrElse { StudioSessionState() }
    }

    private fun readSessionFile(): Result<StudioSessionState> = runCatching {
        json.decodeFromString(StudioSessionState.serializer(), Files.readString(sessionFile, StandardCharsets.UTF_8))
    }

    private fun saveUnlocked(state: StudioSessionState) {
        // The new state starts from defaults when the file is damaged, so keep what was in it.
        if (Files.exists(sessionFile) && readSessionFile().isFailure) {
            val copy = copyDamagedStateFile(sessionFile)
            CiacolaLoggers.Deck.warn("Replacing a session file that cannot be read; copy kept: {}", copy != null)
        }
        val normalized = sessionFile.toAbsolutePath().normalize()
        val parent = normalized.parent ?: Path.of(".")
        Files.createDirectories(parent)
        val tmp = Files.createTempFile(parent, ".${normalized.fileName}.", ".tmp")
        val content = json.encodeToString(StudioSessionState.serializer(), state) + "\n"
        try {
            Files.writeString(tmp, content, StandardCharsets.UTF_8)
            try {
                Files.move(tmp, normalized, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(tmp, normalized, StandardCopyOption.REPLACE_EXISTING)
            }
        } finally {
            runCatching { Files.deleteIfExists(tmp) }
        }
    }

    private companion object {
        private val fileLocks = ConcurrentHashMap<Path, Any>()

        private fun lockFor(sessionFile: Path): Any =
            fileLocks.computeIfAbsent(sessionFile.toAbsolutePath().normalize()) { Any() }
    }
}
