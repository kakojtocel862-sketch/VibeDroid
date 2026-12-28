package dev.vibedroid.app.ui.screens

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.browser.customtabs.CustomTabsIntent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AccountTree
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.RocketLaunch
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Upload
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.vibedroid.app.R
import dev.vibedroid.app.data.auth.AuthAccount
import dev.vibedroid.app.data.model.GitProvider
import dev.vibedroid.app.ui.components.BannerMessage
import dev.vibedroid.app.ui.components.BigActionButton
import dev.vibedroid.app.ui.components.EmptyHint
import dev.vibedroid.app.ui.components.LabeledSwitch
import dev.vibedroid.app.ui.components.LoadingBlock
import dev.vibedroid.app.ui.components.PillButton
import dev.vibedroid.app.ui.components.ScreenHeader
import dev.vibedroid.app.ui.components.SectionCard
import dev.vibedroid.app.ui.components.StatusRow
import dev.vibedroid.app.ui.components.ToneSurface
import kotlinx.coroutines.delay

@Composable
fun GitScreen(viewModel: GitViewModel = hiltViewModel()) {
    val state by viewModel.ui.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current

    LaunchedEffect(Unit) {
        viewModel.refreshRepo()
    }

    val attachmentPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        viewModel.addAttachments(uris)
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(key = "header") {
            ScreenHeader(
                title = stringResource(R.string.git_title),
                trailing = {
                    IconButton(onClick = { viewModel.refreshRepo() }) {
                        Icon(
                            imageVector = Icons.Rounded.Refresh,
                            contentDescription = stringResource(R.string.common_refresh),
                        )
                    }
                },
            )
        }
        item(key = "banner") {
            Column(modifier = Modifier.padding(horizontal = 16.dp)) {
                BannerMessage(message = state.banner)
            }
        }
        item(key = "account") {
            Column(modifier = Modifier.padding(horizontal = 16.dp)) {
                SectionCard(
                    title = stringResource(R.string.git_auth_title),
                    subtitle = stringResource(R.string.git_auth_desc),
                    icon = Icons.Rounded.Lock,
                ) {
                    AuthProviderRow(
                        providerName = stringResource(R.string.git_auth_github),
                        account = state.githubAccount,
                        connected = state.githubConnected,
                        signInLabel = stringResource(R.string.git_sign_in_github),
                        onSignIn = { viewModel.startDeviceAuth(GitProvider.GITHUB) },
                        onSignOut = { viewModel.signOut(GitProvider.GITHUB) },
                    )
                    AuthProviderRow(
                        providerName = stringResource(R.string.git_auth_gitlab),
                        account = state.gitlabAccount,
                        connected = state.gitlabConnected,
                        signInLabel = stringResource(R.string.git_sign_in_gitlab),
                        onSignIn = { viewModel.startDeviceAuth(GitProvider.GITLAB) },
                        onSignOut = { viewModel.signOut(GitProvider.GITLAB) },
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = stringResource(R.string.git_auth_saved_securely),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = { viewModel.openAuthSettings() }) {
                            Icon(
                                imageVector = Icons.Rounded.Settings,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(text = stringResource(R.string.git_auth_settings))
                        }
                    }
                }
            }
        }
        item(key = "repo") {
            RepoCard(
                state = state,
                onRefresh = { viewModel.refreshRepo() },
                onCloneUrl = { viewModel.onCloneUrlChange(it) },
                onCloneTarget = { viewModel.onCloneTargetChange(it) },
                onCloneProvider = { viewModel.selectCloneProvider(it) },
                onClone = { viewModel.clone() },
                onCommitMessage = { viewModel.onCommitMessageChange(it) },
                onCommit = { viewModel.commit() },
                onPush = { viewModel.push() },
                modifier = Modifier.padding(horizontal = 16.dp),
            )
        }
        item(key = "release") {
            ReleaseCard(
                state = state,
                context = context,
                onProvider = { viewModel.selectReleaseProvider(it) },
                onSlug = { viewModel.onReleaseRepoSlugChange(it) },
                onTag = { viewModel.onReleaseTagChange(it) },
                onName = { viewModel.onReleaseNameChange(it) },
                onNotes = { viewModel.onReleaseNotesChange(it) },
                onDraft = { viewModel.onReleaseDraftChange(it) },
                onPrerelease = { viewModel.onReleasePrereleaseChange(it) },
                onGenerate = { viewModel.generateNotes() },
                onPickAttachments = { attachmentPicker.launch(arrayOf("*/*")) },
                onRemoveAttachment = { viewModel.removeAttachment(it) },
                onPublish = { viewModel.publishRelease() },
                modifier = Modifier.padding(horizontal = 16.dp),
            )
        }
    }

    // -----------------------------------------------------------------------
    // Device flow dialogs
    // -----------------------------------------------------------------------
    when (val flow = state.flow) {
        DeviceFlowState.Idle -> Unit
        DeviceFlowState.Requesting -> {
            AlertDialog(
                onDismissRequest = { viewModel.cancelAuth() },
                shape = MaterialTheme.shapes.large,
                title = { Text(text = stringResource(R.string.git_auth_requesting)) },
                text = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(modifier = Modifier.size(22.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(12.dp))
                        Text(text = stringResource(R.string.common_wait))
                    }
                },
                confirmButton = {
                    TextButton(onClick = { viewModel.cancelAuth() }) {
                        Text(text = stringResource(R.string.git_auth_cancel))
                    }
                },
            )
        }
        is DeviceFlowState.Waiting -> {
            var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
            LaunchedEffect(flow.expiresAt) {
                while (true) {
                    now = System.currentTimeMillis()
                    delay(500)
                }
            }
            val remaining = ((flow.expiresAt - now) / 1000L).coerceAtLeast(0L).toInt()
            val url = flow.code.verificationUriComplete.ifBlank { flow.code.verificationUri }
            AlertDialog(
                onDismissRequest = { viewModel.cancelAuth() },
                shape = MaterialTheme.shapes.large,
                title = { Text(text = stringResource(R.string.git_auth_code_title)) },
                text = {
                    Column(
                        modifier = Modifier.verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.git_auth_code_desc),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        Surface(
                            shape = RoundedCornerShape(20.dp),
                            color = MaterialTheme.colorScheme.primaryContainer,
                            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                text = flow.code.userCode,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                                style = MaterialTheme.typography.headlineMedium,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold,
                            )
                        }
                        Text(
                            text = stringResource(R.string.git_auth_expires_in, remaining),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (flow.slowDown) {
                            Text(
                                text = stringResource(R.string.git_auth_poll_slow),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.tertiary,
                            )
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = stringResource(R.string.git_auth_waiting),
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                        Button(
                            onClick = {
                                clipboard.setText(AnnotatedString(flow.code.userCode))
                                openBrowser(context, url)
                            },
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(20.dp),
                        ) {
                            Text(text = stringResource(R.string.git_auth_code_open))
                        }
                        OutlinedButton(
                            onClick = { clipboard.setText(AnnotatedString(flow.code.userCode)) },
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(20.dp),
                        ) {
                            Text(text = stringResource(R.string.git_auth_copy_code))
                        }
                    }
                },
                confirmButton = {
                    TextButton(onClick = { viewModel.cancelAuth() }) {
                        Text(text = stringResource(R.string.git_auth_cancel))
                    }
                },
            )
        }
        is DeviceFlowState.Error -> {
            AlertDialog(
                onDismissRequest = { viewModel.dismissAuthError() },
                shape = MaterialTheme.shapes.large,
                title = { Text(text = stringResource(R.string.git_auth_error)) },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = stringResource(flow.messageRes),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.error,
                        )
                        if (flow.detail.isNotBlank()) {
                            Text(
                                text = stringResource(R.string.error_with_reason, flow.detail),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                },
                confirmButton = {
                    TextButton(onClick = { viewModel.dismissAuthError() }) {
                        Text(text = stringResource(R.string.common_ok))
                    }
                },
            )
        }
    }

    if (state.showAuthSettings) {
        var githubId by remember { mutableStateOf(state.githubClientId) }
        var gitlabId by remember { mutableStateOf(state.gitlabClientId) }
        var gitlabBase by remember { mutableStateOf(state.gitlabBaseUrl) }
        AlertDialog(
            onDismissRequest = { viewModel.closeAuthSettings() },
            shape = MaterialTheme.shapes.large,
            title = { Text(text = stringResource(R.string.git_auth_settings)) },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        text = stringResource(R.string.git_auth_oauth_note),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedTextField(
                        value = githubId,
                        onValueChange = { githubId = it },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text(text = stringResource(R.string.git_auth_client_id)) },
                        placeholder = { Text(text = stringResource(R.string.git_auth_client_id_hint)) },
                        singleLine = true,
                        shape = RoundedCornerShape(16.dp),
                    )
                    OutlinedTextField(
                        value = gitlabId,
                        onValueChange = { gitlabId = it },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text(text = stringResource(R.string.git_auth_gitlab_client_id)) },
                        placeholder = { Text(text = stringResource(R.string.git_auth_gitlab_client_id_hint)) },
                        singleLine = true,
                        shape = RoundedCornerShape(16.dp),
                    )
                    OutlinedTextField(
                        value = gitlabBase,
                        onValueChange = { gitlabBase = it },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text(text = stringResource(R.string.git_auth_gitlab_base_url)) },
                        placeholder = { Text(text = stringResource(R.string.git_auth_gitlab_base_url_hint)) },
                        singleLine = true,
                        shape = RoundedCornerShape(16.dp),
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { viewModel.saveAuthSettings(githubId, gitlabId, gitlabBase) }) {
                    Text(text = stringResource(R.string.common_save))
                }
            },
            dismissButton = {
                TextButton(onClick = { viewModel.closeAuthSettings() }) {
                    Text(text = stringResource(R.string.common_cancel))
                }
            },
        )
    }
}

@Composable
private fun AuthProviderRow(
    providerName: String,
    account: AuthAccount?,
    connected: Boolean,
    signInLabel: String,
    onSignIn: () -> Unit,
    onSignOut: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = providerName,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
            )
            when {
                account != null -> Text(
                    text = stringResource(R.string.git_auth_connected_as, account.login),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                )
                connected -> Text(
                    text = stringResource(R.string.git_auth_saved_securely),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                )
                else -> Text(
                    text = stringResource(R.string.git_auth_not_connected),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Spacer(Modifier.width(8.dp))
        if (connected) {
            OutlinedButton(onClick = onSignOut, shape = RoundedCornerShape(18.dp)) {
                Text(text = stringResource(R.string.git_auth_disconnect), maxLines = 1)
            }
        } else {
            Button(onClick = onSignIn, shape = RoundedCornerShape(18.dp)) {
                Text(text = signInLabel, maxLines = 1)
            }
        }
    }
}

@Composable
private fun RepoCard(
    state: GitUiState,
    onRefresh: () -> Unit,
    onCloneUrl: (String) -> Unit,
    onCloneTarget: (String) -> Unit,
    onCloneProvider: (GitProvider) -> Unit,
    onClone: () -> Unit,
    onCommitMessage: (String) -> Unit,
    onCommit: () -> Unit,
    onPush: () -> Unit,
    modifier: Modifier = Modifier,
) {
    SectionCard(
        modifier = modifier,
        title = stringResource(R.string.git_repos_title),
        subtitle = state.workspace,
        icon = Icons.Rounded.AccountTree,
    ) {
        if (!state.repoChecked) {
            LoadingBlock(text = stringResource(R.string.common_loading))
            return@SectionCard
        }
        if (state.isRepo) {
            val status = state.status
            if (status != null) {
                ToneSurface(
                    modifier = Modifier.fillMaxWidth(),
                    color = MaterialTheme.colorScheme.surfaceContainerHighest,
                    contentColor = MaterialTheme.colorScheme.onSurface,
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        StatusRow(
                            label = stringResource(R.string.common_status),
                            value = stringResource(R.string.git_status_branch, status.branch.ifBlank { stringResource(R.string.git_branch_unknown) }),
                        )
                        if (status.ahead > 0) {
                            StatusRow(
                                label = stringResource(R.string.git_push),
                                value = stringResource(R.string.git_status_ahead, status.ahead),
                            )
                        }
                        if (status.behind > 0) {
                            StatusRow(
                                label = stringResource(R.string.common_refresh),
                                value = stringResource(R.string.git_status_behind, status.behind),
                            )
                        }
                        StatusRow(
                            label = stringResource(R.string.common_details),
                            value = stringResource(R.string.git_status_changes, status.changes.size),
                        )
                    }
                }
                if (status.changes.isEmpty()) {
                    EmptyHint(text = stringResource(R.string.git_status_clean))
                } else {
                    status.changes.take(20).forEach { change ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = change.status,
                                style = MaterialTheme.typography.labelMedium,
                                fontFamily = FontFamily.Monospace,
                                color = MaterialTheme.colorScheme.tertiary,
                                modifier = Modifier.width(34.dp),
                            )
                            Text(
                                text = change.path,
                                style = MaterialTheme.typography.bodySmall,
                                fontFamily = FontFamily.Monospace,
                                maxLines = 1,
                            )
                        }
                    }
                    if (status.changes.size > 20) {
                        Text(text = stringResource(R.string.common_ellipsis), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            if (!state.statusError.isNullOrBlank()) {
                Text(
                    text = stringResource(R.string.error_with_reason, state.statusError),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            if (state.remoteUrl.isBlank()) {
                EmptyHint(text = stringResource(R.string.git_no_remote))
            } else {
                Text(
                    text = stringResource(R.string.git_repo_hint, state.remoteUrl),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedButton(
                    onClick = onRefresh,
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(20.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Refresh,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(text = stringResource(R.string.git_status_refresh), maxLines = 1)
                }
                Button(
                    onClick = onPush,
                    modifier = Modifier.weight(1f),
                    enabled = !state.pushing && !state.committing,
                    shape = RoundedCornerShape(20.dp),
                ) {
                    if (state.pushing) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                    } else {
                        Icon(
                            imageVector = Icons.Rounded.Upload,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = stringResource(if (state.pushing) R.string.git_pushing else R.string.git_push),
                        maxLines = 1,
                    )
                }
            }
            OutlinedTextField(
                value = state.commitMessage,
                onValueChange = onCommitMessage,
                modifier = Modifier.fillMaxWidth(),
                label = { Text(text = stringResource(R.string.git_commit_message_hint)) },
                minLines = 2,
                maxLines = 4,
                shape = RoundedCornerShape(18.dp),
            )
            BigActionButton(
                text = stringResource(if (state.committing) R.string.git_committing else R.string.git_commit_all),
                onClick = onCommit,
                icon = Icons.Rounded.Check,
                loading = state.committing,
                enabled = !state.committing && !state.pushing,
            )
            Text(
                text = stringResource(R.string.git_recent_commits),
                style = MaterialTheme.typography.titleSmall,
            )
            if (state.commits.isEmpty()) {
                EmptyHint(text = stringResource(R.string.git_no_commits))
            } else {
                state.commits.take(12).forEach { commit ->
                    Column(modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = commit.hash,
                                style = MaterialTheme.typography.labelMedium,
                                fontFamily = FontFamily.Monospace,
                                color = MaterialTheme.colorScheme.primary,
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = commit.subject,
                                style = MaterialTheme.typography.bodySmall,
                                maxLines = 1,
                                modifier = Modifier.weight(1f),
                            )
                        }
                        Text(
                            text = stringResource(R.string.common_pair_separator, commit.author, commit.date.take(10)),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        } else {
            EmptyHint(text = stringResource(R.string.git_not_repo))
            Text(
                text = stringResource(R.string.git_clone_title),
                style = MaterialTheme.typography.titleSmall,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PillButton(
                    text = stringResource(R.string.git_auth_github),
                    selected = state.cloneProvider == GitProvider.GITHUB,
                    onClick = { onCloneProvider(GitProvider.GITHUB) },
                )
                PillButton(
                    text = stringResource(R.string.git_auth_gitlab),
                    selected = state.cloneProvider == GitProvider.GITLAB,
                    onClick = { onCloneProvider(GitProvider.GITLAB) },
                )
            }
            OutlinedTextField(
                value = state.cloneUrl,
                onValueChange = onCloneUrl,
                modifier = Modifier.fillMaxWidth(),
                label = { Text(text = stringResource(R.string.git_clone_title)) },
                placeholder = { Text(text = stringResource(R.string.git_clone_url_hint)) },
                singleLine = true,
                shape = RoundedCornerShape(18.dp),
            )
            OutlinedTextField(
                value = state.cloneTarget,
                onValueChange = onCloneTarget,
                modifier = Modifier.fillMaxWidth(),
                label = { Text(text = stringResource(R.string.git_clone_target)) },
                placeholder = { Text(text = stringResource(R.string.git_clone_target_hint)) },
                singleLine = true,
                shape = RoundedCornerShape(18.dp),
            )
            BigActionButton(
                text = stringResource(if (state.cloning) R.string.git_cloning else R.string.git_clone_action),
                onClick = onClone,
                icon = Icons.Rounded.Download,
                loading = state.cloning,
                enabled = !state.cloning,
            )
        }
    }
}

@Composable
private fun ReleaseCard(
    state: GitUiState,
    context: Context,
    onProvider: (GitProvider) -> Unit,
    onSlug: (String) -> Unit,
    onTag: (String) -> Unit,
    onName: (String) -> Unit,
    onNotes: (String) -> Unit,
    onDraft: (Boolean) -> Unit,
    onPrerelease: (Boolean) -> Unit,
    onGenerate: () -> Unit,
    onPickAttachments: () -> Unit,
    onRemoveAttachment: (Int) -> Unit,
    onPublish: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val connected = if (state.releaseProvider == GitProvider.GITHUB) state.githubConnected else state.gitlabConnected
    SectionCard(
        modifier = modifier,
        title = stringResource(R.string.release_title),
        subtitle = stringResource(R.string.git_release_title),
        icon = Icons.Rounded.RocketLaunch,
    ) {
        Text(
            text = stringResource(R.string.release_choose_provider),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PillButton(
                text = stringResource(R.string.git_auth_github),
                selected = state.releaseProvider == GitProvider.GITHUB,
                onClick = { onProvider(GitProvider.GITHUB) },
            )
            PillButton(
                text = stringResource(R.string.git_auth_gitlab),
                selected = state.releaseProvider == GitProvider.GITLAB,
                onClick = { onProvider(GitProvider.GITLAB) },
            )
        }
        if (!connected) {
            Text(
                text = stringResource(R.string.git_need_auth),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
        OutlinedTextField(
            value = state.releaseRepoSlug,
            onValueChange = onSlug,
            modifier = Modifier.fillMaxWidth(),
            label = { Text(text = stringResource(R.string.git_repos_title)) },
            placeholder = { Text(text = stringResource(R.string.git_clone_url_hint)) },
            singleLine = true,
            shape = RoundedCornerShape(18.dp),
        )
        OutlinedTextField(
            value = state.releaseTag,
            onValueChange = onTag,
            modifier = Modifier.fillMaxWidth(),
            label = { Text(text = stringResource(R.string.release_tag)) },
            placeholder = { Text(text = stringResource(R.string.release_tag_hint)) },
            singleLine = true,
            shape = RoundedCornerShape(18.dp),
        )
        OutlinedTextField(
            value = state.releaseName,
            onValueChange = onName,
            modifier = Modifier.fillMaxWidth(),
            label = { Text(text = stringResource(R.string.release_name)) },
            placeholder = { Text(text = stringResource(R.string.release_name_hint)) },
            singleLine = true,
            shape = RoundedCornerShape(18.dp),
        )
        OutlinedTextField(
            value = state.releaseNotes,
            onValueChange = onNotes,
            modifier = Modifier.fillMaxWidth(),
            label = { Text(text = stringResource(R.string.release_notes)) },
            placeholder = { Text(text = stringResource(R.string.release_notes_hint)) },
            minLines = 4,
            maxLines = 10,
            shape = RoundedCornerShape(18.dp),
        )
        OutlinedButton(
            onClick = onGenerate,
            modifier = Modifier.fillMaxWidth(),
            enabled = !state.generatingNotes && state.commits.isNotEmpty(),
            shape = RoundedCornerShape(20.dp),
        ) {
            if (state.generatingNotes) {
                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
            } else {
                Icon(
                    imageVector = Icons.Rounded.Description,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
            }
            Spacer(Modifier.width(8.dp))
            Text(
                text = stringResource(
                    if (state.generatingNotes) R.string.release_generating else R.string.release_generate_ai
                ),
            )
        }
        if (state.commits.isEmpty()) {
            EmptyHint(text = stringResource(R.string.release_no_commits_hint))
        }
        LabeledSwitch(
            title = stringResource(R.string.release_draft),
            checked = state.releaseDraft,
            onCheckedChange = onDraft,
        )
        LabeledSwitch(
            title = stringResource(R.string.release_prerelease),
            checked = state.releasePrerelease,
            onCheckedChange = onPrerelease,
        )

        // Attachments
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.release_attachments),
                style = MaterialTheme.typography.titleSmall,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = stringResource(R.string.release_attachments_count, state.attachments.size),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (state.attachments.isEmpty()) {
            EmptyHint(text = stringResource(R.string.release_no_attachments))
        } else {
            state.attachments.forEachIndexed { index, attachment ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Description,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(20.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = attachment.name,
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 1,
                        )
                        if (attachment.size > 0) {
                            Text(
                                text = Formatter.formatShortFileSize(context, attachment.size),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    IconButton(
                        onClick = { onRemoveAttachment(index) },
                        modifier = Modifier.size(36.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = stringResource(R.string.release_remove_attachment),
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }
        }
        OutlinedButton(
            onClick = onPickAttachments,
            modifier = Modifier.fillMaxWidth(),
            enabled = !state.publishing,
            shape = RoundedCornerShape(20.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.Download,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.width(8.dp))
            Text(text = stringResource(R.string.release_add_attachment))
        }

        // Publish
        if (state.publishing) {
            val uploading = state.uploadProgress
            Text(
                text = if (uploading != null) {
                    stringResource(R.string.release_upload_progress, uploading)
                } else {
                    stringResource(R.string.release_publishing)
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        }
        BigActionButton(
            text = stringResource(if (state.publishing) R.string.release_publishing else R.string.release_publish),
            onClick = onPublish,
            icon = Icons.Rounded.RocketLaunch,
            loading = state.publishing,
            enabled = !state.publishing && !state.generatingNotes,
        )
        if (state.publishedUrl.isNotBlank()) {
            ToneSurface(
                modifier = Modifier.fillMaxWidth(),
                color = MaterialTheme.colorScheme.secondaryContainer,
                contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = stringResource(R.string.release_url_label, state.publishedUrl),
                        style = MaterialTheme.typography.bodySmall,
                    )
                    state.publishedFiles.forEach { file ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Rounded.Check,
                                contentDescription = null,
                                modifier = Modifier.size(14.dp),
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = stringResource(R.string.release_attachment_uploaded, file),
                                style = MaterialTheme.typography.labelSmall,
                            )
                        }
                    }
                    TextButton(onClick = { openBrowser(context, state.publishedUrl) }) {
                        Text(text = stringResource(R.string.release_open_url))
                    }
                }
            }
        }
    }
}

private fun openBrowser(context: Context, url: String) {
    if (url.isBlank()) return
    val uri = runCatching { Uri.parse(url) }.getOrNull() ?: return
    runCatching {
        val intent = CustomTabsIntent.Builder().setShowTitle(true).build()
        intent.launchUrl(context, uri)
    }.onFailure {
        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, uri)) }
    }
}
