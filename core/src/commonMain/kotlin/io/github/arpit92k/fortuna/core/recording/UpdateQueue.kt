package io.github.arpit92k.fortuna.core.recording

import io.github.arpit92k.fortuna.core.dated.Dated
import io.github.arpit92k.fortuna.core.domain.Dataset
import io.github.arpit92k.fortuna.core.domain.Source
import io.github.arpit92k.fortuna.core.domain.Status
import io.github.arpit92k.fortuna.core.money.Currency
import io.github.arpit92k.fortuna.core.rates.Rate
import kotlinx.datetime.LocalDate
import kotlinx.datetime.daysUntil

/**
 * What a periodic update dated [date] walks through.
 *
 * By default [sources] are the active sources whose latest snapshot is before
 * [date], the one updated longest ago first, and [leftOut] counts those with a
 * value on or after [date]. With `includeBackfill = true` (step 40), active
 * sources with newer values (and no snapshot on [date]) are included too so a
 * past month-end can be backfilled across accounts. [backfillAvailable] counts
 * active sources that have newer values and no snapshot on [date].
 */
data class UpdateQueue(
    val date: LocalDate,
    val sources: List<Source>,
    val leftOut: Int,
    val currencies: List<CurrencyToConfirm>,
    val backfillAvailable: Int = 0,
)

/**
 * A foreign currency of a source in the update, with the rate in force on
 * the update's date and how many days old it is then. The user keeps it or
 * enters a fresh one.
 */
data class CurrencyToConfirm(
    val currency: Currency,
    val lastRate: Dated<Rate>?,
    val ageInDays: Int?,
)

/** The outcome of [updateQueue]. */
sealed interface UpdateQueueResult {
    data class Success(val queue: UpdateQueue) : UpdateQueueResult

    data class Failure(val error: RecordingError) : UpdateQueueResult
}

/**
 * The queue for a periodic update dated [date], which may be any day up to [today].
 * When [includeBackfill] is true, active sources with a newer value (and no
 * snapshot on [date]) are included for backfilling.
 */
fun Dataset.updateQueue(
    date: LocalDate,
    today: LocalDate,
    includeBackfill: Boolean = false,
): UpdateQueueResult {
    if (date > today) return UpdateQueueResult.Failure(RecordingError.DateInFuture(date, today))

    val active = sources.filter { it.status == Status.ACTIVE }
    val backfillAvailable = active.count { it.snapshots.latest()!!.date > date && it.snapshots.on(date) == null }
    val (due, leftOut) = if (includeBackfill) {
        active.partition { it.snapshots.on(date) == null }
    } else {
        active.partition { it.snapshots.latest()!!.date < date }
    }
    val ordered = due.sortedBy { it.snapshots.latest()!!.date }

    val currencies = ordered.map { it.currency }
        .filter { it != baseCurrency }
        .distinct()
        .sortedBy { it.code }
        .map { currency ->
            val last = rates[currency]?.latestOnOrBefore(date)
            CurrencyToConfirm(currency, last, last?.date?.daysUntil(date))
        }
    return UpdateQueueResult.Success(UpdateQueue(date, ordered, leftOut.size, currencies, backfillAvailable))
}
