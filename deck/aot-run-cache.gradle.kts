// JDK AOT cache for `:deck:run`, like the cache the app packages ship with (see docs/RELEASING.md).
// Applied from deck/build.gradle.kts.
//
// With a cache, Studio starts faster: the JVM maps classes that are already loaded and linked. And
// the first time a run plays a kind of transition or specimen, the frame does not stall while the
// JVM loads, links and interprets its code.
//
// `:deck:run` manages the cache in build/aot/run by itself:
// - When the cache matches this build, the run uses it.
// - When there is no cache, or it does not match, the run starts without one and records a new
//   one. The JVM writes it when the app quits, which takes a few seconds more. The next run uses it.
// - -Pciacola.aot.run=false turns the cache off: the run neither uses nor records one.
//
// A cache matches when the java launcher, the JVM options and every class path jar (path, size and
// modification time) are the same as when it was recorded. Gradle checks this itself, before the
// JVM starts. JetBrains Runtime 25.0.4.1 also checks the jars, but 25.0.3 does not: it uses a cache
// after the jars change and then runs the old classes (JDK-8377932). A cache that does not match is
// never passed to the JVM, and the JVM's own AOT messages are turned off, so a missing or stale
// cache never prints an error or stops the run.
//
// Gradle toolchains cannot ask for a patch version, so the run and the training stop with an error
// when the toolchain's runtime is older than 25.0.4.1 (see JdkRuntimeVersion in buildSrc). A run
// with -Pciacola.aot.run=false uses no cache and has no such check.
//
// Each cache file carries its fingerprint in its name (ciacola-<fingerprint>.aot), and each run
// records to a pending file of its own and moves it into place only when it ends without an error.
// So two runs at the same time, or a run during a training run, never pair a cache with the wrong
// build or write over each other's files.
//
// `:deck:trainRunAotCache` records the cache with a scripted run instead, which steps the app
// through the AOT coverage deck (docs/decks/aot-coverage.deck.json). That deck plays every kind of
// node, build, transition and specimen, so the cache also helps the first transitions of every
// deck. -Pciacola.aot.deck=<id> or -Pciacola.deck=<id> trains on one deck instead.

import dev.sebastiano.ciacola.build.JdkRuntimeVersion
import groovy.json.JsonSlurper
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.UUID
import java.time.Duration
import kotlin.io.path.createTempDirectory

val aotCoverageDeckId: String by extra
val aotCoverageDeckDir: Provider<Directory> by extra
val requestedDeck: Provider<String> = providers.gradleProperty("ciacola.aot.deck")
    .orElse(providers.systemProperty("ciacola.deck"))
    .orElse(providers.gradleProperty("ciacola.deck"))
val decksDirOverride: Provider<String> = providers.systemProperty("ciacola.decks.dir")
    .orElse(providers.gradleProperty("ciacola.decks.dir"))
val decksSourceDir: File = project.file("src/desktopMain/resources/decks")
val runAotCacheDir: Provider<Directory> = layout.buildDirectory.dir("aot/run")
val runAotEnabled: Boolean = providers.gradleProperty("ciacola.aot.run").map { it != "false" }.getOrElse(true)

/** The cache for the build with [fingerprint]: the name says which build it matches. */
fun aotCacheFile(dir: File, fingerprint: String): File = File(dir, "ciacola-${fingerprint.take(32)}.aot")

/**
 * A file of its own for one run to record a cache into. The JVM also writes `<name>.config` next
 * to it while it records, so that name is unique too.
 */
fun aotPendingFile(cache: File): File = File(cache.parentFile, "${cache.name}.${UUID.randomUUID()}.pending")

/** Moves a finished [pending] cache to [cache] in one step, so a run never sees half a file. */
fun publishAotCache(pending: File, cache: File): Boolean = runCatching {
    Files.move(pending.toPath(), cache.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
}.isSuccess

/**
 * Deletes the caches of other builds and old pending files, except [keep]. A file another
 * run still has open may fail to delete on Windows; it is then left for a later run.
 */
fun deleteOtherAotCaches(dir: File, keep: File?) {
    dir.listFiles { file -> file.name.startsWith("ciacola") && file != keep }?.forEach { file ->
        // A pending file belongs to a run that may still be recording: keep it for a day.
        val isPending = file.name.endsWith(".pending") || file.name.endsWith(".pending.config")
        val isOld = System.currentTimeMillis() - file.lastModified() > 24 * 60 * 60 * 1000L
        if (!isPending || isOld) runCatching { file.delete() }
    }
}

/**
 * Identifies the build an AOT cache is valid for: the java launcher, the JVM options and each class
 * path jar's path, size and modification time. `-D` options and the AOT and logging options are
 * left out, because they do not change what the cache holds. Returns null when the class path has
 * a folder, because the JDK AOT cache accepts only jars.
 */
fun aotFingerprint(java: File, classpath: Iterable<File>, jvmArgs: List<String>): String? {
    val digest = MessageDigest.getInstance("SHA-256")
    fun add(value: String) {
        digest.update(value.toByteArray())
        digest.update(0)
    }
    add(java.absolutePath)
    add(java.length().toString())
    add(java.lastModified().toString())
    jvmArgs.filterNot { it.startsWith("-D") || it.startsWith("-XX:AOT") || it.startsWith("-Xlog:") }.forEach(::add)
    for (entry in classpath) {
        if (entry.isDirectory) return null
        add(entry.absolutePath)
        add(entry.length().toString())
        add(entry.lastModified().toString())
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
}

/**
 * Stops the build when [launcher]'s runtime is too old for a JDK AOT cache, with a message that
 * names the version it found, the minimum, and how to fix it. [user] names the task.
 */
fun requireAotSafeRuntime(launcher: JavaLauncher, user: String, otherFix: String? = null) {
    val fix = listOfNotNull(JdkRuntimeVersion.TOOLCHAIN_FIX, otherFix).joinToString(" ")
    val metadata = launcher.metadata
    JdkRuntimeVersion.aotProblemForJavaHome(
        metadata.installationPath.asFile.toPath(),
        metadata.javaRuntimeVersion,
        user,
        fix,
    )?.let { throw GradleException(it) }
}

/** Turns off the JVM's AOT messages, so a cache it cannot use never prints an error. */
val quietAotLogging = listOf("-Xlog:aot=off", "-Xlog:cds=off")

/**
 * Records the cache without the cached adapters and stubs: JetBrains Runtime 25 prints link
 * warnings for them on every launch. The class and heap parts of the cache give the startup gain.
 */
val aotTrainingOptions = listOf("-XX:+UnlockDiagnosticVMOptions", "-XX:-AOTAdapterCaching", "-XX:-AOTStubCaching")

afterEvaluate {
    val runTask = tasks.named<JavaExec>("run")
    runTask.configure {
        val cacheDir = runAotCacheDir.get().asFile
        val enabled = runAotEnabled
        // Set by doFirst when this run records a cache: where the JVM writes it, and where it goes.
        var recording: Pair<File, File>? = null
        doFirst {
            if (!enabled) return@doFirst
            val fingerprint = aotFingerprint(javaLauncher.get().executablePath.asFile, classpath.files, jvmArgs.orEmpty())
                ?: return@doFirst
            requireAotSafeRuntime(
                javaLauncher.get(),
                ":deck:run",
                "Or run with -Pciacola.aot.run=false, which starts the app without a cache.",
            )
            val cache = aotCacheFile(cacheDir, fingerprint)
            if (cache.isFile && cache.length() > 0) {
                jvmArgs(listOf("-XX:AOTCache=${cache.absolutePath}") + quietAotLogging)
                logger.lifecycle("Using the JDK AOT cache at $cache")
            } else {
                cacheDir.mkdirs()
                deleteOtherAotCaches(cacheDir, keep = null)
                // Only a run that ends without an error moves the pending file into place, so a
                // run that crashes or is stopped leaves no cache behind.
                val pending = aotPendingFile(cache)
                recording = pending to cache
                jvmArgs(listOf("-XX:AOTCacheOutput=${pending.absolutePath}") + aotTrainingOptions + quietAotLogging)
                logger.lifecycle(
                    "No JDK AOT cache matches this build, so this run records one. The JVM writes it " +
                        "when the app quits, which takes a few seconds more. Turn this off with -Pciacola.aot.run=false.",
                )
            }
        }
        doLast {
            val (pending, cache) = recording ?: return@doLast
            recording = null
            if (pending.isFile && pending.length() > 0 && publishAotCache(pending, cache)) {
                logger.lifecycle("Wrote the JDK AOT cache to $cache")
            } else {
                pending.delete()
            }
        }
    }

    tasks.register<JavaExec>("trainRunAotCache") {
        description = "Steps the :deck:run app through the AOT coverage deck, or a given deck, to train the " +
            "JDK AOT cache that :deck:run uses."
        group = "application"
        val run = runTask.get()
        dependsOn(run.taskDependencies)
        javaLauncher.set(run.javaLauncher)
        classpath = run.classpath
        mainClass.set(run.mainClass)
        // The cache only loads when the JVM options match, so start from exactly the run task's
        // options (this also drops the ones added to every JavaExec task, which run does not get).
        val runJvmArgs = run.jvmArgs.orEmpty()
        jvmArgs = runJvmArgs
        val cacheDir = runAotCacheDir.get().asFile
        val explicitDeck = requestedDeck.orNull
        val deck = explicitDeck ?: aotCoverageDeckId
        val decksDir = if (explicitDeck != null) {
            File(decksDirOverride.getOrElse(decksSourceDir.absolutePath))
        } else {
            dependsOn("stageAotCoverageDeck")
            aotCoverageDeckDir.get().asFile
        }
        inputs.property("deck", deck)
        outputs.dir(cacheDir)
        outputs.upToDateWhen { false }
        timeout.set(Duration.ofMinutes(10))
        var scratchDir: File? = null
        // Set by doFirst: where the JVM writes the cache, and the name :deck:run looks for.
        var recording: Pair<File, File>? = null
        systemProperty("ciacola.deck", deck)
        systemProperty("ciacola.debug.autoAdvanceMs", "150")
        systemProperty("ciacola.debug.exitAfterAutoAdvance", "true")
        systemProperty("apple.awt.UIElement", "true")
        doFirst {
            requireAotSafeRuntime(javaLauncher.get(), ":deck:trainRunAotCache")
            // The app opens the first deck when it cannot find the requested one, which would
            // train the cache on the wrong deck. Fail instead. Like the app's deck discovery, match
            // the top-level "id" of each *.deck.json file, or its file name when it has no id.
            val deckFiles = decksDir.listFiles { file ->
                file.isFile && !file.name.startsWith(".") && file.name.endsWith(".deck.json")
            }.orEmpty()
            val found = deckFiles.any { file ->
                val id = runCatching { (JsonSlurper().parse(file) as? Map<*, *>)?.get("id") as? String }
                    .getOrNull()?.trim()?.takeIf { it.isNotEmpty() }
                (id ?: file.name.removeSuffix(".deck.json")) == deck || file.name == "$deck.deck.json"
            }
            if (!found) {
                throw GradleException(
                    "No deck '$deck' in $decksDir. Pass -Pciacola.aot.deck=<id> and, for a deck " +
                        "outside the repository, -Pciacola.decks.dir=<folder>.",
                )
            }
            // :deck:run uses the cache only while its fingerprint, in the file name, matches the build.
            val fingerprint = aotFingerprint(javaLauncher.get().executablePath.asFile, classpath.files, runJvmArgs)
                ?: throw GradleException("The :deck:run class path has a folder, and the JDK AOT cache accepts only jars.")
            val cache = aotCacheFile(cacheDir, fingerprint)
            cacheDir.mkdirs()
            deleteOtherAotCaches(cacheDir, keep = cache)
            val pending = aotPendingFile(cache)
            recording = pending to cache
            // Same options as deck/packaging/train-aot-cache.sh.
            jvmArgs(listOf("-XX:AOTCacheOutput=${pending.absolutePath}") + aotTrainingOptions + "-Xlog:aot=warning")
            // Run from a scratch folder outside the repository, with a scratch home folder and a
            // copy of the decks folder, so the run never reads or writes the workspace session,
            // preferences, logs, recovery files or decks.
            val scratch = createTempDirectory("ciacola-run-aot").toFile()
            scratchDir = scratch
            workingDir = scratch
            val decksCopy = File(scratch, "decks")
            decksDir.copyRecursively(decksCopy)
            decksCopy.listFiles { file -> file.name.startsWith(".") }?.forEach { it.deleteRecursively() }
            systemProperty("ciacola.decks.dir", decksCopy.absolutePath)
            systemProperty("ciacola.home.dir", File(scratch, "home").absolutePath)
            systemProperty("ciacola.log.dir", File(scratch, "logs").absolutePath)
            // The check below needs the app's INFO "Loaded deck" line. This property wins over
            // a CIACOLA_LOG_LEVEL set in the environment.
            systemProperty("ciacola.log.level", "INFO")
            logger.lifecycle("Training the JDK AOT cache with deck '$deck'")
        }
        doLast {
            val scratch = checkNotNull(scratchDir)
            val (pending, cache) = checkNotNull(recording)
            val log = File(scratch, "logs/ciacola.log")
            // Only the app's own "Loaded deck <id> (...)" line is read: deck id, slide count, path.
            val marker = "Loaded deck $deck ("
            val loaded = log.takeIf { it.isFile }?.useLines { lines -> lines.firstOrNull { marker in it } }
            if (loaded == null) {
                pending.delete()
                throw GradleException("The training run did not load deck '$deck'. See $log.")
            }
            logger.lifecycle(loaded.substring(loaded.indexOf(marker)))
            if (!pending.isFile || pending.length() == 0L) throw GradleException("The training run did not write $pending")
            if (!publishAotCache(pending, cache)) throw GradleException("Could not move $pending to $cache")
            logger.lifecycle("Wrote the JDK AOT cache to $cache")
            scratch.deleteRecursively()
        }
    }
}
