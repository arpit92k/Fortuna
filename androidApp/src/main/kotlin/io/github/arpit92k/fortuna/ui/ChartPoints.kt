package io.github.arpit92k.fortuna.ui

import io.github.arpit92k.fortuna.core.domain.Dataset
import io.github.arpit92k.fortuna.core.insights.Gain
import io.github.arpit92k.fortuna.core.insights.investedOn
import io.github.arpit92k.fortuna.core.insights.timeline
import io.github.arpit92k.fortuna.core.money.Money
import kotlinx.datetime.DatePeriod
import kotlinx.datetime.LocalDate
import kotlinx.datetime.minus
import kotlin.math.abs
import kotlin.math.pow

// The figures behind the charts, worked out from the core's insights. Kept
// apart from the drawing, so they can be checked without a screen.

/**
 * One tagged or noted value on a chart date, explaining a jump or event (step 33).
 * [source] is the account's name on the net worth chart, and null on a single
 * account's own chart.
 */
data class ChartAnnotation(
    val source: String? = null,
    val tags: List<String> = emptyList(),
    val note: String? = null,
) {
    /** Compact explanation shown when pressing a marked point on the chart. */
    fun summary(): String {
        val parts = buildList {
            if (tags.isNotEmpty()) add(tags.joinToString(", "))
            if (!note.isNullOrBlank()) add(note.trim())
        }.joinToString(" — ")
        return if (source != null) "$source: $parts" else parts
    }
}

/**
 * One point of a chart: a value on a date, what had been put in by then
 * (so the gap between the two lines is everything gained), and any tags or
 * notes recorded on that date.
 */
data class ChartPoint(
    val date: LocalDate,
    val value: Money,
    val invested: Money? = null,
    val annotations: List<ChartAnnotation> = emptyList(),
) {
    /** The value in whole units of its currency, as the chart draws it: 1234.56 for £1,234.56. */
    val amount: Double get() = value.wholeUnits()

    val investedAmount: Double? get() = invested?.wholeUnits()

    /** Gained by this point: the value less what was put in. */
    val gain: Money? get() = invested?.let { value - it }

    /** Whether this date carries a tag or note, and so gets a marker on the chart. */
    val marked: Boolean get() = annotations.isNotEmpty()
}

private fun Money.wholeUnits(): Double = minorUnits / 10.0.pow(currency.decimalPlaces)

/**
 * Net worth from the first value recorded up to [today]. The core gives a
 * point on every date a value or a rate was recorded, and on the two ends;
 * nothing changes between them, so these points draw the whole line.
 * Tagged values and values with a note become markers on their date.
 * Empty when nothing has been recorded.
 */
fun netWorthPoints(data: Dataset, today: LocalDate): List<ChartPoint> {
    val first = data.sources.flatMap { source -> source.snapshots.map { it.date } }.minOrNull() ?: return emptyList()
    if (first > today) return emptyList()
    val annotationsByDate = mutableMapOf<LocalDate, MutableList<ChartAnnotation>>()
    for (source in data.sources) {
        for ((date, snapshot) in source.snapshots) {
            if (snapshot.tags.isNotEmpty() || !snapshot.note.isNullOrBlank()) {
                annotationsByDate.getOrPut(date) { mutableListOf() } += ChartAnnotation(
                    source = source.name,
                    tags = snapshot.tags,
                    note = snapshot.note,
                )
            }
        }
    }
    return data.timeline(first, today).map {
        ChartPoint(it.date, it.total, data.investedOn(it.date), annotationsByDate[it.date].orEmpty())
    }
}

/**
 * A source's values, oldest first, carried on to [today]: the latest value
 * still holds until a newer one is recorded, as on the net worth chart.
 * The carried-forward point on [today] never duplicates an earlier marker.
 */
fun sourcePoints(values: List<ChartPoint>, today: LocalDate): List<ChartPoint> {
    val latest = values.lastOrNull() ?: return emptyList()
    return if (latest.date < today) values + latest.copy(date = today, annotations = emptyList()) else values
}

/**
 * The range the chart's vertical axis shows for [amounts]: the lowest to the
 * highest, with a margin so the line does not touch the edges. Where every
 * amount is on one side of zero, the margin stops at zero rather than
 * crossing it. A flat line gets a margin of a tenth of its value. A line
 * flat at zero, such as an account at zero throughout, sits at the bottom.
 */
fun chartRange(amounts: List<Double>): ClosedFloatingPointRange<Double> {
    require(amounts.isNotEmpty()) { "A chart needs at least one amount" }
    val low = amounts.min()
    val high = amounts.max()
    val margin = if (high > low) (high - low) * 0.15 else maxOf(abs(high) * 0.1, 1.0)
    val bottom = (low - margin).let { if (low >= 0 && it < 0) 0.0 else it }
    val top = (high + margin).let { if (high <= 0 && it > 0) 0.0 else it }
    // A line flat at zero would leave no height at all, which the chart cannot draw: show zero to one.
    return if (top > bottom) bottom..top else 0.0..1.0
}

/** How far back the full-screen chart looks. */
enum class ChartRange {
    THREE_MONTHS,
    SIX_MONTHS,

    /** Since the first of January. */
    YEAR_TO_DATE,
    ONE_YEAR,
    ALL,
    ;

    /** The first day shown on [today], or null for everything. */
    fun start(today: LocalDate): LocalDate? = when (this) {
        THREE_MONTHS -> today.minus(DatePeriod(months = 3))
        SIX_MONTHS -> today.minus(DatePeriod(months = 6))
        YEAR_TO_DATE -> LocalDate(today.year, 1, 1)
        ONE_YEAR -> today.minus(DatePeriod(years = 1))
        ALL -> null
    }
}

/**
 * [points] from [from] on. Values hold until the next is recorded, so the
 * value in force on [from] starts the line there. All of them when [from] is
 * null or before the first point.
 */
fun pointsFrom(points: List<ChartPoint>, from: LocalDate?): List<ChartPoint> {
    if (from == null || points.isEmpty() || points.first().date >= from) return points
    val inForce = points.last { it.date <= from }
    val start = if (inForce.date == from) inForce else inForce.copy(date = from, annotations = emptyList())
    return listOf(start) + points.filter { it.date > from }
}

/**
 * Formats the popup shown when pressing [point] on a chart, including any
 * tags or notes recorded on that date.
 */
fun formatChartMarker(
    point: ChartPoint,
    hidden: Boolean,
    dateText: String,
    valueText: String,
    gainLine: String?,
    percentText: String?,
): String {
    val lines = mutableListOf<String>()
    if (hidden) {
        lines += listOfNotNull(dateText, percentText).joinToString("  ·  ")
    } else {
        lines += "$dateText  ·  $valueText"
        if (gainLine != null) lines += gainLine
    }
    point.annotations.take(3).forEach { annotation ->
        val text = annotation.summary()
        if (text.isNotEmpty()) lines += text
    }
    return lines.joinToString("\n")
}

/**
 * Where the breakdown of the change over [shown] starts: the first point the
 * chart shows, so its parts add up to the change measured from that point.
 * A range that starts before the history starts at its first value, as the
 * chart does, rather than at nothing. [shown] must not be empty.
 */
fun breakdownStart(shown: List<ChartPoint>): LocalDate = shown.first().date

/** The figures above the full-screen chart, over the points it shows. */
data class RangeSummary(
    /** The value at the end. */
    val value: Money,
    /** From the first value to the last, including money put in or taken out. */
    val change: Money,
    /** What was earned over the range, or null where what was put in is not known. */
    val gain: Gain?,
)

/**
 * The value, change and gain over [points], oldest first. The gain leaves out
 * money put in or taken out, and is measured, as elsewhere, against the value
 * at the start plus what was added since. For a debt, the gain is turned
 * round: interest owed is a loss. Null with no points.
 */
fun rangeSummary(points: List<ChartPoint>, liability: Boolean = false): RangeSummary? {
    val first = points.firstOrNull() ?: return null
    val last = points.last()
    val gain = if (first.invested != null && last.invested != null) {
        val earned = (last.value - last.invested) - (first.value - first.invested)
        val base = first.value + (last.invested - first.invested)
        Gain(if (liability) -earned else earned, base.takeIf { it.minorUnits > 0 })
    } else {
        null
    }
    return RangeSummary(last.value, last.value - first.value, gain)
}
