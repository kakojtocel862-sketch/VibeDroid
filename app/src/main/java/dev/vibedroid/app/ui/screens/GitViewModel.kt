package dev.vibedroid.app.ui.screens

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.vibedroid.app.R
import dev.vibedroid.app.data.auth.AuthAccount
import dev.vibedroid.app.data.auth.DeviceAuthManager
import dev.vibedroid.app.data.auth.DeviceCode
import dev.vibedroid.app.data.model.GitCommit
import dev.vibedroid.app.data.model.GitProvider
import dev.vibedroid.app.data.model.GitStatus
import dev.vibedroid.app.data.model.PollResult
import dev.vibedroid.app.data.model.ReleaseAttachment
import dev.vibedroid.app.data.model.ReleaseRequest
import dev.vibedroid.app.data.network.OpenCodeClient
import dev.vibedroid.app.data.prefs.AppPreferences
import dev.vibedroid.app.data.repo.GitReleaseRepository
import dev.vibedroid.app.ui.UiMessage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject

sealed interface DeviceFlowState {
    data object Idle : DeviceFlowState
    data object Requesting : DeviceFlowState
    data class Waiting(
        val provider: GitProvider,
        val code: DeviceCode,
        val expiresAt: Long,
        val intervalSec: Int,
        val clientId: String,
        val slowDown: Boolean = false,
    ) : DeviceFlowState

    data class Error(val messageRes: Int, val detail: String = "") : DeviceFlowState
}

data class GitUiState(
    val workspace: String = "",
    val githubAccount: AuthAccount? = null,
    val gitlabAccount: AuthAccount? = null,
    val githubConnected: Boolean = false,
    val gitlabConnected: Boolean = false,
    val githubClientId: String = "",
    val gitlabClientId: String = "",
    val gitlabBaseUrl: String = "https://gitlab.com",
    val showAuthSettings: Boolean = false,
    val flow: DeviceFlowState = DeviceFlowState.Idle,
    val repoChecked: Boolean = false,
    val isRepo: Boolean = false,
    val repoProvider: GitProvider = GitProvider.GITHUB,
    val status: GitStatus? = null,
    val statusError: String? = null,
    val commits: List<GitCommit> = emptyList(),
    val remoteUrl: String = "",
    val cloneUrl: String = "",
    val cloneTarget: String = "",
    val cloneProvider: GitProvider = GitProvider.GITHUB,
    val cloning: Boolean = false,
    val commitMessage: String = "",
    val committing: Boolean = false,
    val pushing: Boolean = false,
    val banner: UiMessage? = null,
    val releaseTag: String = "",
    val releaseName: String = "",
    val releaseNotes: String = "",
    val releaseDraft: Boolean = false,
    val releasePrerelease: Boolean = false,
    val releaseProvider: GitProvider = GitProvider.GITHUB,
    val releaseRepoSlug: String = "",
    val attachments: List<ReleaseAttachment> = emptyList(),
    val generatingNotes: Boolean = false,
    val publishing: Boolean = false,
    val uploadProgress: String? = null,
    val publishedUrl: String = "",
    val publishedFiles: List<String> = emptyList(),
)

@HiltViewModel
class GitViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val prefs: AppPreferences,
    private val auth: DeviceAuthManager,
    private val gitRepo: GitReleaseRepository,
    private val client: OpenCodeClient,
) : ViewModel() {

    private val _ui = MutableStateFlow(GitUiState())
    val ui: StateFlow<GitUiState> = _ui.asStateFlow()

    private var authJob: Job? = null

    init {
        viewModelScope.launch {
            prefs.workingDir.collect { dir ->
                val changed = _ui.value.workspace != dir
                _ui.update { it.copy(workspace = dir) }
                if (changed) refreshRepo()
            }
        }
        viewModelScope.launch {
            prefs.githubClientId.collect { id -> _ui.update { it.copy(githubClientId = id) } }
        }
        viewModelScope.launch {
            prefs.gitlabClientId.collect { id -> _ui.update { it.copy(gitlabClientId = id) } }
        }
        viewModelScope.launch {
            prefs.gitlabBaseUrl.collect { base -> _ui.update { it.copy(gitlabBaseUrl = base) } }
        }
        loadAccounts()
    }

    private fun loadAccounts() {
        val github = auth.cachedAccount(GitProvider.GITHUB)
        val gitlab = auth.cachedAccount(GitProvider.GITLAB)
        _ui.update { current ->
            current.copy(
                githubAccount = github,
                gitlabAccount = gitlab,
                githubConnected = auth.token(GitProvider.GITHUB) != null,
                gitlabConnected = auth.token(GitProvider.GITLAB) != null,
                releaseProvider = when {
                    auth.token(GitProvider.GITHUB) != null -> GitProvider.GITHUB
                    auth.token(GitProvider.GITLAB) != null -> GitProvider.GITLAB
                    else -> current.releaseProvider
                },
            )
        }
        for (provider in listOf(GitProvider.GITHUB, GitProvider.GITLAB)) {
            val token = auth.token(provider) ?: continue
            val cached = if (provider == GitProvider.GITHUB) github else gitlab
            if (cached != null) continue
            viewModelScope.launch {
                val account = auth.fetchAccount(provider, token, _ui.value.gitlabBaseUrl).getOrNull() ?: return@launch
                _ui.update { current ->
                    if (provider == GitProvider.GITHUB) current.copy(githubAccount = account)
                    else current.copy(gitlabAccount = account)
                }
            }
        }
    }

    // -----------------------------------------------------------------------
    // Account / device flow
    // -----------------------------------------------------------------------

    fun openAuthSettings() {
        _ui.update { it.copy(showAuthSettings = true) }
    }

    fun closeAuthSettings() {
        _ui.update { it.copy(showAuthSettings = false) }
    }

    fun saveAuthSettings(githubClientId: String, gitlabClientId: String, gitlabBaseUrl: String) {
        viewModelScope.launch {
            prefs.setGithubClientId(githubClientId)
            prefs.setGitlabClientId(gitlabClientId)
            prefs.setGitlabBaseUrl(gitlabBaseUrl)
            _ui.update { it.copy(showAuthSettings = false, banner = UiMessage(R.string.common_saved)) }
            // Drop cached accounts only if the base URL changed is unnecessary; tokens stay valid.
        }
    }

    fun startDeviceAuth(provider: GitProvider) {
        val state = _ui.value
        val clientId = when (provider) {
            GitProvider.GITHUB -> state.githubClientId
            GitProvider.GITLAB -> state.gitlabClientId
        }.trim()
        if (clientId.isEmpty()) {
            _ui.update {
                it.copy(
                    banner = UiMessage(R.string.git_auth_client_id_required),
                    showAuthSettings = true,
                )
            }
            return
        }
        authJob?.cancel()
        _ui.update { it.copy(flow = DeviceFlowState.Requesting, banner = null) }
        authJob = viewModelScope.launch {
            val result = auth.requestDeviceCode(provider, clientId, _ui.value.gitlabBaseUrl)
            result.onSuccess { code ->
                val expiresAt = System.currentTimeMillis() + code.expiresIn * 1000L
                _ui.update {
                    it.copy(
                        flow = DeviceFlowState.Waiting(
                            provider = provider,
                            code = code,
                            expiresAt = expiresAt,
                            intervalSec = code.interval,
                            clientId = clientId,
                        )
                    )
                }
                pollDeviceToken(provider, clientId, code, expiresAt)
            }.onFailure { throwable ->
                _ui.update {
                    it.copy(
                        flow = DeviceFlowState.Error(
                            R.string.git_auth_error,
                            throwable.message?.takeIf { m -> m.isNotBlank() } ?: throwable.javaClass.simpleName,
                        )
                    )
                }
            }
        }
    }

    private suspend fun pollDeviceToken(provider: GitProvider, clientId: String, code: DeviceCode, expiresAt: Long) {
        var intervalSec = code.interval
        while (currentCoroutineContext().isActive) {
            if (System.currentTimeMillis() >= expiresAt) {
                _ui.update { it.copy(flow = DeviceFlowState.Error(R.string.git_auth_expired)) }
                return
            }
            delay(intervalSec * 1000L)
            if (System.currentTimeMillis() >= expiresAt) {
                _ui.update { it.copy(flow = DeviceFlowState.Error(R.string.git_auth_expired)) }
                return
            }
            when (val result = auth.pollDeviceToken(provider, clientId, code.deviceCode, _ui.value.gitlabBaseUrl)) {
                is PollResult.Authorized -> {
                    auth.saveToken(provider, result.token)
                    val account = auth.fetchAccount(provider, result.token, _ui.value.gitlabBaseUrl).getOrNull()
                    _ui.update { current ->
                        current.copy(
                            flow = DeviceFlowState.Idle,
                            banner = UiMessage(R.string.git_auth_success),
                            githubAccount = if (provider == GitProvider.GITHUB) account else current.githubAccount,
                            gitlabAccount = if (provider == GitProvider.GITLAB) account else current.gitlabAccount,
                            githubConnected = current.githubConnected || provider == GitProvider.GITHUB,
                            gitlabConnected = current.gitlabConnected || provider == GitProvider.GITLAB,
                            releaseProvider = provider,
                        )
                    }
                    return
                }
                PollResult.Pending -> Unit
                PollResult.SlowDown -> {
                    intervalSec += 5
                    _ui.update { current ->
                        val flow = current.flow
                        if (flow is DeviceFlowState.Waiting) {
                            current.copy(flow = flow.copy(intervalSec = intervalSec, slowDown = true))
                        } else {
                            current
                        }
                    }
                }
                is PollResult.Denied -> {
                    _ui.update { it.copy(flow = DeviceFlowState.Error(R.string.git_auth_denied, result.reason)) }
                    return
                }
                PollResult.Expired -> {
                    _ui.update { it.copy(flow = DeviceFlowState.Error(R.string.git_auth_expired)) }
                    return
                }
                is PollResult.Failed -> {
                    _ui.update { it.copy(flow = DeviceFlowState.Error(R.string.git_auth_error, result.reason)) }
                    return
                }
            }
        }
    }

    fun cancelAuth() {
        authJob?.cancel()
        authJob = null
        _ui.update { it.copy(flow = DeviceFlowState.Idle) }
    }

    fun dismissAuthError() {
        if (_ui.value.flow is DeviceFlowState.Error) {
            _ui.update { it.copy(flow = DeviceFlowState.Idle) }
        }
    }

    fun signOut(provider: GitProvider) {
        auth.clearToken(provider)
        _ui.update { current ->
            if (provider == GitProvider.GITHUB) {
                current.copy(githubAccount = null, githubConnected = false)
            } else {
                current.copy(gitlabAccount = null, gitlabConnected = false)
            }
        }
    }

    // -----------------------------------------------------------------------
    // Repository actions
    // -----------------------------------------------------------------------

    fun refreshRepo() {
        val workspace = _ui.value.workspace
        if (workspace.isBlank()) {
            _ui.update { it.copy(repoChecked = true, isRepo = false, status = null, commits = emptyList(), remoteUrl = "") }
            return
        }
        viewModelScope.launch {
            val checked = withContext(Dispatchers.IO) {
                runCatching {
                    val isRepo = gitRepo.isGitRepo(workspace)
                    if (!isRepo) {
                        null
                    } else {
                        val statusResult = gitRepo.status(workspace)
                        val commits = gitRepo.recentCommits(workspace).getOrDefault(emptyList())
                        val remote = gitRepo.remoteUrl(workspace).orEmpty()
                        Triple(statusResult, commits, remote)
                    }
                }
            }
            val value = checked.getOrNull()
            if (value == null) {
                _ui.update {
                    it.copy(
                        repoChecked = true,
                        isRepo = false,
                        status = null,
                        statusError = null,
                        commits = emptyList(),
                        remoteUrl = "",
                    )
                }
                return@launch
            }
            val (statusResult, commits, remote) = value
            val slug = extractRepoSlug(remote)
            val remoteProvider = if (remote.contains("gitlab", ignoreCase = true)) GitProvider.GITLAB else GitProvider.GITHUB
            _ui.update { current ->
                current.copy(
                    repoChecked = true,
                    isRepo = true,
                    repoProvider = remoteProvider,
                    status = statusResult.getOrNull(),
                    statusError = statusResult.exceptionOrNull()?.message,
                    commits = commits,
                    remoteUrl = remote,
                    releaseRepoSlug = current.releaseRepoSlug.ifBlank { slug },
                    releaseProvider = if (auth.token(current.releaseProvider) == null && auth.token(remoteProvider) != null) {
                        remoteProvider
                    } else {
                        current.releaseProvider
                    },
                )
            }
        }
    }

    fun onCloneUrlChange(value: String) = _ui.update { it.copy(cloneUrl = value) }
    fun onCloneTargetChange(value: String) = _ui.update { it.copy(cloneTarget = value) }
    fun selectCloneProvider(provider: GitProvider) = _ui.update { it.copy(cloneProvider = provider) }

    fun clone() {
        val state = _ui.value
        if (state.workspace.isBlank()) {
            _ui.update { it.copy(banner = UiMessage(R.string.git_workspace_missing)) }
            return
        }
        val urlInput = state.cloneUrl.trim()
        if (urlInput.isEmpty()) {
            _ui.update { it.copy(banner = UiMessage(R.string.error_empty_field)) }
            return
        }
        val normalized = gitRepo.normalizeCloneUrl(urlInput, state.cloneProvider, state.gitlabBaseUrl)
        val derived = urlInput.trimEnd('/').substringAfterLast('/').substringAfterLast(':').removeSuffix(".git").ifBlank { "repo" }
        val targetName = state.cloneTarget.trim().ifBlank { derived }
        if (targetName.contains('/') || targetName.contains('\\') || targetName == "." || targetName == "..") {
            _ui.update { it.copy(banner = UiMessage(R.string.error_invalid_workspace)) }
            return
        }
        val targetDir = File(state.workspace, targetName)
        val token = auth.token(state.cloneProvider)
        val username = if (state.cloneProvider == GitProvider.GITLAB) "oauth2" else "x-access-token"
        _ui.update { it.copy(cloning = true, banner = null) }
        viewModelScope.launch {
            val result = gitRepo.cloneRepository(normalized, targetDir.absolutePath, token, username)
            result.onSuccess {
                prefs.setWorkingDir(targetDir.absolutePath)
                _ui.update {
                    it.copy(
                        cloning = false,
                        cloneUrl = "",
                        cloneTarget = "",
                        banner = UiMessage(R.string.git_cloned),
                    )
                }
                refreshRepo()
            }.onFailure { throwable ->
                val reason = throwable.message?.takeIf { it.isNotBlank() } ?: context.getString(R.string.error_git_failed)
                _ui.update {
                    it.copy(
                        cloning = false,
                        banner = UiMessage(R.string.error_with_reason, listOf(reason)),
                    )
                }
            }
        }
    }

    fun onCommitMessageChange(value: String) = _ui.update { it.copy(commitMessage = value) }

    fun commit() {
        val state = _ui.value
        if (!state.isRepo) {
            _ui.update { it.copy(banner = UiMessage(R.string.git_not_repo)) }
            return
        }
        if (state.commitMessage.isBlank()) {
            _ui.update { it.copy(banner = UiMessage(R.string.error_empty_field)) }
            return
        }
        _ui.update { it.copy(committing = true, banner = null) }
        viewModelScope.launch {
            val result = gitRepo.commitAll(state.workspace, state.commitMessage.trim())
            result.onSuccess {
                _ui.update { it.copy(committing = false, commitMessage = "", banner = UiMessage(R.string.git_committed)) }
                refreshRepo()
            }.onFailure { throwable ->
                val reason = throwable.message?.takeIf { it.isNotBlank() } ?: context.getString(R.string.error_git_failed)
                _ui.update {
                    it.copy(
                        committing = false,
                        banner = UiMessage(R.string.error_with_reason, listOf(reason)),
                    )
                }
            }
        }
    }

    fun push() {
        val state = _ui.value
        if (!state.isRepo) {
            _ui.update { it.copy(banner = UiMessage(R.string.git_not_repo)) }
            return
        }
        val provider = state.repoProvider
        val token = auth.token(provider)
        if (token == null) {
            _ui.update { it.copy(banner = UiMessage(R.string.git_need_auth)) }
            return
        }
        val username = if (provider == GitProvider.GITLAB) "oauth2" else "x-access-token"
        _ui.update { it.copy(pushing = true, banner = null) }
        viewModelScope.launch {
            val result = gitRepo.push(state.workspace, token, username)
            result.onSuccess {
                _ui.update { it.copy(pushing = false, banner = UiMessage(R.string.git_pushed)) }
                refreshRepo()
            }.onFailure { throwable ->
                val reason = throwable.message?.takeIf { it.isNotBlank() } ?: context.getString(R.string.error_git_failed)
                _ui.update {
                    it.copy(
                        pushing = false,
                        banner = UiMessage(R.string.error_with_reason, listOf(reason)),
                    )
                }
            }
        }
    }

    // -----------------------------------------------------------------------
    // Release form
    // -----------------------------------------------------------------------

    fun onReleaseTagChange(value: String) = _ui.update { it.copy(releaseTag = value) }
    fun onReleaseNameChange(value: String) = _ui.update { it.copy(releaseName = value) }
    fun onReleaseNotesChange(value: String) = _ui.update { it.copy(releaseNotes = value) }
    fun onReleaseDraftChange(value: Boolean) = _ui.update { it.copy(releaseDraft = value) }
    fun onReleasePrereleaseChange(value: Boolean) = _ui.update { it.copy(releasePrerelease = value) }
    fun onReleaseRepoSlugChange(value: String) = _ui.update { it.copy(releaseRepoSlug = value) }
    fun selectReleaseProvider(provider: GitProvider) = _ui.update { it.copy(releaseProvider = provider) }

    fun addAttachments(uris: List<Uri>) {
        if (uris.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            val added = ArrayList<ReleaseAttachment>()
            for (uri in uris) {
                var name = uri.lastPathSegment ?: "file"
                var size = 0L
                runCatching {
                    context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                        if (cursor.moveToFirst()) {
                            val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                            if (nameIndex >= 0 && !cursor.isNull(nameIndex)) name = cursor.getString(nameIndex)
                            val sizeIndex = cursor.getColumnIndex(OpenableColumns.SIZE)
                            if (sizeIndex >= 0 && !cursor.isNull(sizeIndex)) size = cursor.getLong(sizeIndex)
                        }
                    }
                }
                added.add(ReleaseAttachment(uri = uri.toString(), name = name, size = size))
            }
            _ui.update { it.copy(attachments = it.attachments + added) }
        }
    }

    fun removeAttachment(index: Int) {
        _ui.update { current ->
            if (index !in current.attachments.indices) current
            else current.copy(attachments = current.attachments.filterIndexed { i, _ -> i != index })
        }
    }

    fun generateNotes() {
        val state = _ui.value
        if (state.generatingNotes) return
        if (state.commits.isEmpty()) {
            _ui.update { it.copy(banner = UiMessage(R.string.release_no_commits_hint)) }
            return
        }
        _ui.update { it.copy(generatingNotes = true, banner = null) }
        viewModelScope.launch {
            val version = state.releaseTag.trim().ifBlank {
                state.releaseName.trim().ifBlank { "1.0.0" }
            }
            val prompt = context.getString(R.string.release_ai_prompt, version) + "\n\n" +
                state.commits.joinToString("\n") { "- ${it.subject} (${it.hash})" }
            val result = client.completeWithRouter(prompt)
            result.onSuccess { notes ->
                _ui.update {
                    it.copy(
                        generatingNotes = false,
                        releaseNotes = notes.trim(),
                        banner = UiMessage(R.string.release_ai_generated),
                    )
                }
            }.onFailure {
                _ui.update {
                    it.copy(
                        generatingNotes = false,
                        banner = UiMessage(R.string.release_generate_failed),
                    )
                }
            }
        }
    }

    fun publishRelease() {
        val state = _ui.value
        val provider = state.releaseProvider
        val token = auth.token(provider)
        if (token == null) {
            _ui.update { it.copy(banner = UiMessage(R.string.git_need_auth)) }
            return
        }
        val slug = state.releaseRepoSlug.trim()
        if (state.releaseTag.isBlank() || state.releaseName.isBlank()) {
            _ui.update { it.copy(banner = UiMessage(R.string.release_need_fields)) }
            return
        }
        if (slug.isBlank()) {
            _ui.update { it.copy(banner = UiMessage(R.string.release_need_repo)) }
            return
        }
        val request = ReleaseRequest(
            provider = provider,
            repoSlug = slug,
            tag = state.releaseTag.trim(),
            title = state.releaseName.trim(),
            notes = state.releaseNotes,
            draft = state.releaseDraft,
            prerelease = state.releasePrerelease,
            attachments = state.attachments,
            ref = state.releaseTag.trim(),
        )
        _ui.update { it.copy(publishing = true, uploadProgress = null, banner = null) }
        viewModelScope.launch {
            val result = gitRepo.publishRelease(
                request = request,
                token = token,
                gitlabBaseUrl = state.gitlabBaseUrl,
                onUploading = { name -> _ui.update { it.copy(uploadProgress = name) } },
                onUploaded = { name -> _ui.update { it.copy(banner = UiMessage(R.string.release_attachment_uploaded, listOf(name))) } },
            )
            result.onSuccess { release ->
                _ui.update {
                    it.copy(
                        publishing = false,
                        uploadProgress = null,
                        publishedUrl = release.url,
                        publishedFiles = release.uploaded,
                        attachments = emptyList(),
                        banner = UiMessage(R.string.release_published),
                    )
                }
            }.onFailure { throwable ->
                val reason = throwable.message?.takeIf { it.isNotBlank() } ?: context.getString(R.string.error_release_failed)
                _ui.update {
                    it.copy(
                        publishing = false,
                        uploadProgress = null,
                        banner = UiMessage(R.string.error_with_reason, listOf(reason)),
                    )
                }
            }
        }
    }

    companion object {
        fun extractRepoSlug(remoteUrl: String): String {
            val trimmed = remoteUrl.trim().trimEnd('/')
            if (trimmed.isEmpty()) return ""
            val afterHost = when {
                trimmed.startsWith("git@") -> trimmed.substringAfter(':', "")
                trimmed.contains("://") -> trimmed.substringAfter("://").substringAfter('/', "")
                else -> trimmed
            }
            return afterHost.removeSuffix(".git").trim('/')
        }
    }
}
