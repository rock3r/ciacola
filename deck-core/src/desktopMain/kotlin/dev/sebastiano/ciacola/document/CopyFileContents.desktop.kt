package dev.sebastiano.ciacola.document

import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption

/**
 * Copies what is in [source] to the new file [target]. Throws [FileAlreadyExistsException] when [target] exists.
 *
 * [Files.copy] also copies the read-only mark of a file. Windows then refuses to delete or replace the copy, so a
 * copy that Studio works with needs this function.
 */
fun copyFileContents(source: Path, target: Path) {
    Files.newInputStream(source).use { input ->
        val output = Files.newOutputStream(target, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)
        try {
            output.use { input.copyTo(it) }
        } catch (e: Throwable) {
            runCatching { Files.deleteIfExists(target) }
            throw e
        }
    }
}
