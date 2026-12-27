package io.github.arpit92k.fortuna.update

import io.github.arpit92k.fortuna.Core
import io.github.arpit92k.fortuna.TestPhone
import io.github.arpit92k.fortuna.core.domain.CategoryId
import io.github.arpit92k.fortuna.core.domain.SourceId
import io.github.arpit92k.fortuna.core.money.Currency
import io.github.arpit92k.fortuna.core.money.Money
import io.github.arpit92k.fortuna.core.recording.RecordingResult
import io.github.arpit92k.fortuna.core.recording.addSnapshot
import io.github.arpit92k.fortuna.core.recording.addSource
import io.github.arpit92k.fortuna.navigation.Destination
import io.github.arpit92k.fortuna.navigation.entersValue
import io.github.arpit92k.fortuna.source.ValueEntryProblem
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

/** Step 18: the periodic update, through the real core. */
@OptIn(ExperimentalCoroutinesApi::class)
class UpdateViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    private val phone = TestPhone()
    private val pounds = Currency.forCode("GBP")!!
    private val january = LocalDate(2026, 1, 31)
    private val february = LocalDate(2026, 2, 28)
    private val march = LocalDate(2026, 3, 31)
    private val april = LocalDate(2026, 4, 30)

    // A new dataset's first sources get these ids; setUp checks it.
    private val account = SourceId(6)
    private val mortgage = SourceId(7)
    private val pension = SourceId(8)

    private lateinit var core: Core
    private lateinit var update: UpdateViewModel

    private fun gbp(pence: Long) = Money(pence, pounds)

    @Before
    fun start() {
        Dispatchers.setMain(dispatcher)
        core = phone.unlocked(dispatcher)
        update = UpdateViewModel(core, locale = { Locale.UK })
    }

    @After
    fun stop() = Dispatchers.resetMain()

    private suspend fun add(name: String, category: Long, pence: Long, date: LocalDate): SourceId {
        val result = core.run { record { d, today -> d.addSource(name, CategoryId(category), date, gbp(pence), today) } }
        return assertIs<RecordingResult.Success>(result).dataset.sources.last().id
    }

    /** The current account was last updated in February, the others in January. */
    private suspend fun TestScope.setUp() {
        assertEquals(account, add("Current account", 1, 250_000, january))
        assertEquals(mortgage, add("Mortgage", 5, 18_000_000, january))
        assertEquals(pension, add("Pension", 4, 4_000_000, january))
        core.run { record { d, today -> d.addSnapshot(account, february, gbp(260_000), gbp(0), today) } }
        advanceUntilIdle()
    }

    private fun TestScope.prepare(date: LocalDate?) {
        update.prepare()
        update.date(date)
        advanceUntilIdle()
    }

    private fun TestScope.enter(value: String, added: String = "") {
        update.value(value)
        update.added(added)
        update.save()
        advanceUntilIdle()
    }

    private fun currentName() = update.ui.value.current?.name

    private suspend fun valueOn(id: SourceId, date: LocalDate): Money? =
        core.run { read { d, _ -> d.source(id)!!.snapshots.on(date)?.value } }

    // From the plan: the whole update in one sitting, the one updated longest ago first.
    @Test
    fun everySourceIsUpdatedInOneSitting() = runTest(dispatcher) {
        setUp()
        prepare(april)
        val plan = assertNotNull(update.ui.value.plan)
        assertEquals(listOf("Mortgage", "Pension", "Current account"), plan.due.map { it.name }, "longest ago first")
        assertEquals(0, plan.leftOut)

        update.start()
        assertEquals(1, update.ui.value.position)
        assertEquals(3, update.ui.value.total)
        assertEquals(gbp(18_000_000), update.ui.value.current!!.lastValue)

        enter("178,950.25", added = "-1,500")
        assertEquals("Pension", currentName())
        assertEquals(2, update.ui.value.position)
        enter("41,000")
        enter("2,700", added = "100")
        assertNull(update.ui.value.current, "the sitting is over")

        assertEquals(gbp(17_895_025), valueOn(mortgage, april))
        assertEquals(gbp(4_100_000), valueOn(pension, april))
        assertEquals(gbp(270_000), valueOn(account, april))
    }

    // From the plan: leave half-way, then continue with the sources not yet updated.
    @Test
    fun startingAgainWithTheSameDateContinues() = runTest(dispatcher) {
        setUp()
        prepare(april)
        update.start()
        enter("178,950.25")
        update.stop()

        prepare(april)
        assertEquals(listOf("Pension", "Current account"), update.ui.value.plan!!.due.map { it.name })
        assertEquals(1, update.ui.value.plan!!.leftOut, "the mortgage is done for this date")
    }

    // A skipped source records nothing and is offered again next time.
    @Test
    fun aSkippedSourceIsOfferedAgain() = runTest(dispatcher) {
        setUp()
        prepare(april)
        update.start()
        update.skip()
        assertEquals("Pension", currentName())
        assertEquals(2, update.ui.value.position)
        assertNull(valueOn(mortgage, april))
        update.skip()
        update.skip()
        assertNull(update.ui.value.current)

        update.finish()
        prepare(april)
        assertEquals(3, update.ui.value.plan!!.due.size)
    }

    // From the plan: an update dated before a source's latest value leaves it out and says so.
    @Test
    fun anUpdateBeforeASourcesLatestValueLeavesItOut() = runTest(dispatcher) {
        setUp()
        prepare(march)
        assertEquals(listOf("Mortgage", "Pension", "Current account"), update.ui.value.plan!!.due.map { it.name })
        prepare(february)
        val plan = update.ui.value.plan!!
        assertEquals(listOf("Mortgage", "Pension"), plan.due.map { it.name })
        assertEquals(1, plan.leftOut, "the current account already has a February value")
    }

    @Test
    fun noDateMeansToday() = runTest(dispatcher) {
        setUp()
        prepare(null)
        assertEquals(phone.clock.date, update.ui.value.plan!!.date)
    }

    // Decided: blank counts as nothing added.
    @Test
    fun aBlankAmountAddedCountsAsNothingAdded() = runTest(dispatcher) {
        setUp()
        prepare(april)
        update.start()
        enter("180,000")
        val snapshot = core.run { read { d, _ -> d.source(mortgage)!!.snapshots.on(april)!! } }
        assertEquals(gbp(0), snapshot.amountAdded)
    }

    @Test
    fun aMissingValueIsReported() = runTest(dispatcher) {
        setUp()
        prepare(april)
        update.start()
        update.save()
        assertEquals(ValueEntryProblem.NO_VALUE, update.ui.value.form.problem)
        update.value("abc")
        update.save()
        assertEquals(ValueEntryProblem.NOT_AN_AMOUNT, update.ui.value.form.problem)
        assertEquals("Mortgage", currentName(), "still on the same source")
    }

    // What was typed stays while the app is locked, and the update carries on after unlocking.
    @Test
    fun theUpdateIsKeptAcrossALock() = runTest(dispatcher) {
        setUp()
        prepare(april)
        update.start()
        enter("178,950.25")
        update.value("41,000")
        core.run { lock() }
        advanceUntilIdle()
        core.run { unlock("246810") }
        advanceUntilIdle()
        assertEquals("Pension", currentName())
        assertEquals("41,000", update.ui.value.form.value)
        assertEquals(2, update.ui.value.position)
    }

    @Test
    fun theUpdateStepEarnsTheLongerGrace() {
        assertTrue(entersValue(Destination.UpdateStep))
        assertTrue(!entersValue(Destination.Update))
    }

    // Leaving with something typed and not saved asks first; once saved, nothing is lost.
    @Test
    fun typedButUnsavedInputIsNoticed() = runTest(dispatcher) {
        setUp()
        prepare(april)
        assertFalse(update.hasInput, "not started")
        update.start()
        assertFalse(update.hasInput, "nothing typed")
        update.note("  ")
        assertFalse(update.hasInput, "spaces are nothing")
        update.value("1,000")
        assertTrue(update.hasInput)
        update.save()
        advanceUntilIdle()
        assertFalse(update.hasInput, "saved")
    }

    @Test
    fun backdatedUpdateOptInBackfillsAccountsWithNewerValuesAndAdjustsNextDeposit() = runTest(dispatcher) {
        setUp()
        // Current account already has Jan (£2,500) and Feb (£2,600, added £0).
        // Add an April snapshot to Mortgage (£175k, added -£5k) and Pension (£42k, added £1k).
        core.run {
            record { d, today -> d.addSnapshot(mortgage, april, gbp(17_500_000), gbp(-500_000), today) }
            record { d, today -> d.addSnapshot(pension, april, gbp(4_200_000), gbp(100_000), today) }
        }
        advanceUntilIdle()

        val midFeb = LocalDate(2026, 2, 15)
        prepare(midFeb)
        // Without backfill mode, every account is left out because all have values after Feb 15.
        val beforeToggle = assertNotNull(update.ui.value.plan)
        assertEquals(0, beforeToggle.due.size)
        assertEquals(3, beforeToggle.backfillAvailable)

        // Opting in includes all 3 accounts for backfilling on Feb 15.
        update.includeBackfill(true)
        advanceUntilIdle()
        val plan = assertNotNull(update.ui.value.plan)
        assertEquals(3, plan.due.size)
        assertTrue(plan.due.all { it.isBackfill && !it.isOpeningBackfill })

        update.start()
        // Current account (latest Feb 28 comes first in oldest-latest order)
        assertEquals("Current account", currentName())
        assertEquals(january, update.ui.value.current!!.lastDate, "reference is the snapshot before Feb 15")
        enter("2,550", added = "40")

        // Mortgage: backfilling -£2,000 repayment on Feb 15 adjusts April's -£5,000 repayment to -£3,000.
        assertEquals("Mortgage", currentName())
        enter("178,000", added = "-2,000")

        // Skip Pension to test resuming cleanly.
        assertEquals("Pension", currentName())
        update.skip()
        assertNull(update.ui.value.current)

        assertEquals(gbp(255_000), valueOn(account, midFeb))
        assertEquals(gbp(17_800_000), valueOn(mortgage, midFeb))
        val mortgageApril = core.run { read { d, _ -> d.source(mortgage)!!.snapshots.on(april)!! } }
        assertEquals(gbp(-300_000), mortgageApril.amountAdded, "April repayment adjusted automatically")

        // Resuming on Feb 15 with backfill on offers only Pension.
        update.stop()
        prepare(midFeb)
        assertEquals(listOf("Pension"), update.ui.value.plan!!.due.map { it.name })
        assertEquals(2, update.ui.value.plan!!.leftOut)
    }

    @Test
    fun backdatedUpdateBeforeOpeningTreatsValueAsNewOpeningWithNothingAdded() = runTest(dispatcher) {
        setUp()
        val dec = LocalDate(2025, 12, 15)
        prepare(dec)
        update.includeBackfill(true)
        advanceUntilIdle()

        val plan = assertNotNull(update.ui.value.plan)
        assertTrue(plan.due.all { it.isBackfill && it.isOpeningBackfill && it.referenceIsNext })
        assertEquals(january, plan.due.first().lastDate, "shows next snapshot when before opening")

        update.start()
        enter("179,000", added = "999") // ignored because opening has nothing added
        val decSnap = core.run { read { d, _ -> d.source(mortgage)!!.snapshots.on(dec)!! } }
        assertEquals(gbp(17_900_000), decSnap.value)
        assertEquals(gbp(0), decSnap.amountAdded, "new opening snapshot always has zero added")
    }
}
