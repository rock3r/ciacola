package dev.sebastiano.ciacola.document

actual fun Throwable.isLinkageErrorLike(): Boolean = this is LinkageError

private val siteInternalClasses = setOf(
    SpecimenBuilder::class.java.name,
    "dev.sebastiano.ciacola.document.SpecimenCodeReloads_desktopKt",
)

/**
 * Records the full name of the code that calls `content {}`, synthetic lambda suffix included
 * (for example `buildMySpecimens$lambda$3`). Two specimens declared by the same builder function
 * get different names, so an error can be matched to exactly one of them.
 */
internal actual fun captureSpecimenContentSite(): SpecimenContentSite? {
    val frame = Throwable().stackTrace.firstOrNull { it.className !in siteInternalClasses } ?: return null
    return SpecimenContentSite(
        className = frame.className,
        methodName = frame.methodName,
        fileName = frame.fileName,
        lineNumber = frame.lineNumber,
    )
}

/**
 * `true` when [frame] runs code that the `content {}` call at this site created: the content lambda
 * body, or a lambda nested in it.
 *
 * - Lambdas compiled to methods (`invokedynamic`) are named after their enclosing lambda, so the
 *   content lambda of the site `build$lambda$3` is `build$lambda$3$0`, `build$lambda$3$0$1`, ...
 * - Lambdas compiled to classes are named after their enclosing class instead, for example
 *   `MySpecimensKt$build$1$1` inside the site class `MySpecimensKt$build$1`.
 */
internal fun SpecimenContentSite.ownsFrame(frame: StackTraceElement): Boolean {
    if (frame.className == className && frame.methodName.startsWith("$methodName$")) return true
    // Only a site inside a class-compiled lambda owns nested lambda classes. `$$Lambda` classes are
    // the JVM's own wrappers, shared by every lambda of the file, and say nothing about the site.
    return methodName == "invoke" &&
        frame.className.startsWith("$className$") &&
        !frame.className.contains("$\$Lambda")
}

/** `true` when [error] is a linkage error that names a method created by this site. */
internal fun SpecimenContentSite.namedBy(error: Throwable): Boolean {
    if (error !is LinkageError) return false
    val message = error.message ?: return false
    return message.contains("$className.$methodName$")
}

/**
 * Compose hoists a `content {}` lambda that captures nothing into a `ComposableSingletons$<File>Kt`
 * class, under a name that no longer says where it came from. For such a frame, the owner is the
 * on-screen site in the same file whose `content {}` call comes last before the frame's line.
 */
private fun singletonOwner(frame: StackTraceElement, sites: List<Pair<SpecimenDeclaration, SpecimenContentSite>>): SpecimenDeclaration? {
    val simpleName = frame.className.substringAfterLast('.')
    if (!simpleName.startsWith("ComposableSingletons$")) return null
    val packageName = frame.className.substringBeforeLast('.', missingDelimiterValue = "")
    return sites
        .filter { (_, site) ->
            site.fileName != null &&
                site.fileName == frame.fileName &&
                site.className.substringBeforeLast('.', missingDelimiterValue = "") == packageName &&
                site.lineNumber in 1..frame.lineNumber
        }
        .maxByOrNull { (_, site) -> site.lineNumber }
        ?.first
}

/**
 * The on-screen specimen whose `content {}` code threw [error], or `null`.
 *
 * Returns `null` when the error points at no specimen, or at more than one. Showing no error card
 * is better than replacing a healthy specimen with one.
 */
fun SpecimenFailures.attribute(error: Throwable): SpecimenDeclaration? {
    val sites = mounted.mapNotNull { declaration -> declaration.contentSite?.let { declaration to it } }
    if (sites.isEmpty()) return null
    val matched = LinkedHashSet<SpecimenDeclaration>()
    for (throwable in generateSequence(error) { it.cause }.take(8)) {
        sites.filter { (_, site) -> site.namedBy(throwable) }.forEach { matched += it.first }
        for (frame in throwable.stackTrace) {
            sites.filter { (_, site) -> site.ownsFrame(frame) }.forEach { matched += it.first }
            singletonOwner(frame, sites)?.let { matched += it }
        }
    }
    // The same specimen can be on screen twice (old and rebuilt declaration): that is not ambiguous.
    val ids = matched.map { it.id }.distinct()
    if (ids.size != 1) return null
    return matched.maxBy { it.codeGeneration }
}
