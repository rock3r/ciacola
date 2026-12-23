package dev.sebastiano.ciacola.sim

/**
 * Splits SVG path data into command letters and numbers, for every reader of paths in a deck.
 *
 * The two flags of an arc (`A`) are one digit each and need no separator, so `a10 10 0 0120 0` has
 * the flags `0` and `1` and ends at `20 0`. Icon editors and optimisers write arcs this way.
 */
object SvgPathTokens {
    private val NUMBER = Regex("[-+]?(?:\\d+\\.?\\d*|\\.\\d+)(?:[eE][-+]?\\d+)?")

    /** Numbers one arc takes: `rx ry rotation large-arc-flag sweep-flag x y`. */
    private const val ARC_NUMBERS = 7

    /** The tokens of [pathData]. A letter that is no path command is a token too, so a parser can refuse it. */
    fun split(pathData: String): List<String> {
        val out = ArrayList<String>()
        var inArc = false
        var numbers = 0
        var i = 0
        while (i < pathData.length) {
            val c = pathData[i]
            if (c.isLetter()) {
                out += c.toString()
                inArc = c == 'a' || c == 'A'
                numbers = 0
                i++
                continue
            }
            val isFlag = inArc && numbers % ARC_NUMBERS in 3..4 && (c == '0' || c == '1')
            val token = if (isFlag) c.toString() else NUMBER.matchAt(pathData, i)?.value
            if (token == null) {
                i++
            } else {
                out += token
                numbers++
                i += token.length
            }
        }
        return out
    }

    /**
     * [pathData] with a space between all tokens when it has an arc, else unchanged. Compose's path
     * parser reads flags without separators only in the first arc after a command letter.
     */
    fun spaced(pathData: String): String =
        if (pathData.none { it == 'a' || it == 'A' }) pathData else split(pathData).joinToString(" ")
}
