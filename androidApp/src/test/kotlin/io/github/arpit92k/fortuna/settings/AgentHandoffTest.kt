package io.github.arpit92k.fortuna.settings

import io.github.arpit92k.fortuna.Core
import io.github.arpit92k.fortuna.FakeDocumentFiles
import io.github.arpit92k.fortuna.TestPhone
import io.github.arpit92k.fortuna.core.agent.AGENT_KIND_STRUCTURE
import io.github.arpit92k.fortuna.core.agent.AgentChangeProblem
import io.github.arpit92k.fortuna.core.domain.CategoryId
import io.github.arpit92k.fortuna.core.domain.Status
import io.github.arpit92k.fortuna.core.money.Currency
import io.github.arpit92k.fortuna.core.money.Money
import io.github.arpit92k.fortuna.core.rates.Rate
import io.github.arpit92k.fortuna.core.rates.RateParseResult
import io.github.arpit92k.fortuna.core.recording.addSource
import io.github.arpit92k.fortuna.core.recording.closeSource
import io.github.arpit92k.fortuna.dashboard.DashboardViewModel
import io.github.arpit92k.fortuna.navigation.Destination
import io.github.arpit92k.fortuna.navigation.entersValue
import io.github.arpit92k.fortuna.platform.DocumentFiles
import io.github.arpit92k.fortuna.platform.IncomingAgentPayload
import io.github.arpit92k.fortuna.platform.parseIncomingAgentPayload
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
import kotlin.test.assertNull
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

    @Test
    fun parsesIncomingViewAndSendIntentsAndIgnoresHistoryReplay() {
        assertEquals(
            IncomingAgentPayload.UriLocation("content://downloads/update.json"),
            parseIncomingAgentPayload(
                action = "android.intent.action.VIEW",
                launchedFromHistory = false,
                dataUri = "content://downloads/update.json",
                streamUri = null,
                clipUri = null,
                sharedText = null,
            ),
        )
        assertNull(
            parseIncomingAgentPayload(
                action = "android.intent.action.VIEW",
                launchedFromHistory = true,
                dataUri = "content://downloads/update.json",
                streamUri = null,
                clipUri = null,
                sharedText = null,
            ),
            "re-opening from Recents must never replay an old shared file",
        )
        assertNull(
            parseIncomingAgentPayload(
                action = "android.intent.action.VIEW",
                launchedFromHistory = false,
                dataUri = "https://example.com/update.json",
                streamUri = null,
                clipUri = null,
                sharedText = null,
            ),
            "unsupported URI schemes must be ignored",
        )
        assertEquals(
            IncomingAgentPayload.UriLocation("content://ai-chat/changes.json"),
            parseIncomingAgentPayload(
                action = "android.intent.action.SEND",
                launchedFromHistory = false,
                dataUri = null,
                streamUri = "content://ai-chat/changes.json",
                clipUri = null,
                sharedText = "ignored when stream present",
            ),
        )
        assertEquals(
            IncomingAgentPayload.UriLocation("content://files/clip.json"),
            parseIncomingAgentPayload(
                action = "android.intent.action.SEND",
                launchedFromHistory = false,
                dataUri = null,
                streamUri = null,
                clipUri = "content://files/clip.json",
                sharedText = null,
            ),
        )
        assertEquals(
            IncomingAgentPayload.Text("""{"kind":"fortuna.changes","schemaVersion":1}"""),
            parseIncomingAgentPayload(
                action = "android.intent.action.SEND",
                launchedFromHistory = false,
                dataUri = null,
                streamUri = null,
                clipUri = null,
                sharedText = """{"kind":"fortuna.changes","schemaVersion":1}""",
            ),
        )
        assertNull(
            parseIncomingAgentPayload(
                action = "android.intent.action.MAIN",
                launchedFromHistory = false,
                dataUri = "content://downloads/update.json",
                streamUri = null,
                clipUri = null,
                sharedText = "hello",
            ),
        )
    }

    @Test
    fun queuedIncomingUriWaitsUntilConsumedAfterUnlockAndCancellingLeavesDataUntouched() = runTest(dispatcher) {
        core.run {
            record { data, today -> data.addSource("Current Account", CategoryId(1), jan, Money(500_000, pounds), today) }
        }
        advanceUntilIdle()

        var reads = 0
        val countingFiles = object : DocumentFiles {
            override fun write(location: String, bytes: ByteArray) = files.write(location, bytes)
            override fun read(location: String, maxBytes: Int): ByteArray {
                reads++
                return files.read(location, maxBytes)
            }
        }
        val gatedAgent = AgentHandoffViewModel(core, countingFiles, io = dispatcher)
        files.saved["content://shared"] = """
        {
          "kind": "fortuna.changes",
          "schemaVersion": 1,
          "values": [
            { "account": "Current Account", "date": "2026-02-15", "value": "5500.00" }
          ]
        }
        """.trimIndent().encodeToByteArray()

        // While locked, queuing only holds the URI without reading the file or touching the store.
        gatedAgent.queueIncoming(IncomingAgentPayload.UriLocation("content://shared"))
        advanceUntilIdle()
        assertEquals(0, reads, "file must not be read while queued behind the lock screen")
        assertEquals(AgentHandoffStep.Start(), gatedAgent.step.value)
        assertEquals(IncomingAgentPayload.UriLocation("content://shared"), gatedAgent.pendingIncoming.value)

        // Once unlocked, consuming reads the file and opens the preview without saving yet.
        assertTrue(gatedAgent.consumeIncoming())
        assertNull(gatedAgent.pendingIncoming.value)
        advanceUntilIdle()
        assertEquals(1, reads)
        val preview = assertIs<AgentHandoffStep.Preview>(gatedAgent.step.value)
        assertEquals(1, preview.plan.totalChanges)
        assertEquals(Money(500_000, pounds), dashboard.ui.value!!.netWorth, "nothing written before confirmation")

        // Cancelling leaves existing data untouched.
        gatedAgent.reset()
        assertEquals(AgentHandoffStep.Start(), gatedAgent.step.value)
        assertEquals(Money(500_000, pounds), dashboard.ui.value!!.netWorth)
    }

    @Test
    fun sharedJsonTextOpensPreviewOrReportsProblemsWithoutChangingData() = runTest(dispatcher) {
        core.run {
            record { data, today -> data.addSource("Current Account", CategoryId(1), jan, Money(500_000, pounds), today) }
        }
        advanceUntilIdle()

        // Bad shared text (e.g. a chat message) is refused cleanly.
        agent.queueIncoming(IncomingAgentPayload.Text("not json at all"))
        assertTrue(agent.consumeIncoming())
        advanceUntilIdle()
        assertIs<AgentHandoffStep.Problems>(agent.step.value)
        assertEquals(Money(500_000, pounds), dashboard.ui.value!!.netWorth)

        // Valid shared JSON opens preview and applies only on confirmation.
        agent.queueIncoming(
            IncomingAgentPayload.Text(
                """
                {
                  "kind": "fortuna.changes",
                  "schemaVersion": 1,
                  "values": [
                    { "account": "Current Account", "date": "2026-02-15", "value": "5750.00", "added": "750.00" }
                  ]
                }
                """.trimIndent(),
            ),
        )
        assertTrue(agent.consumeIncoming())
        advanceUntilIdle()
        assertIs<AgentHandoffStep.Preview>(agent.step.value)
        assertEquals(Money(500_000, pounds), dashboard.ui.value!!.netWorth)

        agent.confirm()
        advanceUntilIdle()
        assertEquals(AgentHandoffStep.Done(appliedChanges = 1), agent.step.value)
        assertEquals(Money(575_000, pounds), dashboard.ui.value!!.netWorth)
    }

    @Test
    fun importsMultiYearHistoricalBatchWithSequentialBackfillAdjustments() = runTest(dispatcher) {
        core.run {
            record { data, today -> data.addSource("Global ISA", CategoryId(2), LocalDate(2026, 1, 15), Money(1_000_000, pounds), today) }
        }
        advanceUntilIdle()

        val valuesJson = (1..12).joinToString(",\n") { m ->
            val month = m.toString().padStart(2, '0')
            val balance = 4000 + m * 450
            val added = if (m == 1) "0" else "400.00"
            """{ "account": "Global ISA", "date": "2025-$month-15", "value": "$balance.00", "added": "$added" }"""
        }
        val json = """
        {
          "kind": "fortuna.changes",
          "schemaVersion": 1,
          "values": [
            $valuesJson
          ]
        }
        """.trimIndent()
        files.saved["content://history-12m"] = json.encodeToByteArray()

        agent.fileChosen("content://history-12m")
        advanceUntilIdle()

        val preview = assertIs<AgentHandoffStep.Preview>(agent.step.value)
        assertEquals(12, preview.plan.values.size)
        // Jan 2026 opening (£10,000) minus Jan 2025 opening (£4,450) minus 11 * £400 (£4,400) = £1,150.
        val adjustments = preview.plan.values.mapNotNull { it.adjustment }
        assertEquals(1, adjustments.size)
        assertEquals(LocalDate(2026, 1, 15), adjustments.single().date)
        assertEquals(Money(115_000, pounds), adjustments.single().proposed)

        agent.confirm()
        advanceUntilIdle()

        assertEquals(AgentHandoffStep.Done(appliedChanges = 12), agent.step.value)
        val isa = core.dataset.value!!.sources.first { it.name == "Global ISA" }
        assertEquals(13, isa.snapshots.size)
        assertEquals(LocalDate(2025, 1, 15), isa.snapshots.earliest()!!.date)
        assertEquals(Money(115_000, pounds), isa.snapshots.on(LocalDate(2026, 1, 15))!!.amountAdded)
    }

    @Test
    fun backfillsAlreadyClosedAccountThroughAgentHandoff() = runTest(dispatcher) {
        core.run {
            record { data, today -> data.addSource("Old ISA", CategoryId(2), jan, Money(500_000, pounds), today) }
            record { data, today -> data.closeSource(data.sources.last().id, feb, today) }
        }
        advanceUntilIdle()

        val dec = LocalDate(2025, 12, 15)
        files.saved["content://closed-backfill"] = """
        {
          "kind": "fortuna.changes",
          "schemaVersion": 1,
          "values": [
            { "account": "Old ISA", "date": "2025-12-15", "value": "4000.00", "note": "Prior statement" }
          ]
        }
        """.trimIndent().encodeToByteArray()

        agent.fileChosen("content://closed-backfill")
        advanceUntilIdle()
        assertIs<AgentHandoffStep.Preview>(agent.step.value)

        agent.confirm()
        advanceUntilIdle()
        assertEquals(AgentHandoffStep.Done(appliedChanges = 1), agent.step.value)
        val old = core.dataset.value!!.sources.first { it.name == "Old ISA" }
        assertEquals(Status.ARCHIVED, old.status)
        assertEquals(listOf(dec, jan, feb), old.snapshots.map { it.date })
        assertEquals(Money(400_000, pounds), old.snapshots.on(dec)!!.value)
    }
}
