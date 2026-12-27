package io.github.arpit92k.fortuna.core.agent

import io.github.arpit92k.fortuna.core.domain.CategoryId
import io.github.arpit92k.fortuna.core.domain.CategoryKind
import io.github.arpit92k.fortuna.core.domain.Dataset
import io.github.arpit92k.fortuna.core.domain.SourceId
import io.github.arpit92k.fortuna.core.domain.Status
import io.github.arpit92k.fortuna.core.money.Currency
import io.github.arpit92k.fortuna.core.money.Money
import io.github.arpit92k.fortuna.core.rates.Rate
import io.github.arpit92k.fortuna.core.rates.RateParseResult
import io.github.arpit92k.fortuna.core.recording.RecordingError
import io.github.arpit92k.fortuna.core.recording.RecordingResult
import io.github.arpit92k.fortuna.core.recording.addSnapshot
import io.github.arpit92k.fortuna.core.recording.addSource
import io.github.arpit92k.fortuna.core.recording.chooseBaseCurrency
import io.github.arpit92k.fortuna.core.recording.closeSource
import kotlinx.datetime.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** Step 34 (UF-20): validating and atomically applying AI agent change-request files. */
class AgentChangesTest {
    private val pounds = Currency.forCode("GBP")!!
    private val dollars = Currency.forCode("USD")!!
    private val euros = Currency.forCode("EUR")!!
    private val jan = LocalDate(2026, 1, 15)
    private val feb = LocalDate(2026, 2, 15)
    private val mar = LocalDate(2026, 3, 15)
    private val apr = LocalDate(2026, 4, 15)
    private val may = LocalDate(2026, 5, 15)
    private val today = LocalDate(2026, 6, 1)

    private fun RecordingResult.dataset(): Dataset = assertIs<RecordingResult.Success>(this).dataset
    private fun gbp(pence: Long) = Money(pence, pounds)
    private fun usd(cents: Long) = Money(cents, dollars)
    private fun rate(text: String, unit: Currency = dollars, quote: Currency = pounds): Rate =
        assertIs<RateParseResult.Success>(Rate.parse(text, unit, quote)).rate

    private fun seeded(): Dataset = Dataset.new()
        .chooseBaseCurrency(pounds).dataset()
        .addSource("Current Account", CategoryId(1), jan, gbp(500_000), today).dataset()
        .addSnapshot(SourceId(6), apr, gbp(900_000), gbp(350_000), today).dataset()
        .addSource("Old Savings", CategoryId(1), jan, gbp(100_000), today).dataset()
        .closeSource(SourceId(7), feb, today).dataset()

    private fun Dataset.ready(json: String): AgentChangePlan =
        assertIs<AgentChangeCheck.Ready>(checkAgentChanges(json, today)).plan

    private fun Dataset.problems(json: String): List<AgentChangeProblem> =
        assertIs<AgentChangeCheck.Problems>(checkAgentChanges(json, today)).problems

    @Test
    fun appliesMultiActionBatchWithCategoriesRatesAccountsBackfillTagsReopenAndClose() {
        val data = seeded()
        val json = """
        {
          "kind": "fortuna.changes",
          "schemaVersion": 1,
          "categories": [
            { "action": "add", "name": "Crypto", "kind": "asset" },
            { "action": "rename", "from": "Cash", "to": "Bank & Cash" }
          ],
          "rates": [
            { "date": "2026-03-15", "unit": "GBP", "quote": "USD", "rate": "1.25" }
          ],
          "accounts": [
            {
              "action": "add",
              "name": "Bitcoin Wallet",
              "category": "Crypto",
              "currency": "USD",
              "date": "2026-03-15",
              "value": "2500.00",
              "openingPrincipal": "2000.00",
              "note": "Cold storage"
            },
            { "action": "reopen", "name": "Old Savings" },
            {
              "action": "close",
              "name": "Bitcoin Wallet",
              "date": "2026-05-15",
              "movedOut": "2800.00",
              "note": "Sold all",
              "tags": ["Profit taking"]
            }
          ],
          "values": [
            {
              "account": "Current Account",
              "date": "2026-02-15",
              "value": "6000.00",
              "added": "1000.00",
              "note": "Backfilled February",
              "tags": ["Backfill"]
            },
            {
              "account": "Bitcoin Wallet",
              "date": "2026-04-15",
              "value": "3000.00",
              "added": "200.00",
              "tags": ["Rally"]
            },
            {
              "account": "Old Savings",
              "date": "2026-05-15",
              "value": "500.00",
              "added": "500.00"
            }
          ]
        }
        """.trimIndent()

        val plan = data.ready(json)
        assertTrue(plan.conflicts.isEmpty())
        assertTrue(plan.ratesNeeded.isEmpty())

        // Backfilled Feb 15 on Current Account proposes adjusting Apr 15 from £3,500 down to £2,500.
        val backfill = plan.values.first { it.account == "Current Account" && it.date == feb }
        val adjustment = assertNotNull(backfill.adjustment)
        assertEquals(apr, adjustment.date)
        assertEquals(gbp(250_000), adjustment.proposed)

        val updated = data.applyAgentChanges(plan, today = today).dataset()

        assertEquals("Bank & Cash", updated.category(CategoryId(1))!!.name)
        assertEquals(CategoryKind.ASSET, updated.categories.first { it.name == "Crypto" }.kind)
        assertEquals(rate("1.25", pounds, dollars), updated.rates[dollars]!!.on(mar))

        val current = updated.source(SourceId(6))!!
        assertEquals(gbp(600_000), current.snapshots.on(feb)!!.value)
        assertEquals(listOf("Backfill"), current.snapshots.on(feb)!!.tags)
        assertEquals(gbp(250_000), current.snapshots.on(apr)!!.amountAdded, "backfill adjusted next snapshot")

        val reopened = updated.source(SourceId(7))!!
        assertEquals(Status.ACTIVE, reopened.status)
        assertEquals(gbp(50_000), reopened.snapshots.on(may)!!.value)

        val btc = updated.sources.first { it.name == "Bitcoin Wallet" }
        assertEquals(Status.ARCHIVED, btc.status)
        assertEquals(usd(300_000), btc.snapshots.on(apr)!!.value)
        assertEquals(usd(0), btc.snapshots.on(may)!!.value)
        assertEquals(usd(-280_000), btc.snapshots.on(may)!!.amountAdded, "positive movedOut recorded as negative added")
        assertEquals(listOf("Profit taking"), btc.snapshots.on(may)!!.tags)
        assertEquals(listOf("Rally", "Backfill", "Profit taking"), updated.tags)
    }

    @Test
    fun conflictsCanBeSkippedOrReplaced() {
        val data = seeded()
        val json = """
        {
          "kind": "fortuna.changes",
          "schemaVersion": 1,
          "values": [
            { "account": "Current Account", "date": "2026-04-15", "value": "9500.00", "added": "4000.00", "note": "Corrected", "tags": ["Bonus"] },
            { "account": "Current Account", "date": "2026-05-15", "value": "9800.00", "added": "300.00" }
          ]
        }
        """.trimIndent()

        val plan = data.ready(json)
        assertEquals(1, plan.conflicts.size)
        assertEquals(apr, plan.conflicts.single().date)

        val skipped = data.applyAgentChanges(plan, replace = false, today = today).dataset().source(SourceId(6))!!
        assertEquals(gbp(900_000), skipped.snapshots.on(apr)!!.value, "existing date kept when replace = false")
        assertEquals(gbp(980_000), skipped.snapshots.on(may)!!.value, "new date still applied")

        val replaced = data.applyAgentChanges(plan, replace = true, today = today).dataset().source(SourceId(6))!!
        assertEquals(gbp(950_000), replaced.snapshots.on(apr)!!.value)
        assertEquals("Corrected", replaced.snapshots.on(apr)!!.note)
        assertEquals(listOf("Bonus"), replaced.snapshots.on(apr)!!.tags)
    }

    @Test
    fun foreignAccountWithoutRateAsksForOneAndAppliesOnceSupplied() {
        val data = seeded()
        val json = """
        {
          "kind": "fortuna.changes",
          "schemaVersion": 1,
          "accounts": [
            { "action": "add", "name": "Euro Cash", "category": "Cash", "currency": "EUR", "date": "2026-03-15", "value": "1000.00" }
          ]
        }
        """.trimIndent()

        val plan = data.ready(json)
        assertEquals(mapOf(euros to mar), plan.ratesNeeded)

        val refused = assertIs<RecordingResult.Failure>(data.applyAgentChanges(plan, today = today))
        assertEquals(RecordingError.RateNeeded(euros, mar), refused.error)

        val applied = data.applyAgentChanges(plan, mapOf(euros to rate("0.85", euros, pounds)), today = today).dataset()
        assertEquals(rate("0.85", euros, pounds), applied.rates[euros]!!.on(mar))
        assertEquals(Money(100_000, euros), applied.sources.last().snapshots.on(mar)!!.value)
    }

    @Test
    fun rejectsEnvelopeAndFormatErrorsClearly() {
        val data = seeded()

        assertEquals(listOf(AgentChangeProblem.BaseCurrencyNotChosen), Dataset.new().problems("{}"))
        assertIs<AgentChangeProblem.InvalidJson>(data.problems("not json").single())
        assertEquals(listOf(AgentChangeProblem.MissingEnvelope), data.problems("""{"values":[]}"""))
        assertEquals(
            listOf(AgentChangeProblem.WrongKind(AGENT_KIND_STRUCTURE)),
            data.problems(data.exportAgentStructure()),
        )
        assertEquals(
            listOf(AgentChangeProblem.WrongKind(AGENT_KIND_SNAPSHOT)),
            data.problems(data.exportAgentSnapshot(today)),
        )
        assertEquals(
            listOf(AgentChangeProblem.UnsupportedSchemaVersion(2)),
            data.problems("""{"kind":"fortuna.changes","schemaVersion":2}"""),
        )
        assertEquals(
            listOf(AgentChangeProblem.EmptyChanges),
            data.problems("""{"kind":"fortuna.changes","schemaVersion":1}"""),
        )
        // Strict decoding catches typos like "amount" instead of "value".
        assertIs<AgentChangeProblem.InvalidJson>(
            data.problems("""{"kind":"fortuna.changes","schemaVersion":1,"values":[{"account":"Current Account","date":"2026-05-15","amount":"100"}]}""").single(),
        )
    }

    @Test
    fun reportsEveryItemLevelValidationProblemWithoutChangingDataset() {
        val data = seeded()
        val bad = """
        {
          "kind": "fortuna.changes",
          "schemaVersion": 1,
          "categories": [
            { "action": "add", "name": "Cash", "kind": "asset" },
            { "action": "add", "name": "BadKind", "kind": "crypto" },
            { "action": "delete", "name": "Cash" }
          ],
          "rates": [
            { "date": "2027-01-01", "unit": "USD", "quote": "GBP", "rate": "0.80" },
            { "date": "2026-03-15", "unit": "USD", "quote": "EUR", "rate": "0.90" },
            { "date": "2026-03-15", "unit": "USD", "quote": "GBP", "rate": "0" }
          ],
          "accounts": [
            { "action": "add", "name": "New One", "category": "Missing", "date": "2026-03-15", "value": "100" },
            { "action": "reopen", "name": "Current Account" },
            { "action": "close", "name": "Current Account", "date": "2026-04-15" }
          ],
          "values": [
            { "account": "Old Savings", "date": "2026-05-15", "value": "100" },
            { "account": "Ghost", "date": "2026-05-15", "value": "100" },
            { "account": "Current Account", "date": "15/05/2026", "value": "100" },
            { "account": "Current Account", "date": "2026-05-15", "value": "1,234.50" },
            { "account": "Current Account", "date": "2026-01-15", "value": "5000.00", "added": "100.00" },
            { "account": "Current Account", "date": "2026-05-15", "value": "9500.00" },
            { "account": "Current Account", "date": "2026-05-15", "value": "9600.00" }
          ]
        }
        """.trimIndent()

        val problems = data.problems(bad)
        assertTrue(AgentChangeProblem.NameInUse("categories", 1, "Cash") in problems)
        assertTrue(AgentChangeProblem.UnknownCategoryKind(2, "crypto") in problems)
        assertTrue(AgentChangeProblem.UnknownAction("categories", 3, "delete") in problems)
        assertTrue(AgentChangeProblem.DateInFuture("rates", 1, LocalDate(2027, 1, 1)) in problems)
        assertTrue(AgentChangeProblem.WrongRateCurrencies(2, dollars, euros) in problems)
        assertTrue(AgentChangeProblem.BadRate(3, "0") in problems)
        assertTrue(AgentChangeProblem.UnknownCategory("accounts", 1, "Missing") in problems)
        assertTrue(AgentChangeProblem.AccountAlreadyOpen(2, "Current Account") in problems)
        assertTrue(AgentChangeProblem.AccountClosed("values", 1, "Old Savings") in problems)
        assertTrue(AgentChangeProblem.UnknownAccount("values", 2, "Ghost") in problems)
        assertTrue(AgentChangeProblem.BadDate("values", 3, "15/05/2026") in problems)
        assertTrue(AgentChangeProblem.BadAmount("values", 4, "value", "1,234.50") in problems)
        assertTrue(AgentChangeProblem.OpeningHasAdded(5, "Current Account") in problems)
        assertTrue(AgentChangeProblem.DuplicateDate(7, "Current Account", may) in problems)
        // Close on Apr 15 is not after latest (now May 15 from valid value #6).
        assertTrue(AgentChangeProblem.CloseNotAfterLatest(3, "Current Account", may) in problems)
    }

    @Test
    fun outOfOrderBackfillBeforeOpeningValidatesCorrectly() {
        val data = Dataset.new()
            .chooseBaseCurrency(pounds).dataset()
            .addSource("ISA", CategoryId(2), mar, gbp(300_000), today).dataset()

        // Feb is listed before Jan in the JSON, yet Jan becomes the true opening (added = 0) and Feb has added = 500.
        val json = """
        {
          "kind": "fortuna.changes",
          "schemaVersion": 1,
          "values": [
            { "account": "ISA", "date": "2026-02-15", "value": "2000.00", "added": "500.00" },
            { "account": "ISA", "date": "2026-01-15", "value": "1400.00" }
          ]
        }
        """.trimIndent()

        val plan = data.ready(json)
        val updated = data.applyAgentChanges(plan, today = today).dataset().source(SourceId(6))!!
        assertEquals(listOf(jan, feb, mar), updated.snapshots.map { it.date })
        assertEquals(gbp(0), updated.snapshots.on(jan)!!.amountAdded)
        assertEquals(gbp(50_000), updated.snapshots.on(feb)!!.amountAdded)
    }

    @Test
    fun multiDateBackfillBeforeExistingOpeningComputesExactSequentialAdjustment() {
        val data = seeded()
        // Current Account already starts on 2026-01-15 (£5,000) and 2026-04-15 (£9,000, added £3,500).
        // Backfill three 2025 dates before opening + two dates between Jan and Apr.
        val json = """
        {
          "kind": "fortuna.changes",
          "schemaVersion": 1,
          "values": [
            { "account": "Current Account", "date": "2025-10-15", "value": "2000.00" },
            { "account": "Current Account", "date": "2025-11-15", "value": "3100.00", "added": "1000.00" },
            { "account": "Current Account", "date": "2025-12-15", "value": "4200.00", "added": "1000.00" },
            { "account": "Current Account", "date": "2026-02-15", "value": "6500.00", "added": "1200.00" },
            { "account": "Current Account", "date": "2026-03-15", "value": "7800.00", "added": "1100.00" }
          ]
        }
        """.trimIndent()

        val plan = data.ready(json)
        // Preview must report ONLY the final cumulative adjustment for each existing later date:
        // - 2026-01-15: £5,000 - £2,000 - £1,000 - £1,000 = £1,000
        // - 2026-04-15: £3,500 - £1,200 - £1,100 = £1,200
        val adjustments = plan.values.mapNotNull { it.adjustment }.associateBy { it.date }
        assertEquals(setOf(jan, apr), adjustments.keys)
        assertEquals(gbp(100_000), adjustments.getValue(jan).proposed)
        assertEquals(gbp(120_000), adjustments.getValue(apr).proposed)

        val updated = data.applyAgentChanges(plan, today = today).dataset().source(SourceId(6))!!
        assertEquals(LocalDate(2025, 10, 15), updated.snapshots.earliest()!!.date)
        assertEquals(gbp(0), updated.snapshots.on(LocalDate(2025, 10, 15))!!.amountAdded)
        assertEquals(gbp(100_000), updated.snapshots.on(jan)!!.amountAdded, "applied Jan adjustment matches preview")
        assertEquals(gbp(120_000), updated.snapshots.on(apr)!!.amountAdded, "applied Apr adjustment matches preview")
    }

    @Test
    fun outOfOrderNewAccountPromotesEarliestHistoricalValueAsOpening() {
        val data = seeded()
        // AI lists the new account with its current balance on 2026-04-15, plus older historical rows in values.
        val json = """
        {
          "kind": "fortuna.changes",
          "schemaVersion": 1,
          "rates": [
            { "date": "2024-01-15", "unit": "USD", "quote": "GBP", "rate": "0.79" }
          ],
          "accounts": [
            {
              "action": "add",
              "name": "US Brokerage",
              "category": "Investments",
              "currency": "USD",
              "date": "2026-04-15",
              "value": "15000.00",
              "note": "Current summary"
            }
          ],
          "values": [
            { "account": "US Brokerage", "date": "2024-01-15", "value": "5000.00", "note": "Started investing", "tags": ["Kickoff"] },
            { "account": "US Brokerage", "date": "2025-01-15", "value": "9500.00", "added": "3000.00" }
          ]
        }
        """.trimIndent()

        val plan = data.ready(json)
        assertTrue(plan.ratesNeeded.isEmpty(), "2024-01-15 USD rate covers the promoted opening date")
        val addedAccount = assertIs<PlannedAccountChange.Add>(plan.accounts.single())
        assertEquals(LocalDate(2024, 1, 15), addedAccount.date)
        assertEquals(usd(500_000), addedAccount.value)
        assertEquals(listOf("Kickoff"), addedAccount.tags)
        assertEquals(listOf(LocalDate(2025, 1, 15), apr), plan.values.map { it.date })
        assertTrue(plan.values.all { it.adjustment == null }, "no bogus backfill adjustment on normalized new account")

        val updated = data.applyAgentChanges(plan, today = today).dataset()
        val brokerage = updated.sources.first { it.name == "US Brokerage" }
        assertEquals(LocalDate(2024, 1, 15), brokerage.snapshots.earliest()!!.date)
        assertEquals(usd(500_000), brokerage.snapshots.on(LocalDate(2024, 1, 15))!!.value)
        assertEquals(listOf("Kickoff"), brokerage.snapshots.on(LocalDate(2024, 1, 15))!!.tags)
        assertEquals(usd(950_000), brokerage.snapshots.on(LocalDate(2025, 1, 15))!!.value)
        assertEquals(usd(300_000), brokerage.snapshots.on(LocalDate(2025, 1, 15))!!.amountAdded)
        assertEquals(usd(1_500_000), brokerage.snapshots.on(apr)!!.value)
        assertEquals(usd(0), brokerage.snapshots.on(apr)!!.amountAdded)
    }

    @Test
    fun backfillsHistoricalValuesIntoAlreadyClosedAccountWithoutReopening() {
        val data = seeded()
        // Old Savings was opened on 2026-01-15 (£1,000) and closed on 2026-02-15 (£0, movedOut £1,000).
        // Backfill a pre-opening date (2025-12-15) and a mid-life date (2026-02-01) while keeping it closed.
        val dec = LocalDate(2025, 12, 15)
        val feb1 = LocalDate(2026, 2, 1)
        val json = """
        {
          "kind": "fortuna.changes",
          "schemaVersion": 1,
          "values": [
            { "account": "Old Savings", "date": "2025-12-15", "value": "800.00", "tags": ["Historic"] },
            { "account": "Old Savings", "date": "2026-02-01", "value": "1200.00", "added": "200.00" }
          ]
        }
        """.trimIndent()

        val plan = data.ready(json)
        val adjustments = plan.values.mapNotNull { it.adjustment }.associateBy { it.date }
        assertEquals(gbp(20_000), adjustments.getValue(jan).proposed, "Jan opening becomes +£200 added")
        assertEquals(gbp(-120_000), adjustments.getValue(feb).proposed, "Feb closing adjusts to -£1,200 moved out")

        val updated = data.applyAgentChanges(plan, today = today).dataset()
        val old = updated.sources.first { it.name == "Old Savings" }
        assertEquals(Status.ARCHIVED, old.status, "stays closed without reopening")
        assertEquals(listOf(dec, jan, feb1, feb), old.snapshots.map { it.date })
        assertEquals(gbp(80_000), old.snapshots.on(dec)!!.value)
        assertEquals(gbp(20_000), old.snapshots.on(jan)!!.amountAdded)
        assertEquals(gbp(120_000), old.snapshots.on(feb1)!!.value)
        assertEquals(gbp(-120_000), old.snapshots.on(feb)!!.amountAdded)

        // Values on or after the closing date are still refused with AccountClosed.
        val onCloseProblems = data.problems(
            """{"kind":"fortuna.changes","schemaVersion":1,"values":[{"account":"Old Savings","date":"2026-02-15","value":"500"}]}""",
        )
        assertEquals(listOf(AgentChangeProblem.AccountClosed("values", 1, "Old Savings")), onCloseProblems)
    }
}
