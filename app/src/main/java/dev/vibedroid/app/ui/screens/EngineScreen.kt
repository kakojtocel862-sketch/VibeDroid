package dev.vibedroid.app.ui.screens

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.Send
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.vibedroid.app.BuildConfig
import dev.vibedroid.app.R
import dev.vibedroid.app.data.model.EnginePhase
import dev.vibedroid.app.data.model.InstallStep
import dev.vibedroid.app.data.model.ProviderCatalog
import dev.vibedroid.app.data.model.ProviderKey
import dev.vibedroid.app.ui.components.BannerMessage
import dev.vibedroid.app.ui.components.BigActionButton
import dev.vibedroid.app.ui.components.EmptyHint
import dev.vibedroid.app.ui.components.LabeledSwitch
import dev.vibedroid.app.ui.components.LoadingBlock
import dev.vibedroid.app.ui.components.MonospaceBlock
import dev.vibedroid.app.ui.components.PillButton
import dev.vibedroid.app.ui.components.ScreenHeader
import dev.vibedroid.app.ui.components.SectionCard
import dev.vibedroid.app.ui.components.StatusRow
import dev.vibedroid.app.ui.components.ToneSurface
import dev.vibedroid.app.ui.engineErrorText
import dev.vibedroid.app.ui.enginePhaseText
import dev.vibedroid.app.ui.text
import dev.vibedroid.app.util.LanguageManager

@Composable
fun EngineScreen(viewModel: EngineViewModel = hiltViewModel()) {
    val state by viewModel.ui.collectAsStateWithLifecycle()
    val currentTag = LanguageManager.currentTag()

    LaunchedEffect(currentTag) {
        viewModel.refreshLanguage(currentTag)
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(key = "header") {
            ScreenHeader(
                title = stringResource(R.string.engine_title),
                trailing = {
                    IconButton(onClick = { viewModel.loadConfig() }) {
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
        item(key = "status") {
            EngineStatusCard(
                state = state,
                onStart = { viewModel.startEngine() },
                onStop = { viewModel.stopEngine() },
                onRestart = { viewModel.restartEngine() },
                onAutoStart = { viewModel.setAutoStart(it) },
                onReinstallPackages = { viewModel.reinstallPackages() },
                modifier = Modifier.padding(horizontal = 16.dp),
            )
        }
        item(key = "language") {
            LanguageCard(
                currentTag = state.languageTag,
                onSelect = { viewModel.setLanguage(it) },
                modifier = Modifier.padding(horizontal = 16.dp),
            )
        }
        item(key = "keys") {
            KeysCard(
                state = state,
                onAdd = { viewModel.openAddKey() },
                onEdit = { viewModel.openEditKey(it) },
                onDelete = { viewModel.requestDeleteKey(it) },
                onPing = { viewModel.pingSavedKey(it) },
                onToggle = { key, enabled -> viewModel.toggleKeyEnabled(key, enabled) },
                modifier = Modifier.padding(horizontal = 16.dp),
            )
        }
        item(key = "logs") {
            LogsCard(
                logs = state.logs,
                onClear = { viewModel.clearLogs() },
                modifier = Modifier.padding(horizontal = 16.dp),
            )
        }
        item(key = "terminal") {
            TerminalCard(
                state = state,
                onInputChange = { viewModel.onTerminalInputChange(it) },
                onRun = { viewModel.runTerminalCommand() },
                onClear = { viewModel.clearTerminal() },
                modifier = Modifier.padding(horizontal = 16.dp),
            )
        }
        item(key = "config") {
            ConfigCard(
                state = state,
                onTab = { viewModel.selectConfigTab(it) },
                onTextChange = { viewModel.onConfigTextChange(it) },
                onSave = { viewModel.saveConfig() },
                modifier = Modifier.padding(horizontal = 16.dp),
            )
        }
        item(key = "about") {
            AboutCard(modifier = Modifier.padding(horizontal = 16.dp))
        }
    }

    val keyForm = state.keyForm
    if (keyForm != null) {
        KeyFormDialog(
            form = keyForm,
            onDismiss = { viewModel.closeKeyForm() },
            onProvider = { viewModel.onKeyProviderChange(it) },
            onLabel = { viewModel.onKeyLabelChange(it) },
            onKeyValue = { viewModel.onKeyValueChange(it) },
            onPriority = { viewModel.onKeyPriorityChange(it) },
            onModels = { viewModel.onKeyModelsChange(it) },
            onBaseUrl = { viewModel.onKeyBaseUrlChange(it) },
            onEnabled = { viewModel.onKeyEnabledChange(it) },
            onToggleShow = { viewModel.toggleShowKey() },
            onPing = { viewModel.pingKeyForm() },
            onSave = { viewModel.saveKeyForm() },
        )
    }

    val deleteKey = state.deleteKey
    if (deleteKey != null) {
        AlertDialog(
            onDismissRequest = { viewModel.dismissDeleteKey() },
            shape = MaterialTheme.shapes.large,
            title = { Text(text = stringResource(R.string.engine_key_delete_title)) },
            text = {
                Text(
                    text = stringResource(
                        R.string.engine_key_delete_desc,
                        deleteKey.label.ifBlank { ProviderCatalog.byId(deleteKey.providerId).displayName },
                    ),
                )
            },
            confirmButton = {
                TextButton(onClick = { viewModel.confirmDeleteKey() }) {
                    Text(text = stringResource(R.string.common_delete), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { viewModel.dismissDeleteKey() }) {
                    Text(text = stringResource(R.string.common_cancel))
                }
            },
        )
    }
}

@Composable
private fun EngineStatusCard(
    state: EngineUiState,
    onStart: () -> Unit,
    onStop: () -> Unit,
    onRestart: () -> Unit,
    onAutoStart: (Boolean) -> Unit,
    onReinstallPackages: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val engine = state.engine
    val phase = engine.phase
    val busy = phase == EnginePhase.PREPARING || phase == EnginePhase.STARTING_ROUTER ||
        phase == EnginePhase.STARTING_OPENCODE || phase == EnginePhase.STOPPING
    val running = phase == EnginePhase.RUNNING
    val packagesRunning = state.install.running && state.install.step == InstallStep.PACKAGES
    SectionCard(
        modifier = modifier,
        title = stringResource(R.string.engine_status_title),
        icon = Icons.Rounded.Memory,
    ) {
        StatusRow(
            label = stringResource(R.string.engine_status_engine),
            value = enginePhaseText(phase),
            valueColor = when (phase) {
                EnginePhase.RUNNING -> MaterialTheme.colorScheme.primary
                EnginePhase.ERROR -> MaterialTheme.colorScheme.error
                else -> MaterialTheme.colorScheme.onSurface
            },
        )
        StatusRow(
            label = stringResource(R.string.engine_status_router),
            value = stringResource(if (engine.routerRunning) R.string.common_running else R.string.common_stopped),
            valueColor = if (engine.routerRunning) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
        )
        StatusRow(
            label = stringResource(R.string.engine_status_opencode),
            value = stringResource(if (engine.opencodeRunning) R.string.common_running else R.string.common_stopped),
            valueColor = if (engine.opencodeRunning) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
        )
        StatusRow(
            label = stringResource(R.string.engine_status_rootfs),
            value = stringResource(if (engine.rootfsInstalled) R.string.common_installed else R.string.common_not_installed),
            valueColor = if (engine.rootfsInstalled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
        )
        StatusRow(
            label = stringResource(R.string.engine_status_packages),
            value = stringResource(if (engine.basePackagesInstalled) R.string.common_installed else R.string.common_not_installed),
            valueColor = if (engine.basePackagesInstalled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (phase == EnginePhase.ERROR) {
            Text(
                text = engineErrorText(engine),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error,
            )
        }
        if (running || phase == EnginePhase.ERROR || phase == EnginePhase.STOPPED) {
            if (!running) {
                BigActionButton(
                    text = stringResource(R.string.engine_start),
                    onClick = onStart,
                    icon = Icons.Rounded.PlayArrow,
                    enabled = !busy && engine.nativeReady && engine.rootfsInstalled,
                    loading = busy,
                )
            } else {
                BigActionButton(
                    text = stringResource(R.string.engine_restart),
                    onClick = onRestart,
                    icon = Icons.Rounded.RestartAlt,
                    enabled = !busy,
                )
                OutlinedButton(
                    onClick = onStop,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(20.dp),
                    enabled = !busy,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Stop,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(text = stringResource(R.string.engine_stop))
                }
            }
        } else {
            BigActionButton(
                text = stringResource(R.string.common_wait),
                onClick = {},
                icon = Icons.Rounded.Memory,
                loading = true,
                enabled = false,
            )
        }
        LabeledSwitch(
            title = stringResource(R.string.engine_auto_start),
            checked = state.autoStart,
            onCheckedChange = onAutoStart,
        )
        OutlinedButton(
            onClick = onReinstallPackages,
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(20.dp),
            enabled = !state.install.running && engine.rootfsInstalled,
        ) {
            if (packagesRunning) {
                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
            } else {
                Icon(
                    imageVector = Icons.Rounded.Refresh,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
            }
            Spacer(Modifier.width(8.dp))
            Text(
                text = stringResource(
                    if (packagesRunning) R.string.onboarding_installing_packages else R.string.engine_packages_reinstall,
                ),
            )
        }
        Text(
            text = stringResource(R.string.engine_packages_note),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun LanguageCard(
    currentTag: String,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val languages = LanguageManager.languages
    val current = languages.firstOrNull { it.tag == currentTag } ?: languages.first()
    SectionCard(
        modifier = modifier,
        title = stringResource(R.string.engine_language_title),
        subtitle = stringResource(R.string.engine_language_desc),
        icon = Icons.Rounded.Language,
    ) {
        Text(
            text = stringResource(R.string.engine_language_current, stringResource(current.labelRes)),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            languages.forEach { language ->
                PillButton(
                    text = stringResource(language.labelRes),
                    selected = language.tag == currentTag,
                    onClick = { onSelect(language.tag) },
                )
            }
        }
    }
}

@Composable
private fun KeysCard(
    state: EngineUiState,
    onAdd: () -> Unit,
    onEdit: (ProviderKey) -> Unit,
    onDelete: (ProviderKey) -> Unit,
    onPing: (ProviderKey) -> Unit,
    onToggle: (ProviderKey, Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    SectionCard(
        modifier = modifier,
        title = stringResource(R.string.engine_keys_title),
        subtitle = stringResource(R.string.engine_keys_desc),
        icon = Icons.Rounded.Key,
    ) {
        if (state.providers.isEmpty()) {
            ToneSurface(
                modifier = Modifier.fillMaxWidth(),
                color = MaterialTheme.colorScheme.surfaceContainerHighest,
                contentColor = MaterialTheme.colorScheme.onSurface,
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = stringResource(R.string.engine_key_none_title),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = stringResource(R.string.engine_key_none_desc),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        } else {
            state.providers.forEach { key ->
                KeyRow(
                    key = key,
                    pinging = key.id in state.pingingIds,
                    onEdit = { onEdit(key) },
                    onDelete = { onDelete(key) },
                    onPing = { onPing(key) },
                    onToggle = { enabled -> onToggle(key, enabled) },
                )
            }
        }
        BigActionButton(
            text = stringResource(R.string.engine_key_add),
            onClick = onAdd,
            icon = Icons.Rounded.Add,
        )
    }
}

@Composable
private fun KeyRow(
    key: ProviderKey,
    pinging: Boolean,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    onPing: () -> Unit,
    onToggle: (Boolean) -> Unit,
) {
    val def = ProviderCatalog.byId(key.providerId)
    val title = key.label.ifBlank { def.displayName }
    val masked = stringResource(R.string.engine_key_masked)
    val maskedKey = if (key.apiKey.isBlank()) {
        ""
    } else if (key.apiKey.length <= 4) {
        masked
    } else {
        masked + key.apiKey.takeLast(4)
    }
    val subtitle = if (maskedKey.isNotEmpty()) {
        stringResource(R.string.common_pair_separator, def.displayName, maskedKey)
    } else {
        def.displayName
    }
    val pingFallback = stringResource(R.string.error_ping_failed)
    val statusText = when (key.lastStatus) {
        ProviderKey.STATUS_OK -> stringResource(R.string.engine_key_status_ok, key.latencyMs)
        ProviderKey.STATUS_FAIL -> stringResource(
            R.string.engine_key_status_fail,
            key.lastError.ifBlank { pingFallback },
        )
        else -> stringResource(R.string.engine_key_status_unknown)
    }
    val statusColor = when (key.lastStatus) {
        ProviderKey.STATUS_OK -> MaterialTheme.colorScheme.primary
        ProviderKey.STATUS_FAIL -> MaterialTheme.colorScheme.error
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    ToneSurface(
        modifier = Modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surfaceContainerHighest,
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Switch(checked = key.enabled, onCheckedChange = onToggle)
            }
            Text(
                text = statusText,
                style = MaterialTheme.typography.labelMedium,
                color = statusColor,
                fontWeight = FontWeight.Medium,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Surface(
                    shape = RoundedCornerShape(50),
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                ) {
                    Text(
                        text = stringResource(R.string.engine_key_priority_short, key.priority),
                        style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                }
                Surface(
                    shape = RoundedCornerShape(50),
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                ) {
                    Text(
                        text = if (key.models.isEmpty()) {
                            stringResource(R.string.engine_key_model_default)
                        } else {
                            stringResource(R.string.engine_key_models_count, key.models.size)
                        },
                        style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                }
                Spacer(Modifier.weight(1f))
                TextButton(onClick = onPing, enabled = !pinging) {
                    if (pinging) {
                        CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                    } else {
                        Icon(
                            imageVector = Icons.Rounded.Check,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                    Spacer(Modifier.width(4.dp))
                    Text(
                        text = stringResource(if (pinging) R.string.engine_key_pinging else R.string.engine_key_ping),
                        maxLines = 1,
                    )
                }
                IconButton(onClick = onEdit, modifier = Modifier.size(36.dp)) {
                    Icon(
                        imageVector = Icons.Rounded.Edit,
                        contentDescription = stringResource(R.string.common_edit),
                        modifier = Modifier.size(18.dp),
                    )
                }
                IconButton(onClick = onDelete, modifier = Modifier.size(36.dp)) {
                    Icon(
                        imageVector = Icons.Rounded.Delete,
                        contentDescription = stringResource(R.string.common_delete),
                        tint = MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun KeyFormDialog(
    form: KeyFormState,
    onDismiss: () -> Unit,
    onProvider: (String) -> Unit,
    onLabel: (String) -> Unit,
    onKeyValue: (String) -> Unit,
    onPriority: (String) -> Unit,
    onModels: (String) -> Unit,
    onBaseUrl: (String) -> Unit,
    onEnabled: (Boolean) -> Unit,
    onToggleShow: () -> Unit,
    onPing: () -> Unit,
    onSave: () -> Unit,
) {
    val context = LocalContext.current
    val def = ProviderCatalog.byId(form.providerId)
    AlertDialog(
        onDismissRequest = onDismiss,
        shape = MaterialTheme.shapes.large,
        title = {
            Text(
                text = stringResource(
                    if (form.isNew) R.string.engine_key_add_title else R.string.engine_key_edit_title,
                ),
            )
        },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = stringResource(R.string.engine_key_provider),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    ProviderCatalog.providers.forEach { provider ->
                        PillButton(
                            text = provider.displayName,
                            selected = provider.id == form.providerId,
                            onClick = { onProvider(provider.id) },
                        )
                    }
                }
                Text(
                    text = stringResource(def.descriptionRes),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (def.defaultModels.isNotEmpty()) {
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = stringResource(R.string.provider_models_title),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        def.defaultModels.take(5).forEach { model ->
                            Text(
                                text = stringResource(R.string.engine_model_bullet, model),
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = FontFamily.Monospace,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
                OutlinedTextField(
                    value = form.label,
                    onValueChange = onLabel,
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(text = stringResource(R.string.engine_key_label)) },
                    placeholder = { Text(text = stringResource(R.string.engine_key_label_hint)) },
                    singleLine = true,
                    shape = RoundedCornerShape(16.dp),
                )
                OutlinedTextField(
                    value = form.apiKey,
                    onValueChange = onKeyValue,
                    modifier = Modifier.fillMaxWidth(),
                    label = {
                        Text(
                            text = if (def.requiresKey) {
                                stringResource(R.string.engine_key_value)
                            } else {
                                stringResource(
                                    R.string.common_parens,
                                    stringResource(R.string.engine_key_value),
                                    stringResource(R.string.common_optional),
                                )
                            },
                        )
                    },
                    placeholder = { Text(text = stringResource(R.string.engine_key_value_hint)) },
                    singleLine = true,
                    visualTransformation = if (form.showKey) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        IconButton(onClick = onToggleShow) {
                            Icon(
                                imageVector = if (form.showKey) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                contentDescription = stringResource(
                                    if (form.showKey) R.string.engine_key_hide else R.string.engine_key_show,
                                ),
                            )
                        }
                    },
                    shape = RoundedCornerShape(16.dp),
                )
                OutlinedTextField(
                    value = form.priorityText,
                    onValueChange = onPriority,
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(text = stringResource(R.string.engine_key_priority)) },
                    placeholder = { Text(text = stringResource(R.string.engine_key_priority_hint)) },
                    supportingText = { Text(text = stringResource(R.string.engine_key_priority_help)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    shape = RoundedCornerShape(16.dp),
                )
                OutlinedTextField(
                    value = form.modelsText,
                    onValueChange = onModels,
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(text = stringResource(R.string.engine_key_models)) },
                    placeholder = { Text(text = stringResource(R.string.engine_key_models_hint)) },
                    supportingText = { Text(text = stringResource(R.string.engine_key_models_help)) },
                    minLines = 2,
                    maxLines = 4,
                    shape = RoundedCornerShape(16.dp),
                )
                OutlinedTextField(
                    value = form.baseUrlOverride,
                    onValueChange = onBaseUrl,
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(text = stringResource(R.string.engine_key_base_url)) },
                    placeholder = { Text(text = stringResource(R.string.engine_key_base_url_hint)) },
                    singleLine = true,
                    shape = RoundedCornerShape(16.dp),
                )
                LabeledSwitch(
                    title = stringResource(R.string.engine_key_enabled),
                    checked = form.enabled,
                    onCheckedChange = onEnabled,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(
                        onClick = onPing,
                        enabled = !form.pinging,
                        shape = RoundedCornerShape(18.dp),
                    ) {
                        if (form.pinging) {
                            CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                        } else {
                            Icon(
                                imageVector = Icons.Rounded.Refresh,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = stringResource(
                                if (form.pinging) R.string.engine_key_pinging else R.string.engine_key_ping,
                            ),
                        )
                    }
                    if (def.docsUrl.isNotBlank()) {
                        TextButton(onClick = { openEngineUrl(context, def.docsUrl) }) {
                            Text(text = stringResource(R.string.engine_key_docs))
                        }
                    }
                }
                if (form.pingMessage != null) {
                    val ok = form.pingOk == true
                    ToneSurface(
                        modifier = Modifier.fillMaxWidth(),
                        color = if (ok) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.errorContainer,
                        contentColor = if (ok) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onErrorContainer,
                    ) {
                        Text(text = form.pingMessage.text(), style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onSave) {
                Text(text = stringResource(R.string.common_save))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(text = stringResource(R.string.common_cancel))
            }
        },
    )
}

@Composable
private fun LogsCard(
    logs: List<String>,
    onClear: () -> Unit,
    modifier: Modifier = Modifier,
) {
    SectionCard(
        modifier = modifier,
        title = stringResource(R.string.engine_logs),
        icon = Icons.Rounded.Terminal,
    ) {
        if (logs.isEmpty()) {
            EmptyHint(text = stringResource(R.string.engine_logs_empty))
        } else {
            MonospaceBlock(
                text = logs.takeLast(120).joinToString("\n"),
                maxHeight = 220,
            )
        }
        TextButton(onClick = onClear, enabled = logs.isNotEmpty()) {
            Icon(
                imageVector = Icons.Rounded.Delete,
                contentDescription = null,
                modifier = Modifier.size(16.dp),
            )
            Spacer(Modifier.width(6.dp))
            Text(text = stringResource(R.string.engine_clear_logs))
        }
    }
}

@Composable
private fun TerminalCard(
    state: EngineUiState,
    onInputChange: (String) -> Unit,
    onRun: () -> Unit,
    onClear: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scroll = rememberScrollState()
    LaunchedEffect(state.terminalLines.size) {
        if (state.terminalLines.isNotEmpty()) {
            scroll.animateScrollTo(scroll.maxValue)
        }
    }
    SectionCard(
        modifier = modifier,
        title = stringResource(R.string.engine_terminal_title),
        subtitle = stringResource(R.string.engine_terminal_desc),
        icon = Icons.Rounded.Terminal,
    ) {
        Text(
            text = stringResource(R.string.engine_terminal_workdir),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHighest,
        ) {
            Text(
                text = if (state.terminalLines.isEmpty()) {
                    stringResource(R.string.engine_terminal_welcome)
                } else {
                    state.terminalLines.joinToString("\n")
                },
                color = if (state.terminalLines.isEmpty()) {
                    MaterialTheme.colorScheme.onSurfaceVariant
                } else {
                    MaterialTheme.colorScheme.onSurface
                },
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 72.dp, max = 220.dp)
                    .verticalScroll(scroll)
                    .padding(12.dp),
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OutlinedTextField(
                value = state.terminalInput,
                onValueChange = onInputChange,
                modifier = Modifier.weight(1f),
                placeholder = { Text(text = stringResource(R.string.engine_terminal_input_hint)) },
                singleLine = true,
                enabled = !state.terminalRunning,
                textStyle = TextStyle(fontFamily = FontFamily.Monospace),
                shape = RoundedCornerShape(16.dp),
            )
            Spacer(Modifier.width(8.dp))
            Button(
                onClick = onRun,
                enabled = !state.terminalRunning && state.terminalInput.isNotBlank(),
                shape = RoundedCornerShape(18.dp),
            ) {
                if (state.terminalRunning) {
                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                } else {
                    Icon(
                        imageVector = Icons.Rounded.Send,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                }
                Spacer(Modifier.width(6.dp))
                Text(
                    text = stringResource(
                        if (state.terminalRunning) R.string.engine_terminal_running else R.string.engine_terminal_run,
                    ),
                    maxLines = 1,
                )
            }
        }
        TextButton(onClick = onClear, enabled = state.terminalLines.isNotEmpty() && !state.terminalRunning) {
            Text(text = stringResource(R.string.engine_terminal_clear))
        }
    }
}

@Composable
private fun ConfigCard(
    state: EngineUiState,
    onTab: (String) -> Unit,
    onTextChange: (String) -> Unit,
    onSave: () -> Unit,
    modifier: Modifier = Modifier,
) {
    SectionCard(
        modifier = modifier,
        title = stringResource(R.string.engine_config_title),
        icon = Icons.Rounded.Edit,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            PillButton(
                text = stringResource(R.string.engine_config_opencode),
                selected = state.configTab == EngineUiState.CONFIG_OPENCODE,
                onClick = { onTab(EngineUiState.CONFIG_OPENCODE) },
            )
            PillButton(
                text = stringResource(R.string.engine_config_router),
                selected = state.configTab == EngineUiState.CONFIG_ROUTER,
                onClick = { onTab(EngineUiState.CONFIG_ROUTER) },
            )
            PillButton(
                text = stringResource(R.string.engine_config_agents),
                selected = state.configTab == EngineUiState.CONFIG_AGENTS,
                onClick = { onTab(EngineUiState.CONFIG_AGENTS) },
            )
        }
        when (state.configTab) {
            EngineUiState.CONFIG_ROUTER -> {
                Text(
                    text = stringResource(R.string.engine_config_router_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = stringResource(R.string.engine_config_router_hint),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.tertiary,
                )
                if (state.configLoading) {
                    LoadingBlock(text = stringResource(R.string.common_loading))
                } else {
                    MonospaceBlock(text = state.routerText, maxHeight = 300)
                }
            }
            EngineUiState.CONFIG_OPENCODE -> {
                Text(
                    text = stringResource(R.string.engine_config_opencode_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (state.configLoading) {
                    LoadingBlock(text = stringResource(R.string.common_loading))
                } else {
                    ConfigEditor(
                        value = state.opencodeText,
                        onChange = onTextChange,
                        enabled = !state.configSaving,
                    )
                }
            }
            else -> {
                Text(
                    text = stringResource(R.string.engine_config_agents_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (state.configLoading) {
                    LoadingBlock(text = stringResource(R.string.common_loading))
                } else {
                    ConfigEditor(
                        value = state.agentsText,
                        onChange = onTextChange,
                        enabled = !state.configSaving,
                    )
                }
            }
        }
        if (state.configError != null) {
            ToneSurface(
                modifier = Modifier.fillMaxWidth(),
                color = MaterialTheme.colorScheme.errorContainer,
                contentColor = MaterialTheme.colorScheme.onErrorContainer,
            ) {
                Text(text = state.configError.text(), style = MaterialTheme.typography.bodySmall)
            }
        }
        if (state.configTab != EngineUiState.CONFIG_ROUTER) {
            BigActionButton(
                text = stringResource(R.string.engine_config_save),
                onClick = onSave,
                icon = Icons.Rounded.Check,
                loading = state.configSaving,
                enabled = !state.configLoading && !state.configSaving,
            )
        }
    }
}

@Composable
private fun ConfigEditor(
    value: String,
    onChange: (String) -> Unit,
    enabled: Boolean,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        modifier = Modifier.fillMaxWidth(),
        enabled = enabled,
        minLines = 8,
        maxLines = 18,
        textStyle = TextStyle(
            fontFamily = FontFamily.Monospace,
            fontSize = MaterialTheme.typography.bodySmall.fontSize,
            lineHeight = MaterialTheme.typography.bodySmall.lineHeight,
        ),
        shape = RoundedCornerShape(16.dp),
    )
}

@Composable
private fun AboutCard(modifier: Modifier = Modifier) {
    SectionCard(
        modifier = modifier,
        title = stringResource(R.string.engine_about_title),
        icon = Icons.Rounded.Info,
    ) {
        Text(
            text = stringResource(R.string.engine_about_desc, BuildConfig.VERSION_NAME),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

private fun openEngineUrl(context: Context, url: String) {
    if (url.isBlank()) return
    val uri = runCatching { Uri.parse(url) }.getOrNull() ?: return
    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, uri)) }
}
