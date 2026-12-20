package io.github.arpit92k.fortuna.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.arpit92k.fortuna.Core
import io.github.arpit92k.fortuna.core.dated.Dated
import io.github.arpit92k.fortuna.core.domain.Dataset
import io.github.arpit92k.fortuna.core.domain.Status
import io.github.arpit92k.fortuna.core.money.Currency
import io.github.arpit92k.fortuna.core.rates.Rate
import io.github.arpit92k.fortuna.core.recording.BaseCurrencyChangePlan
import io.github.arpit92k.fortuna.core.recording.RecordingError
import io.github.arpit92k.fortuna.core.recording.RecordingResult
import io.github.arpit92k.fortuna.core.recording.changeBaseCurrency
import io.github.arpit92k.fortuna.core.recording.deleteRate
import io.github.arpit92k.fortuna.core.recording.planBaseCurrencyChange
import io.github.arpit92k.fortuna.core.recording.recordRate
import io.github.arpit92k.fortuna.core.session.SessionState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.datetime.LocalDate

/** A foreign currency in use, its rates newest first, and the sources in it. */
data class CurrencyRates(
    val currency: Currency,
    val rates: List<Dated<Rate>>,
    val usedBy: List<String>,
)

/** Why a rate could not be saved or deleted. */
sealed interface RateActionProblem {
    /** The rate is the only one on or before the opening value of [source], dated [date]. */
    data class NeededBy(val source: String, val date: LocalDate) : RateActionProblem

    data object InFuture : RateActionProblem

    data object NotSaved : RateActionProblem
}

/** An in-progress change of the base currency (UF-09, step 32). */
data class BaseCurrencyChangeUi(
    val plan: BaseCurrencyChangePlan,
    val rates: Map<Currency, Rate> = emptyMap(),
    val working: Boolean = false,
) {
    val ready: Boolean get() = plan.ratesNeeded.keys.all { it in rates }
}

/** S-16. */
data class CurrenciesUi(
    val base: Currency,
    val currencies: List<CurrencyRates>,
    val problem: RateActionProblem? = null,
    /** The rate being asked about before it is deleted. */
    val deleting: RateToDelete? = null,
    /** The base currency change being prepared or confirmed, if any. */
    val changingBase: BaseCurrencyChangeUi? = null,
)

data class RateToDelete(val currency: Currency, val date: LocalDate)

/** The foreign currencies in use, by code: those of sources and those with rates. */
fun currenciesOf(data: Dataset): List<CurrencyRates> {
    val base = data.baseCurrency ?: return emptyList()
    val inUse = (data.sources.map { it.currency } + data.rates.keys).filter { it != base }.distinct().sortedBy { it.code }
    return inUse.map { currency ->
        CurrencyRates(
            currency = currency,
            rates = data.rates[currency]?.toList().orEmpty().reversed(),
            usedBy = data.sources.filter { it.currency == currency && it.status == Status.ACTIVE }.map { it.name },
        )
    }
}

/**
 * S-16 Currencies and rates (UF-09). The core decides what is allowed: a rate
 * cannot be dated in the future, and the rate a source's opening value
 * depends on cannot be deleted.
 */
class CurrenciesViewModel(private val core: Core) : ViewModel() {
    private val mutableUi = MutableStateFlow<CurrenciesUi?>(null)
    val ui: StateFlow<CurrenciesUi?> = mutableUi.asStateFlow()

    init {
        viewModelScope.launch {
            combine(core.state, core.dataset) { state, data -> data.takeIf { state == SessionState.Unlocked } }
                .collect { data ->
                    val base = data?.baseCurrency
                    mutableUi.update { old ->
                        if (data == null || base == null) {
                            null
                        } else {
                            CurrenciesUi(base, currenciesOf(data), old?.problem, old?.deleting, old?.changingBase)
                        }
                    }
                }
        }
    }

    /** Adds a rate for [currency] on [date], today if null, or corrects the rate already on that date. */
    fun saveRate(currency: Currency, date: LocalDate?, rate: Rate) {
        viewModelScope.launch {
            val result = core.run { record { data, today -> data.recordRate(currency, date ?: today, rate, today) } }
            report(result)
        }
    }

    /**
     * Delete on the rate for [currency] on [date]. A rate that cannot be deleted
     * is refused at once, with the reason; any other is asked about first.
     */
    fun askDelete(currency: Currency, date: LocalDate) {
        viewModelScope.launch {
            val result = core.run { read { data, _ -> data.deleteRate(currency, date) } }
            if (!refusedAsNeeded(result)) {
                mutableUi.update { it?.copy(problem = null, deleting = RateToDelete(currency, date)) }
            }
        }
    }

    /** Deletes the rate the screen asked about. */
    fun confirmDelete() {
        val deleting = mutableUi.value?.deleting ?: return
        mutableUi.update { it?.copy(deleting = null) }
        viewModelScope.launch {
            val result = core.run { record { data, _ -> data.deleteRate(deleting.currency, deleting.date) } }
            if (!refusedAsNeeded(result)) report(result)
        }
    }

    fun cancelDelete() = mutableUi.update { it?.copy(deleting = null) }

    /** Plans a change of the main currency to [newBase], asking for any missing rates first (UF-09). */
    fun beginBaseChange(newBase: Currency) {
        val current = mutableUi.value ?: return
        if (newBase == current.base) return
        viewModelScope.launch {
            val plan = core.run { read { data, _ -> data.planBaseCurrencyChange(newBase) } }
            mutableUi.update {
                it?.copy(problem = null, deleting = null, changingBase = BaseCurrencyChangeUi(plan))
            }
        }
    }

    /** Records a missing [rate] supplied for [currency] during an in-progress base currency change. */
    fun baseChangeRate(currency: Currency, rate: Rate) {
        mutableUi.update { ui ->
            val changing = ui?.changingBase ?: return@update ui
            ui.copy(changingBase = changing.copy(rates = changing.rates + (currency to rate)))
        }
    }

    /** Applies the planned base currency change in one atomic update. */
    fun confirmBaseChange() {
        val changing = mutableUi.value?.changingBase ?: return
        if (!changing.ready || changing.working) return
        mutableUi.update { it?.copy(changingBase = changing.copy(working = true)) }
        viewModelScope.launch {
            val result = core.run {
                record { data, today -> data.changeBaseCurrency(changing.plan.newBase, changing.rates, today) }
            }
            if (result is RecordingResult.Success) {
                mutableUi.update { it?.copy(changingBase = null, problem = null) }
            } else {
                mutableUi.update { it?.copy(changingBase = null) }
                report(result)
            }
        }
    }

    fun cancelBaseChange() = mutableUi.update { it?.copy(changingBase = null) }

    /** Says why, if [result] refused a delete because an account's opening value needs the rate. */
    private suspend fun refusedAsNeeded(result: RecordingResult): Boolean {
        val problem = (result as? RecordingResult.Failure)?.error as? RecordingError.RateNeededBySnapshot ?: return false
        val name = core.run { read { data, _ -> data.source(problem.source)?.name.orEmpty() } }
        mutableUi.update { it?.copy(problem = RateActionProblem.NeededBy(name, problem.date), deleting = null) }
        return true
    }

    fun clearProblem() = mutableUi.update { it?.copy(problem = null, deleting = null) }

    private fun report(result: RecordingResult) {
        val problem = when (val error = (result as? RecordingResult.Failure)?.error) {
            null -> null
            is RecordingError.DateInFuture -> RateActionProblem.InFuture
            else -> RateActionProblem.NotSaved
        }
        mutableUi.update { it?.copy(problem = problem) }
    }
}
