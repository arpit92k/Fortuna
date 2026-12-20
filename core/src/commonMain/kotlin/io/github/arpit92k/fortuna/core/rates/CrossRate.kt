package io.github.arpit92k.fortuna.core.rates

import io.github.arpit92k.fortuna.core.money.Currency

/**
 * Derives an exchange rate between [from] and [to] from two rates that each
 * relate one of them to a shared [via] currency: [fromRate] relates [from]
 * and [via], and [toRate] relates [to] and [via], each typed either way round.
 *
 * Exact ratios (such as 0.80 / 0.40 = 2) stay exact; non-terminating ratios
 * are rounded half away from zero to nine significant digits. When one [from]
 * is worth less than 0.0001 [to], the rate is written the other way round
 * (1 [to] = ... [from]) so small currencies keep full precision within
 * [Rate.MAX_DECIMAL_PLACES].
 */
fun crossRate(
    fromRate: Rate,
    toRate: Rate,
    from: Currency,
    to: Currency,
    via: Currency,
): Rate {
    require(from != to && from != via && to != via) {
        "Cross rate needs three distinct currencies, not $from, $to and $via"
    }
    require(setOf(fromRate.unit, fromRate.quote) == setOf(from, via)) {
        "Expected a rate between $from and $via, got $fromRate"
    }
    require(setOf(toRate.unit, toRate.quote) == setOf(to, via)) {
        "Expected a rate between $to and $via, got $toRate"
    }

    // Express 1 [from] in [via] as a / b, and 1 [to] in [via] as p / q.
    val (a, b) = ratioOf(fromRate, from)
    val (p, q) = ratioOf(toRate, to)
    // 1 [from] in [to] = (a / b) / (p / q) = (a * q) / (b * p).
    val num = multiplyDigits(a, q)
    val den = multiplyDigits(b, p)

    // Flip tiny ratios (< 0.0001) to 1 [to] = (den / num) [from] so leading zeros stay <= 3.
    val flip = compareDigits(shiftLeftTens(num, FLIP_THRESHOLD_ZEROS), den) < 0
    val unit = if (flip) to else from
    val quote = if (flip) from else to
    val text = divideToDecimal(
        dividend = if (flip) den else num,
        divisor = if (flip) num else den,
        significantDigits = CROSS_RATE_SIGNIFICANT_DIGITS,
        maxDecimalPlaces = Rate.MAX_DECIMAL_PLACES,
        maxDigits = Rate.MAX_DIGITS,
    )
    return when (val parsed = Rate.parse(text, unit, quote)) {
        is RateParseResult.Success -> parsed.rate
        is RateParseResult.Failure -> throw ArithmeticException("Derived rate $text ($unit/$quote) out of range: ${parsed.problem}")
    }
}

/** Value of 1 [currency] in the other currency of [rate], as numerator and denominator digit strings. */
private fun ratioOf(rate: Rate, currency: Currency): Pair<String, String> {
    val unscaled = rate.unscaled.toString()
    val tenPow = "1" + "0".repeat(rate.scale)
    return if (rate.unit == currency) unscaled to tenPow else tenPow to unscaled
}

private const val CROSS_RATE_SIGNIFICANT_DIGITS: Int = 9
private const val FLIP_THRESHOLD_ZEROS: Int = 4
