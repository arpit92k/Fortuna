package io.github.arpit92k.fortuna.core.agent

import io.github.arpit92k.fortuna.core.dated.DatedValues
import io.github.arpit92k.fortuna.core.domain.Category
import io.github.arpit92k.fortuna.core.domain.CategoryId
import io.github.arpit92k.fortuna.core.domain.CategoryKind
import io.github.arpit92k.fortuna.core.domain.Dataset
import io.github.arpit92k.fortuna.core.domain.Snapshot
import io.github.arpit92k.fortuna.core.domain.Source
import io.github.arpit92k.fortuna.core.domain.SourceId
import io.github.arpit92k.fortuna.core.domain.Status
import io.github.arpit92k.fortuna.core.money.Currency
import io.github.arpit92k.fortuna.core.money.Money
import io.github.arpit92k.fortuna.core.money.MoneyParseResult
import io.github.arpit92k.fortuna.core.rates.Rate
import io.github.arpit92k.fortuna.core.rates.RateParseResult
import io.github.arpit92k.fortuna.core.recording.NextAdjustment
import io.github.arpit92k.fortuna.core.recording.RecordingError
import io.github.arpit92k.fortuna.core.recording.RecordingResult
import io.github.arpit92k.fortuna.core.recording.addCategory
import io.github.arpit92k.fortuna.core.recording.addSnapshot
import io.github.arpit92k.fortuna.core.recording.addSource
import io.github.arpit92k.fortuna.core.recording.closeSource
import io.github.arpit92k.fortuna.core.recording.editSnapshot
import io.github.arpit92k.fortuna.core.recording.insertAdjustment
import io.github.arpit92k.fortuna.core.recording.insertSnapshot
import io.github.arpit92k.fortuna.core.recording.recordRate
import io.github.arpit92k.fortuna.core.recording.renameCategory
import io.github.arpit92k.fortuna.core.recording.reopenSource
import kotlinx.datetime.LocalDate
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

// Validating and applying a change-request file ("fortuna.changes", UF-20).
// Two phases, matching spreadsheet import (step 31): checkAgentChanges reads
// and validates everything without touching the dataset, returning either a
// previewable plan or every problem named by section and 1-based item index.
// applyAgentChanges then runs every action through the core recording rules
// in dependency order, completely or not at all.

private val strictJson = Json {
    ignoreUnknownKeys = false
}

/** One planned category change from an agent file. */
sealed interface PlannedCategoryChange {
    val index: Int

    data class Add(override val index: Int, val name: String, val kind: CategoryKind) : PlannedCategoryChange

    data class Rename(override val index: Int, val from: String, val to: String) : PlannedCategoryChange
}

/** One planned exchange rate entry from an agent file. */
data class PlannedRateChange(
    val index: Int,
    val currency: Currency,
    val date: LocalDate,
    val rate: Rate,
)

/** One planned account lifecycle change from an agent file. */
sealed interface PlannedAccountChange {
    val index: Int
    val name: String

    data class Add(
        override val index: Int,
        override val name: String,
        val category: String,
        val currency: Currency,
        val date: LocalDate,
        val value: Money,
        val openingPrincipal: Money? = null,
        val note: String? = null,
        val tags: List<String> = emptyList(),
    ) : PlannedAccountChange

    data class Close(
        override val index: Int,
        override val name: String,
        val date: LocalDate,
        /** Positive amount moved out or repaid; null means the full latest balance. */
        val movedOut: Money? = null,
        val note: String? = null,
        val tags: List<String> = emptyList(),
    ) : PlannedAccountChange

    data class Reopen(
        override val index: Int,
        override val name: String,
    ) : PlannedAccountChange
}

/** One planned snapshot value entry from an agent file. */
data class PlannedValueChange(
    val index: Int,
    val account: String,
    val date: LocalDate,
    val value: Money,
    val added: Money,
    val note: String? = null,
    val tags: List<String> = emptyList(),
    /** True when the account already has a value on [date] (replaced or skipped per user choice). */
    val conflict: Boolean = false,
    /** If inserted before a later snapshot on an existing account, what that later snapshot's added becomes. */
    val adjustment: NextAdjustment? = null,
)

/** What applying a change-request file will do, and any user decisions needed first. */
data class AgentChangePlan(
    val categories: List<PlannedCategoryChange>,
    val rates: List<PlannedRateChange>,
    val accounts: List<PlannedAccountChange>,
    val values: List<PlannedValueChange>,
    /** Value entries on dates that already have a snapshot. */
    val conflicts: List<PlannedValueChange>,
    /** Foreign currencies still missing a rate early enough, and the earliest date each needs one by. */
    val ratesNeeded: Map<Currency, LocalDate>,
) {
    val totalChanges: Int get() = categories.size + rates.size + accounts.size + values.size
}

/** Why an agent change-request file, or one item in it, was not accepted. */
sealed interface AgentChangeProblem {
    data object BaseCurrencyNotChosen : AgentChangeProblem

    data class InvalidJson(val detail: String) : AgentChangeProblem

    data object MissingEnvelope : AgentChangeProblem

    data class WrongKind(val found: String) : AgentChangeProblem

    data class UnsupportedSchemaVersion(val version: Int) : AgentChangeProblem

    data object EmptyChanges : AgentChangeProblem

    data class UnknownAction(val section: String, val index: Int, val action: String) : AgentChangeProblem

    data class BlankField(val section: String, val index: Int, val field: String) : AgentChangeProblem

    data class BadDate(val section: String, val index: Int, val text: String) : AgentChangeProblem

    data class DateInFuture(val section: String, val index: Int, val date: LocalDate) : AgentChangeProblem

    data class UnknownCurrency(val section: String, val index: Int, val text: String) : AgentChangeProblem

    data class BadAmount(val section: String, val index: Int, val field: String, val text: String) : AgentChangeProblem

    data class BadRate(val index: Int, val text: String) : AgentChangeProblem

    data class WrongRateCurrencies(val index: Int, val unit: Currency, val quote: Currency) : AgentChangeProblem

    data class UnknownCategoryKind(val index: Int, val text: String) : AgentChangeProblem

    data class UnknownCategory(val section: String, val index: Int, val name: String) : AgentChangeProblem

    data class CategoryArchived(val section: String, val index: Int, val name: String) : AgentChangeProblem

    data class NameInUse(val section: String, val index: Int, val name: String) : AgentChangeProblem

    data class UnknownAccount(val section: String, val index: Int, val name: String) : AgentChangeProblem

    data class AccountClosed(val section: String, val index: Int, val name: String) : AgentChangeProblem

    data class AccountAlreadyOpen(val index: Int, val name: String) : AgentChangeProblem

    data class DuplicateDate(val index: Int, val account: String, val date: LocalDate) : AgentChangeProblem

    data class OpeningHasAdded(val index: Int, val account: String) : AgentChangeProblem

    data class CloseNotAfterLatest(val index: Int, val account: String, val latest: LocalDate) : AgentChangeProblem
}

/** Outcome of reading and validating a `fortuna.changes` file. */
sealed interface AgentChangeCheck {
    data class Ready(val plan: AgentChangePlan) : AgentChangeCheck

    data class Problems(val problems: List<AgentChangeProblem>) : AgentChangeCheck
}

/**
 * Reads and validates [text], an AI agent change-request file, against [this]
 * dataset on [today]. Nothing is changed.
 */
fun Dataset.checkAgentChanges(text: String, today: LocalDate): AgentChangeCheck {
    val base = baseCurrency ?: return AgentChangeCheck.Problems(listOf(AgentChangeProblem.BaseCurrencyNotChosen))
    val clean = text.removePrefix("\uFEFF").trim()
    val root = try {
        strictJson.parseToJsonElement(clean).jsonObject
    } catch (e: Exception) {
        return AgentChangeCheck.Problems(listOf(AgentChangeProblem.InvalidJson(e.message ?: "Not a JSON object")))
    }
    val kind = root["kind"]?.let { runCatching { it.jsonPrimitive.contentOrNull }.getOrNull() }
    val version = root["schemaVersion"]?.let { runCatching { it.jsonPrimitive.intOrNull }.getOrNull() }
    if (kind == null || version == null) {
        return AgentChangeCheck.Problems(listOf(AgentChangeProblem.MissingEnvelope))
    }
    if (kind != AGENT_KIND_CHANGES) {
        return AgentChangeCheck.Problems(listOf(AgentChangeProblem.WrongKind(kind)))
    }
    if (version != AGENT_SCHEMA_VERSION) {
        return AgentChangeCheck.Problems(listOf(AgentChangeProblem.UnsupportedSchemaVersion(version)))
    }
    val dto = try {
        strictJson.decodeFromJsonElement(AgentChangesV1.serializer(), root)
    } catch (e: SerializationException) {
        return AgentChangeCheck.Problems(listOf(AgentChangeProblem.InvalidJson(e.message ?: "Invalid change-request format")))
    } catch (e: IllegalArgumentException) {
        return AgentChangeCheck.Problems(listOf(AgentChangeProblem.InvalidJson(e.message ?: "Invalid change-request format")))
    }

    val problems = mutableListOf<AgentChangeProblem>()
    val plannedCategories = mutableListOf<PlannedCategoryChange>()
    val plannedRates = mutableListOf<PlannedRateChange>()
    val plannedAccounts = mutableListOf<PlannedAccountChange>()
    val plannedValues = mutableListOf<PlannedValueChange>()
    val conflicts = mutableListOf<PlannedValueChange>()
    val ratesNeeded = linkedMapOf<Currency, LocalDate>()

    // 1. Categories
    val virtualCategories = categories.map { VirtualCategory(it.name, it.kind, it.status) }.toMutableList()
    dto.categories.forEachIndexed { i, item ->
        val idx = i + 1
        when (item.action.trim().lowercase()) {
            "add" -> {
                val name = item.name?.trim().orEmpty()
                if (name.isEmpty()) {
                    problems += AgentChangeProblem.BlankField("categories", idx, "name")
                    return@forEachIndexed
                }
                val kindParsed = parseCategoryKind(item.kind) ?: run {
                    problems += AgentChangeProblem.UnknownCategoryKind(idx, item.kind.orEmpty())
                    return@forEachIndexed
                }
                if (virtualCategories.any { it.status == Status.ACTIVE && it.name.equals(name, ignoreCase = true) }) {
                    problems += AgentChangeProblem.NameInUse("categories", idx, name)
                    return@forEachIndexed
                }
                virtualCategories += VirtualCategory(name, kindParsed, Status.ACTIVE)
                plannedCategories += PlannedCategoryChange.Add(idx, name, kindParsed)
            }
            "rename" -> {
                val from = item.from?.trim().orEmpty()
                val to = item.to?.trim().orEmpty()
                if (from.isEmpty()) {
                    problems += AgentChangeProblem.BlankField("categories", idx, "from")
                    return@forEachIndexed
                }
                if (to.isEmpty()) {
                    problems += AgentChangeProblem.BlankField("categories", idx, "to")
                    return@forEachIndexed
                }
                val target = virtualCategories.firstOrNull { it.status == Status.ACTIVE && it.name.equals(from, ignoreCase = true) }
                    ?: virtualCategories.firstOrNull { it.name.equals(from, ignoreCase = true) }
                if (target == null) {
                    problems += AgentChangeProblem.UnknownCategory("categories", idx, from)
                    return@forEachIndexed
                }
                if (target.status == Status.ACTIVE &&
                    virtualCategories.any { it !== target && it.status == Status.ACTIVE && it.name.equals(to, ignoreCase = true) }
                ) {
                    problems += AgentChangeProblem.NameInUse("categories", idx, to)
                    return@forEachIndexed
                }
                target.name = to
                plannedCategories += PlannedCategoryChange.Rename(idx, from, to)
            }
            else -> problems += AgentChangeProblem.UnknownAction("categories", idx, item.action)
        }
    }

    // 2. Rates
    val virtualRateDates = mutableMapOf<Currency, MutableSet<LocalDate>>()
    rates.forEach { (currency, history) ->
        virtualRateDates[currency] = history.map { it.date }.toMutableSet()
    }
    dto.rates.forEachIndexed { i, item ->
        val idx = i + 1
        val date = parseIsoDate(item.date) ?: run {
            problems += AgentChangeProblem.BadDate("rates", idx, item.date)
            return@forEachIndexed
        }
        if (date > today) {
            problems += AgentChangeProblem.DateInFuture("rates", idx, date)
            return@forEachIndexed
        }
        val unit = Currency.forCode(item.unit.trim().uppercase()) ?: run {
            problems += AgentChangeProblem.UnknownCurrency("rates", idx, item.unit)
            return@forEachIndexed
        }
        val quote = Currency.forCode(item.quote.trim().uppercase()) ?: run {
            problems += AgentChangeProblem.UnknownCurrency("rates", idx, item.quote)
            return@forEachIndexed
        }
        val explicitCurrency = item.currency?.trim()?.takeIf { it.isNotEmpty() }?.let { code ->
            Currency.forCode(code.uppercase()) ?: run {
                problems += AgentChangeProblem.UnknownCurrency("rates", idx, code)
                return@forEachIndexed
            }
        }
        val foreign = when {
            unit == quote -> null
            unit == base -> quote
            quote == base -> unit
            else -> null
        }
        if (foreign == null || (explicitCurrency != null && explicitCurrency != foreign)) {
            problems += AgentChangeProblem.WrongRateCurrencies(idx, unit, quote)
            return@forEachIndexed
        }
        val parsedRate = when (val res = Rate.parse(item.rate.trim(), unit, quote)) {
            is RateParseResult.Success -> res.rate
            is RateParseResult.Failure -> {
                problems += AgentChangeProblem.BadRate(idx, item.rate)
                return@forEachIndexed
            }
        }
        virtualRateDates.getOrPut(foreign) { mutableSetOf() } += date
        plannedRates += PlannedRateChange(idx, foreign, date, parsedRate)
    }

    fun needRate(currency: Currency, date: LocalDate) {
        if (currency == base) return
        val existingDates = virtualRateDates[currency].orEmpty()
        if (existingDates.any { it <= date }) return
        ratesNeeded[currency] = minOf(ratesNeeded[currency] ?: date, date)
    }

    // 3. Accounts (reopen & add now; close deferred until after values)
    val virtualAccounts = sources.map { source ->
        VirtualAccount(
            name = source.name,
            currency = source.currency,
            status = source.status,
            existingId = source.id,
            existingDates = source.snapshots.map { it.date }.toSet(),
            openingDate = source.snapshots.earliest()!!.date,
            latestDate = source.snapshots.latest()!!.date,
        )
    }.toMutableList()
    val deferredCloses = mutableListOf<Pair<Int, AgentAccountItemDto>>()

    dto.accounts.forEachIndexed { i, item ->
        val idx = i + 1
        when (item.action.trim().lowercase()) {
            "reopen" -> {
                val name = item.name.trim()
                if (name.isEmpty()) {
                    problems += AgentChangeProblem.BlankField("accounts", idx, "name")
                    return@forEachIndexed
                }
                val active = virtualAccounts.firstOrNull { it.status == Status.ACTIVE && it.name.equals(name, ignoreCase = true) }
                val closed = virtualAccounts.lastOrNull { it.status == Status.ARCHIVED && it.name.equals(name, ignoreCase = true) }
                when {
                    closed == null && active != null -> problems += AgentChangeProblem.AccountAlreadyOpen(idx, active.name)
                    closed == null -> problems += AgentChangeProblem.UnknownAccount("accounts", idx, name)
                    active != null -> problems += AgentChangeProblem.NameInUse("accounts", idx, active.name)
                    else -> {
                        closed.status = Status.ACTIVE
                        plannedAccounts += PlannedAccountChange.Reopen(idx, closed.name)
                    }
                }
            }
            "add" -> {
                val name = item.name.trim()
                if (name.isEmpty()) {
                    problems += AgentChangeProblem.BlankField("accounts", idx, "name")
                    return@forEachIndexed
                }
                if (virtualAccounts.any { it.status == Status.ACTIVE && it.name.equals(name, ignoreCase = true) }) {
                    problems += AgentChangeProblem.NameInUse("accounts", idx, name)
                    return@forEachIndexed
                }
                val catName = item.category?.trim().orEmpty()
                if (catName.isEmpty()) {
                    problems += AgentChangeProblem.BlankField("accounts", idx, "category")
                    return@forEachIndexed
                }
                val category = virtualCategories.firstOrNull { it.status == Status.ACTIVE && it.name.equals(catName, ignoreCase = true) }
                    ?: virtualCategories.firstOrNull { it.name.equals(catName, ignoreCase = true) }
                when {
                    category == null -> {
                        problems += AgentChangeProblem.UnknownCategory("accounts", idx, catName)
                        return@forEachIndexed
                    }
                    category.status != Status.ACTIVE -> {
                        problems += AgentChangeProblem.CategoryArchived("accounts", idx, category.name)
                        return@forEachIndexed
                    }
                }
                val currency = item.currency?.trim()?.takeIf { it.isNotEmpty() }?.let { code ->
                    Currency.forCode(code.uppercase()) ?: run {
                        problems += AgentChangeProblem.UnknownCurrency("accounts", idx, code)
                        return@forEachIndexed
                    }
                } ?: base
                val dateText = item.date?.trim().orEmpty()
                val date = parseIsoDate(dateText) ?: run {
                    problems += AgentChangeProblem.BadDate("accounts", idx, dateText)
                    return@forEachIndexed
                }
                if (date > today) {
                    problems += AgentChangeProblem.DateInFuture("accounts", idx, date)
                    return@forEachIndexed
                }
                val valueText = item.value?.trim().orEmpty()
                val value = parseAmount(valueText, currency) ?: run {
                    problems += AgentChangeProblem.BadAmount("accounts", idx, "value", valueText)
                    return@forEachIndexed
                }
                val principal = item.openingPrincipal?.trim()?.takeIf { it.isNotEmpty() }?.let { pText ->
                    parseAmount(pText, currency) ?: run {
                        problems += AgentChangeProblem.BadAmount("accounts", idx, "openingPrincipal", pText)
                        return@forEachIndexed
                    }
                }
                needRate(currency, date)
                val addedAcc = VirtualAccount(
                    name = name,
                    currency = currency,
                    status = Status.ACTIVE,
                    existingId = null,
                    existingDates = emptySet(),
                    openingDate = date,
                    latestDate = date,
                )
                addedAcc.fileDates += date
                virtualAccounts += addedAcc
                plannedAccounts += PlannedAccountChange.Add(
                    index = idx,
                    name = name,
                    category = category.name,
                    currency = currency,
                    date = date,
                    value = value,
                    openingPrincipal = principal,
                    note = item.note?.trim()?.takeIf { it.isNotEmpty() },
                    tags = item.tags.mapNotNull { it.trim().takeIf { t -> t.isNotEmpty() } },
                )
            }
            "close" -> deferredCloses += idx to item
            else -> problems += AgentChangeProblem.UnknownAction("accounts", idx, item.action)
        }
    }

    // 4. Values (validated chronologically per account so out-of-order backfills resolve cleanly)
    data class IndexedValue(val index: Int, val acc: VirtualAccount, val date: LocalDate, val value: Money, val added: Money, val note: String?, val tags: List<String>)
    val parsedValues = mutableListOf<IndexedValue>()
    dto.values.forEachIndexed { i, item ->
        val idx = i + 1
        val accountName = item.account.trim()
        if (accountName.isEmpty()) {
            problems += AgentChangeProblem.BlankField("values", idx, "account")
            return@forEachIndexed
        }
        val acc = virtualAccounts.firstOrNull { it.status == Status.ACTIVE && it.name.equals(accountName, ignoreCase = true) }
            ?: virtualAccounts.lastOrNull { it.name.equals(accountName, ignoreCase = true) }
        if (acc == null) {
            problems += AgentChangeProblem.UnknownAccount("values", idx, accountName)
            return@forEachIndexed
        }
        val date = parseIsoDate(item.date.trim()) ?: run {
            problems += AgentChangeProblem.BadDate("values", idx, item.date)
            return@forEachIndexed
        }
        if (date > today) {
            problems += AgentChangeProblem.DateInFuture("values", idx, date)
            return@forEachIndexed
        }
        // Closed accounts accept historical backfills strictly before their closing date without reopening.
        if (acc.status != Status.ACTIVE && date >= acc.latestDate) {
            problems += AgentChangeProblem.AccountClosed("values", idx, acc.name)
            return@forEachIndexed
        }
        val value = parseAmount(item.value.trim(), acc.currency) ?: run {
            problems += AgentChangeProblem.BadAmount("values", idx, "value", item.value)
            return@forEachIndexed
        }
        val addedText = item.added?.trim().orEmpty()
        val added = if (addedText.isEmpty()) {
            Money(0, acc.currency)
        } else {
            parseAmount(addedText, acc.currency) ?: run {
                problems += AgentChangeProblem.BadAmount("values", idx, "added", addedText)
                return@forEachIndexed
            }
        }
        parsedValues += IndexedValue(
            index = idx,
            acc = acc,
            date = date,
            value = value,
            added = added,
            note = item.note?.trim()?.takeIf { it.isNotEmpty() },
            tags = item.tags.mapNotNull { it.trim().takeIf { t -> t.isNotEmpty() } },
        )
    }

    for ((_, group) in parsedValues.groupBy { it.acc }) {
        val sorted = group.sortedWith(compareBy({ it.date }, { it.index }))
        val acc = sorted.first().acc
        // Effective opening date after considering all values in the file for this account.
        val earliestInFile = sorted.first().date
        val effectiveOpening = minOf(acc.openingDate, earliestInFile)

        // Check for duplicate dates or opening-with-added first.
        val validEntries = mutableListOf<IndexedValue>()
        for (entry in sorted) {
            if (!acc.fileDates.add(entry.date)) {
                problems += AgentChangeProblem.DuplicateDate(entry.index, acc.name, entry.date)
                continue
            }
            val isOpening = entry.date == effectiveOpening
            if (isOpening && entry.added.minorUnits != 0L) {
                problems += AgentChangeProblem.OpeningHasAdded(entry.index, acc.name)
                continue
            }
            if (entry.date < acc.openingDate) {
                needRate(acc.currency, entry.date)
            }
            validEntries += entry
        }

        // If a brand-new account was listed in "accounts" with a later date and older
        // historical values appear in "values", promote the earliest value as the true
        // opening snapshot so history applies cleanly in chronological order.
        val existingAddIdx = if (acc.existingId == null) {
            plannedAccounts.indexOfFirst { it is PlannedAccountChange.Add && it.name.equals(acc.name, ignoreCase = true) }
        } else {
            -1
        }
        val normalizedEntries: List<IndexedValue> = if (existingAddIdx >= 0 && validEntries.isNotEmpty()) {
            val originalAdd = plannedAccounts[existingAddIdx] as PlannedAccountChange.Add
            val earliest = validEntries.first()
            if (earliest.date < originalAdd.date) {
                plannedAccounts[existingAddIdx] = originalAdd.copy(
                    date = earliest.date,
                    value = earliest.value,
                    openingPrincipal = null,
                    note = earliest.note ?: originalAdd.note,
                    tags = earliest.tags,
                )
                val demoted = IndexedValue(
                    index = originalAdd.index,
                    acc = acc,
                    date = originalAdd.date,
                    value = originalAdd.value,
                    added = Money(0, acc.currency),
                    note = originalAdd.note,
                    tags = originalAdd.tags,
                )
                (validEntries.drop(1) + demoted).sortedWith(compareBy({ it.date }, { it.index }))
            } else {
                validEntries
            }
        } else {
            validEntries
        }

        // Simulate backfills sequentially against the existing account's snapshots so
        // previewed NextAdjustments match applyAgentChanges exactly even across multi-date backfills.
        val sim = acc.existingId?.let { id ->
            source(id)?.let { SimulatedHistory(it.snapshots, it.openingPrincipal) }
        }
        val accountPlanned = mutableListOf<PlannedValueChange>()
        for (entry in normalizedEntries) {
            val isConflict = entry.date in acc.existingDates
            val adjustment = if (sim != null && !isConflict && entry.date < acc.latestDate) {
                sim.previewAndInsert(entry.date, entry.value, entry.added)
            } else {
                null
            }
            acc.openingDate = minOf(acc.openingDate, entry.date)
            acc.latestDate = maxOf(acc.latestDate, entry.date)
            val planned = PlannedValueChange(
                index = entry.index,
                account = acc.name,
                date = entry.date,
                value = entry.value,
                added = entry.added,
                note = entry.note,
                tags = entry.tags,
                conflict = isConflict,
                adjustment = adjustment,
            )
            accountPlanned += planned
            if (isConflict) conflicts += planned
        }
        // When multiple backfilled entries adjust the same later existing date, keep only the
        // final cumulative adjustment on the last entry that touched that date so preview never
        // shows intermediate, superseded amounts.
        val lastByAdjustedDate = mutableMapOf<LocalDate, Int>()
        accountPlanned.forEachIndexed { i, p -> p.adjustment?.let { lastByAdjustedDate[it.date] = i } }
        accountPlanned.forEachIndexed { i, p ->
            val adj = p.adjustment
            plannedValues += if (adj != null && lastByAdjustedDate[adj.date] != i) p.copy(adjustment = null) else p
        }
    }

    // 5. Deferred account closures
    for ((idx, item) in deferredCloses) {
        val name = item.name.trim()
        if (name.isEmpty()) {
            problems += AgentChangeProblem.BlankField("accounts", idx, "name")
            continue
        }
        val acc = virtualAccounts.firstOrNull { it.status == Status.ACTIVE && it.name.equals(name, ignoreCase = true) }
            ?: virtualAccounts.lastOrNull { it.name.equals(name, ignoreCase = true) }
        when {
            acc == null -> {
                problems += AgentChangeProblem.UnknownAccount("accounts", idx, name)
                continue
            }
            acc.status != Status.ACTIVE -> {
                problems += AgentChangeProblem.AccountClosed("accounts", idx, acc.name)
                continue
            }
        }
        val dateText = item.date?.trim().orEmpty()
        val date = parseIsoDate(dateText) ?: run {
            problems += AgentChangeProblem.BadDate("accounts", idx, dateText)
            continue
        }
        if (date > today) {
            problems += AgentChangeProblem.DateInFuture("accounts", idx, date)
            continue
        }
        if (date <= acc.latestDate) {
            problems += AgentChangeProblem.CloseNotAfterLatest(idx, acc.name, acc.latestDate)
            continue
        }
        val movedOut = item.movedOut?.trim()?.takeIf { it.isNotEmpty() }?.let { mText ->
            parseAmount(mText, acc.currency) ?: run {
                problems += AgentChangeProblem.BadAmount("accounts", idx, "movedOut", mText)
                continue
            }
        }
        acc.status = Status.ARCHIVED
        plannedAccounts += PlannedAccountChange.Close(
            index = idx,
            name = acc.name,
            date = date,
            movedOut = movedOut,
            note = item.note?.trim()?.takeIf { it.isNotEmpty() },
            tags = item.tags.mapNotNull { it.trim().takeIf { t -> t.isNotEmpty() } },
        )
    }

    if (problems.isNotEmpty()) return AgentChangeCheck.Problems(problems)
    val plan = AgentChangePlan(
        categories = plannedCategories,
        rates = plannedRates,
        accounts = plannedAccounts.sortedBy { it.index },
        values = plannedValues.sortedWith(compareBy({ it.account.lowercase() }, { it.date }, { it.index })),
        conflicts = conflicts.sortedBy { it.index },
        ratesNeeded = ratesNeeded,
    )
    if (plan.totalChanges == 0) return AgentChangeCheck.Problems(listOf(AgentChangeProblem.EmptyChanges))
    return AgentChangeCheck.Ready(plan)
}

/**
 * Applies [plan] atomically through the core recording rules: supplied missing
 * rates, file rates, categories, account additions/reopenings, values (in date
 * order per account; existing dates replaced when [replace] and skipped
 * otherwise), and account closures. Any broken rule refuses the whole batch
 * and leaves [this] dataset untouched.
 */
fun Dataset.applyAgentChanges(
    plan: AgentChangePlan,
    suppliedRates: Map<Currency, Rate> = emptyMap(),
    replace: Boolean = false,
    today: LocalDate,
): RecordingResult {
    var data = this

    // 1. Supplied missing rates
    for ((currency, date) in plan.ratesNeeded) {
        val rate = suppliedRates[currency] ?: return RecordingResult.Failure(RecordingError.RateNeeded(currency, date))
        data = when (val res = data.recordRate(currency, date, rate, today)) {
            is RecordingResult.Success -> res.dataset
            is RecordingResult.Failure -> return res
        }
    }

    // 2. Rates from the file
    for (entry in plan.rates) {
        data = when (val res = data.recordRate(entry.currency, entry.date, entry.rate, today)) {
            is RecordingResult.Success -> res.dataset
            is RecordingResult.Failure -> return res
        }
    }

    // 3. Categories
    for (entry in plan.categories) {
        val res = when (entry) {
            is PlannedCategoryChange.Add -> data.addCategory(entry.name, entry.kind)
            is PlannedCategoryChange.Rename -> {
                val target = data.findCategory(entry.from)
                    ?: return RecordingResult.Failure(RecordingError.NoSuchCategory(CategoryId(-1)))
                data.renameCategory(target.id, entry.to)
            }
        }
        data = when (res) {
            is RecordingResult.Success -> res.dataset
            is RecordingResult.Failure -> return res
        }
    }

    // 4. Account reopenings & additions
    for (entry in plan.accounts) {
        val res = when (entry) {
            is PlannedAccountChange.Reopen -> {
                val target = data.sources.lastOrNull { it.status == Status.ARCHIVED && it.name.equals(entry.name, ignoreCase = true) }
                    ?: return RecordingResult.Failure(RecordingError.NoSuchSource(SourceId(-1)))
                data.reopenSource(target.id)
            }
            is PlannedAccountChange.Add -> {
                val cat = data.categories.firstOrNull { it.status == Status.ACTIVE && it.name.equals(entry.category, ignoreCase = true) }
                    ?: return RecordingResult.Failure(RecordingError.NoSuchCategory(CategoryId(-1)))
                val added = data.addSource(
                    name = entry.name,
                    categoryId = cat.id,
                    openingDate = entry.date,
                    openingValue = entry.value,
                    today = today,
                    note = entry.note,
                    openingPrincipal = entry.openingPrincipal,
                )
                if (added is RecordingResult.Success && entry.tags.isNotEmpty()) {
                    val created = added.dataset.sources.last()
                    added.dataset.editSnapshot(
                        created.id,
                        entry.date,
                        entry.value,
                        Money(0, created.currency),
                        note = entry.note,
                        tags = entry.tags,
                    )
                } else {
                    added
                }
            }
            is PlannedAccountChange.Close -> continue
        }
        data = when (res) {
            is RecordingResult.Success -> res.dataset
            is RecordingResult.Failure -> return res
        }
    }

    // 5. Values (already sorted by account and date)
    for (entry in plan.values) {
        val source = data.activeSource(entry.account) ?: data.archivedSource(entry.account)
            ?: return RecordingResult.Failure(RecordingError.NoSuchSource(SourceId(-1)))
        val existing = source.snapshots.on(entry.date)
        val openingDate = source.snapshots.earliest()!!.date
        val latestDate = source.snapshots.latest()!!.date
        val res = when {
            existing != null -> if (replace) {
                val added = if (entry.date == openingDate) Money(0, source.currency) else entry.added
                data.editSnapshot(source.id, entry.date, entry.value, added, note = entry.note, tags = entry.tags)
            } else {
                continue
            }
            entry.date > latestDate -> data.addSnapshot(
                source.id,
                entry.date,
                entry.value,
                entry.added,
                today,
                note = entry.note,
                tags = entry.tags,
            )
            else -> {
                val added = if (entry.date < openingDate) Money(0, source.currency) else entry.added
                data.insertSnapshot(
                    source.id,
                    entry.date,
                    entry.value,
                    added,
                    today,
                    note = entry.note,
                    tags = entry.tags,
                )
            }
        }
        data = when (res) {
            is RecordingResult.Success -> res.dataset
            is RecordingResult.Failure -> return res
        }
    }

    // 6. Account closures
    for (entry in plan.accounts) {
        if (entry !is PlannedAccountChange.Close) continue
        val source = data.activeSource(entry.name)
            ?: return RecordingResult.Failure(RecordingError.NoSuchSource(SourceId(-1)))
        data = when (val res = data.closeSource(
            id = source.id,
            date = entry.date,
            today = today,
            amountAdded = entry.movedOut?.let { -it },
            note = entry.note,
            tags = entry.tags,
        )) {
            is RecordingResult.Success -> res.dataset
            is RecordingResult.Failure -> return res
        }
    }

    return RecordingResult.Success(data)
}

// ---- Wire DTOs for "fortuna.changes" (schema version 1) ----

@Serializable
private class AgentChangesV1(
    val kind: String,
    val schemaVersion: Int,
    val categories: List<AgentCategoryItemDto> = emptyList(),
    val rates: List<AgentRateItemDto> = emptyList(),
    val accounts: List<AgentAccountItemDto> = emptyList(),
    val values: List<AgentValueItemDto> = emptyList(),
)

@Serializable
private class AgentCategoryItemDto(
    val action: String,
    val name: String? = null,
    val kind: String? = null,
    val from: String? = null,
    val to: String? = null,
)

@Serializable
private class AgentRateItemDto(
    val currency: String? = null,
    val date: String,
    val unit: String,
    val quote: String,
    val rate: String,
)

@Serializable
private class AgentAccountItemDto(
    val action: String,
    val name: String,
    val category: String? = null,
    val currency: String? = null,
    val date: String? = null,
    val value: String? = null,
    val openingPrincipal: String? = null,
    val movedOut: String? = null,
    val note: String? = null,
    val tags: List<String> = emptyList(),
)

@Serializable
private class AgentValueItemDto(
    val account: String,
    val date: String,
    val value: String,
    val added: String? = null,
    val note: String? = null,
    val tags: List<String> = emptyList(),
)

// ---- Helpers ----

private class VirtualCategory(var name: String, val kind: CategoryKind, val status: Status)

private class SimulatedHistory(
    var snapshots: DatedValues<Snapshot>,
    var openingPrincipal: Money?,
) {
    fun previewAndInsert(date: LocalDate, value: Money, added: Money): NextAdjustment? {
        val next = snapshots.firstOrNull { it.date > date } ?: run {
            snapshots = snapshots.with(date, Snapshot(value, added))
            return null
        }
        val earliest = snapshots.earliest()!!
        val becomesOpening = date < earliest.date
        val openingPutIn = openingPrincipal ?: earliest.value.value
        val proposed = if (next.date == earliest.date) openingPutIn - value else next.value.amountAdded - added
        val adjustment = NextAdjustment(next.date, next.value.amountAdded, proposed)
        snapshots = snapshots.with(date, Snapshot(value, added))
            .with(next.date, next.value.copy(amountAdded = proposed))
        if (becomesOpening) openingPrincipal = null
        return adjustment
    }
}

private class VirtualAccount(
    val name: String,
    val currency: Currency,
    var status: Status,
    val existingId: SourceId?,
    val existingDates: Set<LocalDate>,
    var openingDate: LocalDate,
    var latestDate: LocalDate,
    val fileDates: MutableSet<LocalDate> = mutableSetOf(),
)

private fun Dataset.findCategory(name: String): Category? =
    categories.firstOrNull { it.status == Status.ACTIVE && it.name.equals(name, ignoreCase = true) }
        ?: categories.firstOrNull { it.name.equals(name, ignoreCase = true) }

private fun Dataset.activeSource(name: String): Source? =
    sources.firstOrNull { it.status == Status.ACTIVE && it.name.equals(name, ignoreCase = true) }

private fun Dataset.archivedSource(name: String): Source? =
    sources.lastOrNull { it.status == Status.ARCHIVED && it.name.equals(name, ignoreCase = true) }

private fun parseCategoryKind(text: String?): CategoryKind? = when (text?.trim()?.lowercase()) {
    "asset" -> CategoryKind.ASSET
    "liability", "debt" -> CategoryKind.LIABILITY
    else -> null
}

private fun parseIsoDate(text: String): LocalDate? = runCatching { LocalDate.parse(text) }.getOrNull()

private fun parseAmount(text: String, currency: Currency): Money? =
    (Money.parse(text, currency) as? MoneyParseResult.Success)?.money
