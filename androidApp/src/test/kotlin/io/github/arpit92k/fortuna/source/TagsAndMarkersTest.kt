package io.github.arpit92k.fortuna.source

import io.github.arpit92k.fortuna.Core
import io.github.arpit92k.fortuna.TestPhone
import io.github.arpit92k.fortuna.core.domain.CategoryId
import io.github.arpit92k.fortuna.core.money.Currency
import io.github.arpit92k.fortuna.core.money.Money
import io.github.arpit92k.fortuna.core.recording.addSource
import io.github.arpit92k.fortuna.dashboard.DashboardViewModel
import io.github.arpit92k.fortuna.ui.ChartAnnotation
import io.github.arpit92k.fortuna.ui.ChartPoint
import io.github.arpit92k.fortuna.ui.formatChartMarker
import io.github.arpit92k.fortuna.ui.pointsFrom
import io.github.arpit92k.fortuna.update.UpdateViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.datetime.LocalDate
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.util.Locale
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Step 33: tags on values and markers on source and net worth charts. */
@OptIn(ExperimentalCoroutinesApi::class)
class TagsAndMarkersTest {
    private val dispatcher = StandardTestDispatcher()
    private val phone = TestPhone()
    private val pounds = Currency.forCode("GBP")!!
    private val jan = LocalDate(2026, 1, 15)
    private val apr = LocalDate(2026, 4, 15)
    private val may = LocalDate(2026, 5, 15)
    private val jun = LocalDate(2026, 6, 1)

    private lateinit var core: Core
    private lateinit var valueEntry: ValueEntryViewModel
    private lateinit var sourcePage: SourcePageViewModel
    private lateinit var dashboard: DashboardViewModel
    private lateinit var update: UpdateViewModel

    @Before
    fun start() {
        Dispatchers.setMain(dispatcher)
        core = phone.unlocked(dispatcher)
        valueEntry = ValueEntryViewModel(core, locale = { Locale.UK })
        sourcePage = SourcePageViewModel(core, today = { jun })
        dashboard = DashboardViewModel(core)
        update = UpdateViewModel(core, locale = { Locale.UK })
    }

    @After
    fun stop() = Dispatchers.resetMain()

    @Test
    fun taggedJumpShowsMarkerOnBothSourceAndNetWorthCharts() = runTest(dispatcher) {
        core.run {
            record { data, today -> data.addSource("Current Account", CategoryId(1), jan, Money(500_000, pounds), today) }
        }
        advanceUntilIdle()
        val data = core.dataset.value!!
        val id = data.sources.single().id
        val source = valueEntrySourceOf(data, id, jun)!!

        // Record a tagged jump on Apr 15 via S-12.
        var saved = false
        valueEntry.open(source, editing = null, existing = null, note = null)
        valueEntry.value("9100")
        valueEntry.added("3600")
        valueEntry.date(apr)
        valueEntry.note("Annual bonus")
        valueEntry.addTag("Bonus")
        valueEntry.save(source, editing = null) { saved = true }
        advanceUntilIdle()

        assertTrue(saved)
        // Tag is persisted in the user's own tag list for future entries.
        assertEquals(listOf("Bonus"), core.dataset.value!!.tags)

        // Source page shows the tag on the history row and marks Apr 15 (not carried-forward today).
        sourcePage.show(id)
        advanceUntilIdle()
        val page = sourcePage.ui.value!!
        assertEquals(listOf("Bonus"), page.entries.first { it.date == apr }.tags)
        val aprSourcePoint = page.chart.first { it.date == apr }
        assertTrue(aprSourcePoint.marked)
        assertEquals("Bonus — Annual bonus", aprSourcePoint.annotations.single().summary())
        assertFalse(page.chart.last().marked, "carried-forward today point must not duplicate the marker")

        // Dashboard net worth chart marks Apr 15 with the source name, tag and note.
        val timeline = dashboard.ui.value!!.timeline
        val aprNetWorthPoint = timeline.first { it.date == apr }
        assertTrue(aprNetWorthPoint.marked)
        assertEquals("Current Account: Bonus — Annual bonus", aprNetWorthPoint.annotations.single().summary())

        // Slicing the chart after Apr 15 does not carry Apr 15's marker onto the synthetic start date.
        val sliced = pointsFrom(page.chart, may)
        assertEquals(may, sliced.first().date)
        assertFalse(sliced.first().marked)
    }

    @Test
    fun periodicUpdateCanTagAValueFromTheUsersList() = runTest(dispatcher) {
        core.run {
            record { data, today -> data.addSource("Current Account", CategoryId(1), jan, Money(500_000, pounds), today) }
        }
        advanceUntilIdle()
        update.prepare()
        update.date(apr)
        advanceUntilIdle()
        update.start()
        update.value("5500")
        update.added("500")
        update.addTag("Tax refund")
        assertTrue(update.hasInput)
        update.save()
        advanceUntilIdle()

        assertEquals(listOf("Tax refund"), core.dataset.value!!.tags)
        assertEquals(listOf("Tax refund"), core.dataset.value!!.sources.single().snapshots.on(apr)!!.tags)
    }

    @Test
    fun chartMarkerFormatterIncludesTagsAndNotesShownAndHidden() {
        val point = ChartPoint(
            date = apr,
            value = Money(910_000, pounds),
            invested = Money(860_000, pounds),
            annotations = listOf(ChartAnnotation(source = "Current Account", tags = listOf("Bonus"), note = "Annual bonus")),
        )
        val shown = formatChartMarker(
            point = point,
            hidden = false,
            dateText = "Apr 15, 2026",
            valueText = "£9,100.00",
            gainLine = "gain +£500.00 (+5.8%)",
            percentText = "+5.8%",
        )
        assertEquals(
            "Apr 15, 2026  ·  £9,100.00\ngain +£500.00 (+5.8%)\nCurrent Account: Bonus — Annual bonus",
            shown,
        )

        val hidden = formatChartMarker(
            point = point,
            hidden = true,
            dateText = "Apr 15, 2026",
            valueText = "£9,100.00",
            gainLine = "gain +£500.00 (+5.8%)",
            percentText = "+5.8%",
        )
        assertEquals(
            "Apr 15, 2026  ·  +5.8%\nCurrent Account: Bonus — Annual bonus",
            hidden,
        )
    }
}
