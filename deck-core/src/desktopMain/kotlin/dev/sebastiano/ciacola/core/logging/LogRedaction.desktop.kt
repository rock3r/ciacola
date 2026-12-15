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

    /** Names whose value is a secret, followed by an optional closing quote and `:` or `=`. */
    private const val SECRET_KEY =
        """(?i)\b((?:api[_-]?key|access[_-]?token|refresh[_-]?token|client[_-]?secret|secret|password)""" +
            """["']?\s*[:=]\s*)"""

    /** Characters that end an unquoted value. */
    private const val VALUE_END = """\s,;"'&()\[\]{}"""

    private val rules: List<Pair<Regex, String>> = listOf(
        // "Authorization: <scheme> <credential>" for any scheme (Basic, Bearer, Digest, Token, …),
        // or a bare credential. The scheme goes too, so nothing of the credential is left.
        Regex(
            """(?i)\b(authorization["']?\s*[:=]\s*)(["']?)(?:[A-Za-z][\w.+-]*\s+)?(?!<redacted>)[^$VALUE_END]+""",
        ) to "$1$2$MASK",
        // "Bearer <token>" anywhere else.
        Regex("""(?i)\b(Bearer\s+)(?!<redacted>)[^$VALUE_END]+""") to "$1$MASK",
        // Quoted values, through their closing quote: password="a b c", 'secret': 'x', "apiKey": "y".
        Regex(SECRET_KEY + """"(?:[^"\\\n]|\\.)*"""") to "$1\"$MASK\"",
        Regex(SECRET_KEY + """'(?:[^'\\\n]|\\.)*'""") to "$1'$MASK'",
        // A quote that never closes (a cut-off message): mask to the end of the line.
        Regex(SECRET_KEY + """(["'])(?!<redacted>)[^\n]*""") to "$1$2$MASK",
        // Unquoted values: api_key=…, password: …, access_token=…
        Regex(SECRET_KEY + """(?!["']|<redacted>)[^$VALUE_END]+""") to "$1$MASK",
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
