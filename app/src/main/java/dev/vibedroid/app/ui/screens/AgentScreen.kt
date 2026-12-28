package dev.vibedroid.app.ui.screens

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Send
import androidx.compose.material.icons.rounded.SmartToy
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.vibedroid.app.R
import dev.vibedroid.app.data.model.ChatMessage
import dev.vibedroid.app.data.model.EnginePhase
import dev.vibedroid.app.data.model.PartKind
import dev.vibedroid.app.ui.components.BannerMessage
import dev.vibedroid.app.ui.components.CapsuleBar
import dev.vibedroid.app.ui.components.MessageBubble
import dev.vibedroid.app.ui.components.PermissionCard
import dev.vibedroid.app.ui.components.StatusDot
import dev.vibedroid.app.ui.text
import java.io.File

@Composable
fun AgentScreen(viewModel: AgentViewModel = hiltViewModel()) {
    val state by viewModel.ui.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val listState = rememberLazyListState()

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        viewModel.refreshStorageAccess()
    }

    val lastMessage = state.messages.lastOrNull()
    val lastPartCount = lastMessage?.parts?.size ?: 0
    val lastPartTextLength = lastMessage?.parts?.lastOrNull()?.text?.length ?: 0
    LaunchedEffect(state.messages.size, lastPartCount, lastPartTextLength) {
        if (state.messages.isNotEmpty()) {
            listState.animateScrollToItem(state.messages.lastIndex)
        }
    }

    val running = state.engineStatus.phase == EnginePhase.RUNNING
    val starting = state.engineStatus.phase == EnginePhase.PREPARING ||
        state.engineStatus.phase == EnginePhase.STARTING_ROUTER ||
        state.engineStatus.phase == EnginePhase.STARTING_OPENCODE
    val connectionRes = when {
        running && state.connected -> R.string.agent_connected
        running || starting -> R.string.agent_connecting
        else -> R.string.agent_disconnected
    }
    val dotColor = when {
        running && state.connected -> MaterialTheme.colorScheme.primary
        running || starting -> MaterialTheme.colorScheme.tertiary
        else -> MaterialTheme.colorScheme.error
    }

    val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                )
            }
            val path = treeUriToHostPath(uri)
            viewModel.setWorkspacePath(path ?: "")
        }
    }
    val storagePermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { _ ->
        viewModel.refreshStorageAccess()
    }

    Column(modifier = Modifier.fillMaxSize().imePadding()) {
        // Header with connection state and new chat action.
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 20.dp, end = 10.dp, top = 10.dp, bottom = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.nav_agent),
                    style = MaterialTheme.typography.headlineMedium,
                    color = MaterialTheme.colorScheme.onBackground,
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    StatusDot(color = dotColor)
                    Spacer(Modifier.width(7.dp))
                    Text(
                        text = stringResource(connectionRes),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            IconButton(
                onClick = { viewModel.newChat() },
                enabled = state.messages.isNotEmpty() || state.sessionId.isNotBlank() || state.streaming,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Add,
                    contentDescription = stringResource(R.string.agent_new_chat),
                )
            }
        }

        // Floating capsule: project, model, skills, branch.
        CapsuleBar(
            project = File(state.workspace).name.ifBlank { stringResource(R.string.agent_workspace_default_name) },
            model = state.models.firstOrNull { it.id == state.selectedModel }?.displayName
                ?: state.selectedModel.removePrefix("vibedroid/"),
            skills = stringResource(R.string.agent_skills_enabled_count, state.skills.size),
            branch = state.branch.ifBlank { stringResource(R.string.git_branch_unknown) },
            onProject = { viewModel.openWorkspaceSheet() },
            onModel = { viewModel.openModelSheet() },
            onSkills = { viewModel.openSkillsSheet() },
            onBranch = { viewModel.openWorkspaceSheet() },
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
        )

        BannerMessage(
            message = state.error,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
        )
        BannerMessage(
            message = state.notice,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
        )

        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            if (state.messages.isEmpty()) {
                EmptyChat(online = running && state.connected)
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    items(state.messages, key = { it.id }) { message ->
                        MessageBubble(
                            message = message,
                            streaming = state.streaming,
                            onReplyPermission = { permission, reply -> viewModel.replyPermission(permission, reply) },
                            onCopy = { clipboard.setText(AnnotatedString(message.toPlainText())) },
                        )
                    }
                    if (state.streaming) {
                        item(key = "thinking-indicator") {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    text = stringResource(R.string.agent_thinking),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }
        }

        // Pending tool permissions are shown right above the composer.
        if (state.permissions.isNotEmpty()) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                state.permissions.forEach { permission ->
                    PermissionCard(
                        permission = permission,
                        onReply = { p, reply -> viewModel.replyPermission(p, reply) },
                    )
                }
            }
        }

        // Composer.
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            tonalElevation = 2.dp,
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.Bottom,
            ) {
                OutlinedTextField(
                    value = state.input,
                    onValueChange = { viewModel.onInputChange(it) },
                    modifier = Modifier.weight(1f),
                    placeholder = { Text(text = stringResource(R.string.agent_input_placeholder)) },
                    shape = RoundedCornerShape(24.dp),
                    maxLines = 6,
                )
                Spacer(Modifier.width(8.dp))
                if (state.streaming) {
                    Surface(
                        onClick = { viewModel.stop() },
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.errorContainer,
                        contentColor = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.size(52.dp),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Rounded.Stop,
                                contentDescription = stringResource(R.string.agent_stop),
                            )
                        }
                    }
                } else {
                    val canSend = state.input.isNotBlank()
                    Surface(
                        onClick = { if (canSend) viewModel.send() },
                        enabled = canSend,
                        shape = CircleShape,
                        color = if (canSend) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerHighest,
                        contentColor = if (canSend) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(52.dp),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Rounded.Send,
                                contentDescription = stringResource(R.string.agent_send),
                            )
                        }
                    }
                }
            }
        }
    }

    // -----------------------------------------------------------------------
    // Dialogs
    // -----------------------------------------------------------------------

    if (state.showWorkspaceSheet) {
        AlertDialog(
            onDismissRequest = { viewModel.closeWorkspaceSheet() },
            shape = MaterialTheme.shapes.large,
            title = { Text(text = stringResource(R.string.agent_workspace_title)) },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        text = stringResource(R.string.agent_workspace_desc),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = stringResource(R.string.agent_workspace_current, state.workspace),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedTextField(
                        value = state.workspacePathInput,
                        onValueChange = { viewModel.onWorkspacePathInputChange(it) },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text(text = stringResource(R.string.agent_workspace_use_path)) },
                        placeholder = { Text(text = stringResource(R.string.agent_workspace_path_hint)) },
                        singleLine = true,
                        shape = RoundedCornerShape(16.dp),
                    )
                    Button(
                        onClick = { viewModel.setWorkspacePath(state.workspacePathInput) },
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(20.dp),
                    ) {
                        Text(text = stringResource(R.string.agent_workspace_use_path))
                    }
                    OutlinedButton(
                        onClick = { folderPicker.launch(null) },
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(20.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.FolderOpen,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(text = stringResource(R.string.agent_workspace_pick))
                    }
                    OutlinedButton(
                        onClick = { viewModel.useInternalWorkspace() },
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(20.dp),
                    ) {
                        Text(text = stringResource(R.string.agent_workspace_internal))
                    }
                    if (state.storageAccess) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Rounded.Check,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = stringResource(R.string.agent_workspace_storage_granted),
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    } else {
                        OutlinedButton(
                            onClick = {
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                                    openAllFilesSettings(context)
                                } else {
                                    storagePermissionLauncher.launch(
                                        arrayOf(
                                            android.Manifest.permission.READ_EXTERNAL_STORAGE,
                                            android.Manifest.permission.WRITE_EXTERNAL_STORAGE,
                                        )
                                    )
                                }
                            },
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(20.dp),
                        ) {
                            Text(text = stringResource(R.string.agent_workspace_grant_storage))
                        }
                    }
                    state.workspaceMessage?.let { message ->
                        Text(
                            text = message.text(),
                            style = MaterialTheme.typography.bodySmall,
                            color = if (message.resId == R.string.error_invalid_workspace) {
                                MaterialTheme.colorScheme.error
                            } else {
                                MaterialTheme.colorScheme.primary
                            },
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { viewModel.closeWorkspaceSheet() }) {
                    Text(text = stringResource(R.string.common_close))
                }
            },
        )
    }

    if (state.showModelSheet) {
        AlertDialog(
            onDismissRequest = { viewModel.closeModelSheet() },
            shape = MaterialTheme.shapes.large,
            title = { Text(text = stringResource(R.string.agent_model_title)) },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = stringResource(R.string.agent_model_desc),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (state.providers.none { it.enabled }) {
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = stringResource(R.string.error_no_provider_keys),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    state.models.forEach { model ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { viewModel.selectModel(model.id) }
                                .padding(vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(
                                selected = model.id == state.selectedModel,
                                onClick = null,
                            )
                            Spacer(Modifier.width(8.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = model.displayName,
                                    style = MaterialTheme.typography.titleSmall,
                                )
                                Text(
                                    text = if (model.routeModelId == "auto") {
                                        stringResource(R.string.agent_model_auto_desc)
                                    } else {
                                        model.id
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { viewModel.closeModelSheet() }) {
                    Text(text = stringResource(R.string.common_close))
                }
            },
        )
    }

    if (state.showSkillsSheet) {
        AlertDialog(
            onDismissRequest = { viewModel.closeSkillsSheet() },
            shape = MaterialTheme.shapes.large,
            title = { Text(text = stringResource(R.string.agent_skills_title)) },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (state.skills.isEmpty()) {
                        Text(
                            text = stringResource(R.string.agent_skills_empty),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else {
                        Text(
                            text = stringResource(R.string.agent_skills_enabled_count, state.skills.size),
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        state.skills.forEach { skill ->
                            Column {
                                Text(text = skill.name, style = MaterialTheme.typography.titleSmall)
                                if (skill.description.isNotBlank()) {
                                    Text(
                                        text = skill.description,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { viewModel.closeSkillsSheet() }) {
                    Text(text = stringResource(R.string.common_close))
                }
            },
        )
    }
}

@Composable
private fun EmptyChat(online: Boolean) {
    Column(
        modifier = Modifier.fillMaxSize().padding(horizontal = 28.dp, vertical = 20.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Surface(
            shape = CircleShape,
            color = MaterialTheme.colorScheme.primaryContainer,
            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
            modifier = Modifier.size(76.dp),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = Icons.Rounded.SmartToy,
                    contentDescription = null,
                    modifier = Modifier.size(38.dp),
                )
            }
        }
        Spacer(Modifier.height(16.dp))
        Text(
            text = stringResource(R.string.agent_empty_title),
            style = MaterialTheme.typography.titleLarge,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = stringResource(R.string.agent_empty_desc),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        if (!online) {
            Spacer(Modifier.height(12.dp))
            Text(
                text = stringResource(R.string.error_engine_not_running),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                textAlign = TextAlign.Center,
            )
        }
    }
}

private fun ChatMessage.toPlainText(): String = parts.joinToString("\n\n") { part ->
    when (part.kind) {
        PartKind.TEXT, PartKind.REASONING -> part.text
        PartKind.TOOL -> listOf(part.title, part.tool, part.input, part.output, part.error)
            .filter { it.isNotBlank() }
            .joinToString("\n")
        PartKind.PATCH -> ""
        PartKind.ERROR -> part.error.ifBlank { part.text }
    }
}.trim()

private fun treeUriToHostPath(uri: Uri): String? {
    return runCatching {
        val docId = DocumentsContract.getTreeDocumentId(uri)
        val parts = docId.split(":", limit = 2)
        val volume = parts[0]
        val relative = parts.getOrElse(1) { "" }.trim('/')
        val base = when (volume) {
            "primary" -> "/storage/emulated/0"
            "home" -> "/storage/emulated/0/Documents"
            "raw" -> return@runCatching if (relative.startsWith("/")) relative else "/$relative"
            else -> "/storage/$volume"
        }
        if (relative.isEmpty()) base else "$base/$relative"
    }.getOrNull()
}

private fun openAllFilesSettings(context: Context) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        val intent = Intent(
            Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
            Uri.parse("package:${context.packageName}"),
        )
        runCatching { context.startActivity(intent) }
            .onFailure {
                runCatching { context.startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)) }
            }
    }
}
