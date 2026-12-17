package dev.sebastiano.ciacola

import dev.sebastiano.ciacola.ShippedJarTimeRepair.Decision
import dev.sebastiano.ciacola.ShippedJarTimeRepair.Expected
import dev.sebastiano.ciacola.ShippedJarTimeRepair.Outcome
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import java.security.MessageDigest
import java.time.Instant
import kotlin.io.path.deleteIfExists
import kotlin.io.path.getLastModifiedTime
import kotlin.io.path.writeBytes
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull

class ShippedJarTimeRepairTest {
    private val pinned = 1_704_067_200_000L
    private val bytes = "the packaged jar".toByteArray()
    private val sha256 = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    private val expected = Expected(pinned, bytes.size.toLong(), sha256)
    private val oneHourEarly = FileTime.fromMillis(pinned - 3_600_000L)
    private val dir: Path = Files.createTempDirectory("jar-time-repair")
    private val jar: Path = dir.resolve("Ciacola-windows-x64-1.0.0.jar")

    @AfterTest
    fun cleanUp() {
        jar.deleteIfExists()
        dir.deleteIfExists()
    }

    @Test
    fun noPropertiesMeansNothingToDo() {
        assertNull(ShippedJarTimeRepair.expectedFrom { null })
        var hashed = false
        val decision = ShippedJarTimeRepair.decide(null, 1, Instant.EPOCH) { hashed = true; sha256 }
        assertEquals(Decision.NOT_CONFIGURED, decision)
        assertFalse(hashed)
    }

    @Test
    fun noPropertiesLeavesTheJarUnchanged() {
        writeJar(bytes, oneHourEarly)
        assertEquals(Outcome.NOT_CONFIGURED, ShippedJarTimeRepair.repair(jar, null))
        assertEquals(oneHourEarly, jar.getLastModifiedTime())
    }

    @Test
    fun partialOrInvalidPropertiesCountAsNotConfigured() {
        val all = mapOf(
            ShippedJarTimeRepair.TIME_PROPERTY to pinned.toString(),
            ShippedJarTimeRepair.SIZE_PROPERTY to bytes.size.toString(),
            ShippedJarTimeRepair.SHA256_PROPERTY to sha256.uppercase(),
        )
        assertEquals(expected, ShippedJarTimeRepair.expectedFrom(all::get))
        for (key in all.keys) {
            assertNull(ShippedJarTimeRepair.expectedFrom((all - key)::get), "without $key")
        }
        assertNull(ShippedJarTimeRepair.expectedFrom((all + (ShippedJarTimeRepair.SHA256_PROPERTY to "abc"))::get))
        assertNull(ShippedJarTimeRepair.expectedFrom((all + (ShippedJarTimeRepair.SIZE_PROPERTY to "-1"))::get))
    }

    @Test
    fun onlyTheTimeDiffersSoTheTimeIsSetBack() {
        assertEquals(
            Decision.REPAIR,
            ShippedJarTimeRepair.decide(expected, bytes.size.toLong(), oneHourEarly.toInstant()) { sha256 },
        )
        writeJar(bytes, oneHourEarly)
        assertEquals(Outcome.REPAIRED, ShippedJarTimeRepair.repair(jar, expected))
        assertEquals(Instant.ofEpochMilli(pinned), jar.getLastModifiedTime().toInstant())
        // A second run finds nothing to do.
        assertEquals(Outcome.ALREADY_CORRECT, ShippedJarTimeRepair.repair(jar, expected))
    }

    @Test
    fun correctTimeNeedsNoHash() {
        var hashed = false
        val decision = ShippedJarTimeRepair.decide(expected, bytes.size.toLong(), Instant.ofEpochMilli(pinned)) {
            hashed = true
            sha256
        }
        assertEquals(Decision.ALREADY_CORRECT, decision)
        assertFalse(hashed)
    }

    @Test
    fun sizeDiffersSoTheJarIsLeftAlone() {
        var hashed = false
        val decision = ShippedJarTimeRepair.decide(expected, bytes.size + 1L, oneHourEarly.toInstant()) {
            hashed = true
            sha256
        }
        assertEquals(Decision.SIZE_DIFFERS, decision)
        assertFalse(hashed)

        writeJar(bytes + 1, oneHourEarly)
        assertEquals(Outcome.SIZE_DIFFERS, ShippedJarTimeRepair.repair(jar, expected))
        assertEquals(oneHourEarly, jar.getLastModifiedTime())
    }

    @Test
    fun hashDiffersSoTheJarIsLeftAlone() {
        val other = bytes.copyOf().also { it[0] = (it[0] + 1).toByte() }
        assertEquals(
            Decision.HASH_DIFFERS,
            ShippedJarTimeRepair.decide(expected, bytes.size.toLong(), oneHourEarly.toInstant()) { "0".repeat(64) },
        )
        writeJar(other, oneHourEarly)
        assertEquals(Outcome.HASH_DIFFERS, ShippedJarTimeRepair.repair(jar, expected))
        assertEquals(oneHourEarly, jar.getLastModifiedTime())
    }

    @Test
    fun aMissingJarFailsWithoutThrowing() {
        assertEquals(Outcome.FAILED, ShippedJarTimeRepair.repair(jar, expected))
    }

    @Test
    fun findsTheJarFromTheClassPathWhenTheCodeSourceIsNotAJar() {
        writeJar(bytes, oneHourEarly)
        val other = dir.resolve("classes").also { Files.createDirectories(it) }
        try {
            assertEquals(jar, ShippedJarTimeRepair.appJarFrom(jar, ""))
            assertEquals(jar, ShippedJarTimeRepair.appJarFrom(null, jar.toString()))
            assertEquals(jar, ShippedJarTimeRepair.appJarFrom(other, listOf(other, jar).joinToString(File.pathSeparator)))
            assertNull(ShippedJarTimeRepair.appJarFrom(null, other.toString()))
            assertNull(ShippedJarTimeRepair.appJarFrom(null, ""))
        } finally {
            other.deleteIfExists()
        }
    }

    private fun writeJar(content: ByteArray, time: FileTime) {
        jar.writeBytes(content)
        Files.setLastModifiedTime(jar, time)
    }
}
