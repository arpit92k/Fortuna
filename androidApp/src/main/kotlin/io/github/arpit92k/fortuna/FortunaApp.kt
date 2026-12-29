package io.github.arpit92k.fortuna

import io.github.arpit92k.fortuna.about.AboutViewModel
import io.github.arpit92k.fortuna.about.AboutScreen
import io.github.arpit92k.fortuna.growth.growthOf
import io.github.arpit92k.fortuna.growth.GrowthScreen
import io.github.arpit92k.fortuna.dashboard.ZeroAccountsViewModel
import io.github.arpit92k.fortuna.ui.currenciesInUse
import androidx.compose.runtime.remember
import io.github.arpit92k.fortuna.dashboard.netWorthChangeIn
import io.github.arpit92k.fortuna.chart.ChartScreen
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import io.github.arpit92k.fortuna.source.ConfirmDialog
import androidx.compose.ui.res.stringResource
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import io.github.arpit92k.fortuna.core.domain.Status
import io.github.arpit92k.fortuna.core.session.SessionState
import io.github.arpit92k.fortuna.dashboard.AmountsViewModel
import io.github.arpit92k.fortuna.dashboard.DashboardScreen
import io.github.arpit92k.fortuna.dashboard.DashboardViewModel
import io.github.arpit92k.fortuna.lock.BiometricOfferDialog
import io.github.arpit92k.fortuna.lock.BiometricsViewModel
import io.github.arpit92k.fortuna.lock.LockScreen
import io.github.arpit92k.fortuna.platform.openEmail
import io.github.arpit92k.fortuna.report.BugReportScreen
import io.github.arpit92k.fortuna.report.BugReportViewModel
import io.github.arpit92k.fortuna.report.CrashOfferDialog
import io.github.arpit92k.fortuna.lock.LockViewModel
import io.github.arpit92k.fortuna.lock.RecoverFlow
import io.github.arpit92k.fortuna.lock.RecoverViewModel
import io.github.arpit92k.fortuna.navigation.Destination
import io.github.arpit92k.fortuna.navigation.Navigator
import io.github.arpit92k.fortuna.navigation.entersValue
import io.github.arpit92k.fortuna.settings.AgentHandoffScreen
import io.github.arpit92k.fortuna.settings.AgentHandoffViewModel
import io.github.arpit92k.fortuna.settings.ClosedSourcesScreen
import io.github.arpit92k.fortuna.settings.CategoriesScreen
import io.github.arpit92k.fortuna.settings.ImportScreen
import io.github.arpit92k.fortuna.source.closedSourcesOf
import io.github.arpit92k.fortuna.settings.BackupScreen
import io.github.arpit92k.fortuna.settings.BackupViewModel
import io.github.arpit92k.fortuna.settings.CurrenciesScreen
import io.github.arpit92k.fortuna.settings.CurrenciesViewModel
import io.github.arpit92k.fortuna.settings.CategoriesViewModel
import io.github.arpit92k.fortuna.settings.ImportViewModel
import io.github.arpit92k.fortuna.settings.SettingsScreen
import io.github.arpit92k.fortuna.setup.RestoreViewModel
import io.github.arpit92k.fortuna.setup.SetupFlow
import io.github.arpit92k.fortuna.setup.SetupViewModel
import io.github.arpit92k.fortuna.source.AddSourceScreen
import io.github.arpit92k.fortuna.source.AddSourceViewModel
import io.github.arpit92k.fortuna.source.SourcePageScreen
import io.github.arpit92k.fortuna.source.SourceClosing
import io.github.arpit92k.fortuna.source.SourcePageViewModel
import io.github.arpit92k.fortuna.source.ValueEntryScreen
import io.github.arpit92k.fortuna.source.valueEntrySourceOf
import io.github.arpit92k.fortuna.source.ValueEntryViewModel
import io.github.arpit92k.fortuna.source.rateInUse
import io.github.arpit92k.fortuna.ui.FortunaTheme
import io.github.arpit92k.fortuna.ui.LocalAmountsHidden
import io.github.arpit92k.fortuna.ui.WidthClass
import io.github.arpit92k.fortuna.update.UpdateStartScreen
import io.github.arpit92k.fortuna.update.UpdateStepScreen
import io.github.arpit92k.fortuna.update.UpdateViewModel
import kotlinx.datetime.toKotlinLocalDate

/** The app's view models, each made once for the activity. */
class Screens(
    val setup: SetupViewModel,
    val restore: RestoreViewModel,
    val lock: LockViewModel,
    val recover: RecoverViewModel,
    val navigator: Navigator,
    val dashboard: DashboardViewModel,
    val addSource: AddSourceViewModel,
    val sourcePage: SourcePageViewModel,
    val valueEntry: ValueEntryViewModel,
    val update: UpdateViewModel,
    val currencies: CurrenciesViewModel,
    val backup: BackupViewModel,
    val amounts: AmountsViewModel,
    val zeroAccounts: ZeroAccountsViewModel,
    val about: AboutViewModel,
    val report: BugReportViewModel,
    val biometrics: BiometricsViewModel,
    val categories: CategoriesViewModel? = null,
    val importer: ImportViewModel? = null,
    val agentHandoff: AgentHandoffViewModel? = null,
)

/**
 * The whole app: setup or a restore when there is no data, the lock screen or
 * the way in with the recovery phrase while locked, and the app itself once
 * unlocked.
 *
 * The lock screen goes over whatever was open. Where the user was, and anything
 * typed, live in view models that outlive the lock, so unlocking returns the
 * user to where they were (UF-02).
 */
@Composable
fun FortunaApp(core: Core, screens: Screens) {
    val state by core.state.collectAsState()
    FortunaTheme {
        Surface(Modifier.fillMaxSize()) {
            val report by screens.report.ui.collectAsState()
            // S-18 goes over whatever is showing, locked or not: a report needs no PIN.
            if (report.open) {
                val context = LocalContext.current
                BugReportScreen(
                    ui = report,
                    report = screens.report.reportText,
                    onDescription = screens.report::description,
                    onSend = { screens.report.send { openEmail(context, it) } },
                    onDeleteCrashes = screens.report::deleteCrashes,
                    onBack = screens.report::close,
                )
                return@Surface
            }
            if (report.offerCrash) {
                CrashOfferDialog(onReport = screens.report::open, onDelete = screens.report::deleteCrashes, onNotNow = screens.report::notNow)
            }
            when (state) {
                SessionState.NoData, is SessionState.SettingUp -> SetupFlow(screens.setup, screens.restore, onReport = screens.report::open)
                is SessionState.Locked -> {
                    val recovering by screens.recover.step.collectAsState()
                    if (recovering != null) {
                        RecoverFlow(screens.recover)
                    } else {
                        val ui by screens.lock.ui.collectAsState()
                        val biometrics by screens.biometrics.ui.collectAsState()
                        val pendingShare = screens.agentHandoff?.pendingIncoming?.collectAsState()?.value != null
                        LockScreen(
                            ui,
                            onDigit = screens.lock::digit,
                            onDelete = screens.lock::deleteDigit,
                            onOk = screens.lock::ok,
                            onForgotPin = screens.recover::begin,
                            onReport = screens.report::open,
                            biometrics = biometrics,
                            onBiometric = screens.biometrics::unlock,
                            onEnableAfterUnlock = screens.biometrics::enableAfterUnlock,
                            onShown = {
                                screens.biometrics.refresh()
                                screens.biometrics.lockScreenShown()
                            },
                            pendingShare = pendingShare,
                        )
                    }
                }
                SessionState.Unlocked -> {
                    // Hidden or shown everywhere at once, as the dashboard's eye says.
                    val hidden by screens.amounts.hidden.collectAsState()
                    CompositionLocalProvider(LocalAmountsHidden provides hidden) { UnlockedApp(core, screens) }
                    // Once, after setup or a restore, on a phone that can.
                    val biometrics by screens.biometrics.ui.collectAsState()
                    if (biometrics.offer) {
                        BiometricOfferDialog(onYes = screens.biometrics::enable, onNo = screens.biometrics::notNow)
                    }
                }
            }
        }
    }
}

@Composable
private fun UnlockedApp(core: Core, screens: Screens) {
    val stack by screens.navigator.stack.collectAsState()
    val dataset by core.dataset.collectAsState()
    val current = stack.last()
    val navigator = screens.navigator

    // A screen where a value is entered earns the two-minute grace period.
    LaunchedEffect(current) {
        val entering = entersValue(current)
        core.post { enteringValue = entering }
    }

    // A source deleted, here or elsewhere, takes its screens with it.
    LaunchedEffect(current, dataset) {
        val id = (current as? Destination.Source)?.id ?: (current as? Destination.ValueEntry)?.id ?: (current as? Destination.Chart)?.source
        val data = dataset
        if (id != null && data != null && data.source(id) == null) navigator.forget(id)
    }

    // Leaving a page with something typed and not saved asks first, from the arrow and the system back alike.
    var confirmingLeave by rememberSaveable { mutableStateOf(false) }
    val tryLeave: () -> Unit = {
        if (hasUnsavedInput(current, screens)) {
            confirmingLeave = true
        } else {
            leave(current, screens)
        }
    }
    if (confirmingLeave) {
        ConfirmDialog(
            title = stringResource(R.string.discard_title),
            text = stringResource(R.string.discard_text),
            confirm = stringResource(R.string.discard_confirm),
            onConfirm = {
                confirmingLeave = false
                leave(current, screens)
            },
            onDismiss = { confirmingLeave = false },
            dismiss = stringResource(R.string.discard_keep),
        )
    }

    BackHandler(enabled = stack.size > 1) { tryLeave() }

    // The tour of what the app does, once, the first time it is open.
    LaunchedEffect(Unit) {
        if (!screens.about.seen) navigator.open(Destination.About(firstRun = true))
    }

    // Share-to-Fortuna (UF-20, step 36): consume any queued file or text once unlocked
    // and open straight into the AI assistant preview screen.
    val incomingShare = screens.agentHandoff?.pendingIncoming?.collectAsState()?.value
    LaunchedEffect(incomingShare) {
        val agent = screens.agentHandoff ?: return@LaunchedEffect
        if (incomingShare != null && agent.consumeIncoming()) {
            navigator.open(Destination.AgentHandoff)
        }
    }

    val dashboard: @Composable (Modifier) -> Unit = { modifier ->
        val ui by screens.dashboard.ui.collectAsState()
        DashboardScreen(
            ui = ui,
            onAddSource = { navigator.open(Destination.AddSource) },
            onOpen = { navigator.open(Destination.Source(it)) },
            onOpenChart = { navigator.open(Destination.Chart()) },
            onGrowth = { navigator.open(Destination.Growth) },
            onUpdate = {
                screens.update.prepare()
                navigator.open(Destination.Update)
            },
            onSettings = { navigator.open(Destination.Settings) },
            onLock = {
                screens.biometrics.suppressAutoPrompt()
                core.post { lock() }
            },
            onToggleAmounts = screens.amounts::toggle,
            onShowIn = screens.dashboard::showIn,
            onToggleZero = { screens.zeroAccounts.hide(!screens.zeroAccounts.hidden.value) },
            onAgentHandoff = { navigator.open(Destination.AgentHandoff) },
            onImport = { navigator.open(Destination.Import) },
            modifier = modifier,
        )
    }

    when (current) {
        Destination.Dashboard -> dashboard(Modifier)
        Destination.AddSource -> {
            val form by screens.addSource.form.collectAsState()
            val data = dataset ?: return
            val base = data.baseCurrency ?: return
            val today = java.time.LocalDate.now().toKotlinLocalDate()
            AddSourceScreen(
                form = form,
                categories = data.categories.filter { it.status == Status.ACTIVE },
                base = base,
                rateInUse = rateInUse(data, form.currency ?: base, form.date ?: today),
                today = today,
                onName = screens.addSource::name,
                onCategory = { screens.addSource.category(it.id) },
                onCurrency = screens.addSource::currency,
                onAmount = screens.addSource::amount,
                onOpeningGain = screens.addSource::openingGain,
                onDate = screens.addSource::date,
                onRate = screens.addSource::rate,
                onNote = screens.addSource::note,
                onSave = { screens.addSource.save(base) { navigator.back() } },
                currenciesInUse = currenciesInUse(data.sources.map { it.currency }),
                onBack = tryLeave,
            )
        }
        is Destination.Source -> BoxWithConstraints {
            LaunchedEffect(current.id) { screens.sourcePage.show(current.id) }
            val ui by screens.sourcePage.ui.collectAsState()
            val closeProblem by screens.sourcePage.closeProblem.collectAsState()
            val reopenRefused by screens.sourcePage.reopenRefused.collectAsState()
            val page: @Composable (Modifier) -> Unit = { modifier ->
                SourcePageScreen(
                    ui = ui?.takeIf { it.id == current.id },
                    onAddValue = { navigator.open(Destination.ValueEntry(current.id)) },
                    onOpenChart = { navigator.open(Destination.Chart(current.id)) },
                    onShowInBase = screens.sourcePage::showInBase,
                    onEdit = { navigator.open(Destination.ValueEntry(current.id, editing = it)) },
                    onDeleteLatest = { screens.sourcePage.deleteLatest(current.id) },
                    onDeleteValue = { screens.sourcePage.deleteValue(current.id, it) },
                    onDeleteSource = { screens.sourcePage.deleteSource(current.id) { navigator.forget(current.id) } },
                    onBack = tryLeave,
                    modifier = modifier,
                    closing = SourceClosing(
                        today = java.time.LocalDate.now().toKotlinLocalDate(),
                        problem = closeProblem,
                        onClose = { date, moved, onClosed -> screens.sourcePage.close(current.id, date, moved, onClosed = onClosed) },
                        onClearProblem = screens.sourcePage::clearCloseProblem,
                        onReopen = { screens.sourcePage.reopen(current.id) },
                        reopenRefused = reopenRefused,
                        onClearReopenRefused = screens.sourcePage::clearReopenRefused,
                    ),
                    onMove = { screens.sourcePage.move(current.id, it) },
                )
            }
            // On an expanded window the list stays beside the source it opened.
            if (WidthClass.of(maxWidth) == WidthClass.EXPANDED) {
                Row(Modifier.fillMaxSize()) {
                    dashboard(Modifier.weight(0.42f))
                    VerticalDivider()
                    page(Modifier.weight(0.58f))
                }
            } else {
                page(Modifier)
            }
        }
        Destination.Update -> {
            val ui by screens.update.ui.collectAsState()
            UpdateStartScreen(
                ui = ui,
                base = dataset?.baseCurrency,
                onDate = screens.update::date,
                onRate = screens.update::recordRate,
                onStart = {
                    screens.update.start()
                    navigator.open(Destination.UpdateStep)
                },
                onIncludeBackfill = screens.update::includeBackfill,
                onBack = tryLeave,
            )
        }
        Destination.UpdateStep -> {
            val ui by screens.update.ui.collectAsState()
            // After the last source, back to the dashboard.
            LaunchedEffect(ui.started, ui.current == null, ui.plan != null) {
                if (ui.started && ui.plan != null && ui.current == null) {
                    screens.update.finish()
                    navigator.reset()
                }
            }
            UpdateStepScreen(
                ui = ui,
                onValue = screens.update::value,
                onAdded = screens.update::added,
                onNote = screens.update::note,
                onSave = screens.update::save,
                onSkip = screens.update::skip,
                availableTags = dataset?.tags.orEmpty(),
                onToggleTag = screens.update::toggleTag,
                onAddTag = screens.update::addTag,
                onBack = tryLeave,
            )
        }
        Destination.Settings -> SettingsScreen(
            biometrics = screens.biometrics.ui.collectAsState().value,
            onBiometrics = { on -> if (on) screens.biometrics.enable() else screens.biometrics.disable() },
            zeroAccountsHidden = screens.zeroAccounts.hidden.collectAsState().value,
            onZeroAccountsHidden = screens.zeroAccounts::hide,
            anyAtZero = (screens.dashboard.ui.collectAsState().value?.atZero ?: 0) > 0,
            onCurrencies = { navigator.open(Destination.Currencies) },
            onBackup = { navigator.open(Destination.Backup) },
            onReport = screens.report::open,
            closedCount = dataset?.sources?.count { it.status == Status.ARCHIVED } ?: 0,
            onClosed = { navigator.open(Destination.ClosedSources) },
            onCategories = { navigator.open(Destination.Categories) },
            onImport = { navigator.open(Destination.Import) },
            onAgentHandoff = { navigator.open(Destination.AgentHandoff) },
            onAbout = { navigator.open(Destination.About()) },
            onBack = tryLeave,
        )
        Destination.Import -> {
            val importer = screens.importer ?: return
            val step by importer.step.collectAsState()
            val base = dataset?.baseCurrency ?: return
            // The system pickers: the user chooses where the template goes, and which file to read.
            val saveTemplate = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(CSV_TYPE)) { uri ->
                importer.saveTemplate(uri?.toString())
            }
            val chooseFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
                importer.fileChosen(uri?.toString())
            }
            ImportScreen(
                step = step,
                base = base,
                onSaveTemplate = { saveTemplate.launch(importer.templateName) },
                onChooseFile = { chooseFile.launch(arrayOf("text/*", "application/vnd.ms-excel", "application/octet-stream")) },
                onReplace = importer::replace,
                onRate = importer::rate,
                onConfirm = importer::confirm,
                onReset = importer::reset,
                onBack = tryLeave,
            )
        }
        Destination.AgentHandoff -> {
            val agent = screens.agentHandoff ?: return
            val step by agent.step.collectAsState()
            val base = dataset?.baseCurrency ?: return
            val today = java.time.LocalDate.now().toKotlinLocalDate()
            val saveStructure = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(JSON_TYPE)) { uri ->
                agent.saveStructure(uri?.toString())
            }
            val saveSnapshot = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(JSON_TYPE)) { uri ->
                agent.saveSnapshot(uri?.toString())
            }
            val chooseFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
                agent.fileChosen(uri?.toString())
            }
            AgentHandoffScreen(
                step = step,
                base = base,
                schemaGuide = agent.schemaGuide,
                onSaveStructure = { saveStructure.launch(agent.structureFileName(today)) },
                onSaveSnapshot = { saveSnapshot.launch(agent.snapshotFileName(today)) },
                onGuideCopied = agent::guideCopied,
                onChooseFile = { chooseFile.launch(arrayOf(JSON_TYPE, "text/*", "application/octet-stream")) },
                onReplace = agent::replace,
                onRate = agent::rate,
                onConfirm = agent::confirm,
                onReset = agent::reset,
                onBack = tryLeave,
            )
        }
        Destination.Categories -> {
            val categories = screens.categories ?: return
            val ui by categories.ui.collectAsState()
            CategoriesScreen(
                ui = ui,
                onAdd = categories::add,
                onEdit = categories::edit,
                onArchive = categories::archive,
                onRestore = categories::restore,
                onClearProblem = categories::clearProblem,
                onBack = tryLeave,
            )
        }
        Destination.ClosedSources -> ClosedSourcesScreen(
            rows = dataset?.let(::closedSourcesOf).orEmpty(),
            onOpen = { navigator.open(Destination.Source(it)) },
            onBack = tryLeave,
        )
        Destination.Backup -> {
            val ui by screens.backup.ui.collectAsState()
            // The system picker: the user chooses where the file goes, and the app may write only there.
            val pick = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(BACKUP_TYPE)) { uri ->
                screens.backup.save(uri?.toString())
            }
            BackupScreen(
                ui = ui,
                onSave = {
                    screens.backup.clearMessage()
                    pick.launch(screens.backup.suggestedName(java.time.LocalDate.now().toKotlinLocalDate()))
                },
                onBack = tryLeave,
            )
        }
        Destination.Currencies -> {
            val ui by screens.currencies.ui.collectAsState()
            CurrenciesScreen(
                ui = ui,
                onSave = screens.currencies::saveRate,
                onAskDelete = screens.currencies::askDelete,
                onConfirmDelete = screens.currencies::confirmDelete,
                onCancelDelete = screens.currencies::cancelDelete,
                onClearProblem = screens.currencies::clearProblem,
                onBeginBaseChange = screens.currencies::beginBaseChange,
                onBaseChangeRate = screens.currencies::baseChangeRate,
                onConfirmBaseChange = screens.currencies::confirmBaseChange,
                onCancelBaseChange = screens.currencies::cancelBaseChange,
                onBack = tryLeave,
            )
        }
        is Destination.About -> AboutScreen(firstRun = current.firstRun, onDone = tryLeave)
        Destination.Growth -> {
            val ui by screens.dashboard.ui.collectAsState()
            val data = dataset
            val shownIn = ui?.shownIn
            val today = java.time.LocalDate.now().toKotlinLocalDate()
            // In the currency the dashboard shows.
            val growth = remember(data, shownIn) { data?.let { growthOf(it, today, shownIn) } }
            GrowthScreen(growth, onBack = tryLeave)
        }
        is Destination.Chart -> {
            val id = current.source
            if (id == null) {
                val ui by screens.dashboard.ui.collectAsState()
                val data = dataset
                val today = java.time.LocalDate.now().toKotlinLocalDate()
                ChartScreen(
                    title = stringResource(R.string.dashboard_chart_title),
                    points = ui?.timeline.orEmpty(),
                    onBack = tryLeave,
                    // Where the change in net worth over the range came from.
                    // In the currency the dashboard shows, as the chart is.
                    breakdown = remember(data, ui?.shownIn) {
                        val shown = ui?.shownIn
                        if (data == null || data.baseCurrency == null || shown == null) {
                            null
                        } else {
                            { from: kotlinx.datetime.LocalDate? -> netWorthChangeIn(data, from, today, shown) }
                        }
                    },
                )
            } else {
                LaunchedEffect(id) { screens.sourcePage.show(id) }
                val ui by screens.sourcePage.ui.collectAsState()
                val page = ui?.takeIf { it.id == id }
                ChartScreen(
                    title = page?.name.orEmpty(),
                    points = page?.shownChart.orEmpty(),
                    liability = page?.liability == true,
                    onBack = tryLeave,
                )
            }
        }
        is Destination.ValueEntry -> {
            val data = dataset ?: return
            val source = valueEntrySourceOf(data, current.id, java.time.LocalDate.now().toKotlinLocalDate()) ?: return
            val snapshot = current.editing?.let { data.source(current.id)?.snapshots?.on(it) }
            LaunchedEffect(current) {
                screens.valueEntry.open(
                    source,
                    current.editing,
                    snapshot?.let { it.value to it.amountAdded },
                    snapshot?.note,
                    snapshot?.tags.orEmpty(),
                )
            }
            val form by screens.valueEntry.form.collectAsState()
            ValueEntryScreen(
                form = form,
                source = source,
                name = data.source(current.id)?.name.orEmpty(),
                editing = current.editing,
                onValue = screens.valueEntry::value,
                onAdded = screens.valueEntry::added,
                onDate = screens.valueEntry::date,
                onNote = screens.valueEntry::note,
                onSave = { screens.valueEntry.save(source, current.editing) { navigator.back() } },
                onReplace = { screens.valueEntry.save(source, current.editing, replace = true) { navigator.back() } },
                onKeep = screens.valueEntry::keepExisting,
                onNextAdded = screens.valueEntry::nextAdded,
                availableTags = data.tags,
                onToggleTag = screens.valueEntry::toggleTag,
                onAddTag = screens.valueEntry::addTag,
                base = data.baseCurrency,
                rateInUse = rateInUse(data, source.currency, form.date ?: source.today),
                onRate = screens.valueEntry::rate,
                onBack = tryLeave,
            )
        }
    }
}

/** A backup is not a type the phone knows, so it is saved as plain bytes. */
private const val BACKUP_TYPE = "application/octet-stream"
private const val CSV_TYPE = "text/csv"
private const val JSON_TYPE = "application/json"

/** Whether [current] has something typed and not saved, which leaving would lose. */
private fun hasUnsavedInput(current: Destination, screens: Screens): Boolean = when (current) {
    Destination.AddSource -> screens.addSource.hasInput
    is Destination.ValueEntry -> screens.valueEntry.hasChanges
    Destination.UpdateStep -> screens.update.hasInput
    else -> false
}

/** Leaves [current], forgetting anything typed on a form left without saving. */
private fun leave(current: Destination, screens: Screens) {
    when (current) {
        Destination.AddSource -> screens.addSource.discard()
        is Destination.ValueEntry -> screens.valueEntry.discard()
        // Leaving the walk keeps the date; what was entered is already saved.
        Destination.UpdateStep -> screens.update.stop()
        Destination.Update -> screens.update.finish()
        Destination.Currencies -> {
            screens.currencies.clearProblem()
            screens.currencies.cancelBaseChange()
        }
        Destination.Categories -> screens.categories?.clearProblem()
        Destination.Import -> screens.importer?.reset()
        Destination.AgentHandoff -> screens.agentHandoff?.reset()
        Destination.Backup -> screens.backup.clearMessage()
        // Done, Skip or back: the tour is not shown again.
        is Destination.About -> screens.about.markSeen()
        else -> {}
    }
    screens.navigator.back()
}
