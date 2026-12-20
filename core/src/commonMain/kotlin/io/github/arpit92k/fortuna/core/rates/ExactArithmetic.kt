package io.github.arpit92k.fortuna.core.rates

// Exact arithmetic on non-negative whole numbers written as decimal digits,
// for the one conversion function. Numbers here can be larger than a Long
// (an amount of up to 19 digits times a rate of up to 15), so they are kept
// as digit arrays, most significant digit first.
//
// The divisor always fits in a ULong below 10^18: a rate has at most 15
// digits and the decimal places of two currencies differ by at most 3. That
// keeps every step of the long division below 10^19, within a ULong.

/** The product of two numbers given as decimal digit text. */
internal fun multiplyDigits(a: String, b: String): IntArray {
    val result = IntArray(a.length + b.length)
    for (i in a.indices.reversed()) {
        val x = a[i] - '0'
        for (j in b.indices.reversed()) {
            val sum = x * (b[j] - '0') + result[i + j + 1]
            result[i + j] += sum / 10
            result[i + j + 1] = sum % 10
        }
    }
    return result
}

/**
 * [dividend] divided by [divisor], rounded to the nearest whole number, with
 * exact halves rounded up. The caller applies the sign, which makes the
 * overall rounding half away from zero.
 *
 * @throws ArithmeticException if the result does not fit in a Long.
 */
internal fun divideRoundingHalfUp(dividend: IntArray, divisor: ULong): Long {
    require(divisor > 0uL && divisor < MAX_DIVISOR) { "Divisor out of range: $divisor" }

    var quotient = 0L
    var remainder = 0uL
    for (digit in dividend) {
        remainder = remainder * 10uL + digit.toULong()
        val next = (remainder / divisor).toLong()
        remainder %= divisor
        if (quotient > (Long.MAX_VALUE - next) / 10) throw ArithmeticException("Converted amount out of range")
        quotient = quotient * 10 + next
    }
    if (remainder * 2uL >= divisor) {
        if (quotient == Long.MAX_VALUE) throw ArithmeticException("Converted amount out of range")
        quotient += 1
    }
    return quotient
}

/**
 * Exact non-negative [dividend] divided by positive [divisor], written as
 * plain decimal text rounded half-up to [significantDigits] significant digits
 * (within [maxDecimalPlaces] and [maxDigits]). Trailing fractional zeros are
 * stripped so exact ratios stay exact.
 */
internal fun divideToDecimal(
    dividend: IntArray,
    divisor: IntArray,
    significantDigits: Int,
    maxDecimalPlaces: Int,
    maxDigits: Int,
): String {
    val num = trimLeadingZeros(dividend)
    val den = trimLeadingZeros(divisor)
    require(!isZero(den)) { "Divisor must be positive" }

    var rem = intArrayOf(0)
    val whole = StringBuilder()
    for (digit in num) {
        rem = appendDigit(rem, digit)
        val (q, nextRem) = divModDigit(rem, den)
        if (whole.isNotEmpty() || q != 0) whole.append(('0'.code + q).toChar())
        rem = nextRem
    }
    if (whole.isEmpty()) whole.append('0')

    val fraction = StringBuilder()
    var sig = if (whole.length == 1 && whole[0] == '0') 0 else whole.length
    while (!isZero(rem) && fraction.length < maxDecimalPlaces && sig < significantDigits && sig < maxDigits) {
        rem = appendDigit(rem, 0)
        val (q, nextRem) = divModDigit(rem, den)
        fraction.append(('0'.code + q).toChar())
        if (sig > 0 || q != 0) sig++
        rem = nextRem
    }

    if (compareDigits(multiplyBySmall(rem, 2), den) >= 0) {
        var carry = 1
        for (i in fraction.length - 1 downTo 0) {
            if (carry == 0) break
            val d = (fraction[i] - '0') + carry
            if (d == 10) {
                fraction[i] = '0'
                carry = 1
            } else {
                fraction[i] = ('0'.code + d).toChar()
                carry = 0
            }
        }
        if (carry == 1) {
            for (i in whole.length - 1 downTo 0) {
                if (carry == 0) break
                val d = (whole[i] - '0') + carry
                if (d == 10) {
                    whole[i] = '0'
                    carry = 1
                } else {
                    whole[i] = ('0'.code + d).toChar()
                    carry = 0
                }
            }
            if (carry == 1) whole.insert(0, '1')
        }
    }

    while (fraction.isNotEmpty() && fraction[fraction.length - 1] == '0') {
        fraction.deleteAt(fraction.length - 1)
    }
    return if (fraction.isEmpty()) whole.toString() else "$whole.$fraction"
}

internal fun compareDigits(a: IntArray, b: IntArray): Int {
    val x = trimLeadingZeros(a)
    val y = trimLeadingZeros(b)
    if (x.size != y.size) return x.size.compareTo(y.size)
    for (i in x.indices) {
        if (x[i] != y[i]) return x[i].compareTo(y[i])
    }
    return 0
}

internal fun multiplyBySmall(a: IntArray, factor: Int): IntArray {
    if (factor == 0 || isZero(a)) return intArrayOf(0)
    val out = IntArray(a.size + 1)
    var carry = 0
    for (i in a.indices.reversed()) {
        val product = a[i] * factor + carry
        out[i + 1] = product % 10
        carry = product / 10
    }
    out[0] = carry
    return trimLeadingZeros(out)
}

internal fun shiftLeftTens(a: IntArray, zeros: Int): IntArray {
    val x = trimLeadingZeros(a)
    if (zeros == 0 || isZero(x)) return x
    return IntArray(x.size + zeros) { if (it < x.size) x[it] else 0 }
}

private fun isZero(a: IntArray): Boolean = a.all { it == 0 }

private fun trimLeadingZeros(a: IntArray): IntArray {
    var first = 0
    while (first < a.size - 1 && a[first] == 0) first++
    return if (first == 0) a else a.copyOfRange(first, a.size)
}

private fun appendDigit(a: IntArray, digit: Int): IntArray {
    if (isZero(a)) return intArrayOf(digit)
    return IntArray(a.size + 1) { if (it < a.size) a[it] else digit }
}

private fun subtractDigits(a: IntArray, b: IntArray): IntArray {
    val out = a.copyOf()
    var borrow = 0
    val offset = a.size - b.size
    for (i in a.indices.reversed()) {
        val sub = (if (i >= offset) b[i - offset] else 0) + borrow
        if (out[i] >= sub) {
            out[i] -= sub
            borrow = 0
        } else {
            out[i] = out[i] + 10 - sub
            borrow = 1
        }
    }
    return trimLeadingZeros(out)
}

/** For 0 <= [rem] < 10 * [den], returns quotient digit (0..9) and remainder. */
private fun divModDigit(rem: IntArray, den: IntArray): Pair<Int, IntArray> {
    if (compareDigits(rem, den) < 0) return 0 to rem
    for (q in 9 downTo 1) {
        val product = multiplyBySmall(den, q)
        if (compareDigits(product, rem) <= 0) return q to subtractDigits(rem, product)
    }
    return 0 to rem
}

private const val MAX_DIVISOR: ULong = 1_000_000_000_000_000_000uL
