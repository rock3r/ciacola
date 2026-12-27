package dev.sebastiano.ciacola.document

import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.min

/** Characters [start] until [end] of a text. */
data class RollSpan(val start: Int, val end: Int)

/** What one digit wheel shows at one moment. The caller keeps one instance and fills it again for each wheel. */
class DigitPose {
    /** The digit that has not left yet, or [BLANK]. */
    var low: Int = BLANK

    /** The digit that comes after [low] from below, or [BLANK]. */
    var high: Int = BLANK

    /** How far the wheel is from [low] (0) to [high] (1). At 0 the wheel stands still on [low]. */
    var turn: Float = 0f

    /** How much of the wheel's width is open: 0 while the number does not have this digit. */
    var visibility: Float = 1f

    /** How many digits the wheel turns now while the eased progress goes from 0 to 1. */
    var rate: Float = 0f

    companion object {
        const val BLANK: Int = -1
    }
}

/** How one digit wheel turns. Every value is a function of the eased progress only. */
sealed class WheelMotion {
    /** False when the wheel shows the same digit from start to end. */
    abstract val moves: Boolean

    /** Sets [out] to the state of the wheel at eased progress [e], from 0 to 1. */
    abstract fun poseAt(e: Float, out: DigitPose)
}

/**
 * A wheel of a real odometer. The number counts from [start] in whole [steps], and this wheel shows the
 * digit at [divisor]. It turns only while the wheels to its right go from 9 to 0, or back.
 *
 * [start] is in units of the fastest wheel that counts, so no wheel turns faster than that one.
 */
internal class CountingWheel(
    private val start: Long,
    private val steps: Int,
    private val up: Boolean,
    private val divisor: Long,
    private val blankZero: Boolean,
    override val moves: Boolean,
) : WheelMotion() {
    override fun poseAt(e: Float, out: DigitPose) {
        val position = steps * e.toDouble()
        val whole = floor(position).toLong().coerceIn(0L, steps.toLong())
        val part = (position - whole).toFloat().coerceIn(0f, 1f)
        val value = if (up) start + whole else start - whole
        val magnitude = abs(value)
        // Below zero, counting up makes the digits smaller.
        val growing = if (up) value >= 0 else value <= 0
        val quotient = magnitude / divisor
        val rest = magnitude % divisor
        val turning = part > 0f && (if (growing) rest == divisor - 1 else rest == 0L)
        val first = if (turning && !growing) quotient - 1 else quotient
        out.low = label(first)
        out.high = label(first + 1)
        out.turn = if (!turning) 0f else if (growing) part else 1f - part
        out.visibility = if (blankZero && first <= 0L) out.turn else 1f
        out.rate = when {
            !turning -> 0f
            divisor == 1L -> steps.toFloat()
            // A carry starts and stops at once, so its blur grows and shrinks over a quarter of a turn.
            else -> steps * min(1f, 4f * min(out.turn, 1f - out.turn))
        }
    }

    private fun label(quotient: Long): Int = if (blankZero && quotient <= 0L) DigitPose.BLANK else (quotient % 10).toInt()
}

/**
 * A wheel that would turn too fast to count, or that only one end has. It turns [steps] digits: the first
 * half counts on from [from], and the second half counts up to [to]. When it cannot show every digit, it
 * leaves some out half way, where it is fastest. A `null` digit is an empty place on the wheel.
 */
internal class StripWheel(
    private val from: Int?,
    private val to: Int?,
    private val steps: Int,
    private val up: Boolean,
) : WheelMotion() {
    override val moves: Boolean get() = true

    override fun poseAt(e: Float, out: DigitPose) {
        val position = steps * e.toDouble()
        val whole = floor(position).toInt().coerceIn(0, steps)
        val part = (position - whole).toFloat().coerceIn(0f, 1f)
        val now = label(whole)
        val next = label(min(whole + 1, steps))
        when {
            part <= 0f -> {
                out.low = now
                out.high = next
                out.turn = 0f
            }
            up -> {
                out.low = now
                out.high = next
                out.turn = part
            }
            else -> {
                out.low = next
                out.high = now
                out.turn = 1f - part
            }
        }
        out.visibility = when {
            from == null -> min(1f, position.toFloat())
            to == null -> min(1f, (steps - position).toFloat())
            else -> 1f
        }
        out.rate = if (part > 0f) steps.toFloat() else 0f
    }

    private fun label(step: Int): Int {
        if (step == 0 && from == null) return DigitPose.BLANK
        if (step == steps && to == null) return DigitPose.BLANK
        val digit = if (step * 2 < steps) {
            (from ?: 0) + (if (up) step else -step)
        } else {
            (to ?: 0) - (if (up) steps - step else step - steps)
        }
        return digit.mod(10)
    }
}

/** One part of the text, in reading order. A `null` span means that the text at that end does not have it. */
sealed interface DigitRollPart {
    val from: RollSpan?
    val to: RollSpan?

    /** Text that both ends have. It never turns and is never masked. */
    class Still(override val from: RollSpan, override val to: RollSpan) : DigitRollPart

    /** A sign or a separator that only one end has. It fades. */
    class Mark internal constructor(
        override val from: RollSpan?,
        override val to: RollSpan?,
        private val follows: WheelMotion?,
        private val fadeStart: Float,
        private val fadeEnd: Float,
    ) : DigitRollPart {
        /** How visible the mark is at eased progress [e]. [scratch] is overwritten. */
        fun visibilityAt(e: Float, scratch: DigitPose): Float {
            if (follows != null) {
                follows.poseAt(e, scratch)
                return scratch.visibility
            }
            val shown = ((e - fadeStart) / (fadeEnd - fadeStart)).coerceIn(0f, 1f)
            return if (from == null) shown else 1f - shown
        }
    }

    /** One digit. */
    class Wheel internal constructor(
        override val from: RollSpan?,
        override val to: RollSpan?,
        val motion: WheelMotion,
    ) : DigitRollPart
}

/** Two texts split into still text and digit wheels. */
class DigitRollPlan internal constructor(val parts: List<DigitRollPart>)

/**
 * Splits two texts for [MorphDigits.Odometer].
 *
 * Both texts need the same number of numbers, and the same text around them. The numbers can have
 * different digit counts, group separators, decimals and signs.
 */
object DigitRoll {
    /**
     * The fastest a wheel turns, in digits per second. That is 0.4 of a digit per frame at 60 frames per
     * second. From 0.5 on, a wheel can seem to stand still or to turn backwards.
     */
    const val MAX_DIGITS_PER_SECOND: Float = 24f

    /**
     * How many digits a wheel can turn in [durationMs] and stay below [MAX_DIGITS_PER_SECOND], on a curve
     * whose steepest part is [peakSlope] times as fast as a linear one.
     */
    fun maxSteps(durationMs: Float, peakSlope: Float): Int {
        if (!(durationMs > 0f) || !(peakSlope > 0f) || peakSlope.isInfinite()) return 0
        return floor(MAX_DIGITS_PER_SECOND * durationMs / 1000f / peakSlope).toInt()
    }

    /**
     * The plan from [from] to [to] where no wheel turns more than [maxSteps] digits. `null` when the texts
     * do not match, when no number changes, or when there is no time to turn even one digit.
     */
    fun plan(from: String, to: String, maxSteps: Int = Int.MAX_VALUE): DigitRollPlan? {
        if (maxSteps < 1) return null
        val before = RollTokens.of(from)
        val after = RollTokens.of(to)
        if (before.numbers.isEmpty() || before.numbers.size != after.numbers.size) return null
        for (i in before.literals.indices) {
            if (from.sliceOf(before.literals[i]) != to.sliceOf(after.literals[i])) return null
        }
        var changes = false
        val parts = ArrayList<DigitRollPart>()
        for (i in before.numbers.indices) {
            addStill(before.literals[i], after.literals[i], parts)
            val a = before.numbers[i]
            val b = after.numbers[i]
            if (from.substring(a.start, a.end) != to.substring(b.start, b.end)) changes = true
            val first = RollNumber.of(from, a, b.knownDecimal(to)) ?: return null
            val second = RollNumber.of(to, b, a.knownDecimal(from)) ?: return null
            if (!addNumber(first, second, maxSteps, parts)) return null
        }
        addStill(before.literals.last(), after.literals.last(), parts)
        return if (changes) DigitRollPlan(parts) else null
    }

    private fun String.sliceOf(span: RollSpan): String = substring(span.start, span.end)

    private fun addStill(from: RollSpan, to: RollSpan, parts: MutableList<DigitRollPart>) {
        if (from.end > from.start) parts += DigitRollPart.Still(from, to)
    }

    private fun addNumber(a: RollNumber, b: RollNumber, maxSteps: Int, parts: MutableList<DigitRollPart>): Boolean {
        val scale = maxOf(a.fractionDigits, b.fractionDigits)
        val places = maxOf(a.wholeDigits, b.wholeDigits) + scale
        if (places > MAX_PLACES) return false
        val start = a.valueAt(scale)
        val end = b.valueAt(scale)

        fun travelOf(place: Int): Long = abs(end / POWERS[place] - start / POWERS[place])

        // The fastest wheel that can still count every digit. The wheels to its left follow it. The wheels to
        // its right leave digits out, and it must be enough slower than the limit that they can all differ.
        // A wheel that leaves digits out does not turn back at zero, so a change of sign needs no such room.
        val gap = if ((start < 0L) != (end < 0L)) 0 else MIN_STEP_GAP
        var slowest = 0
        while (slowest < places && maxSteps - travelOf(slowest) < min(gap * slowest, maxSteps / 2)) slowest++
        val slowestSteps = if (slowest < places) travelOf(slowest) else 0L
        val growing = abs(end) >= abs(start)

        val motions = List(places) { place ->
            val digitA = a.digitAt(place, scale)
            val digitB = b.digitAt(place, scale)
            val travel = travelOf(place)
            val oneSided = digitA == null || digitB == null
            val writtenValue = if (digitA != null) start else end
            // Nothing counts up to a digit after the decimal point that the other end does not write.
            val cannotCount = oneSided && (place < scale || abs(writtenValue) / POWERS[place] == 0L)
            if (place < slowest || cannotCount) {
                // The rightmost wheel turns the most. With one speed for all, they would show the same digits.
                val limit = if (place < slowest) maxSteps - place * (maxSteps - slowestSteps) / slowest else maxSteps.toLong()
                StripWheel(
                    from = digitA?.let { a.text[it].digitToInt() },
                    to = digitB?.let { b.text[it].digitToInt() },
                    steps = min(travel, limit).toInt().coerceAtLeast(1),
                    up = growing,
                )
            } else {
                val first = start / POWERS[slowest]
                val last = end / POWERS[slowest]
                CountingWheel(
                    start = first,
                    steps = abs(last - first).toInt(),
                    up = last >= first,
                    divisor = POWERS[place - slowest],
                    blankZero = oneSided,
                    moves = travel > 0L,
                )
            }
        }

        addSign(a, b, start, end, parts)
        for (place in places - 1 downTo 0) {
            parts += DigitRollPart.Wheel(a.digitAt(place, scale)?.charSpan(), b.digitAt(place, scale)?.charSpan(), motions[place])
            // A group separator comes and goes with the digit before it, a decimal point with the digit after it.
            val partner = if (place == scale) place - 1 else place
            val oneSided = partner >= 0 && (a.digitAt(partner, scale) == null || b.digitAt(partner, scale) == null)
            addSeparators(a.separatorAfter(place, scale), b.separatorAfter(place, scale), a, b, if (oneSided) motions[partner] else null, parts)
        }
        return true
    }

    private fun addSign(a: RollNumber, b: RollNumber, start: Long, end: Long, parts: MutableList<DigitRollPart>) {
        if (a.sign == null && b.sign == null) return
        if (a.sign != null && b.sign != null && a.text[a.sign] == b.text[b.sign]) {
            parts += DigitRollPart.Still(a.sign.charSpan(), b.sign.charSpan())
            return
        }
        // The sign changes where the count goes through zero.
        val total = abs(start).toFloat() + abs(end).toFloat()
        val zeroAt = if (total > 0f) abs(start).toFloat() / total else 0.5f
        val fadeStart = (zeroAt - SIGN_FADE).coerceAtLeast(0f)
        val fadeEnd = (zeroAt + SIGN_FADE).coerceAtMost(1f)
        a.sign?.let { parts += DigitRollPart.Mark(it.charSpan(), null, null, fadeStart, fadeEnd) }
        b.sign?.let { parts += DigitRollPart.Mark(null, it.charSpan(), null, fadeStart, fadeEnd) }
    }

    private fun addSeparators(
        inA: Int?,
        inB: Int?,
        a: RollNumber,
        b: RollNumber,
        wheel: WheelMotion?,
        parts: MutableList<DigitRollPart>,
    ) {
        if (inA != null && inB != null && a.text[inA] == b.text[inB]) {
            parts += DigitRollPart.Still(inA.charSpan(), inB.charSpan())
            return
        }
        if (inA != null) parts += DigitRollPart.Mark(inA.charSpan(), null, wheel, 0f, 1f)
        if (inB != null) parts += DigitRollPart.Mark(null, inB.charSpan(), wheel, 0f, 1f)
    }

    private fun Int.charSpan() = RollSpan(this, this + 1)

    private const val MAX_PLACES = 17
    private const val SIGN_FADE = 0.08f

    /** How many digits more a wheel turns than the one to its left, when both are too fast to count and there is time. */
    private const val MIN_STEP_GAP = 3
    private val POWERS = LongArray(MAX_PLACES + 1).also { powers ->
        powers[0] = 1L
        for (i in 1..MAX_PLACES) powers[i] = powers[i - 1] * 10L
    }

    /** One number in a text: an optional sign, then digits with single separators between them. */
    private class NumberToken(val start: Int, val digitsStart: Int, val end: Int) {
        val sign: Int? get() = if (digitsStart > start) start else null

        fun separators(text: String): List<Int> = (digitsStart until end).filter { !text[it].isRollDigit() }

        /** The decimal separator, when this number alone shows which one it is. */
        fun knownDecimal(text: String): Char? {
            val separators = separators(text)
            val last = separators.lastOrNull() ?: return null
            if (text[last] != '.' && text[last] != ',') return null
            if (separators.count { text[it] == text[last] } != 1) return null
            if (separators.size > 1) return text[last]
            return if (isAmbiguous(text, last)) null else text[last]
        }

        /** `1,234` is a group in one language and a decimal in another. */
        fun isAmbiguous(text: String, separator: Int): Boolean {
            val before = separator - digitsStart
            return end - separator - 1 == 3 && before in 1..3 && text[digitsStart] != '0'
        }
    }

    /** The numbers of a text and the text around them: there is always one literal more than there are numbers. */
    private class RollTokens(val literals: List<RollSpan>, val numbers: List<NumberToken>) {
        companion object {
            fun of(text: String): RollTokens {
                val literals = ArrayList<RollSpan>()
                val numbers = ArrayList<NumberToken>()
                var literalStart = 0
                var i = 0
                while (i < text.length) {
                    if (!text[i].isRollDigit()) {
                        i++
                        continue
                    }
                    var end = i + 1
                    while (end < text.length) {
                        val isNumber = text[end].isRollDigit() ||
                            (text[end] in SEPARATORS && end + 1 < text.length && text[end + 1].isRollDigit())
                        if (!isNumber) break
                        end++
                    }
                    // The dash in "COVID-19" and in "10-20" is not a sign.
                    val hasSign = i > literalStart && text[i - 1] in SIGNS && (i < 2 || !text[i - 2].isLetterOrDigit())
                    val start = if (hasSign) i - 1 else i
                    literals += RollSpan(literalStart, start)
                    numbers += NumberToken(start, i, end)
                    literalStart = end
                    i = end
                }
                literals += RollSpan(literalStart, text.length)
                return RollTokens(literals, numbers)
            }
        }
    }

    /** A number whose separators are understood. Positions are offsets in [text]. */
    private class RollNumber(
        val text: String,
        val sign: Int?,
        private val digits: List<Int>,
        private val groups: List<Int>,
        private val decimal: Int?,
    ) {
        val wholeDigits: Int = if (decimal == null) digits.size else digits.count { it < decimal }
        val fractionDigits: Int = digits.size - wholeDigits

        /** The value as a whole number, with [scale] digits after the decimal point. */
        fun valueAt(scale: Int): Long {
            var value = 0L
            for (at in digits) value = value * 10L + text[at].digitToInt()
            value *= POWERS[scale - fractionDigits]
            return if (sign != null && text[sign] != '+') -value else value
        }

        fun digitAt(place: Int, scale: Int): Int? = digits.getOrNull(scale + wholeDigits - 1 - place)

        fun separatorAfter(place: Int, scale: Int): Int? {
            val next = (digitAt(place, scale) ?: return null) + 1
            return next.takeIf { it == decimal || it in groups }
        }

        companion object {
            fun of(text: String, token: NumberToken, otherDecimal: Char?): RollNumber? {
                val separators = token.separators(text)
                val last = separators.lastOrNull()
                val decimal = when {
                    last == null -> null
                    token.knownDecimal(text) != null -> last
                    separators.size == 1 && text[last] == otherDecimal -> last
                    else -> null
                }
                val groups = if (decimal == null) separators else separators.dropLast(1)
                if (!areGroups(text, groups, token.digitsStart, decimal ?: token.end)) return null
                val digits = (token.digitsStart until token.end).filter { text[it].isRollDigit() }
                if (digits.size > MAX_PLACES) return null
                return RollNumber(text, token.sign, digits, groups, decimal)
            }

            /** False for dates, versions and lists, such as `12.05.2024` and `1,2,3`. */
            private fun areGroups(text: String, groups: List<Int>, start: Int, end: Int): Boolean {
                if (groups.isEmpty()) return true
                if (groups.any { text[it] != text[groups[0]] }) return false
                if (groups[0] - start !in 1..3 || end - groups.last() - 1 != 3) return false
                return groups.zipWithNext().all { (a, b) -> b - a - 1 in 2..3 }
            }
        }
    }

    private const val SEPARATORS = ",.'\u2019\u00A0\u202F\u2009"
    private const val SIGNS = "-\u2212+"

    private fun Char.isRollDigit(): Boolean = this in '0'..'9'
}
