package dev.sebastiano.ciacola

import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineExceptionHandler

/**
 * Prints every coroutine exception nothing caught, with [LEAKED_COROUTINE_MARKER], the moment it
 * happens (#288).
 *
 * `runTest` reports such an exception only when the *next* test starts, as
 * `UncaughtExceptionsBeforeTest`, and keeps the original as a suppressed exception that Gradle's
 * log leaves out. The `desktopTest` task echoes these marked lines, so the build log names the
 * exception, its coroutine and its stack, and the test that leaked it is the one running then.
 * Registered for the test JVM through `META-INF/services`; it only reports, it handles nothing.
 */
class LeakedCoroutineExceptionReporter :
    AbstractCoroutineContextElement(CoroutineExceptionHandler),
    CoroutineExceptionHandler {
    override fun handleException(context: CoroutineContext, exception: Throwable) {
        // One marker per line: Gradle hands the test output over line by line.
        val report = "in $context on ${Thread.currentThread().name}\n${exception.stackTraceToString()}"
        System.err.println(report.trimEnd().lines().joinToString("\n") { "$LEAKED_COROUTINE_MARKER $it" })
    }
}

/** The prefix the `desktopTest` task looks for; keep it in sync with `deck/build.gradle.kts`. */
const val LEAKED_COROUTINE_MARKER = "[leaked coroutine exception]"
