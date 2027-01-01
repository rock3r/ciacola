package dev.sebastiano.ciacola.welcome

import dev.sebastiano.ciacola.core.paths.CiacolaAppPaths.HostOs
import java.nio.file.Files
import java.nio.file.Path
import javax.swing.filechooser.FileSystemView

/**
 * Where the New Deck dialog starts: the folder of [openDeck], so that decks of one project stay together, or else
 * the documents folder of the user. Without a folder, Java's dialog can start in the program folder of Ciacola.
 */
internal fun newDeckFolder(openDeck: Path?, documents: () -> Path = ::documentsFolder): Path =
    openDeck?.toAbsolutePath()?.parent?.takeIf { Files.isDirectory(it) } ?: documents()

/** The documents folder of the user, which can have another name or place. The home folder when there is none. */
internal fun documentsFolder(
    hostOs: HostOs = HostOs.fromOsName(System.getProperty("os.name")),
    home: Path = Path.of(System.getProperty("user.home")),
    env: (String) -> String? = System::getenv,
    windowsDocuments: () -> Path = { FileSystemView.getFileSystemView().defaultDirectory.toPath() },
): Path {
    val named = when (hostOs) {
        // OneDrive often moves this folder, and only Windows knows where to.
        HostOs.Windows -> runCatching(windowsDocuments).getOrNull()
        HostOs.Linux -> linuxDocuments(home, env)
        HostOs.MacOs -> null
    }
    return listOfNotNull(named, home.resolve("Documents")).firstOrNull { Files.isDirectory(it) } ?: home
}

/** Linux desktops write the names of the folders, in the language of the user, into `user-dirs.dirs`. */
private fun linuxDocuments(home: Path, env: (String) -> String?): Path? = runCatching {
    val config = env("XDG_CONFIG_HOME")?.takeIf { it.isNotBlank() }?.let(Path::of) ?: home.resolve(".config")
    val value = Files.readAllLines(config.resolve("user-dirs.dirs"))
        .mapNotNull { DocumentsLine.matchEntire(it)?.groupValues?.get(1) }
        .lastOrNull()
        ?.replace(EscapedCharacter, "$1")
    when {
        value == null -> null
        value.startsWith("\$HOME") -> home.resolve(value.removePrefix("\$HOME").trimStart('/'))
        else -> Path.of(value).takeIf { it.isAbsolute }
    }
}.getOrNull()

private val DocumentsLine = Regex("""\s*XDG_DOCUMENTS_DIR\s*=\s*"(.*)"\s*""")
private val EscapedCharacter = Regex("""\\(.)""")
