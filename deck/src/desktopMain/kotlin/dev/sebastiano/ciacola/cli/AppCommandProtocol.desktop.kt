package dev.sebastiano.ciacola.cli

import java.io.File
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.PosixFilePermissions
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * The local protocol between scripts/ciacola-cli and a running Ciacola app.
 *
 * The app listens on a Unix domain socket in [AppCommandRegistry.directory], a folder only the
 * same user can open (0700), and describes itself in a registry entry next to it. A connection
 * carries one [AppCommandRequest] line and gets back [AppCommandEvent] lines: output lines, then
 * one event with the exit code or with the reason the app refused to run the command. Every line is
 * one JSON object.
 */
object AppCommandProtocol {
    const val VERSION: Int = 1

    val json: Json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = false
    }

    fun encodeRequest(request: AppCommandRequest): String = json.encodeToString(AppCommandRequest.serializer(), request)

    fun decodeRequest(line: String): AppCommandRequest = json.decodeFromString(AppCommandRequest.serializer(), line)

    fun encodeEvent(event: AppCommandEvent): String = json.encodeToString(AppCommandEvent.serializer(), event)

    fun decodeEvent(line: String): AppCommandEvent = json.decodeFromString(AppCommandEvent.serializer(), line)
}

/**
 * One request. [type] is `run` or `status`. For `run`, [steps] are the commands to run, one after
 * the other: each is the tool and the arguments DeckCli would pass to it, with every path made
 * absolute. [deckPath] is the canonical path of the deck they read. The app runs them only when
 * [deckPath] is the deck it has open, [stamp] is its own build stamp and [environment] is its own
 * [AppEnvironment] fingerprint.
 */
@Serializable
data class AppCommandRequest(
    val version: Int = AppCommandProtocol.VERSION,
    val type: String = TYPE_RUN,
    val stamp: String,
    val deckPath: String? = null,
    val steps: List<AppCommandStep> = emptyList(),
    val environment: String? = null,
) {
    companion object {
        const val TYPE_RUN: String = "run"
        const val TYPE_STATUS: String = "status"
    }
}

/** One command: `agent` or `canonicalizer`, and its arguments. */
@Serializable
data class AppCommandStep(val tool: String, val args: List<String>)

/**
 * One response line. Exactly one of these is set: [out] or [err] (a line of output, with
 * [newline] false for a last line that has no line break), [exit] (the command finished), [refused]
 * (the app did not run it, and why), or [status] (the answer to a `status` request).
 */
@Serializable
data class AppCommandEvent(
    val out: String? = null,
    val err: String? = null,
    val newline: Boolean = true,
    val exit: Int? = null,
    val refused: String? = null,
    val status: AppCommandStatus? = null,
)

/** What the app has open right now. */
@Serializable
data class AppCommandStatus(
    val pid: Long,
    val stamp: String,
    val deckPath: String? = null,
    val presenting: Boolean = false,
    val unsavedChanges: Boolean = false,
)

/** A registry entry: one running app, its socket and the deck it has open. */
@Serializable
data class AppCommandRegistryEntry(
    val pid: Long,
    val socket: String,
    val stamp: String,
    val deckPath: String? = null,
)

/**
 * Registry entries live in one folder per user: `~/Library/Application Support/Ciacola/cli` on
 * macOS and `~/.local/share/ciacola/cli` elsewhere. The folder does not follow
 * `-Dciacola.home.dir`, so the command line finds an app whatever home folder the app uses.
 * `-Dciacola.cli.registry.dir` (or `CIACOLA_CLI_REGISTRY_DIR`) moves it, for tests.
 * scripts/ciacola-cli checks the same folder before it starts a JVM.
 */
object AppCommandRegistry {
    const val DIRECTORY_PROPERTY: String = "ciacola.cli.registry.dir"
    const val DIRECTORY_ENV: String = "CIACOLA_CLI_REGISTRY_DIR"

    fun directory(
        property: (String) -> String? = System::getProperty,
        env: (String) -> String? = System::getenv,
    ): Path {
        property(DIRECTORY_PROPERTY)?.takeIf { it.isNotBlank() }?.let { return Path.of(it) }
        env(DIRECTORY_ENV)?.takeIf { it.isNotBlank() }?.let { return Path.of(it) }
        val home = Path.of(property("user.home") ?: ".")
        val mac = property("os.name").orEmpty().lowercase().let { "mac" in it || "darwin" in it }
        return if (mac) {
            home.resolve("Library").resolve("Application Support").resolve("Ciacola").resolve("cli")
        } else {
            home.resolve(".local").resolve("share").resolve("ciacola").resolve("cli")
        }
    }

    /** Creates [dir] if needed and makes it private to this user (0700). */
    fun ensurePrivateDirectory(dir: Path) {
        Files.createDirectories(dir)
        runCatching { Files.setPosixFilePermissions(dir, PosixFilePermissions.fromString("rwx------")) }
    }

    fun entryFile(dir: Path, pid: Long): Path = dir.resolve("$pid.json")

    fun socketFile(dir: Path, pid: Long): Path = dir.resolve("$pid.sock")

    /** Writes [entry] atomically, so a reader never sees half a file. */
    fun write(dir: Path, entry: AppCommandRegistryEntry) {
        ensurePrivateDirectory(dir)
        val target = entryFile(dir, entry.pid)
        val temp = dir.resolve("${entry.pid}.json.tmp")
        Files.writeString(temp, AppCommandProtocol.json.encodeToString(AppCommandRegistryEntry.serializer(), entry))
        Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    }

    /** Reads every entry; an entry that does not parse is skipped. */
    fun readAll(dir: Path): List<Pair<Path, AppCommandRegistryEntry>> {
        val files = dir.toFile().listFiles { file -> file.isFile && file.name.endsWith(".json") }.orEmpty()
        return files.sortedBy { it.name }.mapNotNull { file ->
            runCatching {
                file.toPath() to AppCommandProtocol.json.decodeFromString(
                    AppCommandRegistryEntry.serializer(),
                    file.readText(StandardCharsets.UTF_8),
                )
            }.getOrNull()
        }
    }

    /** Deletes the entry and the socket of [pid]. */
    fun remove(dir: Path, pid: Long) {
        runCatching { Files.deleteIfExists(entryFile(dir, pid)) }
        runCatching { Files.deleteIfExists(socketFile(dir, pid)) }
    }
}

/**
 * The build stamp: a hash of the sources this build was made from, written by the Gradle task
 * `:deck:generateBuildStamp` into the resource `ciacola-build-stamp.txt`. The app and the staged
 * command line read the same resource, so equal stamps mean the same code.
 */
object AppBuildStamp {
    const val RESOURCE: String = "ciacola-build-stamp.txt"

    val current: String? by lazy {
        AppBuildStamp::class.java.classLoader.getResourceAsStream(RESOURCE)
            ?.use { it.readBytes().toString(StandardCharsets.UTF_8).trim() }
            ?.takeIf { it.isNotEmpty() }
    }
}

/**
 * A SHA-256 checksum of the environment variables the deck tools read: every `CIACOLA_*` (except
 * the command line's own `CIACOLA_CLI_*`), `SYSTEMONE_*` and `XDG_*` variable, and `HOME`,
 * `APPDATA` and `LOCALAPPDATA`. The app runs a command only when the command line has the same
 * checksum, so a command never sees other settings or folders in the app than it would see on its
 * own. Only the checksum leaves the process, never the values.
 */
object AppEnvironment {
    private val prefixes = listOf("CIACOLA_", "SYSTEMONE_", "XDG_")
    private val names = setOf("HOME", "APPDATA", "LOCALAPPDATA")

    val current: String by lazy { fingerprint(System.getenv()) }

    fun fingerprint(env: Map<String, String>): String {
        val relevant = env.filterKeys { name ->
            (name in names || prefixes.any(name::startsWith)) && !name.startsWith("CIACOLA_CLI_")
        }
        val text = relevant.toSortedMap().entries.joinToString("\n") { (name, value) -> "$name=$value" }
        val digest = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(StandardCharsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }
}

/** The canonical form of [path], used to compare deck files. */
internal fun canonicalDeckPath(path: String): String =
    runCatching { File(path).canonicalPath }.getOrElse { File(path).absolutePath }
