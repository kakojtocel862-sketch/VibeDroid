package dev.vibedroid.app.ui.screens

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.vibedroid.app.R
import dev.vibedroid.app.config.OpenCodeConfigManager
import dev.vibedroid.app.config.RouterModel
import dev.vibedroid.app.data.model.ChatMessage
import dev.vibedroid.app.data.model.EnginePhase
import dev.vibedroid.app.data.model.EngineStatus
import dev.vibedroid.app.data.model.PartKind
import dev.vibedroid.app.data.model.PendingPermission
import dev.vibedroid.app.data.model.ProviderKey
import dev.vibedroid.app.data.model.SkillSummary
import dev.vibedroid.app.data.model.UiPart
import dev.vibedroid.app.data.network.OpenCodeClient
import dev.vibedroid.app.data.network.OpenCodeEvent
import dev.vibedroid.app.data.prefs.AppPreferences
import dev.vibedroid.app.data.repo.GitReleaseRepository
import dev.vibedroid.app.engine.EngineStateHolder
import dev.vibedroid.app.engine.LinuxSandboxManager
import dev.vibedroid.app.ui.UiMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject

data class AgentUiState(
    val workspace: String = "",
    val selectedModel: String = AppPreferences.AUTO_MODEL,
    val providers: List<ProviderKey> = emptyList(),
    val models: List<RouterModel> = emptyList(),
    val skills: List<SkillSummary> = emptyList(),
    val branch: String = "",
    val engineStatus: EngineStatus = EngineStatus(),
    val connected: Boolean = false,
    val messages: List<ChatMessage> = emptyList(),
    val streaming: Boolean = false,
    val permissions: List<PendingPermission> = emptyList(),
    val sessionId: String = "",
    val input: String = "",
    val error: UiMessage? = null,
    val notice: UiMessage? = null,
    val showWorkspaceSheet: Boolean = false,
    val showModelSheet: Boolean = false,
    val showSkillsSheet: Boolean = false,
    val workspacePathInput: String = "",
    val workspaceMessage: UiMessage? = null,
    val storageAccess: Boolean = false,
)

@HiltViewModel
class AgentViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val prefs: AppPreferences,
    private val config: OpenCodeConfigManager,
    private val client: OpenCodeClient,
    private val sandbox: LinuxSandboxManager,
    private val holder: EngineStateHolder,
    private val gitRepo: GitReleaseRepository,
) : ViewModel() {

    private val _ui = MutableStateFlow(AgentUiState(workspace = prefs.defaultWorkingDir()))
    val ui: StateFlow<AgentUiState> = _ui.asStateFlow()

    private var eventsJob: Job? = null
    private var connectivityJob: Job? = null
    private var wasRunning = false

    init {
        _ui.update {
            it.copy(
                workspace = prefs.defaultWorkingDir(),
                skills = config.enabledSkills(),
                storageAccess = sandbox.hasStorageAccess(),
                engineStatus = holder.status.value,
                connected = false,
            )
        }
        viewModelScope.launch {
            prefs.workingDir.collect { dir ->
                val previous = _ui.value.workspace
                _ui.update { it.copy(workspace = dir, workspacePathInput = dir) }
                if (previous != dir) {
                    resetSession()
                    refreshBranch()
                }
            }
        }
        viewModelScope.launch {
            prefs.selectedModel.collect { model ->
                _ui.update { it.copy(selectedModel = model) }
            }
        }
        viewModelScope.launch {
            prefs.providers.collect { providers ->
                _ui.update { it.copy(providers = providers, models = config.exposedModels(providers)) }
            }
        }
        viewModelScope.launch {
            holder.status.collect { status ->
                _ui.update { it.copy(engineStatus = status) }
            }
        }
        viewModelScope.launch {
            holder.status
                .map { it.phase == EnginePhase.RUNNING }
                .distinctUntilChanged()
                .collect { running ->
                    if (running) {
                        startEvents()
                        startConnectivityLoop()
                    } else {
                        stopStreamingJobs()
                    }
                    wasRunning = running
                }
        }
    }

    private fun stopStreamingJobs() {
        connectivityJob?.cancel()
        connectivityJob = null
        eventsJob?.cancel()
        eventsJob = null
        _ui.update { it.copy(connected = false, streaming = false, permissions = emptyList()) }
    }

    private fun startEvents() {
        eventsJob?.cancel()
        eventsJob = viewModelScope.launch {
            client.events(_ui.value.workspace).collect { event -> handleEvent(event) }
        }
    }

    private fun startConnectivityLoop() {
        connectivityJob?.cancel()
        connectivityJob = viewModelScope.launch {
            while (isActive) {
                val reachable = withContext(Dispatchers.IO) { client.isReachable() }
                val previous = _ui.value.connected
                _ui.update { it.copy(connected = reachable) }
                if (reachable && !previous && eventsJob?.isActive != true) {
                    startEvents()
                }
                delay(4_000)
            }
        }
    }

    private fun resetSession() {
        _ui.update {
            it.copy(
                sessionId = "",
                messages = emptyList(),
                permissions = emptyList(),
                streaming = false,
                error = null,
                notice = null,
            )
        }
    }

    private fun handleEvent(event: OpenCodeEvent) {
        val state = _ui.value
        val activeSession = state.sessionId
        when (event) {
            is OpenCodeEvent.MessageUpserted -> {
                if (event.sessionId.isNotBlank() && activeSession.isNotBlank() && event.sessionId != activeSession) return
                _ui.update { current ->
                    val index = current.messages.indexOfFirst { it.id == event.id }
                    if (index >= 0) {
                        val list = current.messages.toMutableList()
                        list[index] = list[index].copy(role = event.role)
                        current.copy(messages = list)
                    } else {
                        current.copy(messages = current.messages + ChatMessage(id = event.id, role = event.role))
                    }
                }
            }
            is OpenCodeEvent.PartUpserted -> {
                if (event.sessionId.isNotBlank() && activeSession.isNotBlank() && event.sessionId != activeSession) return
                _ui.update { current ->
                    val messages = current.messages.toMutableList()
                    var index = messages.indexOfFirst { it.id == event.messageId }
                    if (index < 0) {
                        messages.add(ChatMessage(id = event.messageId, role = "assistant"))
                        index = messages.lastIndex
                    }
                    val message = messages[index]
                    val parts = message.parts.toMutableList()
                    val partIndex = parts.indexOfFirst { it.id == event.part.id }
                    if (partIndex >= 0) parts[partIndex] = mergePart(parts[partIndex], event.part) else parts.add(event.part)
                    messages[index] = message.copy(parts = parts)
                    current.copy(messages = messages)
                }
            }
            is OpenCodeEvent.MessageRemoved -> {
                _ui.update { current ->
                    current.copy(messages = current.messages.filterNot { it.id == event.messageId })
                }
            }
            is OpenCodeEvent.SessionIdle -> {
                if (event.sessionId.isNotBlank() && activeSession.isNotBlank() && event.sessionId != activeSession) return
                _ui.update { it.copy(streaming = false) }
                refreshBranch()
            }
            is OpenCodeEvent.SessionError -> {
                if (event.sessionId.isNotBlank() && activeSession.isNotBlank() && event.sessionId != activeSession) return
                _ui.update {
                    it.copy(
                        streaming = false,
                        error = if (event.message.isBlank()) {
                            UiMessage(R.string.error_generic)
                        } else {
                            UiMessage(R.string.error_with_reason, listOf(event.message))
                        },
                    )
                }
            }
            is OpenCodeEvent.PermissionAsked -> {
                if (event.permission.sessionId.isNotBlank() && activeSession.isNotBlank() &&
                    event.permission.sessionId != activeSession
                ) return
                _ui.update { current ->
                    if (current.permissions.any { it.id == event.permission.id }) current
                    else current.copy(permissions = current.permissions + event.permission)
                }
            }
            is OpenCodeEvent.PermissionReplied -> {
                _ui.update { current ->
                    current.copy(permissions = current.permissions.filterNot { it.id == event.requestId })
                }
            }
            is OpenCodeEvent.SessionUpdated -> Unit
        }
    }

    /** Keeps the expanded tool output when a later event has an empty output field. */
    private fun mergePart(old: UiPart, new: UiPart): UiPart {
        if (new.kind != old.kind) return new
        return new.copy(
            input = new.input.ifBlank { old.input },
            output = new.output.ifBlank { old.output },
            error = new.error.ifBlank { old.error },
            diff = new.diff.ifEmpty { old.diff },
            title = new.title.ifBlank { old.title },
            text = new.text.ifEmpty { old.text },
        )
    }

    // -----------------------------------------------------------------------
    // Chat actions
    // -----------------------------------------------------------------------

    fun onInputChange(value: String) {
        _ui.update { it.copy(input = value) }
    }

    fun dismissBanners() {
        _ui.update { it.copy(error = null, notice = null) }
    }

    fun send() {
        val state = _ui.value
        val text = state.input.trim()
        if (text.isEmpty()) {
            _ui.update { it.copy(error = UiMessage(R.string.error_no_text)) }
            return
        }
        if (state.engineStatus.phase != EnginePhase.RUNNING) {
            _ui.update { it.copy(error = UiMessage(R.string.error_engine_not_running)) }
            return
        }
        if (state.workspace.isBlank()) {
            _ui.update { it.copy(error = UiMessage(R.string.error_no_workspace)) }
            return
        }
        _ui.update { it.copy(input = "", streaming = true, error = null, notice = null) }
        viewModelScope.launch {
            try {
                var sessionId = _ui.value.sessionId
                if (sessionId.isBlank()) {
                    sessionId = client.createSession(state.workspace).getOrThrow()
                    _ui.update { it.copy(sessionId = sessionId) }
                }
                client.sendPrompt(sessionId, state.workspace, _ui.value.selectedModel, text).getOrThrow()
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (t: Throwable) {
                val reason = t.message?.takeIf { it.isNotBlank() } ?: context.getString(R.string.agent_send_failed)
                _ui.update {
                    it.copy(
                        streaming = false,
                        input = if (it.input.isBlank()) text else it.input,
                        error = UiMessage(R.string.error_with_reason, listOf(reason)),
                    )
                }
            }
        }
    }

    fun stop() {
        val state = _ui.value
        _ui.update { it.copy(streaming = false) }
        if (state.sessionId.isBlank()) return
        viewModelScope.launch {
            client.abortSession(state.sessionId, state.workspace)
        }
    }

    fun newChat() {
        stop()
        resetSession()
    }

    fun replyPermission(permission: PendingPermission, reply: String) {
        viewModelScope.launch {
            val sessionId = permission.sessionId.ifBlank { _ui.value.sessionId }
            val result = client.replyPermission(sessionId, permission.id, reply, _ui.value.workspace)
            if (result.isSuccess) {
                _ui.update { current ->
                    current.copy(permissions = current.permissions.filterNot { it.id == permission.id })
                }
            } else {
                val reason = result.exceptionOrNull()?.message ?: context.getString(R.string.error_generic)
                _ui.update { it.copy(error = UiMessage(R.string.error_with_reason, listOf(reason))) }
            }
        }
    }

    // -----------------------------------------------------------------------
    // Workspace / model / skills
    // -----------------------------------------------------------------------

    fun openWorkspaceSheet() {
        _ui.update { it.copy(showWorkspaceSheet = true, workspacePathInput = it.workspace, workspaceMessage = null, storageAccess = sandbox.hasStorageAccess()) }
    }

    fun closeWorkspaceSheet() {
        _ui.update { it.copy(showWorkspaceSheet = false, workspaceMessage = null) }
    }

    fun onWorkspacePathInputChange(value: String) {
        _ui.update { it.copy(workspacePathInput = value) }
    }

    fun refreshStorageAccess() {
        _ui.update { it.copy(storageAccess = sandbox.hasStorageAccess()) }
    }

    fun setWorkspacePath(path: String) {
        val trimmed = path.trim()
        if (trimmed.isEmpty()) {
            _ui.update { it.copy(workspaceMessage = UiMessage(R.string.error_invalid_workspace)) }
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            val dir = File(trimmed)
            val valid = if (dir.exists()) {
                dir.isDirectory && dir.canRead()
            } else {
                runCatching { dir.mkdirs() }.getOrDefault(false)
            }
            if (!valid) {
                _ui.update { it.copy(workspaceMessage = UiMessage(R.string.error_invalid_workspace)) }
            } else {
                prefs.setWorkingDir(dir.absolutePath)
                _ui.update {
                    it.copy(
                        workspaceMessage = UiMessage(R.string.agent_workspace_changed),
                        notice = UiMessage(R.string.agent_workspace_changed),
                        showWorkspaceSheet = false,
                        error = null,
                    )
                }
            }
        }
    }

    fun useInternalWorkspace() {
        val dir = prefs.defaultWorkingDir()
        setWorkspacePath(dir.absolutePath)
    }

    fun openModelSheet() {
        _ui.update { it.copy(showModelSheet = true) }
    }

    fun closeModelSheet() {
        _ui.update { it.copy(showModelSheet = false) }
    }

    fun selectModel(id: String) {
        viewModelScope.launch {
            prefs.setSelectedModel(id)
            _ui.update { it.copy(selectedModel = id, showModelSheet = false) }
        }
    }

    fun openSkillsSheet() {
        _ui.update { it.copy(showSkillsSheet = true, skills = config.enabledSkills()) }
    }

    fun closeSkillsSheet() {
        _ui.update { it.copy(showSkillsSheet = false) }
    }

    fun refreshSkills() {
        _ui.update { it.copy(skills = config.enabledSkills()) }
    }

    private fun refreshBranch() {
        val workspace = _ui.value.workspace
        if (workspace.isBlank()) {
            _ui.update { it.copy(branch = "") }
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            val branch = runCatching {
                if (!gitRepo.isGitRepo(workspace)) {
                    ""
                } else {
                    gitRepo.status(workspace).getOrNull()?.branch?.takeIf { it.isNotBlank() }
                        ?: context.getString(R.string.git_branch_unknown)
                }
            }.getOrDefault("")
            _ui.update { it.copy(branch = branch) }
        }
    }
}
