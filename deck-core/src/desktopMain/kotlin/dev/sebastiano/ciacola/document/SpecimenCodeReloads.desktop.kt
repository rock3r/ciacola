package dev.sebastiano.ciacola.document

actual fun Throwable.isLinkageErrorLike(): Boolean = this is LinkageError

private val siteInternalClasses = setOf(
    SpecimenBuilder::class.java.name,
    "dev.sebastiano.ciacola.document.SpecimenCodeReloads_desktopKt",
)

internal actual fun captureSpecimenContentSite(): SpecimenContentSite? {
    val frame = Throwable().stackTrace.firstOrNull { it.className !in siteInternalClasses } ?: return null
    return SpecimenContentSite(
        className = frame.className.substringBefore('$'),
        methodName = frame.methodName.substringBefore('$'),
        fileName = frame.fileName,
        lineNumber = frame.lineNumber,
    )
}

/**
 * `true` when a frame of [error] runs code declared at [site]: the `content {}` lambda body, or a
 * function that the lambda was compiled into.
 */
internal fun SpecimenContentSite.matches(error: Throwable): Boolean =
    generateSequence(error) { it.cause }.take(8).any { throwable ->
        // A LinkageError names the missing member in its message, for example
        // `'void MySpecimensKt.registerMySpecimen$lambda$0(...)'`.
        val namesMissingMember = throwable is LinkageError &&
            throwable.message?.contains("$className.$methodName") == true
        namesMissingMember || throwable.stackTrace.any { frame ->
            val outerClass = frame.className.substringBefore('$')
            if (outerClass != className) return@any false
            frame.methodName.substringBefore('$') == methodName ||
                frame.className.startsWith("$className\$$methodName\$")
        }
    }

/** The on-screen specimen whose `content {}` code appears in [error], or `null`. */
fun SpecimenFailures.attribute(error: Throwable): SpecimenDeclaration? =
    mounted.firstOrNull { declaration -> declaration.contentSite?.matches(error) == true }
