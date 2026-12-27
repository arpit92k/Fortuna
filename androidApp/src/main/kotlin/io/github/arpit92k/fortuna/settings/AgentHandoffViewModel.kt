package io.github.arpit92k.fortuna.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.arpit92k.fortuna.Core
import io.github.arpit92k.fortuna.core.agent.AGENT_SCHEMA_GUIDE
import io.github.arpit92k.fortuna.core.agent.AgentChangeCheck
import io.github.arpit92k.fortuna.core.agent.AgentChangePlan
import io.github.arpit92k.fortuna.core.agent.AgentChangeProblem
import io.github.arpit92k.fortuna.core.agent.applyAgentChanges
import io.github.arpit92k.fortuna.core.agent.checkAgentChanges
import io.github.arpit92k.fortuna.core.agent.exportAgentSnapshot
import io.github.arpit92k.fortuna.core.agent.exportAgentStructure
import io.github.arpit92k.fortuna.core.money.Currency
import io.github.arpit92k.fortuna.core.rates.Rate
import io.github.arpit92k.fortuna.core.recording.RecordingResult
import io.github.arpit92k.fortuna.platform.DocumentFiles
import io.github.arpit92k.fortuna.platform.FileTooLargeException
import io.github.arpit92k.fortuna.platform.IncomingAgentPayload
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.datetime.LocalDate
import java.io.IOException

/** Where the user is in the AI assistant file handoff flow (UF-20). */
sealed interface AgentHandoffStep {
    /** Export structure-only or full JSON, copy the AI schema guide, or pick a change file. */
    data class Start(val message: AgentHandoffMessage? = null, val working: Boolean = false) : AgentHandoffStep

    /** The chosen change-request file failed validation; every problem is listed. */
    data class Problems(val problems: List<AgentChangeProblem>) : AgentHandoffStep

    /** Preview of every proposed change, with conflict choice and any missing rates. */
    data class Preview(
        val plan: AgentChangePlan,
        val replace: Boolean = false,
        val rates: Map<Currency, Rate> = emptyMap(),
        val working: Boolean = false,
        val failed: Boolean = false,
    ) : AgentHandoffStep {
        /** Every missing foreign rate has been supplied. */
        val ready: Boolean get() = plan.ratesNeeded.keys.all { it in rates }
    }

    /** Applied atomically; reminds the user to delete the unprotected file. */
    data class Done(val appliedChanges: Int) : AgentHandoffStep
}

enum class AgentHandoffMessage {
    STRUCTURE_SAVED,
    SNAPSHOT_SAVED,
    GUIDE_COPIED,
    NOT_SAVED,
    CANNOT_READ,
}

/**
 * File-based AI assistant handoff (UF-20, step 35): export a balance-free
 * structure file or an opt-in full snapshot, copy the format guide, or open
 * an agent-generated `fortuna.changes` file to preview and apply atomically.
 */
class AgentHandoffViewModel(
    private val core: Core,
    private val files: DocumentFiles,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : ViewModel() {
    private val mutableStep = MutableStateFlow<AgentHandoffStep>(AgentHandoffStep.Start())
    val step: StateFlow<AgentHandoffStep> = mutableStep.asStateFlow()

    private val mutablePendingIncoming = MutableStateFlow<IncomingAgentPayload?>(null)
    val pendingIncoming: StateFlow<IncomingAgentPayload?> = mutablePendingIncoming.asStateFlow()

    val schemaGuide: String = AGENT_SCHEMA_GUIDE

    fun structureFileName(today: LocalDate): String = "Fortuna structure $today.json"

    fun snapshotFileName(today: LocalDate): String = "Fortuna snapshot $today.json"

    /** Writes the balance-free structure file where the picker said. */
    fun saveStructure(location: String?) {
        if (location == null) return
        mutableStep.value = AgentHandoffStep.Start(working = true)
        viewModelScope.launch {
            val saved = runCatching {
                val text = core.run { read { data, _ -> data.exportAgentStructure() } }
                withContext(io) { files.write(location, text.encodeToByteArray()) }
            }.isSuccess
            mutableStep.value = AgentHandoffStep.Start(
                if (saved) AgentHandoffMessage.STRUCTURE_SAVED else AgentHandoffMessage.NOT_SAVED,
            )
        }
    }

    /** Writes an opt-in unencrypted full snapshot where the picker said. */
    fun saveSnapshot(location: String?) {
        if (location == null) return
        mutableStep.value = AgentHandoffStep.Start(working = true)
        viewModelScope.launch {
            val saved = runCatching {
                val text = core.run { read { data, today -> data.exportAgentSnapshot(today) } }
                withContext(io) { files.write(location, text.encodeToByteArray()) }
            }.isSuccess
            mutableStep.value = AgentHandoffStep.Start(
                if (saved) AgentHandoffMessage.SNAPSHOT_SAVED else AgentHandoffMessage.NOT_SAVED,
            )
        }
    }

    /** Notes that the user copied the AI schema guide to the clipboard. */
    fun guideCopied() {
        mutableStep.update { if (it is AgentHandoffStep.Start && !it.working) AgentHandoffStep.Start(AgentHandoffMessage.GUIDE_COPIED) else it }
    }

    /**
     * Holds a shared or opened change-request file/text until Fortuna is unlocked
     * (UF-20, step 36). Performs no file I/O and touches nothing in the core.
     */
    fun queueIncoming(payload: IncomingAgentPayload) {
        mutablePendingIncoming.value = payload
    }

    /**
     * Takes any queued incoming payload once Fortuna is unlocked and starts
     * validating it for preview. Returns true if a payload was waiting.
     */
    fun consumeIncoming(): Boolean {
        val payload = mutablePendingIncoming.value ?: return false
        mutablePendingIncoming.value = null
        when (payload) {
            is IncomingAgentPayload.UriLocation -> fileChosen(payload.uri)
            is IncomingAgentPayload.Text -> textChosen(payload.text)
        }
        return true
    }

    /** Reads and validates a change-request file picked by the user. */
    fun fileChosen(location: String?) {
        if (location == null) return
        mutableStep.value = AgentHandoffStep.Start(working = true)
        viewModelScope.launch {
            val text = try {
                withContext(io) { files.read(location, MAX_AGENT_BYTES) }.decodeToString()
            } catch (e: IOException) {
                null
            } catch (e: FileTooLargeException) {
                null
            } catch (e: SecurityException) {
                null
            }
            if (text == null) {
                mutableStep.value = AgentHandoffStep.Start(AgentHandoffMessage.CANNOT_READ)
                return@launch
            }
            validateText(text)
        }
    }

    /** Validates change-request JSON text shared directly into Fortuna. */
    fun textChosen(text: String) {
        if (text.encodeToByteArray().size > MAX_AGENT_BYTES) {
            mutableStep.value = AgentHandoffStep.Start(AgentHandoffMessage.CANNOT_READ)
            return
        }
        mutableStep.value = AgentHandoffStep.Start(working = true)
        viewModelScope.launch { validateText(text) }
    }

    private suspend fun validateText(text: String) {
        val check = core.run { read { data, today -> data.checkAgentChanges(text, today) } }
        mutableStep.value = when (check) {
            is AgentChangeCheck.Ready -> AgentHandoffStep.Preview(check.plan)
            is AgentChangeCheck.Problems -> AgentHandoffStep.Problems(check.problems)
        }
    }

    fun replace(replace: Boolean) = updatePreview { it.copy(replace = replace) }

    fun rate(currency: Currency, rate: Rate) = updatePreview { it.copy(rates = it.rates + (currency to rate)) }

    /** Applies the previewed agent changes atomically. */
    fun confirm() {
        val preview = mutableStep.value as? AgentHandoffStep.Preview ?: return
        if (!preview.ready || preview.working) return
        mutableStep.value = preview.copy(working = true, failed = false)
        viewModelScope.launch {
            val result = core.run {
                record { data, today -> data.applyAgentChanges(preview.plan, preview.rates, preview.replace, today) }
            }
            mutableStep.value = if (result is RecordingResult.Success) {
                val skipped = if (preview.replace) 0 else preview.plan.conflicts.size
                AgentHandoffStep.Done(preview.plan.totalChanges - skipped)
            } else {
                preview.copy(working = false, failed = true)
            }
        }
    }

    /** Returns to the start screen, clearing any loaded preview or errors. */
    fun reset() {
        mutableStep.value = AgentHandoffStep.Start()
    }

    private fun updatePreview(change: (AgentHandoffStep.Preview) -> AgentHandoffStep.Preview) =
        mutableStep.update { if (it is AgentHandoffStep.Preview && !it.working) change(it) else it }

    companion object {
        const val MAX_AGENT_BYTES: Int = 8 * 1024 * 1024
    }
}
