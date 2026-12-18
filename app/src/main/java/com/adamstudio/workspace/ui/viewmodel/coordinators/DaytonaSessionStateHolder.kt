package com.adamstudio.workspace.ui.viewmodel.coordinators

import com.adamstudio.workspace.data.remote.DaytonaVmTelemetry
import com.adamstudio.workspace.domain.StudioFormatUtils
import com.adamstudio.workspace.ui.viewmodel.TerminalEntry
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.ConcurrentHashMap

/**
 * Shared reactive holder for Daytona terminal output, VM telemetry snapshots,
 * and busy-state indicators scoped per conversation session.
 */
internal class DaytonaSessionStateHolder(
    private val host: StudioCoordinatorHost,
) {
    private val terminalEntriesByConv: ConcurrentHashMap<String, List<TerminalEntry>>
        get() = host.sessionRegistry.terminalEntriesByConv
    private val terminalCwdByConv: ConcurrentHashMap<String, String>
        get() = host.sessionRegistry.terminalCwdByConv
    private val commandHistoryByConv: ConcurrentHashMap<String, List<String>>
        get() = host.sessionRegistry.commandHistoryByConv
    private val vmTelemetryByConv: ConcurrentHashMap<String, DaytonaVmTelemetry>
        get() = host.sessionRegistry.vmTelemetryByConv
    private val vmTelemetryHistoryByConv: ConcurrentHashMap<String, List<DaytonaVmTelemetry>>
        get() = host.sessionRegistry.vmTelemetryHistoryByConv
    private val vmTelemetryErrorByConv: ConcurrentHashMap<String, String>
        get() = host.sessionRegistry.vmTelemetryErrorByConv

    private val _terminalEntries = MutableStateFlow(defaultTerminalWelcomeEntries())
    val terminalEntries: StateFlow<List<TerminalEntry>> = _terminalEntries.asStateFlow()

    private val _terminalCwd = MutableStateFlow("~/adam-app")
    val terminalCwd: StateFlow<String> = _terminalCwd.asStateFlow()

    private val _commandHistory = MutableStateFlow<List<String>>(emptyList())
    val commandHistory: StateFlow<List<String>> = _commandHistory.asStateFlow()

    private val _vmTelemetry = MutableStateFlow<DaytonaVmTelemetry?>(null)
    val vmTelemetry: StateFlow<DaytonaVmTelemetry?> = _vmTelemetry.asStateFlow()

    private val _vmTelemetryHistory = MutableStateFlow<List<DaytonaVmTelemetry>>(emptyList())
    val vmTelemetryHistory: StateFlow<List<DaytonaVmTelemetry>> = _vmTelemetryHistory.asStateFlow()

    private val _vmTelemetryLoading = MutableStateFlow(false)
    val vmTelemetryLoading: StateFlow<Boolean> = _vmTelemetryLoading.asStateFlow()

    private val _vmTelemetryError = MutableStateFlow<String?>(null)
    val vmTelemetryError: StateFlow<String?> = _vmTelemetryError.asStateFlow()

    private val _daytonaBusy = MutableStateFlow(false)
    val daytonaBusy: StateFlow<Boolean> = _daytonaBusy.asStateFlow()

    private val _daytonaCommandLabel = MutableStateFlow("")
    val daytonaCommandLabel: StateFlow<String> = _daytonaCommandLabel.asStateFlow()

    fun defaultTerminalWelcomeEntries(cwd: String = "~/adam-app"): List<TerminalEntry> = listOf(
        TerminalEntry(
            id = "welcome",
            kind = "system",
            output = "Daytona Cloud Terminal siap. Ketik 'help' untuk daftar perintah lokal, gunakan ↑/↓ untuk riwayat, atau tekan Deploy untuk menjalankan preview.",
            cwd = cwd,
        )
    )

    fun syncForActiveSession(sessionKey: String) {
        val cwd = terminalCwdByConv[sessionKey] ?: "~/adam-app"
        _terminalCwd.value = cwd
        _terminalEntries.value = terminalEntriesByConv[sessionKey] ?: defaultTerminalWelcomeEntries(cwd)
        _commandHistory.value = commandHistoryByConv[sessionKey].orEmpty()
        _vmTelemetry.value = vmTelemetryByConv[sessionKey]
        _vmTelemetryHistory.value = vmTelemetryHistoryByConv[sessionKey].orEmpty()
        _vmTelemetryError.value = vmTelemetryErrorByConv[sessionKey]
        _vmTelemetryLoading.value = host.sessionRegistry.isVmTelemetryLoading(sessionKey)

        val daytonaLabel = host.sessionRegistry.daytonaBusyLabelByConv[sessionKey]
        _daytonaBusy.value = daytonaLabel != null
        _daytonaCommandLabel.value = daytonaLabel.orEmpty()
    }

    fun getTerminalCwd(sessionKey: String): String = terminalCwdByConv[sessionKey] ?: "~/adam-app"

    fun updateTerminalCwd(sessionKey: String, nextCwd: String) {
        terminalCwdByConv[sessionKey] = nextCwd
        if (sessionKey == host.currentSessionKey()) {
            _terminalCwd.value = nextCwd
        }
    }

    fun recordCommandHistory(sessionKey: String, command: String): List<String> {
        val nextHist = ((commandHistoryByConv[sessionKey].orEmpty()).filterNot { it == command } + command).takeLast(50)
        commandHistoryByConv[sessionKey] = nextHist
        if (sessionKey == host.currentSessionKey()) {
            _commandHistory.value = nextHist
        }
        return nextHist
    }

    fun clearTerminal(convId: String? = null) {
        val key = convId ?: host.currentSessionKey()
        val cwd = getTerminalCwd(key)
        val next = listOf(
            TerminalEntry(
                id = StudioFormatUtils.generateId(),
                kind = "system",
                output = "Terminal dibersihkan. Direktori kerja aktif: $cwd",
                cwd = cwd,
            )
        )
        terminalEntriesByConv[key] = next
        if (key == host.currentSessionKey()) {
            _terminalEntries.value = next
        }
    }

    fun appendTerminalEntry(entry: TerminalEntry, convId: String? = null) {
        val key = convId ?: host.currentSessionKey()
        val prev = terminalEntriesByConv[key] ?: defaultTerminalWelcomeEntries(getTerminalCwd(key))
        val next = (prev + entry).takeLast(150)
        terminalEntriesByConv[key] = next
        if (key == host.currentSessionKey()) {
            _terminalEntries.value = next
        }
    }

    fun updateTerminalEntry(convId: String, entryId: String, fallbackCwd: String = "~/adam-app", transform: (TerminalEntry) -> TerminalEntry) {
        val updated = (terminalEntriesByConv[convId] ?: defaultTerminalWelcomeEntries(fallbackCwd)).map { entry ->
            if (entry.id == entryId) transform(entry) else entry
        }
        terminalEntriesByConv[convId] = updated
        if (convId == host.currentSessionKey()) {
            _terminalEntries.value = updated
        }
    }

    fun setDaytonaBusyFor(sessionKey: String, busy: Boolean, label: String = "") {
        host.sessionRegistry.setDaytonaBusy(sessionKey, busy, label)
        if (sessionKey == host.currentSessionKey()) {
            _daytonaBusy.value = busy
            _daytonaCommandLabel.value = if (busy) label else ""
        }
    }

    fun setVmTelemetryLoadingFor(sessionKey: String, loading: Boolean) {
        host.sessionRegistry.setVmTelemetryLoading(sessionKey, loading)
        if (sessionKey == host.currentSessionKey()) {
            _vmTelemetryLoading.value = loading
        }
    }

    fun currentTelemetry(convId: String): DaytonaVmTelemetry? = vmTelemetryByConv[convId]

    fun recordTelemetry(convId: String, telemetry: DaytonaVmTelemetry, appendHistory: Boolean = true) {
        val nextHist = if (appendHistory) {
            val prevHist = vmTelemetryHistoryByConv[convId].orEmpty().filter { it.sandboxId == telemetry.sandboxId }
            (prevHist + telemetry).takeLast(18)
        } else {
            vmTelemetryHistoryByConv[convId].orEmpty()
        }
        vmTelemetryByConv[convId] = telemetry
        if (appendHistory) {
            vmTelemetryHistoryByConv[convId] = nextHist
        }
        vmTelemetryErrorByConv.remove(convId)
        if (convId == host.currentSessionKey()) {
            _vmTelemetry.value = telemetry
            if (appendHistory) {
                _vmTelemetryHistory.value = nextHist
            }
            _vmTelemetryError.value = null
        }
    }

    fun setTelemetryError(convId: String, message: String?) {
        if (message == null) {
            vmTelemetryErrorByConv.remove(convId)
        } else {
            vmTelemetryErrorByConv[convId] = message
        }
        if (convId == host.currentSessionKey()) {
            _vmTelemetryError.value = message
        }
    }

    fun clearTelemetry(convId: String, clearHistory: Boolean = true) {
        vmTelemetryByConv.remove(convId)
        if (clearHistory) {
            vmTelemetryHistoryByConv.remove(convId)
        }
        vmTelemetryErrorByConv.remove(convId)
        if (convId == host.currentSessionKey()) {
            _vmTelemetry.value = null
            if (clearHistory) {
                _vmTelemetryHistory.value = emptyList()
            }
            _vmTelemetryError.value = null
        }
    }
}
