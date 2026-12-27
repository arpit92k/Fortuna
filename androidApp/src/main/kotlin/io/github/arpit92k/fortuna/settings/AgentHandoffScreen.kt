package io.github.arpit92k.fortuna.settings

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import io.github.arpit92k.fortuna.R
import io.github.arpit92k.fortuna.core.agent.AgentChangeProblem
import io.github.arpit92k.fortuna.core.agent.PlannedAccountChange
import io.github.arpit92k.fortuna.core.agent.PlannedCategoryChange
import io.github.arpit92k.fortuna.core.agent.PlannedValueChange
import io.github.arpit92k.fortuna.core.domain.CategoryKind
import io.github.arpit92k.fortuna.core.money.Currency
import io.github.arpit92k.fortuna.core.rates.Rate
import io.github.arpit92k.fortuna.source.ConfirmDialog
import io.github.arpit92k.fortuna.ui.RateDialog
import io.github.arpit92k.fortuna.ui.amount
import io.github.arpit92k.fortuna.ui.change
import io.github.arpit92k.fortuna.ui.formatDate
import io.github.arpit92k.fortuna.ui.formatRate

/**
 * AI assistant handoff (UF-20, step 35): export a structure-only file (zero
 * amounts) or an opt-in full JSON copy, copy the schema guide, or pick an
 * agent-generated change file to preview and apply atomically.
 */
@Composable
fun AgentHandoffScreen(
    step: AgentHandoffStep,
    base: Currency,
    schemaGuide: String,
    onSaveStructure: () -> Unit,
    onSaveSnapshot: () -> Unit,
    onGuideCopied: () -> Unit,
    onChooseFile: () -> Unit,
    onReplace: (Boolean) -> Unit,
    onRate: (Currency, Rate) -> Unit,
    onConfirm: () -> Unit,
    onReset: () -> Unit,
    onBack: () -> Unit,
) {
    var rateFor by rememberSaveable { mutableStateOf<String?>(null) }
    var confirmSnapshotExport by rememberSaveable { mutableStateOf(false) }
    val context = LocalContext.current

    Page(stringResource(R.string.agent_title), onBack, "agent-handoff") {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 8.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            when (step) {
                is AgentHandoffStep.Start -> {
                    Text(stringResource(R.string.agent_body), style = MaterialTheme.typography.bodyLarge)

                    Card(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text(stringResource(R.string.agent_export_title), style = MaterialTheme.typography.titleMedium)
                            Text(
                                stringResource(R.string.agent_export_body),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            OutlinedButton(
                                onClick = onSaveStructure,
                                enabled = !step.working,
                                modifier = Modifier.fillMaxWidth().testTag("agent-save-structure"),
                            ) {
                                Text(stringResource(R.string.agent_save_structure))
                            }
                            OutlinedButton(
                                onClick = { confirmSnapshotExport = true },
                                enabled = !step.working,
                                modifier = Modifier.fillMaxWidth().testTag("agent-save-snapshot"),
                            ) {
                                Text(stringResource(R.string.agent_save_snapshot))
                            }
                            TextButton(
                                onClick = {
                                    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                    clipboard?.setPrimaryClip(ClipData.newPlainText("Fortuna AI guide", schemaGuide))
                                    onGuideCopied()
                                },
                                enabled = !step.working,
                                modifier = Modifier.testTag("agent-copy-guide"),
                            ) {
                                Text(stringResource(R.string.agent_copy_guide))
                            }
                        }
                    }

                    Card(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text(stringResource(R.string.agent_apply_title), style = MaterialTheme.typography.titleMedium)
                            Text(
                                stringResource(R.string.agent_apply_body),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Button(
                                onClick = onChooseFile,
                                enabled = !step.working,
                                modifier = Modifier.fillMaxWidth().testTag("agent-choose-file"),
                            ) {
                                Text(stringResource(R.string.agent_choose_file))
                            }
                        }
                    }

                    if (step.working) CircularProgressIndicator()
                    step.message?.let { message ->
                        val isError = message == AgentHandoffMessage.NOT_SAVED ||
                            message == AgentHandoffMessage.CANNOT_READ ||
                            message == AgentHandoffMessage.SNAPSHOT_SAVED
                        Text(
                            stringResource(
                                when (message) {
                                    AgentHandoffMessage.STRUCTURE_SAVED -> R.string.agent_structure_saved
                                    AgentHandoffMessage.SNAPSHOT_SAVED -> R.string.agent_snapshot_saved
                                    AgentHandoffMessage.GUIDE_COPIED -> R.string.agent_guide_copied
                                    AgentHandoffMessage.NOT_SAVED -> R.string.agent_not_saved
                                    AgentHandoffMessage.CANNOT_READ -> R.string.agent_cannot_read
                                },
                            ),
                            color = if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                            modifier = Modifier.testTag("agent-message"),
                        )
                    }
                }

                is AgentHandoffStep.Problems -> {
                    Text(stringResource(R.string.agent_problems_title), style = MaterialTheme.typography.titleMedium)
                    step.problems.forEach { problem ->
                        Text(
                            agentProblemText(problem),
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.testTag("agent-problem"),
                        )
                    }
                    Text(stringResource(R.string.import_problems_nothing_changed), style = MaterialTheme.typography.bodyMedium)
                    Button(onClick = onReset, modifier = Modifier.testTag("agent-again")) {
                        Text(stringResource(R.string.import_again))
                    }
                }

                is AgentHandoffStep.Preview -> {
                    val plan = step.plan
                    Text(
                        pluralStringResource(R.plurals.agent_preview_summary, plan.totalChanges, plan.totalChanges),
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.testTag("agent-summary"),
                    )

                    if (plan.categories.isNotEmpty()) {
                        PreviewSection(stringResource(R.string.categories_title)) {
                            plan.categories.forEach { cat ->
                                when (cat) {
                                    is PlannedCategoryChange.Add -> {
                                        val kindLabel = stringResource(
                                            if (cat.kind == CategoryKind.LIABILITY) R.string.categories_kind_debt else R.string.categories_kind_asset,
                                        )
                                        Text(stringResource(R.string.agent_preview_cat_add, cat.name, kindLabel))
                                    }
                                    is PlannedCategoryChange.Rename -> {
                                        Text(stringResource(R.string.agent_preview_cat_rename, cat.from, cat.to))
                                    }
                                }
                            }
                        }
                    }

                    if (plan.rates.isNotEmpty()) {
                        PreviewSection(stringResource(R.string.update_rates)) {
                            plan.rates.forEach { entry ->
                                Text(stringResource(R.string.import_rate_given, formatRate(entry.rate), formatDate(entry.date)))
                            }
                        }
                    }

                    if (plan.accounts.isNotEmpty()) {
                        PreviewSection(stringResource(R.string.agent_preview_accounts)) {
                            plan.accounts.forEach { acc ->
                                when (acc) {
                                    is PlannedAccountChange.Add -> {
                                        Text(
                                            stringResource(
                                                R.string.agent_preview_acc_add,
                                                acc.name,
                                                acc.category,
                                                amount(acc.value),
                                                formatDate(acc.date),
                                            ),
                                        )
                                    }
                                    is PlannedAccountChange.Reopen -> {
                                        Text(stringResource(R.string.agent_preview_acc_reopen, acc.name))
                                    }
                                    is PlannedAccountChange.Close -> {
                                        Text(stringResource(R.string.agent_preview_acc_close, acc.name, formatDate(acc.date)))
                                    }
                                }
                            }
                        }
                    }

                    if (plan.values.isNotEmpty()) {
                        var expandedAccounts by rememberSaveable { mutableStateOf(emptySet<String>()) }
                        val valueGroups = plan.values.groupBy { it.account }.entries.toList()
                        PreviewSection(stringResource(R.string.agent_preview_values)) {
                            valueGroups.forEachIndexed { groupIdx, (accountName, entries) ->
                                if (entries.size <= PREVIEW_GROUP_THRESHOLD) {
                                    entries.forEachIndexed { idx, entry ->
                                        PreviewValueRow(entry, step.replace)
                                        if (idx < entries.lastIndex) HorizontalDivider()
                                    }
                                } else {
                                    val expanded = accountName in expandedAccounts
                                    val conflictCount = entries.count { it.conflict }
                                    val adjustments = entries.mapNotNull { it.adjustment }
                                    Row(
                                        Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                            Text(
                                                stringResource(R.string.agent_preview_group_title, accountName, entries.size),
                                                style = MaterialTheme.typography.titleSmall,
                                            )
                                            Text(
                                                stringResource(
                                                    R.string.agent_preview_group_range,
                                                    formatDate(entries.first().date),
                                                    formatDate(entries.last().date),
                                                ),
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                            if (conflictCount > 0) {
                                                Text(
                                                    pluralStringResource(R.plurals.agent_preview_group_conflicts, conflictCount, conflictCount),
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.tertiary,
                                                )
                                            }
                                            for (adj in adjustments) {
                                                Text(
                                                    stringResource(
                                                        R.string.agent_preview_adjustment,
                                                        formatDate(adj.date),
                                                        change(adj.proposed),
                                                    ),
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                )
                                            }
                                        }
                                        TextButton(
                                            onClick = {
                                                expandedAccounts = if (expanded) expandedAccounts - accountName else expandedAccounts + accountName
                                            },
                                            modifier = Modifier.testTag("agent-group-toggle-$accountName"),
                                        ) {
                                            Text(stringResource(if (expanded) R.string.agent_preview_group_hide else R.string.agent_preview_group_show))
                                        }
                                    }
                                    if (expanded) {
                                        entries.forEachIndexed { idx, entry ->
                                            HorizontalDivider()
                                            PreviewValueRow(entry, step.replace)
                                        }
                                    }
                                }
                                if (groupIdx < valueGroups.lastIndex) HorizontalDivider()
                            }
                        }
                    }

                    if (plan.conflicts.isNotEmpty()) {
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .toggleable(value = step.replace, role = Role.Switch, onValueChange = onReplace)
                                .testTag("agent-replace"),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(16.dp),
                        ) {
                            Text(
                                pluralStringResource(R.plurals.import_conflicts, plan.conflicts.size, plan.conflicts.size),
                                modifier = Modifier.weight(1f),
                            )
                            Switch(checked = step.replace, onCheckedChange = null)
                        }
                    }

                    plan.ratesNeeded.forEach { (currency, date) ->
                        val given = step.rates[currency]
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                if (given == null) {
                                    stringResource(R.string.import_rate_needed, currency.code, formatDate(date))
                                } else {
                                    stringResource(R.string.import_rate_given, formatRate(given), formatDate(date))
                                },
                                modifier = Modifier.weight(1f),
                            )
                            TextButton(
                                onClick = { rateFor = currency.code },
                                modifier = Modifier.testTag("agent-rate-${currency.code}"),
                            ) {
                                Text(stringResource(if (given == null) R.string.import_enter_rate else R.string.currencies_change))
                            }
                        }
                    }

                    if (step.failed) {
                        Text(stringResource(R.string.add_source_problem_not_saved), color = MaterialTheme.colorScheme.error)
                    }

                    Button(
                        onClick = onConfirm,
                        enabled = step.ready && !step.working,
                        modifier = Modifier.fillMaxWidth().testTag("agent-confirm"),
                    ) {
                        Text(stringResource(R.string.agent_confirm))
                    }
                    TextButton(onClick = onReset, enabled = !step.working) {
                        Text(stringResource(R.string.date_cancel))
                    }
                }

                is AgentHandoffStep.Done -> {
                    Text(
                        pluralStringResource(R.plurals.agent_done, step.appliedChanges, step.appliedChanges),
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.testTag("agent-done"),
                    )
                    Text(stringResource(R.string.import_delete_file), color = MaterialTheme.colorScheme.error)
                    Button(onClick = onBack, modifier = Modifier.testTag("agent-done-ok")) {
                        Text(stringResource(R.string.date_ok))
                    }
                }
            }
        }
    }

    if (confirmSnapshotExport) {
        ConfirmDialog(
            title = stringResource(R.string.agent_snapshot_warn_title),
            text = stringResource(R.string.agent_snapshot_warn_text),
            confirm = stringResource(R.string.agent_snapshot_warn_confirm),
            onConfirm = {
                confirmSnapshotExport = false
                onSaveSnapshot()
            },
            onDismiss = { confirmSnapshotExport = false },
        )
    }

    val preview = step as? AgentHandoffStep.Preview ?: return
    val currency = rateFor?.let { Currency.forCode(it) } ?: return
    val date = preview.plan.ratesNeeded[currency] ?: return
    RateDialog(
        title = stringResource(R.string.import_rate_title, currency.code),
        foreign = currency,
        base = base,
        date = date,
        initial = preview.rates[currency],
        onConfirm = { rate, _ -> onRate(currency, rate); rateFor = null },
        onDismiss = { rateFor = null },
    )
}

private const val PREVIEW_GROUP_THRESHOLD = 3

@Composable
private fun PreviewValueRow(entry: PlannedValueChange, replace: Boolean) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        val headline = if (entry.added.minorUnits != 0L) {
            stringResource(
                R.string.agent_preview_value_with_added,
                entry.account,
                formatDate(entry.date),
                amount(entry.value),
                change(entry.added),
            )
        } else {
            stringResource(
                R.string.agent_preview_value,
                entry.account,
                formatDate(entry.date),
                amount(entry.value),
            )
        }
        Text(headline, style = MaterialTheme.typography.bodyMedium)
        val details = buildList {
            if (entry.tags.isNotEmpty()) add(entry.tags.joinToString(", "))
            entry.note?.let { add(it) }
        }.joinToString(" — ")
        if (details.isNotEmpty()) {
            Text(
                details,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (entry.conflict) {
            Text(
                stringResource(
                    if (replace) R.string.agent_preview_conflict_replace else R.string.agent_preview_conflict_skip,
                ),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.tertiary,
            )
        }
        entry.adjustment?.let { adj ->
            Text(
                stringResource(
                    R.string.agent_preview_adjustment,
                    formatDate(adj.date),
                    change(adj.proposed),
                ),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun PreviewSection(title: String, content: @Composable () -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            content()
        }
    }
}

@Composable
private fun agentProblemText(problem: AgentChangeProblem): String = when (problem) {
    AgentChangeProblem.BaseCurrencyNotChosen -> stringResource(R.string.agent_problem_no_base)
    is AgentChangeProblem.InvalidJson -> stringResource(R.string.agent_problem_invalid_json)
    AgentChangeProblem.MissingEnvelope -> stringResource(R.string.agent_problem_envelope)
    is AgentChangeProblem.WrongKind -> stringResource(R.string.agent_problem_wrong_kind, problem.found)
    is AgentChangeProblem.UnsupportedSchemaVersion -> stringResource(R.string.agent_problem_version, problem.version)
    AgentChangeProblem.EmptyChanges -> stringResource(R.string.agent_problem_empty)
    is AgentChangeProblem.UnknownAction -> stringResource(R.string.agent_problem_action, problem.section, problem.index, problem.action)
    is AgentChangeProblem.BlankField -> stringResource(R.string.agent_problem_blank, problem.section, problem.index, problem.field)
    is AgentChangeProblem.BadDate -> stringResource(R.string.agent_problem_date, problem.section, problem.index, problem.text)
    is AgentChangeProblem.DateInFuture -> stringResource(R.string.agent_problem_future, problem.section, problem.index, formatDate(problem.date))
    is AgentChangeProblem.UnknownCurrency -> stringResource(R.string.agent_problem_currency, problem.section, problem.index, problem.text)
    is AgentChangeProblem.BadAmount -> stringResource(R.string.agent_problem_amount, problem.section, problem.index, problem.field, problem.text)
    is AgentChangeProblem.BadRate -> stringResource(R.string.agent_problem_rate, problem.index, problem.text)
    is AgentChangeProblem.WrongRateCurrencies -> stringResource(R.string.agent_problem_rate_currencies, problem.index, problem.unit.code, problem.quote.code)
    is AgentChangeProblem.UnknownCategoryKind -> stringResource(R.string.agent_problem_cat_kind, problem.index, problem.text)
    is AgentChangeProblem.UnknownCategory -> stringResource(R.string.agent_problem_category, problem.section, problem.index, problem.name)
    is AgentChangeProblem.CategoryArchived -> stringResource(R.string.agent_problem_category_archived, problem.section, problem.index, problem.name)
    is AgentChangeProblem.NameInUse -> stringResource(R.string.agent_problem_name_in_use, problem.section, problem.index, problem.name)
    is AgentChangeProblem.UnknownAccount -> stringResource(R.string.agent_problem_account, problem.section, problem.index, problem.name)
    is AgentChangeProblem.AccountClosed -> stringResource(R.string.agent_problem_account_closed, problem.section, problem.index, problem.name)
    is AgentChangeProblem.AccountAlreadyOpen -> stringResource(R.string.agent_problem_already_open, problem.index, problem.name)
    is AgentChangeProblem.DuplicateDate -> stringResource(R.string.agent_problem_duplicate_date, problem.index, problem.account, formatDate(problem.date))
    is AgentChangeProblem.OpeningHasAdded -> stringResource(R.string.agent_problem_opening_added, problem.index, problem.account)
    is AgentChangeProblem.CloseNotAfterLatest -> stringResource(R.string.agent_problem_close_date, problem.index, problem.account, formatDate(problem.latest))
}
