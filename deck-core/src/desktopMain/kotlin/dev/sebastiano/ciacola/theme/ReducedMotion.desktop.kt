package dev.sebastiano.ciacola.theme

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Reads the macOS "Reduce motion" setting off the UI thread, with a bounded timeout, so the UI
 * thread never waits on a subprocess or on the system.
 *
 * The JVM gets no notification when the setting changes. [refresh] reads it again: Studio calls it
 * when one of its windows gains focus, which is what happens after the user changes the setting in
 * System Settings and comes back. [current] is snapshot state, so composables that read it follow
 * the new value.
 */
object SystemReducedMotionDetector {
    private val cached = AtomicReference<Boolean?>(null)
    private val mutex = Mutex()
    private val observed = mutableStateOf<Boolean?>(null)

    @Volatile
    private var lastReadNanos: Long = 0L

    fun cachedOrNull(): Boolean? = cached.get()

    /** The last value read, `false` before the first read. Reading it in composition follows changes. */
    val current: Boolean
        get() = observed.value ?: cached.get() ?: false

    suspend fun detectOnce(query: () -> Boolean = ::queryOsReduceMotion): Boolean {
        cached.get()?.let { return it }
        // The lock is taken and released on the IO pool, never on the caller's dispatcher, so a
        // caller that goes away while the read runs can never leave it held.
        return withContext(Dispatchers.IO) {
            mutex.withLock {
                cached.get()?.let { return@withLock it }
                read(query)
            }
        }
    }

    /**
     * Reads the setting again, unless it was read less than [minIntervalMillis] ago (several windows
     * can gain focus in one click). Returns the current value.
     */
    suspend fun refresh(
        minIntervalMillis: Long = REFRESH_MIN_INTERVAL_MILLIS,
        query: () -> Boolean = ::queryOsReduceMotion,
    ): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            val known = cached.get()
            if (known != null && System.nanoTime() - lastReadNanos < minIntervalMillis * 1_000_000L) return@withLock known
            read(query)
        }
    }

    /** Runs on the IO pool, under [mutex]. */
    private fun read(query: () -> Boolean): Boolean {
        val detected = runCatching(query).getOrDefault(false)
        lastReadNanos = System.nanoTime()
        cached.set(detected)
        observed.value = detected
        return detected
    }

    fun resetForTesting() {
        cached.set(null)
        observed.value = null
        lastReadNanos = 0L
    }

    private const val REFRESH_MIN_INTERVAL_MILLIS = 1_000L
}

fun queryOsReduceMotion(
    osName: String = System.getProperty("os.name").orEmpty(),
    defaultsBinary: String = "/usr/bin/defaults",
    timeoutMillis: Long = 500L,
): Boolean {
    if (!osName.contains("mac", ignoreCase = true) && !osName.contains("darwin", ignoreCase = true)) {
        return false
    }
    return runCatching {
        val process = ProcessBuilder(defaultsBinary, "read", "com.apple.universalaccess", "reduceMotion")
            .redirectErrorStream(true)
            .start()
        val finished = process.waitFor(timeoutMillis, TimeUnit.MILLISECONDS)
        if (!finished) {
            process.destroyForcibly()
            return@runCatching false
        }
        if (process.exitValue() != 0) {
            return@runCatching false
        }
        val output = process.inputStream.bufferedReader().use { it.readText() }.trim()
        output == "1" || output.equals("true", ignoreCase = true)
    }.getOrDefault(false)
}

/**
 * Returns the macOS "Reduce motion" setting without blocking the UI thread on the first read. The
 * value follows later reads by [SystemReducedMotionDetector.refresh].
 */
@Composable
fun rememberSystemReducedMotion(): Boolean {
    LaunchedEffect(Unit) { SystemReducedMotionDetector.detectOnce() }
    return SystemReducedMotionDetector.current
}
