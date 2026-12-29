package io.github.arpit92k.fortuna.chart

import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.arpit92k.fortuna.R
import io.github.arpit92k.fortuna.ui.AmountText
import io.github.arpit92k.fortuna.ui.BackButton
import io.github.arpit92k.fortuna.ui.ChartPoint
import io.github.arpit92k.fortuna.ui.ChartRange
import io.github.arpit92k.fortuna.ui.GainText
import io.github.arpit92k.fortuna.ui.ValueChart
import io.github.arpit92k.fortuna.ui.breakdownStart
import io.github.arpit92k.fortuna.ui.formatDate
import io.github.arpit92k.fortuna.ui.pointsFrom
import io.github.arpit92k.fortuna.ui.rangeSummary
import io.github.arpit92k.fortuna.core.insights.NetWorthChange
import kotlinx.datetime.LocalDate
import kotlinx.datetime.toKotlinLocalDate

/**
 * A chart full screen: [points] over the chosen range, with the value at its
 * end, the change over it, and what was earned over it. Room to grow: more
 * detail about the chart belongs here rather than on the cards.
 *
 * [liability] turns the gain round, as interest on a debt is a loss.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChartScreen(
    title: String,
    points: List<ChartPoint>,
    onBack: () -> Unit,
    liability: Boolean = false,
    breakdown: ((LocalDate?) -> NetWorthChange?)? = null,
) {
    var range by rememberSaveable { mutableStateOf(ChartRange.ALL) }
    var showAllNotes by rememberSaveable { mutableStateOf(false) }
    val today = remember { java.time.LocalDate.now().toKotlinLocalDate() }
    val shown = remember(points, range) { pointsFrom(points, range.start(today)) }
    val summary = remember(shown, liability) { rangeSummary(shown, liability) }
    val split = remember(shown, breakdown) { if (shown.isEmpty()) null else breakdown?.invoke(breakdownStart(shown)) }
    val markedEntries = remember(shown) {
        shown.filter { it.marked }.reversed().flatMap { point -> point.annotations.map { point.date to it } }
    }

    Column(Modifier.fillMaxSize().safeDrawingPadding().testTag(CHART_SCREEN)) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 4.dp, top = 4.dp, end = 16.dp)) {
            BackButton(onBack)
            Text(title, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        BoxWithConstraints(Modifier.fillMaxWidth().weight(1f)) {
            // Tall enough with no notes below: the chart takes what the figures leave.
            // Too short (e.g. landscape) or with marked notes below: the page scrolls and
            // the chart keeps a guaranteed height so any number of notes never squeezes it away.
            val fillRemaining = maxHeight >= MinFillHeight && markedEntries.isEmpty()
            val scrollingHeight = (maxHeight - HeaderAllowance).coerceIn(ScrollingChartHeight, MaxScrollingChartHeight)
            Column(
                Modifier
                    .fillMaxSize()
                    .then(if (fillRemaining) Modifier else Modifier.verticalScroll(rememberScrollState()))
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                if (summary != null) {
                    Row(horizontalArrangement = Arrangement.spacedBy(24.dp), modifier = Modifier.padding(horizontal = 8.dp)) {
                        Figure(stringResource(R.string.chart_screen_value), Modifier.weight(1f)) {
                            AmountText(summary.value, style = MaterialTheme.typography.titleMedium, modifier = Modifier.testTag("range-value"))
                        }
                        Figure(stringResource(R.string.chart_screen_change), Modifier.weight(1f)) {
                            AmountText(summary.change, style = MaterialTheme.typography.titleMedium, signed = true, modifier = Modifier.testTag("range-change"))
                        }
                        summary.gain?.let { gain ->
                            Figure(stringResource(if (liability) R.string.chart_screen_interest else R.string.chart_screen_gain), Modifier.weight(1f)) {
                                GainText(gain, style = MaterialTheme.typography.titleMedium, modifier = Modifier.testTag("range-gain"))
                            }
                        }
                    }
                }
                if (split != null) Breakdown(split)
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().testTag("chart-ranges")) {
                    ChartRange.entries.forEachIndexed { index, choice ->
                        SegmentedButton(
                            selected = range == choice,
                            onClick = {
                                range = choice
                                showAllNotes = false
                            },
                            shape = SegmentedButtonDefaults.itemShape(index, ChartRange.entries.size),
                            modifier = Modifier.testTag("range-${choice.name}"),
                        ) { Text(stringResource(choice.label())) }
                    }
                }
                if (fillRemaining) {
                    ValueChart(shown, Modifier.fillMaxWidth().weight(1f), fill = true)
                } else {
                    ValueChart(shown, Modifier.fillMaxWidth().height(scrollingHeight), fill = true)
                }
                if (markedEntries.isNotEmpty()) {
                    val visibleEntries = if (showAllNotes) markedEntries else markedEntries.take(InitialVisibleNotes)
                    Column(
                        Modifier.fillMaxWidth().padding(horizontal = 8.dp).testTag("chart-markers-list"),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            stringResource(R.string.chart_marked_title),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        visibleEntries.forEach { (date, annotation) ->
                            Text(
                                "${formatDate(date)} · ${annotation.summary()}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                        if (markedEntries.size > InitialVisibleNotes) {
                            TextButton(
                                onClick = { showAllNotes = !showAllNotes },
                                modifier = Modifier.testTag("chart-markers-toggle"),
                            ) {
                                Text(
                                    if (showAllNotes) {
                                        stringResource(R.string.chart_marked_show_fewer)
                                    } else {
                                        stringResource(R.string.chart_marked_show_all, markedEntries.size)
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Where the change in net worth over the range came from. Accounts added only when there were some. */
@Composable
private fun Breakdown(split: NetWorthChange) {
    Row(horizontalArrangement = Arrangement.spacedBy(16.dp), modifier = Modifier.padding(horizontal = 8.dp).testTag("breakdown")) {
        Figure(stringResource(R.string.chart_screen_deposits), Modifier.weight(1f)) {
            AmountText(split.added, style = MaterialTheme.typography.bodyLarge, signed = true, modifier = Modifier.testTag("breakdown-deposits"))
        }
        Figure(stringResource(R.string.chart_screen_growth), Modifier.weight(1f)) {
            AmountText(split.growth, style = MaterialTheme.typography.bodyLarge, signed = true, modifier = Modifier.testTag("breakdown-growth"))
        }
        Figure(stringResource(R.string.chart_screen_currency), Modifier.weight(1f)) {
            AmountText(split.currencyEffect, style = MaterialTheme.typography.bodyLarge, signed = true, modifier = Modifier.testTag("breakdown-currency"))
        }
        if (split.newlyTracked.minorUnits != 0L) {
            Figure(stringResource(R.string.chart_screen_new_accounts), Modifier.weight(1f)) {
                AmountText(split.newlyTracked, style = MaterialTheme.typography.bodyLarge, signed = true, modifier = Modifier.testTag("breakdown-new"))
            }
        }
    }
}

@Composable
private fun Figure(label: String, modifier: Modifier, value: @Composable () -> Unit) {
    Column(modifier) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        value()
    }
}

private fun ChartRange.label(): Int = when (this) {
    ChartRange.THREE_MONTHS -> R.string.chart_range_3m
    ChartRange.SIX_MONTHS -> R.string.chart_range_6m
    ChartRange.YEAR_TO_DATE -> R.string.chart_range_ytd
    ChartRange.ONE_YEAR -> R.string.chart_range_1y
    ChartRange.ALL -> R.string.chart_range_all
}

/** Below this height the chart page scrolls, rather than squeezing the chart. */
private val MinFillHeight = 480.dp

/** Space reserved for the figures and range selector when sizing a scrolling chart. */
private val HeaderAllowance = 240.dp

/** Minimum and maximum heights of the chart when the page scrolls. */
private val ScrollingChartHeight = 280.dp
private val MaxScrollingChartHeight = 380.dp

/** How many marked notes are shown before the user expands the full list. */
private const val InitialVisibleNotes = 5

const val CHART_SCREEN = "chart-screen"
