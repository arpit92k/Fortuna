package io.github.arpit92k.fortuna.core.agent

import io.github.arpit92k.fortuna.core.domain.CategoryKind
import io.github.arpit92k.fortuna.core.domain.Dataset
import io.github.arpit92k.fortuna.core.domain.Status
import io.github.arpit92k.fortuna.core.insights.history
import io.github.arpit92k.fortuna.core.insights.netWorthOn
import io.github.arpit92k.fortuna.core.rates.convert
import kotlinx.datetime.LocalDate
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

// File-based AI agent handoff (UF-20, step 34).
//
// Three versioned JSON documents let any AI agent work with Fortuna completely
// offline while keeping the encrypted store, PIN and recovery phrase untouched:
// 1. Structure export ("fortuna.structure"): names, categories, currencies,
//    tags and last-updated dates only — strictly zero amounts or rate figures.
// 2. Full snapshot export ("fortuna.snapshot"): opt-in unencrypted copy with
//    history, rates, tags, notes and exact calculated summaries for analysis.
// 3. Change request ("fortuna.changes"): proposed updates from an agent,
//    validated and applied atomically in AgentChanges.kt.

/** Schema version written and read by the agent handoff files. */
const val AGENT_SCHEMA_VERSION: Int = 1

const val AGENT_KIND_STRUCTURE: String = "fortuna.structure"
const val AGENT_KIND_SNAPSHOT: String = "fortuna.snapshot"
const val AGENT_KIND_CHANGES: String = "fortuna.changes"

@OptIn(ExperimentalSerializationApi::class)
internal val agentJson: Json = Json {
    prettyPrint = true
    explicitNulls = false
    encodeDefaults = true
}

/**
 * Exports a balance-free structure file (`fortuna.structure`) containing only
 * the base currency, categories, account names/categories/currencies/statuses/
 * last-updated dates, foreign currencies (with last rate date only), and the
 * user's tag list.
 *
 * Strictly zero monetary amounts, exchange rate figures or free-text notes are
 * ever included, so it is safe to hand to any AI assistant to help prepare
 * accurate updates without exposing wealth.
 */
fun Dataset.exportAgentStructure(): String {
    val base = checkNotNull(baseCurrency) { "Export needs the base currency, which setup chooses" }
    val foreignCodes = (sources.map { it.currency } + rates.keys)
        .filter { it != base }
        .distinct()
        .sortedBy { it.code }
    val dto = AgentStructureV1(
        kind = AGENT_KIND_STRUCTURE,
        schemaVersion = AGENT_SCHEMA_VERSION,
        baseCurrency = base.code,
        categories = categories.map { AgentCategoryDto(it.name, it.kind.toWire(), it.status.toWire()) },
        accounts = sources.map { source ->
            AgentStructureAccountDto(
                name = source.name,
                category = category(source.categoryId)?.name.orEmpty(),
                currency = source.currency.code,
                status = source.status.toWire(),
                firstDate = source.snapshots.earliest()?.date?.toString(),
                lastUpdated = source.snapshots.latest()?.date?.toString(),
            )
        },
        foreignCurrencies = foreignCodes.map { currency ->
            AgentForeignCurrencyDto(
                code = currency.code,
                earliestRateDate = rates[currency]?.earliest()?.date?.toString(),
                lastRateDate = rates[currency]?.latest()?.date?.toString(),
            )
        },
        tags = tags,
    )
    return agentJson.encodeToString(AgentStructureV1.serializer(), dto) + "\n"
}

/**
 * Exports an opt-in, unencrypted full readable JSON snapshot (`fortuna.snapshot`)
 * as of [today] for analysis by an AI agent. Includes exact calculated net worth
 * and per-account totals alongside raw history, rates, tags and notes.
 */
fun Dataset.exportAgentSnapshot(today: LocalDate): String {
    val base = checkNotNull(baseCurrency) { "Export needs the base currency, which setup chooses" }
    val worth = netWorthOn(today)
    val dto = AgentSnapshotV1(
        kind = AGENT_KIND_SNAPSHOT,
        schemaVersion = AGENT_SCHEMA_VERSION,
        asOf = today.toString(),
        baseCurrency = base.code,
        summary = AgentSummaryDto(
            netWorth = worth.total.toDecimalText(),
            assets = worth.assets.toDecimalText(),
            liabilities = worth.liabilities.toDecimalText(),
        ),
        categories = categories.map { AgentCategoryDto(it.name, it.kind.toWire(), it.status.toWire()) },
        tags = tags,
        accounts = sources.map { source ->
            val cat = category(source.categoryId)!!
            val sourceHistory = history(source.id)
            val latest = source.snapshots.latest()!!
            val valueInBase = if (source.currency == base) {
                null
            } else {
                rates[source.currency]?.latestOnOrBefore(today)?.value?.let { convert(latest.value.value, it) }
            }
            AgentSnapshotAccountDto(
                name = source.name,
                category = cat.name,
                kind = cat.kind.toWire(),
                currency = source.currency.code,
                status = source.status.toWire(),
                note = source.note,
                openingPrincipal = source.openingPrincipal?.toDecimalText(),
                lastUpdated = latest.date.toString(),
                currentValue = latest.value.value.toDecimalText(),
                currentValueInBase = valueInBase?.toDecimalText(),
                totalAdded = sourceHistory.totalAdded.toDecimalText(),
                totalGrowth = sourceHistory.totalGrowth.toDecimalText(),
                history = sourceHistory.entries.map { entry ->
                    AgentSnapshotEntryDto(
                        date = entry.date.toString(),
                        value = entry.value.toDecimalText(),
                        amountAdded = (entry.amountAdded ?: entry.value.let { io.github.arpit92k.fortuna.core.money.Money(0, it.currency) }).toDecimalText(),
                        change = entry.change?.toDecimalText(),
                        growth = entry.growth?.toDecimalText(),
                        note = entry.note,
                        tags = entry.tags.takeIf { it.isNotEmpty() },
                    )
                },
            )
        },
        rates = rates.entries.sortedBy { it.key.code }.map { (currency, history) ->
            AgentRateHistoryDto(
                currency = currency.code,
                history = history.map { (date, rate) ->
                    AgentRateEntryDto(
                        date = date.toString(),
                        unit = rate.unit.code,
                        quote = rate.quote.code,
                        rate = rate.toDecimalText(),
                    )
                },
            )
        },
    )
    return agentJson.encodeToString(AgentSnapshotV1.serializer(), dto) + "\n"
}

/**
 * Concise schema and example prompt an AI assistant can follow to produce a
 * valid Fortuna change-request file (`fortuna.changes`).
 */
val AGENT_SCHEMA_GUIDE: String = """
Fortuna AI change-request format (schemaVersion 1)

Output a single UTF-8 JSON file with "kind": "fortuna.changes" and "schemaVersion": 1.
Rules:
- Dates must be ISO calendar dates (YYYY-MM-DD) and not in the future.
- Amounts and rates must be plain decimal strings with a dot and no thousands separators (e.g. "10800.00", "-450.00", "0.78").
- Use exact account and category names from the structure file when updating existing ones.
- For assets, "added" is net deposits (deposits minus withdrawals). For liabilities (debts), "value" is positive (amount owed) and "added" is new borrowing minus repayments (negative for repayments).
- For closing an account, "movedOut" is optional (positive amount moved out or repaid; omit for the full balance, or "0" for a write-off).
- Every section ("categories", "rates", "accounts", "values") is optional, but include at least one change.

Historical & backdated imports:
- Any past date (up to today) is allowed in "accounts", "values" and "rates", so you can convert historical statements, spreadsheets or PDFs from any format into a single file.
- For a new account with historical data, put its earliest date in "accounts" ("action": "add") and all later dates in "values" (if older dates appear in "values", Fortuna promotes the earliest date as the opening balance).
- The earliest date of an account is its opening balance and must omit "added" (or set "added": "0"). When backdating earlier than an existing account's "firstDate", include historical "rates" on or before that earliest date for any foreign-currency account.
- Already-closed historical accounts can be imported in one file: "accounts" "add" on the opening date, historical "values" in between, and "accounts" "close" on the closing date. You can also backfill historical values strictly before the closing date ("lastUpdated") of an already-closed ("archived") account without reopening it.

Example:
$AGENT_GUIDE_EXAMPLE
""".trimIndent() + "\n"

internal const val AGENT_GUIDE_EXAMPLE: String = """{
  "kind": "fortuna.changes",
  "schemaVersion": 1,
  "categories": [
    { "action": "add", "name": "Crypto", "kind": "asset" }
  ],
  "rates": [
    { "date": "2026-04-15", "unit": "USD", "quote": "GBP", "rate": "0.78" }
  ],
  "accounts": [
    {
      "action": "add",
      "name": "Bitcoin Wallet",
      "category": "Crypto",
      "currency": "USD",
      "date": "2026-04-15",
      "value": "2500.00",
      "openingPrincipal": "2000.00",
      "note": "Hardware wallet"
    }
  ],
  "values": [
    {
      "account": "Current Account",
      "date": "2026-04-15",
      "value": "9100.00",
      "added": "3650.00",
      "note": "Annual bonus",
      "tags": ["Bonus"]
    }
  ]
}"""

// ---- Private serialization DTOs (schema version 1) ----

@Serializable
private class AgentStructureV1(
    val kind: String,
    val schemaVersion: Int,
    val baseCurrency: String,
    val categories: List<AgentCategoryDto>,
    val accounts: List<AgentStructureAccountDto>,
    val foreignCurrencies: List<AgentForeignCurrencyDto>,
    val tags: List<String>,
)

@Serializable
private class AgentCategoryDto(
    val name: String,
    val kind: AgentCategoryKindWire,
    val status: AgentStatusWire,
)

@Serializable
private class AgentStructureAccountDto(
    val name: String,
    val category: String,
    val currency: String,
    val status: AgentStatusWire,
    val firstDate: String?,
    val lastUpdated: String?,
)

@Serializable
private class AgentForeignCurrencyDto(
    val code: String,
    val earliestRateDate: String?,
    val lastRateDate: String?,
)

@Serializable
private class AgentSnapshotV1(
    val kind: String,
    val schemaVersion: Int,
    val asOf: String,
    val baseCurrency: String,
    val summary: AgentSummaryDto,
    val categories: List<AgentCategoryDto>,
    val tags: List<String>,
    val accounts: List<AgentSnapshotAccountDto>,
    val rates: List<AgentRateHistoryDto>,
)

@Serializable
private class AgentSummaryDto(
    val netWorth: String,
    val assets: String,
    val liabilities: String,
)

@Serializable
private class AgentSnapshotAccountDto(
    val name: String,
    val category: String,
    val kind: AgentCategoryKindWire,
    val currency: String,
    val status: AgentStatusWire,
    val note: String?,
    val openingPrincipal: String?,
    val lastUpdated: String,
    val currentValue: String,
    val currentValueInBase: String?,
    val totalAdded: String,
    val totalGrowth: String,
    val history: List<AgentSnapshotEntryDto>,
)

@Serializable
private class AgentSnapshotEntryDto(
    val date: String,
    val value: String,
    val amountAdded: String,
    val change: String?,
    val growth: String?,
    val note: String?,
    val tags: List<String>?,
)

@Serializable
private class AgentRateHistoryDto(
    val currency: String,
    val history: List<AgentRateEntryDto>,
)

@Serializable
private class AgentRateEntryDto(
    val date: String,
    val unit: String,
    val quote: String,
    val rate: String,
)

@Serializable
private enum class AgentCategoryKindWire {
    @SerialName("asset") ASSET,
    @SerialName("liability") LIABILITY,
}

@Serializable
private enum class AgentStatusWire {
    @SerialName("active") ACTIVE,
    @SerialName("archived") ARCHIVED,
}

private fun CategoryKind.toWire(): AgentCategoryKindWire = when (this) {
    CategoryKind.ASSET -> AgentCategoryKindWire.ASSET
    CategoryKind.LIABILITY -> AgentCategoryKindWire.LIABILITY
}

private fun Status.toWire(): AgentStatusWire = when (this) {
    Status.ACTIVE -> AgentStatusWire.ACTIVE
    Status.ARCHIVED -> AgentStatusWire.ARCHIVED
}
