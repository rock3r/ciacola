package dev.sebastiano.ciacola.inspector.insights

import androidx.compose.runtime.Immutable
import dev.sebastiano.ciacola.core.paths.CiacolaAppPaths
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.text.Normalizer
import java.util.Locale
import kotlin.io.path.extension
import kotlin.io.path.name
import kotlin.io.path.nameWithoutExtension

/** Directory under `CiacolaAppPaths.configDir` holding imported speaker style guides. */
const val STYLE_GUIDES_DIR_NAME: String = "style-guides"

/** Where a [SpeakerStyleGuide] comes from. */
enum class StyleGuideKind {
    /** Bundled with Ciacola. */
    Preset,

    /** A Markdown file the speaker imported into the library. */
    Imported,

    /** A Markdown file read in place for one run (`--style-guide=<path>`), not kept in the library. */
    File,
}

/**
 * A speaker's personal presentation style guide: plain Markdown, structured like
 * `docs/SEB-STYLE-GUIDE.md` (invariants, anti-patterns, earned exceptions, anchors).
 */
@Immutable
data class SpeakerStyleGuide(
    val id: String,
    val name: String,
    val kind: StyleGuideKind,
    val markdown: String,
) {
    /** The part of the guide the visual critique sends to the model. */
    val criticExcerpt: String by lazy { StyleGuideExcerpt.forCritic(markdown) }
}

/**
 * Picks the critic-relevant part of a style guide, so the model gets the rules rather than the
 * whole corpus write-up. Sections whose heading names anti-patterns, "never" rules, guardrails,
 * principles, ethos or exceptions are kept, with their subsections, plus any earned-exception line
 * found elsewhere so a rule never reaches the critic without its qualification. A guide with none
 * of those sections is sent whole. Either way the result is capped at [MAX_CHARS], cut at a line break.
 */
object StyleGuideExcerpt {
    const val MAX_CHARS: Int = 6_000

    private val HEADING = Regex("""^(#{1,6})\s+(.*)$""")
    private val CRITIC_HEADING = Regex("""(?i)anti-?patterns?|\bnever\b|guardrails?|ethos|philosoph|principles?|exceptions?""")
    private val FENCE = Regex("""^\s*(```|~~~)""")
    private val EXCEPTION_LINE = Regex("""(?i)\bearned exceptions?\b|\bexceptions?\W{0,3}:""")

    fun forCritic(markdown: String, maxChars: Int = MAX_CHARS): String {
        val lines = markdown.replace("\r\n", "\n").replace('\r', '\n').lines()
        val headings = ArrayList<Triple<Int, Int, String>>()
        val fenced = BooleanArray(lines.size)
        var inFence = false
        lines.forEachIndexed { index, line ->
            val fenceLine = FENCE.containsMatchIn(line)
            if (fenceLine) inFence = !inFence
            fenced[index] = inFence || fenceLine
            if (!fenced[index]) {
                HEADING.matchEntire(line.trimEnd())?.let { headings += Triple(index, it.groupValues[1].length, it.groupValues[2]) }
            }
        }
        val keep = BooleanArray(lines.size)
        for ((index, level, text) in headings) {
            if (level < 2 || !CRITIC_HEADING.containsMatchIn(text)) continue
            val end = headings.firstOrNull { (other, otherLevel, _) -> other > index && otherLevel <= level }?.first ?: lines.size
            for (k in index until end) keep[k] = true
        }
        val body = if (keep.none { it }) {
            lines.joinToString("\n").trim()
        } else {
            val exceptions = lines.indices
                .filter { !keep[it] && !fenced[it] && EXCEPTION_LINE.containsMatchIn(lines[it]) }
                .map { lines[it].trim() }
            val kept = lines.filterIndexed { k, _ -> keep[k] }.joinToString("\n").trim()
            if (exceptions.isEmpty()) kept else kept + "\n\n## Earned exceptions elsewhere in the guide\n" + exceptions.joinToString("\n")
        }
        return cap(body.replace(Regex("""\n{3,}"""), "\n\n"), maxChars)
    }

    private fun cap(text: String, maxChars: Int): String {
        if (text.length <= maxChars) return text
        val cut = text.lastIndexOf('\n', maxChars).takeIf { it > maxChars / 2 } ?: maxChars
        return text.substring(0, cut).trim()
    }
}

/** Thrown when a style guide cannot be imported or found; the message is shown to the speaker. */
class StyleGuideException(message: String) : IllegalArgumentException(message)

/**
 * Bundled presets plus the speaker's imported guides under
 * `CiacolaAppPaths.configDir/style-guides/<id>.md`, and which one Hector's visual critique uses.
 * With nothing picked (or the picked guide gone or unreadable), the default is [DEFAULT_PRESET_ID].
 */
class StyleGuideLibrary(
    private val rootDir: Path,
    private val presets: List<SpeakerStyleGuide> = bundledPresets(),
) {
    constructor(appPaths: CiacolaAppPaths) : this(appPaths.configDir.resolve(STYLE_GUIDES_DIR_NAME))

    init {
        require(presets.any { it.id == DEFAULT_PRESET_ID }) { "The default style guide preset is missing." }
    }

    private val lock = Any()

    /** Presets first, then imported guides by name. Unreadable files are skipped. */
    fun list(): List<SpeakerStyleGuide> = synchronized(lock) { presets + importedGuides() }

    fun find(id: String): SpeakerStyleGuide? = list().firstOrNull { it.id == id }

    /**
     * ID of the guide in use: the stored pick when [list] still has it, else [DEFAULT_PRESET_ID]. Another
     * program can empty the file of the pick or save it as something that is not UTF-8 text. The stored
     * pick stays, so the guide is in use again when its file is.
     */
    fun selectedId(): String = synchronized(lock) {
        val stored = runCatching { Files.readString(selectionFile).trim() }.getOrNull().orEmpty()
        if (find(stored) != null) stored else DEFAULT_PRESET_ID
    }

    fun selected(): SpeakerStyleGuide = find(selectedId()) ?: presets.first { it.id == DEFAULT_PRESET_ID }

    fun select(id: String): SpeakerStyleGuide = synchronized(lock) {
        val guide = find(id) ?: throw StyleGuideException("No style guide called '$id'.")
        Files.createDirectories(rootDir)
        writeAtomically(selectionFile, guide.id)
        guide
    }

    /**
     * Copies the Markdown file at [source] into the library (replacing an earlier import with the
     * same name), selects it and returns it.
     */
    fun import(source: Path): SpeakerStyleGuide = synchronized(lock) {
        val markdown = readGuideFile(source)
        val id = importedIdFor(source)
        Files.createDirectories(rootDir)
        writeAtomically(importedFile(id), markdown)
        writeAtomically(selectionFile, id)
        toImported(id, markdown)
    }

    /**
     * Resolves a CLI `--style-guide` value: a library ID, else a Markdown file path read in place.
     */
    fun resolve(idOrPath: String): SpeakerStyleGuide {
        val arg = idOrPath.trim()
        if (arg.isEmpty()) throw StyleGuideException("Style guide must not be blank.")
        find(arg)?.let { return it }
        val file = runCatching { Path.of(arg) }.getOrNull()
        if (file == null || !Files.isRegularFile(file)) {
            val known = list().joinToString(", ") { it.id }
            throw StyleGuideException("No style guide called '$arg', and no Markdown file at that path. Known guides: $known.")
        }
        val markdown = readGuideFile(file)
        return SpeakerStyleGuide(
            id = file.toAbsolutePath().normalize().toString(),
            name = titleOf(markdown) ?: file.nameWithoutExtension,
            kind = StyleGuideKind.File,
            markdown = markdown,
        )
    }

    private val selectionFile: Path get() = rootDir.resolve(SELECTION_FILE_NAME)

    private fun importedFile(id: String): Path = rootDir.resolve("$id.md")

    private fun isSafeId(id: String): Boolean = id.isNotEmpty() && !id.startsWith('.') && !UNSAFE_ID.containsMatchIn(id)

    private fun importedGuides(): List<SpeakerStyleGuide> {
        if (!Files.isDirectory(rootDir)) return emptyList()
        val files = Files.list(rootDir).use { stream ->
            stream.filter { Files.isRegularFile(it) && it.name.endsWith(".md") }.toList()
        }
        return files
            .mapNotNull { file ->
                val id = file.name.removeSuffix(".md")
                if (!isSafeId(id) || presets.any { it.id == id }) return@mapNotNull null
                runCatching { Files.readString(file).removePrefix(BYTE_ORDER_MARK) }.getOrNull()
                    ?.takeIf { it.isNotBlank() }
                    ?.let { toImported(id, it) }
            }
            .sortedWith(compareBy<SpeakerStyleGuide> { it.name.lowercase(Locale.ROOT) }.thenBy { it.id })
    }

    private fun toImported(id: String, markdown: String) =
        SpeakerStyleGuide(id = id, name = titleOf(markdown) ?: id, kind = StyleGuideKind.Imported, markdown = markdown)

    private fun importedIdFor(source: Path): String {
        // macOS hands out decomposed names, so the same name is composed first.
        val fileName = Normalizer.normalize(source.nameWithoutExtension, Normalizer.Form.NFC).lowercase(Locale.ROOT)
        val ascii = fileName
            .replace(UNSAFE_ID, "-")
            .trim('-', '.')
            .ifEmpty { "style-guide" }
        // An ID keeps ASCII only. A hash of the full name keeps two names apart that differ in the
        // characters it drops, such as two Japanese ones, so one guide never replaces the other.
        val base = if (fileName.any { it.code > 0x7F }) "$ascii-${fileName.hashCode().toUInt().toString(16)}" else ascii
        return if (presets.any { it.id == base }) "$base-imported" else base
    }

    private fun readGuideFile(source: Path): String {
        if (!Files.isRegularFile(source)) throw StyleGuideException("${source.name} is not a file.")
        if (source.extension.lowercase(Locale.ROOT) !in MARKDOWN_EXTENSIONS) {
            throw StyleGuideException("A style guide must be a Markdown file (.md or .markdown).")
        }
        val size = runCatching { Files.size(source) }.getOrElse { throw StyleGuideException("Could not read ${source.name}.") }
        if (size > MAX_GUIDE_BYTES) throw StyleGuideException("${source.name} is too large for a style guide (over 512 KB).")
        val markdown = try {
            StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(java.nio.ByteBuffer.wrap(Files.readAllBytes(source)))
                .toString()
                .removePrefix(BYTE_ORDER_MARK)
        } catch (_: CharacterCodingException) {
            throw StyleGuideException("${source.name} is not UTF-8 text.")
        }
        if (markdown.isBlank()) throw StyleGuideException("${source.name} is empty.")
        return markdown
    }

    private fun writeAtomically(target: Path, text: String) {
        val tmp = Files.createTempFile(rootDir, ".style-guide-", ".tmp")
        try {
            Files.writeString(tmp, text, StandardCharsets.UTF_8)
            try {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING)
            }
        } finally {
            Files.deleteIfExists(tmp)
        }
    }

    companion object {
        /** Seb's style guide: the default when no guide is picked. */
        const val DEFAULT_PRESET_ID: String = "seb"

        /** Some editors start a UTF-8 file with it. It would hide a heading on the first line. */
        private const val BYTE_ORDER_MARK: String = "\uFEFF"

        private const val SELECTION_FILE_NAME: String = "selected"
        private const val MAX_GUIDE_BYTES: Long = 512L * 1024L
        private val MARKDOWN_EXTENSIONS = setOf("md", "markdown")
        private val UNSAFE_ID = Regex("""[^a-z0-9._-]+""")
        private val TITLE = Regex("""^#\s+(.+)$""")

        private val PRESET_RESOURCES = listOf(DEFAULT_PRESET_ID to "insights/style-guides/seb.md")

        fun bundledPresets(
            classLoader: ClassLoader = StyleGuideLibrary::class.java.classLoader,
        ): List<SpeakerStyleGuide> = PRESET_RESOURCES.map { (id, path) ->
            val markdown = classLoader.getResourceAsStream(path)?.use { it.readBytes().toString(StandardCharsets.UTF_8) }
                ?: error("Bundled style guide not found: '$path'")
            SpeakerStyleGuide(id = id, name = titleOf(markdown) ?: id, kind = StyleGuideKind.Preset, markdown = markdown)
        }

        /** The guide's first `# ` heading, if any. */
        fun titleOf(markdown: String): String? = markdown.lineSequence()
            .map { it.trim() }
            .firstNotNullOfOrNull { TITLE.matchEntire(it)?.groupValues?.get(1)?.trim() }
            ?.takeIf { it.isNotEmpty() }
    }
}
