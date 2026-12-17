package dev.sebastiano.ciacola

import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import java.security.MessageDigest
import java.time.Instant
import kotlin.concurrent.thread
import kotlin.io.path.fileSize
import kotlin.io.path.getLastModifiedTime
import kotlin.io.path.inputStream
import kotlin.io.path.isRegularFile
import kotlin.io.path.name
import kotlin.io.path.toPath
import org.slf4j.LoggerFactory

private val log = LoggerFactory.getLogger("dev.sebastiano.ciacola.JarTimeRepair")

/**
 * Sets the modification time of the shipped app jar back to the time that the AOT cache recorded,
 * on Windows only.
 *
 * The JDK AOT cache records the size and modification time of each jar on the class path, and the
 * JVM ignores the cache when either differs. The package build gives the jar one fixed time. A zip
 * stores that time as a DOS time, which has no time zone. Expand-Archive and Explorer read only
 * the DOS time and treat it as local time, so outside UTC the unpacked jar is off by whole hours
 * and the app starts without its cache.
 *
 * The JVM checks the cache before any app code runs, so this cannot help the current start. It
 * fixes the time for the next start. It runs on a low-priority background thread. In the normal
 * case it only reads the jar's size and time; it reads the whole jar only when the time is wrong,
 * which happens on the first start after such an unpacking. It changes the time only when the size and
 * the SHA-256 match the values that the package build passes as system properties, so it never
 * makes the JVM trust a jar that was replaced. Development runs have no such properties, so it does
 * nothing there.
 */
internal object ShippedJarTimeRepair {
    const val TIME_PROPERTY = "ciacola.jar.expectedTimeMillis"
    const val SIZE_PROPERTY = "ciacola.jar.expectedSize"
    const val SHA256_PROPERTY = "ciacola.jar.expectedSha256"

    /** What the package build recorded about the jar that the AOT cache was trained on. */
    data class Expected(val timeMillis: Long, val size: Long, val sha256: String)

    enum class Decision {
        /** The app was not started from a package that sets the properties: do nothing. */
        NOT_CONFIGURED,

        /** The jar already has the expected time. */
        ALREADY_CORRECT,

        /** The jar has another size, so it is not the jar the cache was trained on. */
        SIZE_DIFFERS,

        /** The jar has the expected size but other contents. */
        HASH_DIFFERS,

        /** Only the time differs: set it back. */
        REPAIR,
    }

    enum class Outcome { NOT_CONFIGURED, ALREADY_CORRECT, SIZE_DIFFERS, HASH_DIFFERS, REPAIRED, FAILED }

    /** Reads the expected values, or returns null when any of them is missing or not valid. */
    fun expectedFrom(property: (String) -> String?): Expected? {
        val time = property(TIME_PROPERTY)?.trim()?.toLongOrNull() ?: return null
        val size = property(SIZE_PROPERTY)?.trim()?.toLongOrNull()?.takeIf { it >= 0 } ?: return null
        val sha256 = property(SHA256_PROPERTY)?.trim()?.lowercase()
            ?.takeIf { it.length == 64 && it.all { c -> c in '0'..'9' || c in 'a'..'f' } }
            ?: return null
        return Expected(time, size, sha256)
    }

    /** Decides what to do. [sha256] is called only when the size matches and the time does not. */
    fun decide(expected: Expected?, actualSize: Long, actualTime: Instant, sha256: () -> String): Decision {
        if (expected == null) return Decision.NOT_CONFIGURED
        if (actualSize != expected.size) return Decision.SIZE_DIFFERS
        if (actualTime == Instant.ofEpochMilli(expected.timeMillis)) return Decision.ALREADY_CORRECT
        if (!sha256().equals(expected.sha256, ignoreCase = true)) return Decision.HASH_DIFFERS
        return Decision.REPAIR
    }

    /** Starts the repair on a background thread on Windows, when the package set the properties. */
    fun start(): Thread? {
        if (!System.getProperty("os.name").orEmpty().startsWith("Windows")) return null
        val expected = expectedFrom(System::getProperty) ?: return null
        return thread(name = "ciacola-jar-time-repair", isDaemon = true, priority = Thread.MIN_PRIORITY) {
            try {
                val jar = appJar()
                if (jar == null) {
                    log.warn("Could not check the app jar's modification time: the app does not run from a jar")
                } else {
                    repair(jar, expected)
                }
            } catch (e: Exception) {
                log.warn("Could not check the app jar's modification time ({})", e.javaClass.simpleName)
            }
        }
    }

    /**
     * Checks [jar] against [expected] and sets its time when only the time differs. It never throws,
     * and it logs at most one line, naming only the jar file.
     */
    fun repair(jar: Path, expected: Expected?): Outcome {
        val name = jar.name
        return try {
            val decision = decide(expected, jar.fileSize(), jar.getLastModifiedTime().toInstant()) { sha256Of(jar) }
            when (decision) {
                Decision.NOT_CONFIGURED -> Outcome.NOT_CONFIGURED
                Decision.ALREADY_CORRECT -> Outcome.ALREADY_CORRECT
                Decision.SIZE_DIFFERS -> {
                    log.warn("{} has another size than the packaged jar; its modification time was left unchanged", name)
                    Outcome.SIZE_DIFFERS
                }
                Decision.HASH_DIFFERS -> {
                    log.warn("{} has other contents than the packaged jar; its modification time was left unchanged", name)
                    Outcome.HASH_DIFFERS
                }
                Decision.REPAIR -> {
                    Files.setLastModifiedTime(jar, FileTime.fromMillis(checkNotNull(expected).timeMillis))
                    log.info("Set the modification time of {} back to the packaged time; the next start can use the AOT cache", name)
                    Outcome.REPAIRED
                }
            }
        } catch (e: Exception) {
            // Exception messages can hold full paths, so log only the exception type.
            log.warn("Could not repair the modification time of {} ({})", name, e.javaClass.simpleName)
            Outcome.FAILED
        }
    }

    private fun appJar(): Path? {
        val codeSource = runCatching {
            ShippedJarTimeRepair::class.java.protectionDomain?.codeSource?.location?.toURI()?.toPath()
        }.getOrNull()
        return appJarFrom(codeSource, System.getProperty("java.class.path").orEmpty())
    }

    /**
     * Finds the app jar. Classes that the JVM loads from the AOT cache can have a code source that
     * is not the jar file, so fall back to the only jar on [classPath]. The packaged app's class path
     * holds the jar's bare name, relative to the launcher's folder, which is the working folder.
     */
    fun appJarFrom(codeSource: Path?, classPath: String): Path? {
        if (codeSource != null && codeSource.isJar()) return codeSource
        return classPath.split(File.pathSeparatorChar)
            .filter { it.isNotBlank() }
            .map { Path.of(it).toAbsolutePath() }
            .filter { it.isJar() }
            .singleOrNull()
    }

    private fun Path.isJar(): Boolean = isRegularFile() && name.endsWith(".jar")

    private fun sha256Of(file: Path): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(1 shl 16)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
