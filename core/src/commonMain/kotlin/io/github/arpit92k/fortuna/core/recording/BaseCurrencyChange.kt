package io.github.arpit92k.fortuna.core.recording

import io.github.arpit92k.fortuna.core.dated.DatedValues
import io.github.arpit92k.fortuna.core.domain.Dataset
import io.github.arpit92k.fortuna.core.money.Currency
import io.github.arpit92k.fortuna.core.rates.Rate
import io.github.arpit92k.fortuna.core.rates.crossRate
import io.github.arpit92k.fortuna.core.recording.RecordingError.BaseCurrencyHasNoRate
import io.github.arpit92k.fortuna.core.recording.RecordingError.BaseCurrencyNotChosen
import io.github.arpit92k.fortuna.core.recording.RecordingError.DateInFuture
import io.github.arpit92k.fortuna.core.recording.RecordingError.RateNeeded
import io.github.arpit92k.fortuna.core.recording.RecordingError.WrongRateCurrencies
import kotlinx.datetime.LocalDate

// Changing the base currency (UF-09, step 32). A deliberate action in S-16:
// rates relating the old and new base move straight across without rounding,
// rates for other foreign currencies are derived as cross-rates where both
// sides exist, and anything still missing on or before a source's opening
// date is asked of the user first.

/**
 * What changing the base currency to [newBase] needs before it can happen:
 * each currency in [ratesNeeded] needs a rate against [newBase] on or before
 * its date.
 */
data class BaseCurrencyChangePlan(
    val newBase: Currency,
    /** Currencies with no rate early enough against [newBase], and the date each needs one by. */
    val ratesNeeded: Map<Currency, LocalDate>,
)

/**
 * Works out which rates, if any, must be entered before changing the base
 * currency to [newBase]. Nothing is changed.
 */
fun Dataset.planBaseCurrencyChange(newBase: Currency): BaseCurrencyChangePlan {
    val oldBase = baseCurrency ?: return BaseCurrencyChangePlan(newBase, emptyMap())
    if (newBase == oldBase) return BaseCurrencyChangePlan(newBase, emptyMap())

    val earliest = earliestSnapshotsByCurrency()
    val existingBridge = rates[newBase] ?: DatedValues.empty()
    val otherUsed = earliest.keys.filter { it != oldBase && it != newBase }.sortedBy { it.code }

    val needed = linkedMapOf<Currency, LocalDate>()
    if (oldBase in earliest) {
        // The old base needs a rate anyway; if it covers the earliest uncovered
        // foreign currency too, every other foreign currency can be derived from
        // its stored rates against the old base in one go.
        var bridgeDate = earliest.getValue(oldBase)
        for (currency in otherUsed) {
            val open = earliest.getValue(currency)
            if (existingBridge.latestOnOrBefore(open) == null) {
                bridgeDate = minOf(bridgeDate, open)
            }
        }
        if (existingBridge.latestOnOrBefore(bridgeDate) == null) {
            needed[oldBase] = bridgeDate
        }
    } else {
        for (currency in otherUsed) {
            val open = earliest.getValue(currency)
            if (existingBridge.latestOnOrBefore(open) == null) {
                needed[currency] = open
            }
        }
    }
    return BaseCurrencyChangePlan(newBase, needed)
}

/**
 * Changes the dataset's base currency to [newBase] (UF-09), recalculating
 * stored exchange rates against [newBase] in one atomic change.
 *
 * Rates that already relate [newBase] and the old base are kept as typed,
 * without inverting or rounding, so switching back gives the exact rates back.
 * Other foreign currencies are converted by cross-rate on every date where
 * both rates exist. Any rate still missing, as reported by
 * [planBaseCurrencyChange], must be passed in [suppliedRates] relating that
 * currency to [newBase].
 */
fun Dataset.changeBaseCurrency(
    newBase: Currency,
    suppliedRates: Map<Currency, Rate> = emptyMap(),
    today: LocalDate,
): RecordingResult {
    val oldBase = baseCurrency ?: return RecordingResult.Failure(BaseCurrencyNotChosen)
    if (newBase == oldBase) return RecordingResult.Success(this)

    for ((currency, rate) in suppliedRates) {
        if (currency == newBase) return RecordingResult.Failure(BaseCurrencyHasNoRate)
        if (setOf(rate.unit, rate.quote) != setOf(currency, newBase)) {
            return RecordingResult.Failure(WrongRateCurrencies(currency, rate))
        }
    }

    val plan = planBaseCurrencyChange(newBase)
    for ((currency, date) in plan.ratesNeeded) {
        if (currency !in suppliedRates) return RecordingResult.Failure(RateNeeded(currency, date))
        if (date > today) return RecordingResult.Failure(DateInFuture(date, today))
    }

    var bridge = rates[newBase] ?: DatedValues.empty()
    if (oldBase in plan.ratesNeeded) {
        bridge = bridge.with(plan.ratesNeeded.getValue(oldBase), suppliedRates.getValue(oldBase))
    }

    val newRates = linkedMapOf<Currency, DatedValues<Rate>>()
    if (!bridge.isEmpty()) {
        newRates[oldBase] = bridge
    }

    val earliest = earliestSnapshotsByCurrency()
    val others = (earliest.keys + rates.keys).filter { it != oldBase && it != newBase }.distinct().sortedBy { it.code }
    for (currency in others) {
        val oldHistory = rates[currency] ?: DatedValues.empty()
        val dates = (oldHistory.map { it.date } + bridge.map { it.date }).distinct().sorted()
        var converted = DatedValues.empty<Rate>()
        for (date in dates) {
            val fromOld = oldHistory.latestOnOrBefore(date)?.value ?: continue
            val newOld = bridge.latestOnOrBefore(date)?.value ?: continue
            converted = converted.with(date, crossRate(fromOld, newOld, from = currency, to = newBase, via = oldBase))
        }
        if (currency in plan.ratesNeeded) {
            converted = converted.with(plan.ratesNeeded.getValue(currency), suppliedRates.getValue(currency))
        }
        if (!converted.isEmpty()) {
            newRates[currency] = converted
        }
    }

    return RecordingResult.Success(copy(baseCurrency = newBase, rates = newRates))
}

/** The earliest snapshot date of any source (active or archived) in each currency. */
private fun Dataset.earliestSnapshotsByCurrency(): Map<Currency, LocalDate> {
    val earliest = mutableMapOf<Currency, LocalDate>()
    for (source in sources) {
        val open = source.snapshots.earliest()!!.date
        val existing = earliest[source.currency]
        if (existing == null || open < existing) earliest[source.currency] = open
    }
    return earliest
}
