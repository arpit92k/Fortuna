package io.github.arpit92k.fortuna.core.agent

import io.github.arpit92k.fortuna.core.domain.CategoryId
import io.github.arpit92k.fortuna.core.domain.Dataset
import io.github.arpit92k.fortuna.core.domain.SourceId
import io.github.arpit92k.fortuna.core.insights.netWorthOn
import io.github.arpit92k.fortuna.core.money.Currency
import io.github.arpit92k.fortuna.core.money.Money
import io.github.arpit92k.fortuna.core.rates.Rate
import io.github.arpit92k.fortuna.core.rates.RateParseResult
import io.github.arpit92k.fortuna.core.recording.RecordingResult
import io.github.arpit92k.fortuna.core.recording.addSnapshot
import io.github.arpit92k.fortuna.core.recording.addSource
import io.github.arpit92k.fortuna.core.recording.addTag
import io.github.arpit92k.fortuna.core.recording.chooseBaseCurrency
import io.github.arpit92k.fortuna.core.recording.closeSource
import io.github.arpit92k.fortuna.core.recording.recordRate
import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Step 34 (UF-20): structure-only and full JSON exports for AI agents. */
class AgentExportTest {
    private val pounds = Currency.forCode("GBP")!!
    private val dollars = Currency.forCode("USD")!!
    private val jan = LocalDate(2026, 1, 15)
    private val feb = LocalDate(2026, 2, 15)
    private val apr = LocalDate(2026, 4, 15)
    private val today = LocalDate(2026, 6, 1)

    private fun RecordingResult.dataset(): Dataset = assertIs<RecordingResult.Success>(this).dataset
    private fun gbp(pence: Long) = Money(pence, pounds)
    private fun usd(cents: Long) = Money(cents, dollars)
    private fun rate(text: String, unit: Currency = dollars, quote: Currency = pounds): Rate =
        assertIs<RateParseResult.Success>(Rate.parse(text, unit, quote)).rate

    private fun sampleDataset(): Dataset = Dataset.new()
        .chooseBaseCurrency(pounds).dataset()
        .addTag("House sale").dataset()
        .addSource("Current Account", CategoryId(1), jan, gbp(543_210), today, note = "Secret £5432 note").dataset()
        .addSnapshot(SourceId(6), apr, gbp(912_345), gbp(365_000), today, note = "Annual bonus £3650", tags = listOf("Bonus")).dataset()
        .addSource(
            name = "US Brokerage",
            categoryId = CategoryId(2),
            openingDate = feb,
            openingValue = usd(1_234_567),
            today = today,
            note = "Index funds $12345",
            rate = rate("0.79"),
            openingPrincipal = usd(1_000_000),
        ).dataset()
        .recordRate(dollars, apr, rate("0.77"), today).dataset()
        .addSource("Car Loan", CategoryId(5), jan, gbp(987_654), today).dataset()
        .addSource("Old Savings", CategoryId(1), jan, gbp(222_222), today).dataset()
        .closeSource(SourceId(9), feb, today).dataset()

    @Test
    fun structureExportNeverContainsAmountsRatesOrNotes() {
        val data = sampleDataset()
        val jsonText = data.exportAgentStructure()

        // Privacy guarantee: no balances, deposits, principals, rate figures or notes leak.
        val forbidden = listOf(
            "5432", "9123", "3650", "12345", "10000", "9876", "2222",
            "0.79", "0.77", "Secret", "Annual bonus", "Index funds",
        )
        for (secret in forbidden) {
            assertFalse(secret in jsonText, "Structure export must never contain \"$secret\"")
        }

        val root = Json.parseToJsonElement(jsonText).jsonObject
        assertEquals(AGENT_KIND_STRUCTURE, root["kind"]!!.jsonPrimitive.content)
        assertEquals(AGENT_SCHEMA_VERSION, root["schemaVersion"]!!.jsonPrimitive.content.toInt())
        assertEquals("GBP", root["baseCurrency"]!!.jsonPrimitive.content)

        val accounts = root["accounts"]!!.jsonArray
        assertEquals(4, accounts.size)
        val current = accounts[0].jsonObject
        assertEquals("Current Account", current["name"]!!.jsonPrimitive.content)
        assertEquals("Cash", current["category"]!!.jsonPrimitive.content)
        assertEquals("GBP", current["currency"]!!.jsonPrimitive.content)
        assertEquals("active", current["status"]!!.jsonPrimitive.content)
        assertEquals("2026-01-15", current["firstDate"]!!.jsonPrimitive.content)
        assertEquals("2026-04-15", current["lastUpdated"]!!.jsonPrimitive.content)

        val closed = accounts[3].jsonObject
        assertEquals("Old Savings", closed["name"]!!.jsonPrimitive.content)
        assertEquals("archived", closed["status"]!!.jsonPrimitive.content)

        val foreign = root["foreignCurrencies"]!!.jsonArray.single().jsonObject
        assertEquals("USD", foreign["code"]!!.jsonPrimitive.content)
        assertEquals("2026-02-15", foreign["earliestRateDate"]!!.jsonPrimitive.content)
        assertEquals("2026-04-15", foreign["lastRateDate"]!!.jsonPrimitive.content)

        val tags = root["tags"]!!.jsonArray.map { it.jsonPrimitive.content }
        assertEquals(listOf("House sale", "Bonus"), tags)
    }

    @Test
    fun fullSnapshotExportMatchesCoreInsightsAndIncludesHistoryTagsAndRates() {
        val data = sampleDataset()
        val jsonText = data.exportAgentSnapshot(today)
        val root = Json.parseToJsonElement(jsonText).jsonObject

        assertEquals(AGENT_KIND_SNAPSHOT, root["kind"]!!.jsonPrimitive.content)
        assertEquals(AGENT_SCHEMA_VERSION, root["schemaVersion"]!!.jsonPrimitive.content.toInt())
        assertEquals("2026-06-01", root["asOf"]!!.jsonPrimitive.content)
        assertEquals("GBP", root["baseCurrency"]!!.jsonPrimitive.content)

        val expectedWorth = data.netWorthOn(today)
        val summary = root["summary"]!!.jsonObject
        assertEquals(expectedWorth.total.toDecimalText(), summary["netWorth"]!!.jsonPrimitive.content)
        assertEquals(expectedWorth.assets.toDecimalText(), summary["assets"]!!.jsonPrimitive.content)
        assertEquals(expectedWorth.liabilities.toDecimalText(), summary["liabilities"]!!.jsonPrimitive.content)

        val accounts = root["accounts"]!!.jsonArray
        val current = accounts[0].jsonObject
        assertEquals("9123.45", current["currentValue"]!!.jsonPrimitive.content)
        assertNull(current["currentValueInBase"], "base-currency account omits currentValueInBase")
        val aprEntry = current["history"]!!.jsonArray[1].jsonObject
        assertEquals("Annual bonus £3650", aprEntry["note"]!!.jsonPrimitive.content)
        assertEquals(listOf("Bonus"), aprEntry["tags"]!!.jsonArray.map { it.jsonPrimitive.content })

        val us = accounts[1].jsonObject
        assertEquals("12345.67", us["currentValue"]!!.jsonPrimitive.content)
        assertEquals("9506.17", us["currentValueInBase"]!!.jsonPrimitive.content)
        assertEquals("10000.00", us["openingPrincipal"]!!.jsonPrimitive.content)

        val rates = root["rates"]!!.jsonArray.single().jsonObject
        assertEquals("USD", rates["currency"]!!.jsonPrimitive.content)
        assertEquals(2, rates["history"]!!.jsonArray.size)
    }

    @Test
    fun schemaGuideExampleIsValidAndAppliesCleanly() {
        val base = Dataset.new()
            .chooseBaseCurrency(pounds).dataset()
            .addSource("Current Account", CategoryId(1), jan, gbp(545_000), today).dataset()

        assertTrue(AGENT_GUIDE_EXAMPLE in AGENT_SCHEMA_GUIDE)
        val check = base.checkAgentChanges(AGENT_GUIDE_EXAMPLE, today)
        val ready = assertIs<AgentChangeCheck.Ready>(check)
        assertEquals(4, ready.plan.totalChanges)
        assertTrue(ready.plan.ratesNeeded.isEmpty(), "the example file supplies its own USD rate")
        assertTrue(ready.plan.conflicts.isEmpty())

        val updated = base.applyAgentChanges(ready.plan, today = today).dataset()
        assertTrue(updated.categories.any { it.name == "Crypto" })
        assertTrue(updated.sources.any { it.name == "Bitcoin Wallet" })
        assertEquals(gbp(910_000), updated.source(SourceId(6))!!.snapshots.on(apr)!!.value)
        assertEquals(listOf("Bonus"), updated.source(SourceId(6))!!.snapshots.on(apr)!!.tags)
        assertEquals(listOf("Bonus"), updated.tags)
    }
}
