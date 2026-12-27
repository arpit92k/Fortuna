package io.github.arpit92k.fortuna.source

import io.github.arpit92k.fortuna.Core
import io.github.arpit92k.fortuna.TestPhone
import io.github.arpit92k.fortuna.core.domain.CategoryId
import io.github.arpit92k.fortuna.core.domain.SourceId
import io.github.arpit92k.fortuna.core.money.Currency
import io.github.arpit92k.fortuna.core.money.Money
import io.github.arpit92k.fortuna.core.rates.Rate
import io.github.arpit92k.fortuna.core.rates.RateParseResult
import io.github.arpit92k.fortuna.core.recording.RecordingResult
import io.github.arpit92k.fortuna.core.recording.addSource
import io.github.arpit92k.fortuna.dashboard.DashboardViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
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
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Step 17: the source page and value entry, through the real core. */
@OptIn(ExperimentalCoroutinesApi::class)
class SourceFlowTest {
    private val dispatcher = StandardTestDispatcher()
    private val phone = TestPhone()
    private val pounds = Currency.forCode("GBP")!!
    private val january = LocalDate(2026, 1, 31)
    private val april = LocalDate(2026, 4, 30)
    private lateinit var core: Core
    private lateinit var page: SourcePageViewModel
    private lateinit var entry: ValueEntryViewModel
    private lateinit var dashboard: DashboardViewModel
    // A new dataset's first sources get these ids; setUp checks it.
    private val savings = SourceId(6)
    private val mortgage = SourceId(7)

    private fun gbp(pence: Long) = Money(pence, pounds)

    @Before
    fun start() {
        Dispatchers.setMain(dispatcher)
        core = phone.unlocked(dispatcher)
        page = SourcePageViewModel(core)
        entry = ValueEntryViewModel(core, locale = { Locale.UK })
        dashboard = DashboardViewModel(core)
    }

    @After
    fun stop() = Dispatchers.resetMain()

    private suspend fun add(name: String, category: Long, pence: Long, date: LocalDate): SourceId {
        val result = core.run { record { d, today -> d.addSource(name, CategoryId(category), date, gbp(pence), today) } }
        return assertIs<RecordingResult.Success>(result).dataset.sources.last().id
    }

    private suspend fun source(id: SourceId) =
        valueEntrySourceOf(core.run { read { d, _ -> d } }, id, phone.clock.date)!!

    /** Fills in S-12 and saves; returns whether it was saved. */
    private suspend fun TestScope.enter(
        id: SourceId,
        value: String,
        added: String = "",
        date: LocalDate? = null,
        editing: LocalDate? = null,
    ): Boolean {
        val src = source(id)
        entry.open(src, editing, null, null)
        entry.value(value)
        entry.added(added)
        if (editing == null) entry.date(date)
        var saved = false
        entry.save(src, editing) { saved = true }
        advanceUntilIdle()
        return saved
    }

    private suspend fun TestScope.setUp() {
        assertEquals(savings, add("Savings", 1, 300_000, january))
        assertEquals(mortgage, add("Mortgage", 5, 18_000_000, january))
        advanceUntilIdle()
    }

    private fun TestScope.show(id: SourceId): SourcePageUi {
        page.show(id)
        advanceUntilIdle()
        return assertNotNull(page.ui.value)
    }

    // From the plan: record a new value, and the dashboard totals follow.
    @Test
    fun aNewValueSplitsIntoAddedAndGrowth() = runTest(dispatcher) {
        setUp()
        assertTrue(enter(savings, "3,600", added = "500", date = april))

        val ui = show(savings)
        assertEquals(gbp(360_000), ui.value)
        val latest = ui.entries.first()
        assertEquals(april, latest.date)
        assertEquals(gbp(60_000), latest.change)
        assertEquals(gbp(50_000), latest.added)
        assertEquals(gbp(10_000), latest.growth, "£100 of growth")
        assertEquals(gbp(50_000), ui.totalAdded)
        assertEquals(gbp(10_000), ui.totalGrowth)
        assertTrue(ui.entries.last().opening)
        assertEquals(gbp(360_000 - 18_000_000), dashboard.ui.value!!.netWorth)
    }

    // Decided: blank counts as nothing added.
    @Test
    fun aBlankAmountAddedCountsAsNothingAdded() = runTest(dispatcher) {
        setUp()
        assertTrue(enter(savings, "3,100", date = april))
        val latest = show(savings).entries.first()
        assertEquals(gbp(0), latest.added)
        assertEquals(gbp(10_000), latest.growth)
    }

    @Test
    fun aRepaymentLowersADebt() = runTest(dispatcher) {
        setUp()
        assertTrue(enter(mortgage, "178,950.25", added = "-1,500", date = april))
        val latest = show(mortgage).entries.first()
        assertEquals(gbp(-150_000), latest.added)
        assertEquals(gbp(45_025), latest.growth, "£450.25 of interest")
    }

    // From the plan: correct a value.
    @Test
    fun aValueCanBeCorrected() = runTest(dispatcher) {
        setUp()
        enter(savings, "3,600", added = "500", date = april)
        val src = source(savings)
        entry.open(src, april, gbp(360_000) to gbp(50_000), null)
        assertEquals("3600.00", entry.form.value.value, "the form opens with the figures recorded")
        assertEquals("500.00", entry.form.value.added)
        entry.value("3,650")
        var saved = false
        entry.save(src, april) { saved = true }
        advanceUntilIdle()
        assertTrue(saved, "an edit needs no confirmation")
        assertEquals(gbp(15_000), show(savings).entries.first().growth)
    }

    // From the plan: replace a value by entering the same date again, after confirming.
    @Test
    fun theSameDateAgainAsksBeforeReplacing() = runTest(dispatcher) {
        setUp()
        enter(savings, "3,600", date = april)
        val saved = enter(savings, "3,700", date = april)
        assertFalse(saved)
        assertTrue(entry.form.value.confirmReplace, "asks first")
        assertEquals(gbp(360_000), show(savings).value, "nothing replaced yet")

        entry.keepExisting()
        assertFalse(entry.form.value.confirmReplace)

        var replaced = false
        entry.save(source(savings), null, replace = true) { replaced = true }
        advanceUntilIdle()
        assertTrue(replaced)
        assertEquals(gbp(370_000), show(savings).value)
        assertEquals(2, show(savings).entries.size, "replaced, not added")
    }

    // Step 30 (UF-06): a value before the latest goes in the middle, after the user sees what the next one becomes.
    @Test
    fun aValueBeforeTheLatestGoesInTheMiddleAfterShowingTheNextOnesChange() = runTest(dispatcher) {
        setUp()
        enter(savings, "3,600", added = "500", date = april)
        val march = LocalDate(2026, 3, 1)
        // The first save shows the April value's amount added becoming £300, and saves nothing.
        assertFalse(enter(savings, "3,300", added = "200", date = march))
        val adjustment = assertNotNull(entry.form.value.adjustment)
        assertEquals(april, adjustment.date)
        assertEquals(gbp(30_000), adjustment.proposed)
        assertEquals("300.00", entry.form.value.nextAdded)
        // Saving again accepts it; the user could change it first.
        entry.nextAdded("250")
        var saved = false
        entry.save(source(savings), null) { saved = true }
        advanceUntilIdle()
        assertTrue(saved)
        val ui = show(savings)
        assertEquals(listOf(april, march, january), ui.entries.map { it.date })
        assertEquals(gbp(25_000), ui.entries.first().added)
        assertEquals(gbp(20_000), ui.entries[1].added)
    }

    @Test
    fun aDateWithAValueIsReplacedAfterAsking() = runTest(dispatcher) {
        setUp()
        enter(savings, "3,600", date = april)
        assertFalse(enter(savings, "3,100", date = january))
        assertTrue(entry.form.value.confirmReplace)
        var saved = false
        entry.save(source(savings), null, replace = true) { saved = true }
        advanceUntilIdle()
        assertTrue(saved)
        assertEquals(gbp(310_000), show(savings).entries.last().value)
    }

    @Test
    fun anyValueCanBeDeletedAndTheNextOneCoversItsTime() = runTest(dispatcher) {
        setUp()
        enter(savings, "3,300", added = "200", date = LocalDate(2026, 3, 1))
        enter(savings, "3,600", added = "300", date = april)
        val march = show(savings).entries[1]
        assertEquals(gbp(50_000), march.deleteNext?.proposed, "April gets March's £200 too")
        page.deleteValue(savings, march.date)
        advanceUntilIdle()
        val ui = show(savings)
        assertEquals(listOf(april, january), ui.entries.map { it.date })
        assertEquals(gbp(50_000), ui.entries.first().added)
    }

    // From the plan: delete a value; the totals follow.
    @Test
    fun theLatestValueCanBeDeleted() = runTest(dispatcher) {
        setUp()
        enter(savings, "3,600", date = april)
        assertTrue(show(savings).canDeleteLatest)
        page.deleteLatest(savings)
        advanceUntilIdle()
        val ui = show(savings)
        assertEquals(gbp(300_000), ui.value)
        assertFalse(ui.canDeleteLatest, "the opening value is the only one left")
        assertEquals(gbp(300_000 - 18_000_000), dashboard.ui.value!!.netWorth)
    }

    // From the plan: remove a source created by mistake.
    @Test
    fun aSourceWithOnlyItsOpeningValueCanBeDeleted() = runTest(dispatcher) {
        setUp()
        assertTrue(show(mortgage).canDeleteSource)
        var deleted = false
        page.deleteSource(mortgage) { deleted = true }
        advanceUntilIdle()
        assertTrue(deleted)
        assertNull(page.ui.value)
        assertEquals(listOf("Savings"), dashboard.ui.value!!.sources.map { it.name })
        assertEquals(gbp(300_000), dashboard.ui.value!!.netWorth)
    }

    @Test
    fun aSourceWithHistoryIsKept() = runTest(dispatcher) {
        setUp()
        enter(savings, "3,600", date = april)
        assertFalse(show(savings).canDeleteSource)
        var deleted = false
        page.deleteSource(savings) { deleted = true }
        advanceUntilIdle()
        assertFalse(deleted)
    }

    // The opening value has no amount added, whatever is typed.
    @Test
    fun correctingTheOpeningValueAddsNothing() = runTest(dispatcher) {
        setUp()
        assertTrue(enter(savings, "3,050", added = "999", editing = january))
        val opening = show(savings).entries.single()
        assertEquals(gbp(305_000), opening.value)
        assertTrue(opening.opening)
    }

    // What was typed stays across a lock, so nothing is lost.
    @Test
    fun theFormIsKeptAcrossALockAndReopening() = runTest(dispatcher) {
        setUp()
        val src = source(savings)
        entry.open(src, null, null, null)
        entry.value("3,999")
        core.run { lock() }
        core.run { unlock("246810") }
        entry.open(src, null, null, null)
        assertEquals("3,999", entry.form.value.value, "opening the same entry again keeps what was typed")
        entry.discard()
        assertEquals("", entry.form.value.value)
    }

    // Step 28 (UF-07): closing a source, and reopening it.
    @Test
    fun aClosedSourceLeavesTheDashboardAndKeepsItsHistory() = runTest(dispatcher) {
        setUp()
        show(savings)
        var closed = false
        page.close(savings, april, movedOut = "", locale = Locale.UK) { closed = true }
        advanceUntilIdle()
        assertTrue(closed)
        val ui = show(savings)
        assertEquals(april, ui.closedOn)
        assertEquals(gbp(0), ui.value)
        assertEquals(gbp(-300_000), ui.entries.first().added, "all of it moved out")
        assertFalse(ui.canDeleteLatest, "a closed source's values stay as they are")
        assertEquals(listOf("Mortgage"), dashboard.ui.value!!.sources.map { it.name })
        assertEquals(listOf("Savings"), closedSourcesOf(core.run { read { d, _ -> d } }).map { it.name })

        page.reopen(savings)
        advanceUntilIdle()
        assertNull(show(savings).closedOn)
        assertEquals(setOf("Savings", "Mortgage"), dashboard.ui.value!!.sources.map { it.name }.toSet())
    }

    @Test
    fun anAssetWrittenOffCountsAsALoss() = runTest(dispatcher) {
        setUp()
        show(savings)
        page.close(savings, april, movedOut = "0", locale = Locale.UK) {}
        advanceUntilIdle()
        val ui = show(savings)
        assertEquals(gbp(0), ui.entries.first().added)
        assertEquals(gbp(-300_000), ui.entries.first().growth)
    }

    @Test
    fun closingIsRefusedOnOrBeforeTheLatestValueAndForABadAmount() = runTest(dispatcher) {
        setUp()
        show(savings)
        var closed = false
        page.close(savings, january, movedOut = "", locale = Locale.UK) { closed = true }
        advanceUntilIdle()
        assertEquals(ValueEntryProblem.BEFORE_LATEST, page.closeProblem.value)
        page.close(savings, april, movedOut = "12.345", locale = Locale.UK) { closed = true }
        advanceUntilIdle()
        assertEquals(ValueEntryProblem.TOO_MANY_DECIMAL_PLACES, page.closeProblem.value)
        assertFalse(closed)
        assertNull(show(savings).closedOn)
    }

    @Test
    fun aSourceWhoseNameIsTakenAgainStaysClosed() = runTest(dispatcher) {
        setUp()
        show(savings)
        page.close(savings, april, movedOut = "", locale = Locale.UK) {}
        advanceUntilIdle()
        add("Savings", 1, 100, april)
        page.reopen(savings)
        advanceUntilIdle()
        assertEquals("Savings", page.reopenRefused.value)
        assertEquals(april, show(savings).closedOn)
    }

    @Test
    fun backdatingForeignAccountBeforeEarliestRatePromptsAndSavesInlineRateAtomically() = runTest(dispatcher) {
        val dollars = Currency.forCode("USD")!!
        val janRate = assertIs<RateParseResult.Success>(Rate.parse("0.79", dollars, pounds)).rate
        val decRate = assertIs<RateParseResult.Success>(Rate.parse("0.82", dollars, pounds)).rate
        val dec = LocalDate(2025, 12, 15)

        val usdId = core.run {
            record { data, today ->
                data.addSource("US ETF", CategoryId(2), january, Money(500_000, dollars), today, rate = janRate)
            }
        }.let { assertIs<RecordingResult.Success>(it).dataset.sources.last().id }
        advanceUntilIdle()

        val src = source(usdId)
        entry.open(src, null, null, null)
        entry.value("4000")
        entry.date(dec)
        // First save without an inline historical rate reports RATE_NEEDED immediately.
        var saved = false
        entry.save(src, null) { saved = true }
        advanceUntilIdle()
        assertFalse(saved)
        assertEquals(ValueEntryProblem.RATE_NEEDED, entry.form.value.problem)

        // Supply the historical rate inline: first save shows NextAdjustment, second saves both atomically.
        entry.rate(decRate)
        assertNull(entry.form.value.problem)
        assertTrue(entry.hasChanges)
        entry.save(src, null) { saved = true }
        advanceUntilIdle()
        assertFalse(saved)
        assertEquals(january, assertNotNull(entry.form.value.adjustment).date)

        entry.save(src, null) { saved = true }
        advanceUntilIdle()
        assertTrue(saved)
        assertEquals(decRate, core.dataset.value!!.rates[dollars]!!.on(dec))
        assertEquals(dec, core.dataset.value!!.source(usdId)!!.snapshots.earliest()!!.date)
        assertEquals(Money(400_000, dollars), core.dataset.value!!.source(usdId)!!.snapshots.on(dec)!!.value)
    }
}
