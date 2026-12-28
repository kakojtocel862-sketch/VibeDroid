package dev.vibedroid.app.ui.screens

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.vibedroid.app.R
import dev.vibedroid.app.config.OpenCodeConfigManager
import dev.vibedroid.app.data.model.EngineStatus
import dev.vibedroid.app.data.model.InstallState
import dev.vibedroid.app.data.model.InstallStep
import dev.vibedroid.app.data.model.ProviderCatalog
import dev.vibedroid.app.data.model.ProviderKey
import dev.vibedroid.app.data.network.OpenCodeClient
import dev.vibedroid.app.data.prefs.AppPreferences
import dev.vibedroid.app.engine.EngineCommands
import dev.vibedroid.app.engine.EngineStateHolder
import dev.vibedroid.app.engine.LinuxSandboxManager
import dev.vibedroid.app.ui.UiMessage
import dev.vibedroid.app.util.LanguageManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID
import javax.inject.Inject

data class KeyFormState(
    val id: String = "",
    val isNew: Boolean = true,
    val providerId: String = "openrouter",
    val label: String = "",
    val apiKey: String = "",
    val priorityText: String = "10",
    val modelsText: String = "",
    val baseUrlOverride: String = "",
    val enabled: Boolean = true,
    val showKey: Boolean = false,
    val pinging: Boolean = false,
    val pingMessage: UiMessage? = null,
    val pingOk: Boolean? = null,
    val lastStatus: String = ProviderKey.STATUS_UNKNOWN,
    val latencyMs: Long = 0L,
    val lastError: String = "",
) {
    fun toProviderKey(): ProviderKey = ProviderKey(
        id = id,
        providerId = providerId,
        label = label.trim(),
        apiKey = apiKey.trim(),
        priority = priorityText.trim().toIntOrNull() ?: 10,
        enabled = enabled,
        baseUrlOverride = baseUrlOverride.trim(),
        models = modelsText.split(',').map { it.trim() }.filter { it.isNotEmpty() },
        lastStatus = lastStatus,
        lastCheckedAt = if (lastStatus == ProviderKey.STATUS_UNKNOWN) 0L else System.currentTimeMillis(),
        latencyMs = latencyMs,
        lastError = lastError,
    )
}

data class EngineUiState(
    val languageTag: String = "en",
    val engine: EngineStatus = EngineStatus(),
    val logs: List<String> = emptyList(),
    val install: InstallState = InstallState(),
    val autoStart: Boolean = true,
    val providers: List<ProviderKey> = emptyList(),
    val pingingIds: Set<String> = emptySet(),
    val keyForm: KeyFormState? = null,
    val deleteKey: ProviderKey? = null,
    val banner: UiMessage? = null,
    val terminalInput: String = "",
    val terminalLines: List<String> = emptyList(),
    val terminalRunning: Boolean = false,
    val configTab: String = CONFIG_OPENCODE,
    val opencodeText: String = "",
    val routerText: String = "",
    val agentsText: String = "",
    val configLoading: Boolean = true,
    val configSaving: Boolean = false,
    val configError: UiMessage? = null,
) {
    companion object {
        const val CONFIG_OPENCODE = "opencode"
        const val CONFIG_ROUTER = "router"
        const val CONFIG_AGENTS = "agents"
    }
}

@HiltViewModel
class EngineViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val prefs: AppPreferences,
    private val sandbox: LinuxSandboxManager,
    private val holder: EngineStateHolder,
    private val config: OpenCodeConfigManager,
    private val client: OpenCodeClient,
) : ViewModel() {

    private val _ui = MutableStateFlow(EngineUiState(languageTag = LanguageManager.currentTag()))
    val ui: StateFlow<EngineUiState> = _ui.asStateFlow()

    init {
        viewModelScope.launch {
            holder.status.collect { status -> _ui.update { it.copy(engine = status) } }
        }
        viewModelScope.launch {
            holder.logs.collect { logs -> _ui.update { it.copy(logs = logs) } }
        }
        viewModelScope.launch {
            holder.install.collect { install -> _ui.update { it.copy(install = install) } }
        }
        viewModelScope.launch {
            prefs.autoStart.collect { value -> _ui.update { it.copy(autoStart = value) } }
        }
        viewModelScope.launch {
            prefs.providers.collect { list -> _ui.update { it.copy(providers = list.sortedBy { key -> key.priority }) } }
        }
        loadConfig()
    }

    fun refreshLanguage(tag: String) {
        _ui.update { it.copy(languageTag = tag) }
    }

    fun setLanguage(tag: String) {
        LanguageManager.setLanguage(tag)
    }

    fun dismissBanner() = _ui.update { it.copy(banner = null) }

    // -----------------------------------------------------------------------
    // Engine control
    // -----------------------------------------------------------------------

    fun startEngine() = EngineCommands.start(context)

    fun stopEngine() = EngineCommands.stop(context)

    fun restartEngine() = EngineCommands.restart(context)

    fun setAutoStart(value: Boolean) {
        viewModelScope.launch { prefs.setAutoStart(value) }
    }

    fun reinstallPackages() {
        if (holder.install.value.running) return
        if (!sandbox.isRootfsInstalled()) {
            _ui.update { it.copy(banner = UiMessage(R.string.error_engine_rootfs_missing)) }
            return
        }
        holder.clearLogs()
        holder.updateInstall {
            it.copy(running = true, step = InstallStep.PACKAGES, detail = "", error = null, packagesReady = false)
        }
        viewModelScope.launch {
            val result = sandbox.installBasePackages { line -> holder.appendLog(line) }
            result.onSuccess { exit ->
                if (exit == 0) {
                    holder.updateInstall {
                        it.copy(running = false, step = InstallStep.DONE, packagesReady = true, error = null)
                    }
                    holder.updateStatus { it.copy(basePackagesInstalled = true) }
                    _ui.update { it.copy(banner = UiMessage(R.string.onboarding_packages_ready)) }
                } else {
                    val message = context.getString(R.string.engine_terminal_done, exit)
                    holder.updateInstall { it.copy(running = false, error = message) }
                    _ui.update { it.copy(banner = UiMessage(R.string.error_with_reason, listOf(message))) }
                }
            }.onFailure { throwable ->
                val message = throwable.message?.takeIf { it.isNotBlank() } ?: throwable.javaClass.simpleName
                holder.updateInstall { it.copy(running = false, error = message) }
                _ui.update { it.copy(banner = UiMessage(R.string.error_with_reason, listOf(message))) }
            }
        }
    }

    fun clearLogs() {
        holder.clearLogs()
    }

    // -----------------------------------------------------------------------
    // API key pool
    // -----------------------------------------------------------------------

    fun openAddKey() {
        _ui.update {
            it.copy(
                keyForm = KeyFormState(
                    id = UUID.randomUUID().toString(),
                    isNew = true,
                    priorityText = ((it.providers.maxOfOrNull { key -> key.priority } ?: 0) + 1).toString(),
                ),
                banner = null,
            )
        }
    }

    fun openEditKey(key: ProviderKey) {
        _ui.update {
            it.copy(
                keyForm = KeyFormState(
                    id = key.id,
                    isNew = false,
                    providerId = key.providerId,
                    label = key.label,
                    apiKey = key.apiKey,
                    priorityText = key.priority.toString(),
                    modelsText = key.models.joinToString(", "),
                    baseUrlOverride = key.baseUrlOverride,
                    enabled = key.enabled,
                    lastStatus = key.lastStatus,
                    latencyMs = key.latencyMs,
                    lastError = key.lastError,
                ),
                banner = null,
            )
        }
    }

    fun closeKeyForm() {
        _ui.update { it.copy(keyForm = null) }
    }

    private fun updateKeyForm(transform: (KeyFormState) -> KeyFormState) {
        _ui.update { state -> state.keyForm?.let { state.copy(keyForm = transform(it)) } ?: state }
    }

    fun onKeyProviderChange(providerId: String) {
        updateKeyForm { form ->
            form.copy(
                providerId = providerId,
                baseUrlOverride = if (providerId == form.providerId) form.baseUrlOverride else "",
                modelsText = if (providerId == form.providerId) form.modelsText else "",
                pingMessage = null,
                pingOk = null,
                lastStatus = ProviderKey.STATUS_UNKNOWN,
                latencyMs = 0L,
                lastError = "",
            )
        }
    }

    fun onKeyLabelChange(value: String) = updateKeyForm { it.copy(label = value) }
    fun onKeyValueChange(value: String) = updateKeyForm { it.copy(apiKey = value, pingMessage = null, pingOk = null) }
    fun onKeyPriorityChange(value: String) = updateKeyForm { it.copy(priorityText = value.filter { ch -> ch.isDigit() }) }
    fun onKeyModelsChange(value: String) = updateKeyForm { it.copy(modelsText = value) }
    fun onKeyBaseUrlChange(value: String) = updateKeyForm { it.copy(baseUrlOverride = value) }
    fun onKeyEnabledChange(value: Boolean) = updateKeyForm { it.copy(enabled = value) }
    fun toggleShowKey() = updateKeyForm { it.copy(showKey = !it.showKey) }

    fun pingKeyForm() {
        val form = _ui.value.keyForm ?: return
        if (form.pinging) return
        val candidate = form.toProviderKey()
        val providerDef = ProviderCatalog.byId(candidate.providerId)
        if (providerDef.requiresKey && candidate.apiKey.isBlank()) {
            updateKeyForm {
                it.copy(
                    pingOk = false,
                    pingMessage = UiMessage(R.string.engine_key_ping_fail, listOf(context.getString(R.string.error_empty_field))),
                    lastStatus = ProviderKey.STATUS_FAIL,
                    lastError = context.getString(R.string.error_empty_field),
                )
            }
            return
        }
        val baseUrl = ProviderCatalog.effectiveBaseUrl(candidate)
        if (baseUrl.isBlank()) {
            updateKeyForm {
                it.copy(
                    pingOk = false,
                    pingMessage = UiMessage(R.string.engine_key_ping_fail, listOf(context.getString(R.string.error_empty_field))),
                    lastStatus = ProviderKey.STATUS_FAIL,
                    lastError = context.getString(R.string.error_empty_field),
                )
            }
            return
        }
        updateKeyForm { it.copy(pinging = true, pingMessage = null, pingOk = null) }
        viewModelScope.launch {
            val result = client.pingProvider(baseUrl, candidate.apiKey)
            result.onSuccess { latency ->
                updateKeyForm {
                    it.copy(
                        pinging = false,
                        pingOk = true,
                        pingMessage = UiMessage(R.string.engine_key_ping_ok, listOf(latency)),
                        lastStatus = ProviderKey.STATUS_OK,
                        latencyMs = latency,
                        lastError = "",
                    )
                }
                if (!form.isNew) {
                    prefs.updateProviderStatus(candidate.id, ProviderKey.STATUS_OK, latency, System.currentTimeMillis(), "")
                }
            }.onFailure { throwable ->
                val reason = throwable.message?.takeIf { it.isNotBlank() } ?: context.getString(R.string.error_ping_failed)
                updateKeyForm {
                    it.copy(
                        pinging = false,
                        pingOk = false,
                        pingMessage = UiMessage(R.string.engine_key_ping_fail, listOf(reason)),
                        lastStatus = ProviderKey.STATUS_FAIL,
                        latencyMs = 0L,
                        lastError = reason,
                    )
                }
                if (!form.isNew) {
                    prefs.updateProviderStatus(candidate.id, ProviderKey.STATUS_FAIL, 0L, System.currentTimeMillis(), reason)
                }
            }
        }
    }

    fun saveKeyForm() {
        val form = _ui.value.keyForm ?: return
        val candidate = form.toProviderKey()
        val def = ProviderCatalog.byId(candidate.providerId)
        if (def.requiresKey && candidate.apiKey.isBlank()) {
            updateKeyForm { it.copy(pingOk = false, pingMessage = UiMessage(R.string.error_empty_field)) }
            return
        }
        if (candidate.providerId == "custom" && ProviderCatalog.effectiveBaseUrl(candidate).isBlank()) {
            updateKeyForm { it.copy(pingOk = false, pingMessage = UiMessage(R.string.error_empty_field)) }
            return
        }
        viewModelScope.launch {
            prefs.addOrUpdateProvider(candidate)
            _ui.update { it.copy(keyForm = null, banner = UiMessage(R.string.engine_key_saved)) }
        }
    }

    fun requestDeleteKey(key: ProviderKey) {
        _ui.update { it.copy(deleteKey = key) }
    }

    fun dismissDeleteKey() {
        _ui.update { it.copy(deleteKey = null) }
    }

    fun confirmDeleteKey() {
        val key = _ui.value.deleteKey ?: return
        viewModelScope.launch {
            prefs.removeProvider(key.id)
            _ui.update { it.copy(deleteKey = null, banner = UiMessage(R.string.engine_key_deleted)) }
        }
    }

    fun toggleKeyEnabled(key: ProviderKey, enabled: Boolean) {
        viewModelScope.launch {
            prefs.addOrUpdateProvider(key.copy(enabled = enabled))
        }
    }

    fun pingSavedKey(key: ProviderKey) {
        if (key.id in _ui.value.pingingIds) return
        _ui.update { it.copy(pingingIds = it.pingingIds + key.id) }
        viewModelScope.launch {
            val providerDef = ProviderCatalog.byId(key.providerId)
            val baseUrl = ProviderCatalog.effectiveBaseUrl(key)
            val result = if (baseUrl.isBlank() || (providerDef.requiresKey && key.apiKey.isBlank())) {
                Result.failure(IllegalStateException(context.getString(R.string.error_empty_field)))
            } else {
                client.pingProvider(baseUrl, key.apiKey)
            }
            result.onSuccess { latency ->
                prefs.updateProviderStatus(key.id, ProviderKey.STATUS_OK, latency, System.currentTimeMillis(), "")
            }.onFailure { throwable ->
                val reason = throwable.message?.takeIf { it.isNotBlank() } ?: context.getString(R.string.error_ping_failed)
                prefs.updateProviderStatus(key.id, ProviderKey.STATUS_FAIL, 0L, System.currentTimeMillis(), reason)
            }
            _ui.update { it.copy(pingingIds = it.pingingIds - key.id) }
        }
    }

    // -----------------------------------------------------------------------
    // Terminal
    // -----------------------------------------------------------------------

    fun onTerminalInputChange(value: String) = _ui.update { it.copy(terminalInput = value) }

    fun clearTerminal() {
        if (_ui.value.terminalRunning) return
        _ui.update { it.copy(terminalLines = emptyList()) }
    }

    fun runTerminalCommand() {
        val state = _ui.value
        if (state.terminalRunning) return
        val command = state.terminalInput.trim()
        if (command.isEmpty()) return
        if (!sandbox.isRootfsInstalled()) {
            _ui.update {
                it.copy(
                    terminalLines = (it.terminalLines + context.getString(R.string.engine_terminal_not_installed))
                        .takeLast(MAX_TERMINAL_LINES),
                )
            }
            return
        }
        _ui.update {
            it.copy(
                terminalInput = "",
                terminalRunning = true,
                terminalLines = (it.terminalLines + context.getString(R.string.engine_terminal_prompt, command)).takeLast(MAX_TERMINAL_LINES),
            )
        }
        viewModelScope.launch {
            try {
                val exit = withContext(Dispatchers.IO) {
                    sandbox.execStreaming(command, "/root") { line ->
                        _ui.update { current ->
                            current.copy(
                                terminalLines = (current.terminalLines + line).takeLast(MAX_TERMINAL_LINES),
                            )
                        }
                    }
                }
                val doneLine = context.getString(R.string.engine_terminal_done, exit)
                _ui.update {
                    it.copy(
                        terminalRunning = false,
                        terminalLines = (it.terminalLines + doneLine).takeLast(MAX_TERMINAL_LINES),
                    )
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (throwable: Throwable) {
                val reason = throwable.message?.takeIf { it.isNotBlank() } ?: throwable.javaClass.simpleName
                val line = context.getString(R.string.engine_terminal_failed, reason)
                _ui.update {
                    it.copy(
                        terminalRunning = false,
                        terminalLines = (it.terminalLines + line).takeLast(MAX_TERMINAL_LINES),
                    )
                }
            }
        }
    }

    // -----------------------------------------------------------------------
    // Configuration files
    // -----------------------------------------------------------------------

    fun loadConfig() {
        _ui.update { it.copy(configLoading = true, configError = null) }
        viewModelScope.launch {
            val opencode = runCatching { config.readOpencodeJson() }.getOrDefault("")
            val router = runCatching { config.readRouterJson() }.getOrDefault("{}")
            val agents = runCatching { config.readAgentsMd() }.getOrDefault("")
            _ui.update {
                it.copy(
                    configLoading = false,
                    opencodeText = opencode,
                    routerText = router,
                    agentsText = agents,
                )
            }
        }
    }

    fun selectConfigTab(tab: String) {
        _ui.update { it.copy(configTab = tab, configError = null) }
        if (tab == EngineUiState.CONFIG_OPENCODE || tab == EngineUiState.CONFIG_AGENTS) {
            viewModelScope.launch {
                runCatching {
                    if (tab == EngineUiState.CONFIG_OPENCODE) {
                        val text = config.readOpencodeJson()
                        _ui.update { it.copy(opencodeText = text) }
                    } else {
                        val text = config.readAgentsMd()
                        _ui.update { it.copy(agentsText = text) }
                    }
                }
            }
        }
    }

    fun onConfigTextChange(value: String) {
        _ui.update { state ->
            when (state.configTab) {
                EngineUiState.CONFIG_OPENCODE -> state.copy(opencodeText = value, configError = null)
                EngineUiState.CONFIG_AGENTS -> state.copy(agentsText = value, configError = null)
                else -> state
            }
        }
    }

    fun saveConfig() {
        val state = _ui.value
        if (state.configSaving) return
        val tab = state.configTab
        if (tab == EngineUiState.CONFIG_ROUTER) return
        _ui.update { it.copy(configSaving = true, configError = null, banner = null) }
        viewModelScope.launch {
            val result = if (tab == EngineUiState.CONFIG_OPENCODE) {
                config.writeOpencodeJson(state.opencodeText)
            } else {
                runCatching { config.writeAgentsMd(state.agentsText) }
            }
            result.onSuccess {
                _ui.update { it.copy(configSaving = false, banner = UiMessage(R.string.engine_config_saved)) }
                if (tab == EngineUiState.CONFIG_OPENCODE) {
                    // reload router.json too, since a sync may have refreshed it
                    val fallbackRouter = _ui.value.routerText
                    val router = runCatching { config.readRouterJson() }.getOrDefault(fallbackRouter)
                    _ui.update { current -> current.copy(routerText = router) }
                }
            }.onFailure { throwable ->
                val invalid = throwable.message == "invalid_json"
                _ui.update {
                    it.copy(
                        configSaving = false,
                        configError = if (invalid) UiMessage(R.string.error_invalid_json) else UiMessage(
                            R.string.error_with_reason,
                            listOf(throwable.message?.takeIf { m -> m.isNotBlank() } ?: context.getString(R.string.error_generic)),
                        ),
                    )
                }
            }
        }
    }

    companion object {
        private const val MAX_TERMINAL_LINES = 400
    }
}
