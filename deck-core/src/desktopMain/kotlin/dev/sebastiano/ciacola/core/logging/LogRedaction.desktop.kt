package dev.sebastiano.ciacola.core.logging

import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.Layout
import ch.qos.logback.core.LayoutBase

/**
 * The last line of defence for secrets in the app log. Call sites must still never log slide text,
 * notes, comment bodies or keys; this only masks credentials that slip in through exception
 * messages or stack traces, for example an HTTP error that quotes a request header.
 *
 * It cannot recognise slide text, so it does not replace the rules in [CiacolaLoggers].
 */
object LogRedaction {
    const val MASK: String = "<redacted>"

    private val rules: List<Pair<Regex, String>> = listOf(
        // "Bearer <token>", in a header or anywhere else.
        Regex("""(?i)\b(Bearer\s+)[^\s,;"'()\[\]{}]+""") to "$1$MASK",
        // "api_key=…", "apiKey: …", "access_token=…", "password=…", "secret: …", "Authorization: …".
        Regex(
            """(?i)\b((?:api[_-]?key|access[_-]?token|refresh[_-]?token|client[_-]?secret|secret|password|""" +
                """authorization|x-api-key)["']?\s*[:=]\s*["']?)(?!Bearer\b|<redacted>)[^\s,;"'&()\[\]{}]+""",
        ) to "$1$MASK",
        // Key shapes that are secret wherever they appear.
        Regex("""\bsk-[A-Za-z0-9_-]{16,}""") to MASK,
        Regex("""\bgh[pousr]_[A-Za-z0-9]{20,}""") to MASK,
        Regex("""\bxox[abprs]-[A-Za-z0-9-]{10,}""") to MASK,
        Regex("""\bAIza[0-9A-Za-z_-]{35}""") to MASK,
        Regex("""\bAKIA[0-9A-Z]{16}\b""") to MASK,
    )

    /** [text] with every credential it recognises replaced by [MASK]. */
    fun redact(text: String): String {
        var result = text
        for ((regex, replacement) in rules) {
            if (regex.containsMatchIn(result)) result = regex.replace(result, replacement)
        }
        return result
    }
}

/**
 * Formats each event with [delegate], then passes the whole text (message and stack trace) through
 * [LogRedaction]. It runs once per log line, never per frame.
 */
internal class RedactingLayout(private val delegate: Layout<ILoggingEvent>) : LayoutBase<ILoggingEvent>() {
    override fun doLayout(event: ILoggingEvent): String = LogRedaction.redact(delegate.doLayout(event))

    override fun start() {
        if (!delegate.isStarted) delegate.start()
        super.start()
    }

    override fun stop() {
        delegate.stop()
        super.stop()
    }
}
