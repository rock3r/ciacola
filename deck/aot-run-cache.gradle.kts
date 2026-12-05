// JDK AOT cache for `:deck:run`, like the cache the app packages ship with (see docs/RELEASING.md).
// Applied from deck/build.gradle.kts.
//
// Without a cache, the first time a run plays a kind of transition or specimen, the JVM loads,
// links and interprets its code inside a single frame. That frame takes 30-100 ms, so the motion
// visibly stutters. `:deck:trainRunAotCache` steps the app through a deck and writes
// build/aot/run/ciacola.aot. `:deck:run` then uses that file when it exists. After a rebuild the
// jars no longer match the cache: the JVM prints an error and starts without it, so train again.
//
// Without a deck property, the training run uses the AOT coverage deck
// (docs/decks/aot-coverage.deck.json), which plays every kind of node, build, transition and
// specimen, so the cache helps every deck. -Pciacola.aot.deck=<id> or -Pciacola.deck=<id> trains on
// one deck instead.

import groovy.json.JsonSlurper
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
val runAotCacheFile: Provider<RegularFile> = layout.buildDirectory.file("aot/run/ciacola.aot")

afterEvaluate {
    val runTask = tasks.named<JavaExec>("run")
    runTask.configure {
        val cache = runAotCacheFile.get().asFile
        doFirst {
            if (cache.isFile) {
                jvmArgs("-XX:AOTCache=${cache.absolutePath}")
                logger.lifecycle("Using the JDK AOT cache at $cache")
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
        jvmArgs = run.jvmArgs.orEmpty()
        val cache = runAotCacheFile.get().asFile
        val explicitDeck = requestedDeck.orNull
        val deck = explicitDeck ?: aotCoverageDeckId
        val decksDir = if (explicitDeck != null) {
            File(decksDirOverride.getOrElse(decksSourceDir.absolutePath))
        } else {
            dependsOn("stageAotCoverageDeck")
            aotCoverageDeckDir.get().asFile
        }
        inputs.property("deck", deck)
        outputs.file(cache)
        outputs.upToDateWhen { false }
        timeout.set(Duration.ofMinutes(10))
        var scratchDir: File? = null
        // Same options as deck/packaging/train-aot-cache.sh. Adapter and stub caching stay off
        // because JetBrains Runtime 25 prints link warnings for them on every launch.
        jvmArgs(
            "-XX:AOTCacheOutput=${cache.absolutePath}",
            "-XX:+UnlockDiagnosticVMOptions",
            "-XX:-AOTAdapterCaching",
            "-XX:-AOTStubCaching",
            "-Xlog:aot=warning",
        )
        systemProperty("ciacola.deck", deck)
        systemProperty("ciacola.debug.autoAdvanceMs", "150")
        systemProperty("ciacola.debug.exitAfterAutoAdvance", "true")
        systemProperty("apple.awt.UIElement", "true")
        doFirst {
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
            cache.delete()
            cache.parentFile.mkdirs()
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
            val log = File(scratch, "logs/ciacola.log")
            // Only the app's own "Loaded deck <id> (...)" line is read: deck id, slide count, path.
            val marker = "Loaded deck $deck ("
            val loaded = log.takeIf { it.isFile }?.useLines { lines -> lines.firstOrNull { marker in it } }
            if (loaded == null) {
                cache.delete()
                throw GradleException("The training run did not load deck '$deck'. See $log.")
            }
            logger.lifecycle(loaded.substring(loaded.indexOf(marker)))
            if (!cache.isFile) throw GradleException("The training run did not write $cache")
            scratch.deleteRecursively()
        }
    }
}
