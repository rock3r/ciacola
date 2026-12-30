package dev.sebastiano.ciacola.core.logging

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.LoggerContext
import ch.qos.logback.classic.PatternLayout
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.classic.util.ContextInitializer
import ch.qos.logback.core.ConsoleAppender
import ch.qos.logback.core.encoder.LayoutWrappingEncoder
import ch.qos.logback.core.rolling.FixedWindowRollingPolicy
import ch.qos.logback.core.rolling.RollingFileAppender
import ch.qos.logback.core.rolling.SizeBasedTriggeringPolicy
import ch.qos.logback.core.util.FileSize
import dev.sebastiano.ciacola.core.paths.CiacolaAppPaths
import java.awt.Desktop
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.util.Collections
import java.util.WeakHashMap
import org.slf4j.Logger
import org.slf4j.LoggerFactory

/**
 * Ciacola's application log: `ciacola.log` in [CiacolaAppPaths.logDir], plus a copy on stderr.
 *
 * Only Studio calls [install]. The headless CLIs keep the fallback `logback.xml` (warnings and
 * errors on stderr only), so their stdout output and exit behaviour do not change.
 *
 * Never log slide text, speaker notes, or API keys here: the file is meant to be attached to bug
 * reports. Both appenders also pass every line through [LogRedaction], which masks credentials
 * that reach the log through exception messages.
 */
object CiacolaLogging {
    const val LOG_FILE_NAME: String = "ciacola.log"

    /**
     * The file rolls over when it grows past this size. Logback checks the size at most once a
     * minute, so a burst of lines can take the file a little past it.
     */
    const val MAX_FILE_SIZE: String = "5MB"

    /** Rolled-over files kept next to [LOG_FILE_NAME] (`ciacola.1.log` to `ciacola.<n>.log`). */
    const val MAX_ARCHIVED_FILES: Int = 5

    /** System property that sets the log level (`TRACE`, `DEBUG`, `INFO`, `WARN` or `ERROR`). */
    const val LEVEL_PROPERTY: String = "ciacola.log.level"

    /** Environment variable that sets the log level when [LEVEL_PROPERTY] is not set. */
    const val LEVEL_ENV: String = "CIACOLA_LOG_LEVEL"

    /** The level used when neither [LEVEL_PROPERTY] nor [LEVEL_ENV] names a valid level. */
    val DEFAULT_LEVEL: Level = Level.INFO

    private const val FILE_PATTERN = "%d{yyyy-MM-dd HH:mm:ss.SSS} %-5level [%thread] %logger{36} - %msg%n"
    private const val CONSOLE_PATTERN = "%d{HH:mm:ss.SSS} %-5level [%thread] %logger{36} - %msg%n"

    private val logger: Logger by lazy { LoggerFactory.getLogger("dev.sebastiano.ciacola.Ciacola") }

    /**
     * Throwables already written with their stack trace, so that an exception which a window
     * handler logs and then rethrows is not logged a second time by the uncaught-exception handler.
     */
    private val alreadyLogged: MutableSet<Throwable> = Collections.synchronizedSet(
        Collections.newSetFromMap(WeakHashMap()),
    )

    /** The app log file for [appPaths]; it follows every [CiacolaAppPaths] override property. */
    fun logFile(appPaths: CiacolaAppPaths = CiacolaAppPaths.current()): Path =
        appPaths.logDir.resolve(LOG_FILE_NAME)

    /**
     * Replaces the Logback configuration with a rolling file appender writing to [logFile] and, when
     * [console] is true, an stderr appender. Returns the log file, or `null` when the SLF4J backend
     * is not Logback (the app then keeps running without a file log).
     */
    fun install(
        appPaths: CiacolaAppPaths = CiacolaAppPaths.current(),
        console: Boolean = true,
        level: Level = resolveLevel(),
    ): Path? = installWithLimits(
        appPaths = appPaths,
        console = console,
        level = level,
    )

    internal fun installWithLimits(
        appPaths: CiacolaAppPaths = CiacolaAppPaths.current(),
        console: Boolean = true,
        level: Level = resolveLevel(),
        maxFileSize: String = MAX_FILE_SIZE,
        maxArchivedFiles: Int = MAX_ARCHIVED_FILES,
    ): Path? {
        val context = LoggerFactory.getILoggerFactory() as? LoggerContext ?: return null
        val logFile = logFile(appPaths)
        context.reset()
        // shutdown() stops the context; a later install (tests, relaunch in one JVM) restarts it.
        if (!context.isStarted) context.start()

        val root = context.getLogger(Logger.ROOT_LOGGER_NAME)
        root.level = level
        if (console) {
            root.addAppender(consoleAppender(context))
        }
        runCatching { Files.createDirectories(logFile.parent) }
        root.addAppender(fileAppender(context, logFile, maxFileSize, maxArchivedFiles))
        return logFile
    }

    /**
     * The root log level: [LEVEL_PROPERTY] first, then [LEVEL_ENV], then [DEFAULT_LEVEL]. A value
     * that is not a level name (case is ignored) falls back to the next source.
     */
    fun resolveLevel(
        property: (String) -> String? = System::getProperty,
        env: (String) -> String? = System::getenv,
    ): Level = parseLevel(property(LEVEL_PROPERTY)) ?: parseLevel(env(LEVEL_ENV)) ?: DEFAULT_LEVEL

    private fun parseLevel(value: String?): Level? {
        val name = value?.trim()?.uppercase()?.takeIf { it.isNotEmpty() } ?: return null
        return Level.toLevel(name, null)
    }

    /** Drops what [install] set up and goes back to the fallback `logback.xml`; for tests. */
    fun resetToFallback() {
        val context = LoggerFactory.getILoggerFactory() as? LoggerContext ?: return
        context.reset()
        ContextInitializer(context).autoConfig()
    }

    /** Flushes and closes every appender, for a clean exit. */
    fun shutdown() {
        (LoggerFactory.getILoggerFactory() as? LoggerContext)?.stop()
    }

    /**
     * Installs a default handler that logs uncaught exceptions on any thread with their full stack
     * trace, then passes them to the handler that was installed before (if any).
     */
    fun installUncaughtExceptionHandler() {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler(uncaughtExceptionHandler(previous))
    }

    /** The handler [installUncaughtExceptionHandler] installs; exposed for tests. */
    fun uncaughtExceptionHandler(previous: Thread.UncaughtExceptionHandler?): Thread.UncaughtExceptionHandler =
        Thread.UncaughtExceptionHandler { thread, throwable ->
            logUncaught("Uncaught exception in thread '${thread.name}'", throwable)
            previous?.uncaughtException(thread, throwable)
        }

    /**
     * Logs a crash with its full stack trace, unless the same throwable was already logged. Returns
     * whether it wrote anything.
     */
    fun logUncaught(message: String, throwable: Throwable): Boolean {
        if (!alreadyLogged.add(throwable)) return false
        logger.error(message, throwable)
        return true
    }

    /** Logs the app start with the app version, the OS, and the Java runtime. */
    fun logStartup(logFile: Path?) {
        val version = CiacolaLogging::class.java.`package`?.implementationVersion
            ?: System.getProperty("jpackage.app-version")
            ?: "development build"
        logger.info(
            "Ciacola {} starting on {} {} ({}), Java {} ({} {})",
            version,
            System.getProperty("os.name"),
            System.getProperty("os.version"),
            System.getProperty("os.arch"),
            System.getProperty("java.runtime.version") ?: System.getProperty("java.version"),
            System.getProperty("java.vm.vendor"),
            System.getProperty("java.vm.name"),
        )
        if (logFile != null) {
            val root = (LoggerFactory.getILoggerFactory() as? LoggerContext)?.getLogger(Logger.ROOT_LOGGER_NAME)
            logger.info("Writing the app log to {} at level {}", logFile, root?.level ?: DEFAULT_LEVEL)
        }
    }

    /** Logs a normal app exit. */
    fun logExit() {
        logger.info("Ciacola exited normally")
    }

    /**
     * Shows [logFile] in Finder or the file manager: selected where the desktop supports it,
     * otherwise by opening its folder. Returns whether a file manager was asked to show it.
     */
    fun revealLogFile(logFile: Path = logFile()): Boolean {
        val shown = runCatching {
            Files.createDirectories(logFile.parent)
            if (!Desktop.isDesktopSupported()) return@runCatching false
            val desktop = Desktop.getDesktop()
            when {
                Files.exists(logFile) && desktop.isSupported(Desktop.Action.BROWSE_FILE_DIR) -> {
                    desktop.browseFileDirectory(logFile.toFile())
                    true
                }

                desktop.isSupported(Desktop.Action.OPEN) -> {
                    desktop.open(logFile.parent.toFile())
                    true
                }

                else -> false
            }
        }.onFailure { logger.warn("Could not show the log file {}", logFile, it) }.getOrDefault(false)
        if (shown) logger.info("Showed the log file {} in the file manager", logFile)
        return shown
    }

    private fun consoleAppender(context: LoggerContext): ConsoleAppender<ILoggingEvent> =
        ConsoleAppender<ILoggingEvent>().apply {
            this.context = context
            name = "STDERR"
            target = "System.err"
            encoder = encoder(context, CONSOLE_PATTERN)
            start()
        }

    private fun fileAppender(
        context: LoggerContext,
        logFile: Path,
        maxFileSize: String,
        maxArchivedFiles: Int,
    ): RollingFileAppender<ILoggingEvent> {
        val appender = RollingFileAppender<ILoggingEvent>()
        appender.context = context
        appender.name = "FILE"
        // Logback reads backslashes in file name patterns as escapes; forward slashes work on Windows.
        appender.file = logFile.toString().replace('\\', '/')
        appender.encoder = encoder(context, FILE_PATTERN)

        val rollingPolicy = FixedWindowRollingPolicy().apply {
            this.context = context
            setParent(appender)
            fileNamePattern = logFile.resolveSibling("ciacola.%i.log").toString().replace('\\', '/')
            minIndex = 1
            maxIndex = maxArchivedFiles
        }
        val triggeringPolicy = SizeBasedTriggeringPolicy<ILoggingEvent>().apply {
            this.context = context
            this.maxFileSize = FileSize.valueOf(maxFileSize)
        }
        appender.rollingPolicy = rollingPolicy
        appender.triggeringPolicy = triggeringPolicy
        rollingPolicy.start()
        triggeringPolicy.start()
        appender.start()
        return appender
    }

    /** Formats with [pattern], then masks credentials (see [LogRedaction]). */
    private fun encoder(context: LoggerContext, pattern: String): LayoutWrappingEncoder<ILoggingEvent> {
        val patternLayout = PatternLayout().apply {
            this.context = context
            this.pattern = pattern
        }
        val layout = RedactingLayout(patternLayout).apply { this.context = context }
        return LayoutWrappingEncoder<ILoggingEvent>().apply {
            this.context = context
            this.layout = layout
            charset = StandardCharsets.UTF_8
            layout.start()
            start()
        }
    }
}
