package io.github.arpit92k.fortuna.core.recording

import io.github.arpit92k.fortuna.core.domain.CategoryId
import io.github.arpit92k.fortuna.core.domain.Dataset
import io.github.arpit92k.fortuna.core.insights.netWorthOn
import io.github.arpit92k.fortuna.core.money.Currency
import io.github.arpit92k.fortuna.core.money.Money
import io.github.arpit92k.fortuna.core.rates.Rate
import io.github.arpit92k.fortuna.core.rates.RateParseResult
import kotlinx.datetime.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Step 32 (UF-09): changing the base currency. */
class BaseCurrencyChangeTest {
    private val pounds = Currency.forCode("GBP")!!
    private val dollars = Currency.forCode("USD")!!
    private val euros = Currency.forCode("EUR")!!
    private val rupees = Currency.forCode("INR")!!

    private val jan = LocalDate(2026, 1, 15)
    private val feb = LocalDate(2026, 2, 15)
    private val mar = LocalDate(2026, 3, 15)
    private val apr = LocalDate(2026, 4, 15)
    private val today = LocalDate(2026, 6, 1)

    private fun RecordingResult.dataset(): Dataset = assertIs<RecordingResult.Success>(this).dataset
    private fun RecordingResult.error(): RecordingError = assertIs<RecordingResult.Failure>(this).error
    private fun rate(text: String, unit: Currency, quote: Currency): Rate =
        assertIs<RateParseResult.Success>(Rate.parse(text, unit, quote)).rate

    private fun baseGbp(): Dataset = Dataset.new().chooseBaseCurrency(pounds).dataset()

    @Test
    fun changingBeforeBaseIsChosenIsRefused() {
        assertEquals(RecordingError.BaseCurrencyNotChosen, Dataset.new().changeBaseCurrency(dollars, today = today).error())
    }

    @Test
    fun changingToTheSameCurrencyLeavesDatasetUnchanged() {
        val data = baseGbp()
        assertTrue(data.planBaseCurrencyChange(pounds).ratesNeeded.isEmpty())
        assertEquals(data, data.changeBaseCurrency(pounds, today = today).dataset())
    }

    @Test
    fun changingWithNoSourcesNeedsNoRates() {
        val data = baseGbp()
        assertTrue(data.planBaseCurrencyChange(dollars).ratesNeeded.isEmpty())
        val changed = data.changeBaseCurrency(dollars, today = today).dataset()
        assertEquals(dollars, changed.baseCurrency)
        assertTrue(changed.rates.isEmpty())
    }

    @Test
    fun changingToACurrencyWhoseRatesCoverAllHistoryNeedsNoNewRatesAndRoundTripsExactly() {
        // GBP savings opened Jan 15; USD brokerage opened Jan 15 at 1 USD = 0.80 GBP; EUR cash opened Mar 15 at 1 EUR = 0.85 GBP.
        val data = baseGbp()
            .addSource("UK Cash", CategoryId(1), jan, Money(800_000, pounds), today).dataset()
            .addSource("US ETF", CategoryId(2), jan, Money(1_000_000, dollars), today, rate = rate("0.80", dollars, pounds)).dataset()
            .addSource("EU Cash", CategoryId(1), mar, Money(500_000, euros), today, rate = rate("0.85", euros, pounds)).dataset()
            .recordRate(dollars, apr, rate("0.75", dollars, pounds), today).dataset()

        val plan = data.planBaseCurrencyChange(dollars)
        assertTrue(plan.ratesNeeded.isEmpty(), "existing USD rates from Jan 15 cover GBP and EUR too")

        val inUsd = data.changeBaseCurrency(dollars, today = today).dataset()
        assertEquals(dollars, inUsd.baseCurrency)
        assertNull(inUsd.rates[dollars], "the new base currency has no rates of its own")
        // Original USD->GBP rates moved straight to GBP untouched, without rounding.
        assertEquals(data.rates[dollars], inUsd.rates[pounds])
        // EUR got derived cross-rates on Mar 15 (0.85/0.80 = 1.0625) and Apr 15 (0.85/0.75).
        assertEquals(listOf(mar, apr), inUsd.rates[euros]!!.map { it.date })
        assertEquals(rate("1.0625", euros, dollars), inUsd.rates[euros]!!.on(mar))

        // Net worth on Mar 15 in USD: £8,000 / 0.80 = $10,000 + $10,000 + €5,000 * 1.0625 = $5,312.50 -> $25,312.50.
        assertEquals(Money(2_531_250, dollars), inUsd.netWorthOn(mar).total)

        // Switching back to GBP needs no rates and restores the exact original figures.
        assertTrue(inUsd.planBaseCurrencyChange(pounds).ratesNeeded.isEmpty())
        val backInGbp = inUsd.changeBaseCurrency(pounds, today = today).dataset()
        assertEquals(pounds, backInGbp.baseCurrency)
        assertEquals(data.netWorthOn(jan), backInGbp.netWorthOn(jan))
        assertEquals(data.netWorthOn(mar), backInGbp.netWorthOn(mar))
        assertEquals(data.netWorthOn(apr), backInGbp.netWorthOn(apr))
        assertEquals(data.netWorthOn(today), backInGbp.netWorthOn(today))
    }

    @Test
    fun asksForOldBaseRateWhenNewBaseStartedLaterThanOldBaseAccounts() {
        // GBP opened Jan 15, USD opened Feb 15 (rate 0.79), EUR opened Mar 15 (rate 0.85).
        val data = baseGbp()
            .addSource("UK Cash", CategoryId(1), jan, Money(800_000, pounds), today).dataset()
            .addSource("US ETF", CategoryId(2), feb, Money(1_000_000, dollars), today, rate = rate("0.79", dollars, pounds)).dataset()
            .addSource("EU Cash", CategoryId(1), mar, Money(500_000, euros), today, rate = rate("0.85", euros, pounds)).dataset()

        val plan = data.planBaseCurrencyChange(dollars)
        assertEquals(mapOf(pounds to jan), plan.ratesNeeded)

        // Refused without the missing GBP rate.
        assertEquals(RecordingError.RateNeeded(pounds, jan), data.changeBaseCurrency(dollars, today = today).error())

        // Accepted once supplied, keeping the Feb 15 rate and deriving EUR automatically.
        val supplied = mapOf(pounds to rate("1.25", pounds, dollars))
        val inUsd = data.changeBaseCurrency(dollars, supplied, today).dataset()
        assertEquals(dollars, inUsd.baseCurrency)
        assertEquals(listOf(jan, feb), inUsd.rates[pounds]!!.map { it.date })
        assertEquals(rate("1.25", pounds, dollars), inUsd.rates[pounds]!!.on(jan))
        assertEquals(rate("0.79", dollars, pounds), inUsd.rates[pounds]!!.on(feb))
        assertEquals(listOf(mar), inUsd.rates[euros]!!.map { it.date })
        assertEquals(Money(1_000_000, dollars), inUsd.netWorthOn(jan).total)

        // Switching back needs no rates and matches the original figures.
        assertTrue(inUsd.planBaseCurrencyChange(pounds).ratesNeeded.isEmpty())
        val back = inUsd.changeBaseCurrency(pounds, today = today).dataset()
        assertEquals(data.netWorthOn(today), back.netWorthOn(today))
    }

    @Test
    fun changingToABrandNewCurrencyAsksForOneBridgeRateAndDerivesTheRest() {
        // GBP opened Feb 15, USD opened Jan 15 (earlier than GBP!), EUR opened Mar 15.
        val data = baseGbp()
            .addSource("US ETF", CategoryId(2), jan, Money(1_000_000, dollars), today, rate = rate("0.80", dollars, pounds)).dataset()
            .addSource("UK Cash", CategoryId(1), feb, Money(500_000, pounds), today).dataset()
            .addSource("EU Cash", CategoryId(1), mar, Money(400_000, euros), today, rate = rate("0.85", euros, pounds)).dataset()

        // Switching to INR asks for GBP on Jan 15 (the earliest date needed to cover GBP and derive USD/EUR).
        val plan = data.planBaseCurrencyChange(rupees)
        assertEquals(mapOf(pounds to jan), plan.ratesNeeded)

        val inInr = data.changeBaseCurrency(rupees, mapOf(pounds to rate("100", pounds, rupees)), today).dataset()
        assertEquals(rupees, inInr.baseCurrency)
        // 1 USD = 0.80 GBP * 100 INR/GBP = 80 INR; 1 EUR = 0.85 * 100 = 85 INR.
        assertEquals(rate("80", dollars, rupees), inInr.rates[dollars]!!.on(jan))
        assertEquals(rate("85", euros, rupees), inInr.rates[euros]!!.on(mar))
        // On Mar 15: $10,000 * 80 = ₹800,000; £5,000 * 100 = ₹500,000; €4,000 * 85 = ₹340,000 -> ₹1,640,000.
        assertEquals(Money(164_000_000, rupees), inInr.netWorthOn(mar).total)
    }

    @Test
    fun whenOldBaseHasNoSourcesAsksDirectlyForEachUncoveredCurrency() {
        val data = baseGbp()
            .addSource("US ETF", CategoryId(2), jan, Money(1_000_000, dollars), today, rate = rate("0.80", dollars, pounds)).dataset()
            .addSource("EU Cash", CategoryId(1), mar, Money(500_000, euros), today, rate = rate("0.85", euros, pounds)).dataset()

        val plan = data.planBaseCurrencyChange(rupees)
        assertEquals(mapOf(euros to mar, dollars to jan), plan.ratesNeeded)

        val inInr = data.changeBaseCurrency(
            rupees,
            mapOf(
                dollars to rate("80", dollars, rupees),
                euros to rate("85", euros, rupees),
            ),
            today,
        ).dataset()
        assertEquals(rupees, inInr.baseCurrency)
        assertNull(inInr.rates[pounds], "no orphan GBP rate created")
        assertEquals(Money(122_500_000, rupees), inInr.netWorthOn(mar).total)
    }

    @Test
    fun archivedSourcesStillRequireRatesWhenChangingBase() {
        val data = baseGbp()
            .addSource("Old UK Savings", CategoryId(1), jan, Money(500_000, pounds), today).dataset()
            .closeSource(io.github.arpit92k.fortuna.core.domain.SourceId(6), feb, today).dataset()
            .addSource("US ETF", CategoryId(2), mar, Money(1_000_000, dollars), today, rate = rate("0.80", dollars, pounds)).dataset()

        // Even though the GBP source is closed, its Jan 15 history still needs a GBP rate against USD.
        assertEquals(mapOf(pounds to jan), data.planBaseCurrencyChange(dollars).ratesNeeded)
    }

    @Test
    fun rejectsSuppliedRateWithWrongCurrenciesOrForTheNewBase() {
        val data = baseGbp()
            .addSource("UK Cash", CategoryId(1), jan, Money(500_000, pounds), today).dataset()

        assertEquals(
            RecordingError.BaseCurrencyHasNoRate,
            data.changeBaseCurrency(dollars, mapOf(dollars to rate("0.80", dollars, pounds)), today).error(),
        )
        assertIs<RecordingError.WrongRateCurrencies>(
            data.changeBaseCurrency(dollars, mapOf(pounds to rate("0.85", euros, pounds)), today).error(),
        )
    }
}
