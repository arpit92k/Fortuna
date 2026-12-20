package io.github.arpit92k.fortuna.core.insights

import io.github.arpit92k.fortuna.core.domain.CategoryKind
import io.github.arpit92k.fortuna.core.domain.Dataset
import io.github.arpit92k.fortuna.core.domain.Source
import io.github.arpit92k.fortuna.core.domain.SourceId
import io.github.arpit92k.fortuna.core.domain.Status
import io.github.arpit92k.fortuna.core.money.Currency
import io.github.arpit92k.fortuna.core.money.Money
import io.github.arpit92k.fortuna.core.rates.convert
import kotlinx.datetime.LocalDate

// Calculations over a dataset. Nothing here is stored: every figure is worked
// out from snapshots and rates when asked for, using one rule throughout:
// the value and the rate on a date are the latest ones on or before it.
//
// All of these need the base currency, so they are for use after setup.

/** Net worth on [date] in the base currency. A liability counts against it. */
data class NetWorth(
    val date: LocalDate,
    /** The sum of every asset's value. An overdrawn account counts as a negative asset. */
    val assets: Money,
    /** The sum of every liability's value. A credit card in credit counts as a negative liability. */
    val liabilities: Money,
) {
    val total: Money get() = assets - liabilities
}

/** One row of the dashboard's source list. */
data class SourceSummary(
    val source: Source,
    val kind: CategoryKind,
    /** The latest value, in the source's own currency, as its statement shows. */
    val value: Money,
    /** The same value in the base currency, for a foreign source only. */
    val valueInBase: Money?,
    /** The date of the latest snapshot. */
    val lastUpdated: LocalDate,
)

/** A source's snapshots with what changed between each, in its own currency. */
data class SourceHistory(
    val source: Source,
    val entries: List<HistoryEntry>,
    /** Everything added since the opening balance. */
    val totalAdded: Money,
    /**
     * Everything the source earned (or for a liability, the interest and
     * charges), including [openingGain], what it had already made before it
     * was added.
     */
    val totalGrowth: Money,
    /** Of the opening value, what had been gained before the source was added: zero unless a principal was given. */
    val openingGain: Money = Money(0, totalGrowth.currency),
)

/**
 * One snapshot in a [SourceHistory]. For the opening balance, which counts as
 * neither added nor growth, [change], [amountAdded] and [growth] are null.
 */
data class HistoryEntry(
    val date: LocalDate,
    val value: Money,
    val note: String?,
    /** The value minus the previous snapshot's value. */
    val change: Money?,
    val amountAdded: Money?,
    /** The change not explained by the amount added. */
    val growth: Money?,
    val tags: List<String> = emptyList(),
)

/**
 * A change in one source between two of its snapshots, in the base currency,
 * split into its parts. For a liability, positive figures mean the debt grew.
 * The parts always add up to [total]: the currency effect is the remainder.
 */
data class ChangeSplit(
    val total: Money,
    val added: Money,
    val growth: Money,
    val currencyEffect: Money,
)

/** Thrown when a foreign amount has no rate on or before its date, which the recording rules prevent. */
class MissingRateException(val currency: Currency, val date: LocalDate) :
    IllegalStateException("No rate for $currency on or before $date")

// ---- Net worth ----

/**
 * Net worth on [date]: each source's latest snapshot on or before [date], at
 * the latest rate on or before [date]. A source counts from its opening date
 * and not before. Archived sources still count, at their last value.
 */
fun Dataset.netWorthOn(date: LocalDate): NetWorth {
    val base = requireBase()
    var assets = Money(0, base)
    var liabilities = Money(0, base)
    for (source in sources) {
        val value = source.snapshots.latestOnOrBefore(date)?.value?.value ?: continue
        val inBase = toBase(value, date)
        when (kindOf(source)) {
            CategoryKind.ASSET -> assets += inBase
            CategoryKind.LIABILITY -> liabilities += inBase
        }
    }
    return NetWorth(date, assets, liabilities)
}

/**
 * Net worth over the period from [from] to [to], both included: on [from],
 * on every date in between on which a snapshot or a rate was recorded, and on [to].
 * Between those dates nothing changes, so these points draw the whole line.
 */
fun Dataset.timeline(from: LocalDate, to: LocalDate): List<NetWorth> {
    require(from <= to) { "The period starts on $from, after it ends on $to" }
    val changes = sources.flatMap { source -> source.snapshots.map { it.date } } +
        rates.values.flatMap { history -> history.map { it.date } }
    val dates = (changes.filter { it > from && it < to } + from + to).distinct().sorted()
    return dates.map { netWorthOn(it) }
}

// ---- Sources ----

/**
 * The dashboard's list of active sources, in the order they were added, each
 * with its latest value and, for a foreign source, that value in the base
 * currency at the latest rate on or before [today].
 */
fun Dataset.sourceList(today: LocalDate): List<SourceSummary> {
    val base = requireBase()
    return sources.filter { it.status == Status.ACTIVE }.map { source ->
        val latest = source.snapshots.latest()!!
        val value = latest.value.value
        SourceSummary(
            source = source,
            kind = kindOf(source),
            value = value,
            valueInBase = if (source.currency == base) null else toBase(value, today),
            lastUpdated = latest.date,
        )
    }
}

/** A source's history in its own currency, from the opening balance to the latest snapshot. */
fun Dataset.history(id: SourceId): SourceHistory {
    val source = requireNotNull(source(id)) { "No source ${id.value}" }
    val zero = Money(0, source.currency)
    var previous: Money? = null
    var totalAdded = zero
    var totalGrowth = zero
    val entries = source.snapshots.map { (date, snapshot) ->
        val before = previous
        previous = snapshot.value
        if (before == null) {
            HistoryEntry(date, snapshot.value, snapshot.note, change = null, amountAdded = null, growth = null, tags = snapshot.tags)
        } else {
            val change = snapshot.value - before
            val growth = change - snapshot.amountAdded
            totalAdded += snapshot.amountAdded
            totalGrowth += growth
            HistoryEntry(date, snapshot.value, snapshot.note, change, snapshot.amountAdded, growth, tags = snapshot.tags)
        }
    }
    val openingGain = source.snapshots.earliest()?.let { it.value.value - source.openingPutIn!! } ?: zero
    return SourceHistory(source, entries, totalAdded, totalGrowth + openingGain, openingGain)
}

/**
 * The change in a source from its snapshot on [from] to its snapshot on [to],
 * in the base currency, split into added, growth and currency effect:
 *
 * - added: the amounts added of the snapshots after [from] up to [to], at the closing rate
 * - growth: closing value minus opening value minus added, at the closing rate
 * - currency effect: the remainder, so the parts add up to the total after rounding
 *
 * For a source in the base currency the currency effect is zero.
 */
fun Dataset.splitChange(id: SourceId, from: LocalDate, to: LocalDate): ChangeSplit {
    val source = requireNotNull(source(id)) { "No source ${id.value}" }
    require(from < to) { "The split runs from an earlier snapshot to a later one, not $from to $to" }
    val opening = requireNotNull(source.snapshots.on(from)) { "Source ${id.value} has no snapshot on $from" }.value
    val closing = requireNotNull(source.snapshots.on(to)) { "Source ${id.value} has no snapshot on $to" }.value
    val added = source.snapshots
        .filter { it.date > from && it.date <= to }
        .fold(Money(0, source.currency)) { sum, dated -> sum + dated.value.amountAdded }

    val total = toBase(closing, to) - toBase(opening, from)
    val addedInBase = toBase(added, to)
    val growthInBase = toBase(closing - opening - added, to)
    return ChangeSplit(total, addedInBase, growthInBase, total - addedInBase - growthInBase)
}

/**
 * The change in a source from [from] to [to], any two dates from its opening
 * date on, in the base currency, split as [splitChange] splits it. The period
 * is taken in steps, at every date on which the source's value or its
 * currency's rate changed, so a rate that moved between two values counts in
 * the currency effect when it moved. Between two of the source's own values
 * with no rate in between, the result equals [splitChange]'s.
 */
fun Dataset.changeOver(id: SourceId, from: LocalDate, to: LocalDate): ChangeSplit {
    val source = requireNotNull(source(id)) { "No source ${id.value}" }
    require(from <= to) { "The period starts on $from, after it ends on $to" }
    val opening = requireNotNull(source.snapshots.earliest()) { "Source ${id.value} has no values" }.date
    require(from >= opening) { "Source ${id.value} opens on $opening, after $from" }
    val base = requireBase()
    var total = Money(0, base)
    var added = Money(0, base)
    var growth = Money(0, base)
    var start = from
    for (end in changeDates(source).filter { it > from && it < to } + to) {
        if (end == start) continue
        val before = source.snapshots.latestOnOrBefore(start)!!.value.value
        val after = source.snapshots.latestOnOrBefore(end)!!.value.value
        val put = source.snapshots
            .filter { it.date > start && it.date <= end }
            .fold(Money(0, source.currency)) { sum, dated -> sum + dated.value.amountAdded }
        total += toBase(after, end) - toBase(before, start)
        added += toBase(put, end)
        growth += toBase(after - before - put, end)
        start = end
    }
    return ChangeSplit(total, added, growth, total - added - growth)
}

/**
 * The change in net worth over a period, split into its parts. The parts
 * always add up to [total].
 */
data class NetWorthChange(
    val total: Money,
    /** Money paid in, less money borrowed, after each account opened. */
    val added: Money,
    /** What money earned, less the interest on debts. */
    val growth: Money,
    /** What the exchange rates moving did to foreign accounts. */
    val currencyEffect: Money,
    /** The opening values of accounts added during the period. */
    val newlyTracked: Money,
)

/**
 * How net worth changed from [from] to [to], split into net deposits,
 * growth, currency effect and accounts newly tracked. Each account counts
 * from [from], or from its opening date if it opened later, when its opening
 * value counts as newly tracked. A null [from] takes everything since the
 * first value, so every account is newly tracked. A debt counts against net
 * worth: borrowing and interest lower it.
 */
fun Dataset.netWorthChange(from: LocalDate?, to: LocalDate): NetWorthChange {
    val base = requireBase()
    var added = Money(0, base)
    var growth = Money(0, base)
    var currency = Money(0, base)
    var newlyTracked = Money(0, base)
    for (source in sources) {
        val opening = source.snapshots.earliest() ?: continue
        if (opening.date > to) continue
        val sign = if (kindOf(source) == CategoryKind.LIABILITY) -1 else 1
        fun Money.counted() = if (sign < 0) -this else this
        val start = if (from == null || opening.date > from) {
            newlyTracked += toBase(opening.value.value, opening.date).counted()
            opening.date
        } else {
            from
        }
        val split = changeOver(source.id, start, to)
        added += split.added.counted()
        growth += split.growth.counted()
        currency += split.currencyEffect.counted()
    }
    return NetWorthChange(added + growth + currency + newlyTracked, added, growth, currency, newlyTracked)
}

/** One point of a source's value in the base currency, with what had been put in by then. */
data class BasePoint(val date: LocalDate, val value: Money, val invested: Money)

/**
 * A source's value in the base currency from its opening date to [to]: on
 * its opening date, on every later date its value or its currency's rate
 * changed, and on [to]. [BasePoint.invested] is what was put in (for a debt,
 * borrowed), each amount at the rate on its own date, as [investedOn] counts
 * it. Empty if the source opens after [to].
 */
fun Dataset.sourceInBase(id: SourceId, to: LocalDate): List<BasePoint> {
    val source = requireNotNull(source(id)) { "No source ${id.value}" }
    val opening = source.snapshots.earliest()?.date ?: return emptyList()
    if (opening > to) return emptyList()
    val dates = (changeDates(source).filter { it > opening && it < to } + opening + to).distinct().sorted()
    return dates.map { date ->
        val value = source.snapshots.latestOnOrBefore(date)!!.value.value
        var invested = Money(0, requireBase())
        source.snapshots.filter { it.date <= date }.forEachIndexed { index, dated ->
            val put = if (index == 0) source.openingPutIn!! else dated.value.amountAdded
            invested += toBase(put, dated.date)
        }
        BasePoint(date, toBase(value, date), invested)
    }
}

/** Every date on which [source]'s value, or the rate of its currency, changed, in order. */
private fun Dataset.changeDates(source: Source): List<LocalDate> {
    val rateDates = if (source.currency == requireBase()) emptyList() else rates[source.currency]?.map { it.date }.orEmpty()
    return (source.snapshots.map { it.date } + rateDates).distinct().sorted()
}

// ---- Gains and losses ----
//
// Decided: a gain is what money earned, not money put in. Paying £1,000 into
// savings is not a gain; interest, market moves and, for a foreign source,
// the currency effect are. Borrowing more on a debt is not a loss; its
// interest is. Each percentage is the gain against what was there at the
// start plus what was added since.

/**
 * A gain (or, negative, a loss) and the [base] it is measured against: what
 * was there at the start plus what was added since. The base is null where it
 * is not positive, so no percentage would make sense. The core keeps both
 * exact; the screens work out the percentage.
 */
data class Gain(val amount: Money, val base: Money?)

/**
 * What has been put in, as at [date], in the base currency: every asset's
 * opening value and amounts added, less every debt's opening balance and
 * amounts borrowed, each at the rate on its own date. Net worth less this is
 * everything gained since the start.
 */
fun Dataset.investedOn(date: LocalDate): Money {
    var invested = Money(0, requireBase())
    for (source in sources) {
        val sign = if (kindOf(source) == CategoryKind.LIABILITY) -1 else 1
        source.snapshots.filter { it.date <= date }.forEachIndexed { index, dated ->
            // The opening value counts as put in, except any gain it had already made.
            val put = if (index == 0) source.openingPutIn!! else dated.value.amountAdded
            val inBase = toBase(put, dated.date)
            invested += if (sign < 0) -inBase else inBase
        }
    }
    return invested
}

/** Everything gained since the first value was recorded, to [today]: net worth less what was put in. */
fun Dataset.gainSinceStart(today: LocalDate): Gain {
    val invested = investedOn(today)
    val gain = netWorthOn(today).total - invested
    return Gain(gain, positive(invested))
}

/**
 * The gain across every source's latest change: from each one's previous
 * value to its latest, in the base currency, growth and currency effect
 * together. Sources with only an opening value have no change yet.
 */
fun Dataset.latestGain(): Gain {
    var gain = Money(0, requireBase())
    var base = Money(0, requireBase())
    for (source in sources) {
        val latest = source.snapshots.latest() ?: continue
        val previous = source.snapshots.filter { it.date < latest.date }.lastOrNull() ?: continue
        val split = splitChange(source.id, previous.date, latest.date)
        val liability = kindOf(source) == CategoryKind.LIABILITY
        // For a debt, growth is interest: a loss.
        val earned = split.growth + split.currencyEffect
        gain += if (liability) -earned else earned
        val start = toBase(previous.value.value, previous.date) + split.added
        base += if (liability) -start else start
    }
    return Gain(gain, positive(base))
}

/**
 * A source's latest change, in its own currency: what it earned (or for a
 * debt, the interest, as a loss) since its previous value. Null with only an
 * opening value.
 */
fun Dataset.sourceLatestGain(id: SourceId): Gain? {
    val source = requireNotNull(source(id)) { "No source ${id.value}" }
    val entry = history(id).entries.lastOrNull()?.takeIf { it.growth != null } ?: return null
    val growth = entry.growth!!
    val start = entry.value - entry.change!! + entry.amountAdded!!
    val earned = if (kindOf(source) == CategoryKind.LIABILITY) -growth else growth
    return Gain(earned, positive(start))
}

/** [base], or null when it is not positive and a percentage of it would mislead. */
private fun positive(base: Money): Money? = base.takeIf { it.minorUnits > 0 }

// ---- Helpers ----

private fun Dataset.requireBase(): Currency =
    checkNotNull(baseCurrency) { "Insights need the base currency, which setup chooses" }

private fun Dataset.kindOf(source: Source): CategoryKind = category(source.categoryId)!!.kind

/**
 * [amount], in the base currency, shown in [currency] instead: at that
 * currency's latest rate on or before [date], or before its first rate, at
 * its first. For a total already in the base currency, this rounds once more,
 * at the end. Null when [currency] has no rate at all.
 */
fun Dataset.fromBase(amount: Money, currency: Currency, date: LocalDate): Money? {
    require(amount.currency == requireBase()) { "${amount.currency} is not the base currency" }
    if (currency == amount.currency) return amount
    val history = rates[currency] ?: return null
    val rate = (history.latestOnOrBefore(date) ?: history.earliest())?.value ?: return null
    return convert(amount, rate)
}

/** [amount] in the base currency at the latest rate on or before [date]. */
private fun Dataset.toBase(amount: Money, date: LocalDate): Money {
    if (amount.currency == requireBase()) return amount
    val rate = rates[amount.currency]?.latestOnOrBefore(date)?.value ?: throw MissingRateException(amount.currency, date)
    return convert(amount, rate)
}
