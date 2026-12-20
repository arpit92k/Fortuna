package io.github.arpit92k.fortuna.settings

import io.github.arpit92k.fortuna.Core
import io.github.arpit92k.fortuna.TestPhone
import io.github.arpit92k.fortuna.core.domain.CategoryId
import io.github.arpit92k.fortuna.core.money.Currency
import io.github.arpit92k.fortuna.core.money.Money
import io.github.arpit92k.fortuna.core.rates.Rate
import io.github.arpit92k.fortuna.core.rates.RateParseResult
import io.github.arpit92k.fortuna.core.recording.addSource
import io.github.arpit92k.fortuna.core.recording.recordRate
import io.github.arpit92k.fortuna.dashboard.DashboardViewModel
import io.github.arpit92k.fortuna.source.SourcePageViewModel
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
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Step 32 (UF-09): changing the base currency from S-16 through the real core. */
@OptIn(ExperimentalCoroutinesApi::class)
class ChangeBaseCurrencyTest {
    private val dispatcher = StandardTestDispatcher()
    private val phone = TestPhone()
    private val pounds = Currency.forCode("GBP")!!
    private val dollars = Currency.forCode("USD")!!
    private val euros = Currency.forCode("EUR")!!
    private val rupees = Currency.forCode("INR")!!
    private val jan = LocalDate(2026, 1, 15)
    private val feb = LocalDate(2026, 2, 15)
    private val mar = LocalDate(2026, 3, 15)

    private lateinit var core: Core
    private lateinit var currencies: CurrenciesViewModel
    private lateinit var dashboard: DashboardViewModel
    private lateinit var sourcePage: SourcePageViewModel

    private fun rate(text: String, unit: Currency, quote: Currency) =
        assertIs<RateParseResult.Success>(Rate.parse(text, unit, quote)).rate

    @Before
    fun start() {
        Dispatchers.setMain(dispatcher)
        core = phone.unlocked(dispatcher)
        currencies = CurrenciesViewModel(core)
        dashboard = DashboardViewModel(core)
        sourcePage = SourcePageViewModel(core)
    }

    @After
    fun stop() = Dispatchers.resetMain()

    private suspend fun TestScope.seedThreeCurrencies() {
        core.run {
            record { data, today -> data.addSource("UK Cash", CategoryId(1), jan, Money(800_000, pounds), today) }
            record { data, today ->
                data.addSource("US ETF", CategoryId(2), feb, Money(1_000_000, dollars), today, rate = rate("0.80", dollars, pounds))
            }
            record { data, today ->
                data.addSource("EU Cash", CategoryId(1), mar, Money(400_000, euros), today, rate = rate("0.85", euros, pounds))
            }
        }
        advanceUntilIdle()
    }

    @Test
    fun changingBaseCurrencyUpdatesDashboardSourcePagesAndRoundTrips() = runTest(dispatcher) {
        seedThreeCurrencies()
        val originalNetWorth = dashboard.ui.value!!.netWorth
        val ukId = dashboard.ui.value!!.sources.first { it.name == "UK Cash" }.id
        val usId = dashboard.ui.value!!.sources.first { it.name == "US ETF" }.id

        // Even if the dashboard was viewing another currency, changing the base switches it to the new base.
        dashboard.showIn(euros)
        advanceUntilIdle()
        assertEquals(euros, dashboard.ui.value!!.shownIn)

        // Begin changing base currency to USD: GBP needs a rate on Jan 15 (before USD's Feb 15 rate).
        currencies.beginBaseChange(dollars)
        advanceUntilIdle()
        val changing = assertNotNull(currencies.ui.value!!.changingBase)
        assertEquals(mapOf(pounds to jan), changing.plan.ratesNeeded)
        assertFalse(changing.ready)

        // Enter the missing GBP rate on Jan 15 and confirm.
        currencies.baseChangeRate(pounds, rate("1.25", pounds, dollars))
        advanceUntilIdle()
        assertTrue(currencies.ui.value!!.changingBase!!.ready)

        currencies.confirmBaseChange()
        advanceUntilIdle()
        assertNull(currencies.ui.value!!.changingBase)
        assertEquals(dollars, currencies.ui.value!!.base)
        assertEquals(listOf(euros, pounds), currencies.ui.value!!.currencies.map { it.currency })

        // Dashboard and charts now show USD.
        val dashUsd = dashboard.ui.value!!
        assertEquals(dollars, dashUsd.shownIn)
        assertEquals(dollars, dashUsd.netWorth.currency)
        assertTrue(dashUsd.timeline.all { it.value.currency == dollars })

        // UK Cash is now foreign (has inBase in USD); US ETF is now in base (no inBase toggle).
        sourcePage.show(ukId)
        advanceUntilIdle()
        assertEquals(dollars, assertNotNull(sourcePage.ui.value!!.inBase).value.currency)

        sourcePage.show(usId)
        advanceUntilIdle()
        assertNull(sourcePage.ui.value!!.inBase)

        // Changing back to GBP needs no missing rates and gives the exact figures as before.
        currencies.beginBaseChange(pounds)
        advanceUntilIdle()
        assertTrue(currencies.ui.value!!.changingBase!!.plan.ratesNeeded.isEmpty())
        assertTrue(currencies.ui.value!!.changingBase!!.ready)

        currencies.confirmBaseChange()
        advanceUntilIdle()
        assertEquals(pounds, currencies.ui.value!!.base)
        assertEquals(originalNetWorth, dashboard.ui.value!!.netWorth)
    }

    @Test
    fun changingToANewCurrencyAsksForRateAndCancellingChangesNothing() = runTest(dispatcher) {
        seedThreeCurrencies()
        currencies.beginBaseChange(rupees)
        advanceUntilIdle()
        assertEquals(mapOf(pounds to jan), currencies.ui.value!!.changingBase!!.plan.ratesNeeded)

        currencies.cancelBaseChange()
        advanceUntilIdle()
        assertNull(currencies.ui.value!!.changingBase)
        assertEquals(pounds, currencies.ui.value!!.base)

        currencies.beginBaseChange(rupees)
        advanceUntilIdle()
        currencies.baseChangeRate(pounds, rate("100", pounds, rupees))
        currencies.confirmBaseChange()
        advanceUntilIdle()

        assertEquals(rupees, currencies.ui.value!!.base)
        assertEquals(rupees, dashboard.ui.value!!.netWorth.currency)
        assertEquals(listOf(euros, pounds, dollars), currencies.ui.value!!.currencies.map { it.currency })
    }

    @Test
    fun choosingTheCurrentBaseCurrencyDoesNothing() = runTest(dispatcher) {
        advanceUntilIdle()
        currencies.beginBaseChange(pounds)
        advanceUntilIdle()
        assertNull(currencies.ui.value!!.changingBase)
    }
}
