package io.github.arpit92k.fortuna.core.rates

import io.github.arpit92k.fortuna.core.money.Currency
import io.github.arpit92k.fortuna.core.money.Money
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class CrossRateTest {
    private val pounds = Currency.forCode("GBP")!!
    private val dollars = Currency.forCode("USD")!!
    private val euros = Currency.forCode("EUR")!!
    private val yen = Currency.forCode("JPY")!!
    private val rupiah = Currency.forCode("IDR")!!

    private fun rate(text: String, unit: Currency, quote: Currency): Rate =
        assertIs<RateParseResult.Success>(Rate.parse(text, unit, quote)).rate

    @Test
    fun exactRatiosStayExact() {
        val eurGbp = rate("0.80", euros, pounds)
        val usdGbp = rate("0.40", dollars, pounds)
        val eurUsd = crossRate(eurGbp, usdGbp, from = euros, to = dollars, via = pounds)
        assertEquals(rate("2", euros, dollars), eurUsd)

        val threeHalves = crossRate(rate("0.75", euros, pounds), rate("0.50", dollars, pounds), from = euros, to = dollars, via = pounds)
        assertEquals(rate("1.5", euros, dollars), threeHalves)
    }

    @Test
    fun eitherDirectionOfInputRatesGivesTheSameCrossRate() {
        val eurGbp = rate("0.85", euros, pounds)
        val gbpEur = rate("1.25", pounds, euros) // 1 EUR = 0.80 GBP
        val usdGbp = rate("0.80", dollars, pounds)
        val gbpUsd = rate("1.25", pounds, dollars) // 1 USD = 0.80 GBP

        assertEquals(
            crossRate(eurGbp, usdGbp, from = euros, to = dollars, via = pounds),
            crossRate(eurGbp, gbpUsd, from = euros, to = dollars, via = pounds),
        )
        assertEquals(
            rate("1", euros, dollars),
            crossRate(gbpEur, usdGbp, from = euros, to = dollars, via = pounds),
        )
        assertEquals(
            rate("1", euros, dollars),
            crossRate(gbpEur, gbpUsd, from = euros, to = dollars, via = pounds),
        )
    }

    @Test
    fun repeatingRatiosRoundAccuratelyAndRoundTripToThePenny() {
        val eurGbp = rate("0.85", euros, pounds)
        val usdGbp = rate("0.79", dollars, pounds)

        val eurUsd = crossRate(eurGbp, usdGbp, from = euros, to = dollars, via = pounds)
        // 0.85 / 0.79 = 1.075949367088... -> 9 significant digits = 1.07594937
        assertEquals(rate("1.07594937", euros, dollars), eurUsd)

        // Converting €6,200 directly via GBP vs via derived EUR/USD then USD/GBP agrees to the cent.
        val eurosAmount = Money(620_000, euros)
        val inGbpDirect = convert(eurosAmount, eurGbp) // £5,270.00
        val inUsdViaGbp = convert(inGbpDirect, usdGbp) // $6,670.89
        val inUsdDerived = convert(eurosAmount, eurUsd)
        assertEquals(inUsdViaGbp, inUsdDerived)

        // Switching back USD -> GBP recovers £5,270.00 to the penny.
        val backToGbp = crossRate(eurUsd, usdGbp, from = euros, to = pounds, via = dollars)
        assertEquals(inGbpDirect, convert(eurosAmount, backToGbp))
    }

    @Test
    fun tinyRatesFlipDirectionToPreservePrecision() {
        // 1 GBP = 20000 IDR, 1 USD = 0.80 GBP -> 1 USD = 16000 IDR, so 1 IDR = 0.0000625 USD (< 0.0001).
        val idrGbp = rate("20000", pounds, rupiah)
        val usdGbp = rate("0.80", dollars, pounds)
        val idrUsd = crossRate(idrGbp, usdGbp, from = rupiah, to = dollars, via = pounds)
        assertEquals(dollars, idrUsd.unit)
        assertEquals(rupiah, idrUsd.quote)
        assertEquals(rate("16000", dollars, rupiah), idrUsd)
        assertEquals(Money(10_000, dollars), convert(Money(160_000_000, rupiah), idrUsd))
    }

    @Test
    fun smallNonTinyRatesStayUnitFirst() {
        // 1 JPY = 0.0052 GBP, 1 USD = 0.80 GBP -> 1 JPY = 0.0065 USD (>= 0.0001).
        val jpyGbp = rate("0.0052", yen, pounds)
        val usdGbp = rate("0.80", dollars, pounds)
        val jpyUsd = crossRate(jpyGbp, usdGbp, from = yen, to = dollars, via = pounds)
        assertEquals(rate("0.0065", yen, dollars), jpyUsd)
    }
}
