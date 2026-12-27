package io.github.arpit92k.fortuna.settings

import io.github.arpit92k.fortuna.Core
import io.github.arpit92k.fortuna.FakeDocumentFiles
import io.github.arpit92k.fortuna.TestPhone
import io.github.arpit92k.fortuna.core.agent.AGENT_KIND_STRUCTURE
import io.github.arpit92k.fortuna.core.agent.AgentChangeProblem
import io.github.arpit92k.fortuna.core.domain.CategoryId
import io.github.arpit92k.fortuna.core.money.Currency
import io.github.arpit92k.fortuna.core.money.Money
import io.github.arpit92k.fortuna.core.rates.Rate
import io.github.arpit92k.fortuna.core.rates.RateParseResult
import io.github.arpit92k.fortuna.core.recording.addSource
import io.github.arpit92k.fortuna.dashboard.DashboardViewModel
import io.github.arpit92k.fortuna.navigation.Destination
import io.github.arpit92k.fortuna.navigation.entersValue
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
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** Step 35 (UF-20): AI assistant handoff screen through the real core. */
@OptIn(ExperimentalCoroutinesApi::class)
class AgentHandoffTest {
    private val dispatcher = StandardTestDispatcher()
    private val phone = TestPhone()
    private val files = FakeDocumentFiles()
    private val pounds = Currency.forCode("GBP")!!
    private val dollars = Currency.forCode("USD")!!
    private val jan = LocalDate(2026, 1, 15)
    private val feb = LocalDate(2026, 2, 15)

    private lateinit var core: Core
    private lateinit var agent: AgentHandoffViewModel
    private lateinit var dashboard: DashboardViewModel

    @Before
    fun start() {
        Dispatchers.setMain(dispatcher)
        core = phone.unlocked(dispatcher)
        agent = AgentHandoffViewModel(core, files, io = dispatcher)
        dashboard = DashboardViewModel(core)
    }

    @After
    fun stop() = Dispatchers.resetMain()

    @Test
    fun exportsStructureWithoutAmountsAndFullSnapshotWithAmounts() = runTest(dispatcher) {
        core.run {
            record { data, today -> data.addSource("Current Account", CategoryId(1), jan, Money(543_210, pounds), today, note = "Secret £5432") }
        }
        advanceUntilIdle()

        agent.saveStructure("content://structure")
        advanceUntilIdle()
        assertEquals(AgentHandoffStep.Start(AgentHandoffMessage.STRUCTURE_SAVED), agent.step.value)
        val structureText = files.saved.getValue("content://structure").decodeToString()
        assertTrue("Current Account" in structureText)
        assertFalse("5432" in structureText, "structure export must contain zero amounts")
        assertFalse("Secret" in structureText, "structure export must contain zero notes")

        agent.saveSnapshot("content://snapshot")
        advanceUntilIdle()
        assertEquals(AgentHandoffStep.Start(AgentHandoffMessage.SNAPSHOT_SAVED), agent.step.value)
        val snapshotText = files.saved.getValue("content://snapshot").decodeToString()
        assertTrue("5432.10" in snapshotText)
        assertTrue("Secret £5432" in snapshotText)
    }

    @Test
    fun previewsAndAppliesMultiActionBatchWithMissingRateAndConflictChoice() = runTest(dispatcher) {
        core.run {
            record { data, today -> data.addSource("Current Account", CategoryId(1), jan, Money(500_000, pounds), today) }
        }
        advanceUntilIdle()

        val changesJson = """
        {
          "kind": "fortuna.changes",
          "schemaVersion": 1,
          "categories": [
            { "action": "add", "name": "Crypto", "kind": "asset" }
          ],
          "accounts": [
            { "action": "add", "name": "US Wallet", "category": "Crypto", "currency": "USD", "date": "2026-02-15", "value": "1000.00" }
          ],
          "values": [
            { "account": "Current Account", "date": "2026-01-15", "value": "5200.00" },
            { "account": "Current Account", "date": "2026-02-15", "value": "6000.00", "added": "700.00", "note": "Feb bonus", "tags": ["Bonus"] }
          ]
        }
        """.trimIndent()
        files.saved["content://changes"] = changesJson.encodeToByteArray()

        agent.fileChosen("content://changes")
        advanceUntilIdle()

        val preview = assertIs<AgentHandoffStep.Preview>(agent.step.value)
        assertEquals(4, preview.plan.totalChanges)
        assertEquals(1, preview.plan.conflicts.size)
        assertEquals(mapOf(dollars to feb), preview.plan.ratesNeeded)
        assertFalse(preview.ready, "USD rate must be supplied before applying")
        assertEquals(1, dashboard.ui.value!!.sources.size, "nothing written before confirming")

        val usdRate = assertIs<RateParseResult.Success>(Rate.parse("0.80", dollars, pounds)).rate
        agent.rate(dollars, usdRate)
        agent.replace(true)
        assertTrue(assertIs<AgentHandoffStep.Preview>(agent.step.value).ready)

        agent.confirm()
        advanceUntilIdle()

        assertEquals(AgentHandoffStep.Done(appliedChanges = 4), agent.step.value)
        val dash = dashboard.ui.value!!
        assertEquals(setOf("Current Account", "US Wallet"), dash.sources.map { it.name }.toSet())
        // £6,000 + ($1,000 * 0.80 = £800) = £6,800
        assertEquals(Money(680_000, pounds), dash.netWorth)
        assertEquals(listOf("Bonus"), core.dataset.value!!.tags)
        // Conflict on Jan 15 was replaced because replace = true.
        assertEquals(Money(520_000, pounds), core.dataset.value!!.sources.first { it.name == "Current Account" }.snapshots.on(jan)!!.value)
    }

    @Test
    fun refusesInvalidOrWrongKindFilesAndHandlesUnreadableFiles() = runTest(dispatcher) {
        agent.saveStructure("content://structure")
        advanceUntilIdle()

        // Choosing the structure export as a change file gives a clear WrongKind problem.
        agent.fileChosen("content://structure")
        advanceUntilIdle()
        assertEquals(
            AgentHandoffStep.Problems(listOf(AgentChangeProblem.WrongKind(AGENT_KIND_STRUCTURE))),
            agent.step.value,
        )

        agent.fileChosen("content://missing")
        advanceUntilIdle()
        assertEquals(AgentHandoffStep.Start(AgentHandoffMessage.CANNOT_READ), agent.step.value)

        assertTrue(entersValue(Destination.AgentHandoff), "system file picker earns the two-minute grace period")
    }
}
