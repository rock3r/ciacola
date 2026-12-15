// Generates the offline Google Fonts catalog that deck-core bundles. The generator needs the
// network, so it only runs when a maintainer calls generateGoogleFontsCatalog. A normal build only
// compiles it and runs its offline tests.
plugins {
    alias(libs.plugins.kotlin.jvm)
}

kotlin {
    // deck-core targets JVM 25, so its consumers must too.
    jvmToolchain {
        languageVersion.set(JavaLanguageVersion.of(25))
        vendor.set(JvmVendorSpec.JETBRAINS)
    }
}

// The root build sets Java compatibility to 11 for modules outside the deck; this module has no Java
// sources, but the Kotlin plugin checks that both targets agree.
tasks.withType<JavaCompile>().configureEach {
    sourceCompatibility = "25"
    targetCompatibility = "25"
}

dependencies {
    implementation(project(":deck-core"))
    implementation(libs.kotlinx.serialization.json)
    testImplementation(kotlin("test"))
}

tasks.test {
    useJUnitPlatform()
}

// The google/fonts commit that the bundled catalog was built from. Pass
// -PgoogleFontsRevision=main (or another commit) to move to a newer one, and
// -PgoogleFontsPopularity=live to fetch fresh popularity ranks from fonts.google.com.
// With the defaults, a rebuild reproduces the checked-in catalog. If any family cannot be downloaded
// or read, the task fails and leaves the catalog untouched; -PgoogleFontsAllowPartial=true writes it
// anyway and keeps the previous entries of the failed families.
val googleFontsRevision = "99c71a05dd6b9e1224bd42d3ecef52ad91f72f65"

tasks.register<JavaExec>("generateGoogleFontsCatalog") {
    group = "fonts"
    description = "Regenerates deck-core's offline Google Fonts catalog from the google/fonts repository."
    mainClass.set("dev.sebastiano.ciacola.tools.fonts.GenerateGoogleFontsCatalogKt")
    classpath = sourceSets.main.get().runtimeClasspath
    maxHeapSize = "2g"
    val output = rootProject.layout.projectDirectory
        .file("deck-core/src/desktopMain/resources/fonts/google-fonts-catalog.tsv").asFile
    val revision = providers.gradleProperty("googleFontsRevision").orElse(googleFontsRevision)
    val popularity = providers.gradleProperty("googleFontsPopularity").orElse("reuse")
    val cacheDir = providers.gradleProperty("googleFontsCacheDir").orElse("")
    val limit = providers.gradleProperty("googleFontsLimit")
    val allowPartial = providers.gradleProperty("googleFontsAllowPartial").orElse("false")
    argumentProviders.add(
        CommandLineArgumentProvider {
            listOf(
                "--revision", revision.get(),
                "--output", output.absolutePath,
                "--popularity", popularity.get(),
                "--cache-dir", cacheDir.get(),
                "--allow-partial", allowPartial.get(),
            ) + (limit.orNull?.let { listOf("--limit", it) } ?: emptyList())
        },
    )
    outputs.upToDateWhen { false }
}
