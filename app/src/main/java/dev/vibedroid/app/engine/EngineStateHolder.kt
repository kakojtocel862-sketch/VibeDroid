package dev.vibedroid.app.engine

import dev.vibedroid.app.data.model.EngineStatus
import dev.vibedroid.app.data.model.InstallState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import javax.inject.Inject
import javax.inject.Singleton

/** Single source of truth for engine and installer state, shared by the service and UI. */
@Singleton
class EngineStateHolder @Inject constructor() {
    private val _status = MutableStateFlow(EngineStatus())
    val status: StateFlow<EngineStatus> = _status.asStateFlow()

    private val _logs = MutableStateFlow<List<String>>(emptyList())
    val logs: StateFlow<List<String>> = _logs.asStateFlow()

    private val _install = MutableStateFlow(InstallState())
    val install: StateFlow<InstallState> = _install.asStateFlow()

    fun updateStatus(transform: (EngineStatus) -> EngineStatus) {
        _status.update(transform)
    }

    fun setStatus(status: EngineStatus) {
        _status.value = status
    }

    fun appendLog(line: String) {
        val trimmed = line.trimEnd()
        if (trimmed.isBlank()) return
        _logs.update { current -> (current + trimmed).takeLast(MAX_LOGS) }
    }

    fun appendLogs(lines: List<String>) {
        if (lines.isEmpty()) return
        _logs.update { current -> (current + lines.map { it.trimEnd() }.filter { it.isNotBlank() }).takeLast(MAX_LOGS) }
    }

    fun clearLogs() {
        _logs.value = emptyList()
    }

    fun updateInstall(transform: (InstallState) -> InstallState) {
        _install.update(transform)
    }

    fun setInstall(state: InstallState) {
        _install.value = state
    }

    companion object {
        const val MAX_LOGS = 400
    }
}
