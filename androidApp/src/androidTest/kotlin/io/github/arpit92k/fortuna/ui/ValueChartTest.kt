package io.github.arpit92k.fortuna.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.arpit92k.fortuna.chart.ChartScreen
import io.github.arpit92k.fortuna.core.money.Currency
import io.github.arpit92k.fortuna.core.money.Money
import kotlinx.datetime.LocalDate
import kotlinx.datetime.plus
import kotlinx.datetime.DatePeriod
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.test.assertTrue

/** The chart on a device, with one value, two, and several years of them. */
@RunWith(AndroidJUnit4::class)
class ValueChartTest {
    @get:Rule
    val compose = createComposeRule()

    private val pounds = Currency.forCode("GBP")!!
    private val start = LocalDate(2022, 1, 31)

    private fun point(months: Int, pounds: Long) = ChartPoint(start.plus(DatePeriod(months = months)), Money(pounds * 100, this.pounds))

    private fun show(points: List<ChartPoint>) {
        compose.setContent { FortunaTheme { ValueChart(points) } }
    }

    @Test
    fun oneValueSaysTheChartFillsIn() {
        show(listOf(point(0, 1_000)))
        compose.onNodeWithTag(CHART_EMPTY).assertExists()
        compose.onNodeWithTag(CHART).assertDoesNotExist()
    }

    @Test
    fun twoValuesDrawALine() {
        show(listOf(point(0, 1_000), point(1, 1_200)))
        compose.onNodeWithTag(CHART).assertExists().assertHeightIsAtLeast(150.dp)
    }

    @Test
    fun yearsOfValuesDrawAndAreSummarisedForScreenReaders() {
        show((0 until 60).map { point(it, 10_000L + it * 250L - (it % 7) * 400L) })
        val node = compose.onNodeWithTag(CHART).assertExists().fetchSemanticsNode()
        val description = node.config[SemanticsProperties.ContentDescription].single()
        assertTrue(description.contains("£10,000.00"), "the summary starts from the first value: $description")
    }

    @Test
    fun chartScreenStaysVisibleWithManyMarkedNotes() {
        val points = (0 until 10).map { month ->
            val annotations = (1..5).map { idx ->
                ChartAnnotation(
                    source = "Account $idx",
                    tags = listOf("Update"),
                    note = "Monthly review note #$idx for month $month with extra detail that wraps cleanly",
                )
            }
            ChartPoint(
                date = start.plus(DatePeriod(months = month)),
                value = Money((10_000L + month * 1_500L) * 100, pounds),
                invested = Money((10_000L + month * 1_000L) * 100, pounds),
                annotations = annotations,
            )
        }
        compose.setContent {
            FortunaTheme {
                Box(Modifier.wrapContentSize(Alignment.TopStart, unbounded = true).requiredSize(411.dp, 800.dp)) {
                    ChartScreen(title = "Net worth over time", points = points, onBack = {})
                }
            }
        }
        compose.onNodeWithTag(CHART).assertExists().assertHeightIsAtLeast(250.dp)
        compose.onNodeWithTag("chart-markers-toggle").performScrollTo().performClick()
        compose.onNodeWithTag(CHART).assertExists().assertHeightIsAtLeast(250.dp)
    }
}
