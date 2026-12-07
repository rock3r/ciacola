// Staged command line runtime for scripts/ciacola-cli. Applied from deck/build.gradle.kts.
//
// `:deck:stageCli` writes everything the headless deck tools need to run without Gradle:
//
//   build/cli/stages/<id>/lib/   copies of the jars this build produces (deck classes, project modules)
//   build/cli/stages/<id>/cli.args   a JVM argument file: the class path and the same JVM options the
//                                    `:deck:` JavaExec tasks pass
//   build/cli/stages/<id>/java   the path of the JetBrains Runtime 25 java launcher
//   build/cli/stages/<id>/cli.aot    a JDK AOT cache for this class path (see trainCliAotCache)
//   build/cli/current            the id of the newest complete stage (replaced atomically)
//
// Each run writes a new stage folder and only then switches `current`, so a command that is still
// running from an older stage never sees its jars change. The task keeps the three newest stages and any stage
// younger than one hour.
// Jars from the Gradle cache are not copied: Gradle never changes a cached jar in place.
//
// The deck resources folder (src/desktopMain/resources) stays on the class path as a folder, so a
// changed .deck.json, asset or font is seen without a new stage, as it is by the Gradle tasks.

import java.nio.file.Files
import java.nio.file.StandardCopyOption

val cliJbr25: Provider<JavaLauncher> by extra
val cliDecksSourceDir: File by extra

val cliRootDir: Provider<Directory> = layout.buildDirectory.dir("cli")
val cliClassesDirs: FileCollection by extra
val cliRuntimeFiles: FileCollection by extra
val cliResourcesDir = project.file("src/desktopMain/resources")

// The build stamp (see AppBuildStamp): a SHA-256 of the source, resource and build files this build
// is made from. The app and the staged command line read it as the resource ciacola-build-stamp.txt,
// so scripts/ciacola-cli sends commands only to an app built from the same code and the same bundled
// resources (fonts, deck assets). The app reads resources from the copy made when it was built; the
// staged command line reads the live folder, and scripts/ciacola-cli restages when a file in it
// changes. Only the JSON files directly in the decks folder (decks and their sidecars) are left out:
// both read those from disk on every command.
val cliBuildStampDir: Provider<Directory> = layout.buildDirectory.dir("generated/buildStamp")
val generateBuildStamp = tasks.register("generateBuildStamp") {
    description = "Writes the build stamp that scripts/ciacola-cli compares with a running app's."
    group = "build"
    val sources = rootProject.fileTree(rootProject.projectDir) {
        include("*/src/*Main/**", "third-party/*/src/*Main/**", "third-party/*/src/main/**")
        include("**/*.gradle.kts", "gradle/libs.versions.toml", "gradle.properties")
        exclude("**/build/**", "**/.*/**", "**/.*", "deck/src/desktopMain/resources/decks/*.json")
    }
    inputs.files(sources).withPathSensitivity(PathSensitivity.RELATIVE)
    val root = rootProject.projectDir
    val output = cliBuildStampDir
    outputs.dir(output)
    doLast {
        val digest = java.security.MessageDigest.getInstance("SHA-256")
        sources.files.sortedBy { it.relativeTo(root).invariantSeparatorsPath }.forEach { file ->
            digest.update(file.relativeTo(root).invariantSeparatorsPath.toByteArray())
            digest.update(0)
            digest.update(file.readBytes())
        }
        val stamp = digest.digest().joinToString("") { "%02x".format(it) }
        val dir = output.get().asFile.apply { mkdirs() }
        File(dir, "ciacola-build-stamp.txt").writeText(stamp + "\n")
    }
}


val cliClassesJar = tasks.register<Jar>("cliClassesJar") {
    description = "Packs the deck's compiled desktop classes into one jar for the staged command line runtime."
    group = "distribution"
    archiveFileName.set("ciacola-deck-cli-classes.jar")
    destinationDirectory.set(layout.buildDirectory.dir("cli/work"))
    from(cliClassesDirs)
    // The deck's processed resources carry the stamp too, but the stage reads the resources folder
    // itself, which does not: put the stamp in the classes jar.
    from(generateBuildStamp)
}

/**
 * Trains a JDK AOT cache for the staged runtime with one lint, one canonical check and one frame
 * capture of the foundation deck, with the options deck/packaging/train-aot-cache.sh uses. The
 * cache about halves the start-up time of every command. The training run uses a scratch home
 * folder and a scratch output folder, so it leaves no trend files or images behind. If it fails,
 * the stage still works, only without a cache.
 */
fun trainCliAotCache(
    stageDir: File,
    javaPath: String,
    jars: List<String>,
    writeArgs: (File, List<String>) -> Unit,
) {
    val scratch = Files.createTempDirectory("ciacola-cli-aot").toFile()
    val trainArgs = File(scratch, "train.args")
    // Only the jars: the cache refuses a folder with files in it, and accepts the resources folder
    // when it comes after the trained entries. Lint and the canonical check do not need it.
    writeArgs(trainArgs, jars)
    val cache = File(stageDir, "cli.aot")
    val command = listOf(
        javaPath,
        "@${trainArgs.absolutePath}",
        "-Dciacola.home.dir=${File(scratch, "home").absolutePath}",
        "-XX:AOTCacheOutput=${cache.absolutePath}",
        // JetBrains Runtime 25 prints link warnings for cached adapters and stubs on every launch.
        "-XX:+UnlockDiagnosticVMOptions",
        "-XX:-AOTAdapterCaching",
        "-XX:-AOTStubCaching",
        "dev.sebastiano.ciacola.decks.DeckCli",
        "lint", "--deck=foundation",
        "--then", "verify-canonical",
        "--then", "capture-frames", "--deck=foundation", "--slide=1", "--at-ms=0",
        "--out=${File(scratch, "frames").absolutePath}",
    )
    val log = File(scratch, "train.log")
    val exit = ProcessBuilder(command)
        .directory(scratch)
        .redirectErrorStream(true)
        .redirectOutput(log)
        .start()
        .waitFor()
    if (!cache.isFile) {
        cache.delete()
        logger.warn("Could not train the AOT cache for the staged runtime (exit $exit), so it runs without one. See $log")
        return
    }
    scratch.deleteRecursively()
}

tasks.register("stageCli") {
    description = "Stages the headless deck tools for scripts/ciacola-cli, so they run without Gradle " +
        "until Kotlin or build files change."
    group = "application"
    val runtimeFiles = cliRuntimeFiles
    dependsOn(cliClassesJar, runtimeFiles)
    val classesJar = cliClassesJar.flatMap { it.archiveFile }
    val launcher = cliJbr25.map { it.executablePath.asFile.absolutePath }
    val root = cliRootDir
    val resourcesDir = cliResourcesDir
    val decksDir = cliDecksSourceDir
    val gradleHome = gradle.gradleUserHomeDir
    outputs.upToDateWhen { false }
    doLast {
        val rootDir = root.get().asFile
        val stagesDir = File(rootDir, "stages")
        val stageId = System.currentTimeMillis().toString()
        val stageDir = File(stagesDir, stageId)
        val libDir = File(stageDir, "lib").apply { mkdirs() }
        val entries = mutableListOf<String>()
        fun stageCopy(file: File): String {
            val target = File(libDir, "${entries.size.toString().padStart(3, '0')}-${file.name}")
            Files.copy(file.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            return target.absolutePath
        }
        entries += stageCopy(classesJar.get().asFile)
        runtimeFiles.files.filter { it.exists() }.forEach { file ->
            val inGradleCache = file.toPath().startsWith(gradleHome.toPath())
            entries += when {
                inGradleCache -> file.absolutePath
                file.isFile -> stageCopy(file)
                // A folder from another module of this build (rare): keep it in place.
                else -> file.absolutePath
            }
        }
        val javaPath = launcher.get()
        // The same options every `:deck:` JavaExec task passes (see deck/build.gradle.kts).
        val jvmOptions = listOf(
            "-Dapple.awt.UIElement=true",
            "-Dfile.encoding=UTF-8",
            "-Dstdout.encoding=UTF-8",
            "-Dstderr.encoding=UTF-8",
            "-Dciacola.decks.dir=${decksDir.absolutePath}",
            "-Dciacola.cli.defaultDecksDir=${decksDir.absolutePath}",
            "-Dciacola.cli.stage=$stageId",
        )
        fun quote(value: String) = "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
        val writeArgs = { file: File, classPath: List<String> ->
            file.writeText(
                (jvmOptions.map(::quote) + listOf("-cp", quote(classPath.joinToString(File.pathSeparator))))
                    .joinToString("\n", postfix = "\n"),
            )
        }
        // The resources folder goes last: the AOT cache accepts class path entries added after the
        // ones it was trained with, but not a folder with files in it. No resource in that folder
        // has the same name as one in a jar, so the order does not change what the tools load.
        writeArgs(File(stageDir, "cli.args"), entries + resourcesDir.absolutePath)
        File(stageDir, "java").writeText(javaPath + "\n")
        trainCliAotCache(stageDir, javaPath, entries, writeArgs)
        // Switch `current` only once the stage is complete.
        val pointer = File(rootDir, "current")
        val pending = File(rootDir, "current.$stageId.tmp")
        pending.writeText(stageId + "\n")
        Files.move(pending.toPath(), pointer.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        stagesDir.listFiles { file -> file.isDirectory }.orEmpty()
            .sortedByDescending { it.name.toLongOrNull() ?: 0L }
            .drop(3)
            // A long command (a review wait, a video) may still run from an older stage.
            .filter { System.currentTimeMillis() - it.lastModified() > 60 * 60 * 1000L }
            .forEach { it.deleteRecursively() }
        logger.lifecycle("Staged the deck command line runtime in $stageDir")
    }
}
