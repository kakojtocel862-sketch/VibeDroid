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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Storefront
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.vibedroid.app.R
import dev.vibedroid.app.data.model.InstalledExtension
import dev.vibedroid.app.data.model.StoreItem
import dev.vibedroid.app.ui.components.BannerMessage
import dev.vibedroid.app.ui.components.BigActionButton
import dev.vibedroid.app.ui.components.EmptyHint
import dev.vibedroid.app.ui.components.LoadingBlock
import dev.vibedroid.app.ui.components.PillButton
import dev.vibedroid.app.ui.components.ScreenHeader
import dev.vibedroid.app.ui.components.SectionCard
import dev.vibedroid.app.ui.components.ToneSurface
import dev.vibedroid.app.ui.text
import dev.vibedroid.app.util.LanguageManager

@Composable
fun StoreScreen(viewModel: StoreViewModel = hiltViewModel()) {
    val state by viewModel.ui.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val tag = LanguageManager.currentTag()

    LaunchedEffect(tag) {
        viewModel.setLanguage(tag)
    }

    val editor = state.editor
    if (editor != null) {
        StoreEditorScreen(
            editor = editor,
            previewContent = {
                if (editor.kind == StoreItem.TYPE_SKILL) {
                    viewModel.skillPreviewContent(editor)
                } else {
                    editor.manifest + "\n\n" + editor.pluginSource
                }
            },
            skillPreview = editor.kind == StoreItem.TYPE_SKILL,
            onBack = { viewModel.closeEditor() },
            onKindChange = { viewModel.onEditorKindChange(it) },
            onId = { viewModel.onEditorId(it) },
            onName = { viewModel.onEditorName(it) },
            onDescription = { viewModel.onEditorDescription(it) },
            onBody = { viewModel.onEditorBody(it) },
            onAllowedTools = { viewModel.onEditorAllowedTools(it) },
            onManifest = { viewModel.onEditorManifest(it) },
            onPluginSource = { viewModel.onEditorPluginSource(it) },
            onGenerateManifest = { viewModel.generateManifest() },
            onTogglePreview = { viewModel.toggleEditorPreview() },
            onSave = { viewModel.saveEditor() },
        )
        return
    }

    val visible = state.visibleItems()
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(key = "header") {
            ScreenHeader(
                title = stringResource(R.string.store_title),
                subtitle = stringResource(R.string.store_subtitle),
                trailing = {
                    Row {
                        IconButton(onClick = { viewModel.openCatalogDialog() }) {
                            Icon(
                                imageVector = Icons.Rounded.Settings,
                                contentDescription = stringResource(R.string.store_index_url_title),
                            )
                        }
                        IconButton(onClick = { viewModel.refreshCatalog(forceRemote = true) }) {
                            Icon(
                                imageVector = Icons.Rounded.Refresh,
                                contentDescription = stringResource(R.string.store_refresh_catalog),
                            )
                        }
                    }
                },
            )
        }
        item(key = "banner") {
            Column(modifier = Modifier.padding(horizontal = 16.dp)) {
                BannerMessage(message = state.banner)
                if (state.error != null) {
                    BannerMessage(message = state.error)
                }
                if (state.sourceLabel.isNotBlank()) {
                    Text(
                        text = stringResource(R.string.store_catalog_source, state.sourceLabel),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
            }
        }
        item(key = "search") {
            Column(
                modifier = Modifier.padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = state.query,
                    onValueChange = { viewModel.onQueryChange(it) },
                    modifier = Modifier.fillMaxWidth(),
                    placeholder = { Text(text = stringResource(R.string.store_search_hint)) },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Rounded.Search,
                            contentDescription = null,
                        )
                    },
                    singleLine = true,
                    shape = RoundedCornerShape(24.dp),
                )
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    PillButton(
                        text = stringResource(R.string.store_filter_all),
                        selected = state.filterType == StoreUiState.FILTER_ALL,
                        onClick = { viewModel.setFilter(StoreUiState.FILTER_ALL) },
                    )
                    PillButton(
                        text = stringResource(R.string.store_type_plugin_plural),
                        selected = state.filterType == StoreItem.TYPE_PLUGIN,
                        onClick = { viewModel.setFilter(StoreItem.TYPE_PLUGIN) },
                    )
                    PillButton(
                        text = stringResource(R.string.store_type_skill_plural),
                        selected = state.filterType == StoreItem.TYPE_SKILL,
                        onClick = { viewModel.setFilter(StoreItem.TYPE_SKILL) },
                    )
                    PillButton(
                        text = stringResource(R.string.store_type_mcp_plural),
                        selected = state.filterType == StoreItem.TYPE_MCP,
                        onClick = { viewModel.setFilter(StoreItem.TYPE_MCP) },
                    )
                }
            }
        }
        item(key = "create") {
            SectionCard(
                modifier = Modifier.padding(horizontal = 16.dp),
                title = stringResource(R.string.store_create_custom),
                icon = Icons.Rounded.Add,
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(
                        onClick = { viewModel.openEditor(StoreItem.TYPE_SKILL) },
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(20.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Description,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = stringResource(R.string.store_type_skill),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    OutlinedButton(
                        onClick = { viewModel.openEditor(StoreItem.TYPE_PLUGIN) },
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(20.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Extension,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = stringResource(R.string.store_type_plugin),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
        item(key = "installed-title") {
            Text(
                text = stringResource(R.string.store_installed_section),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onBackground,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 2.dp),
            )
        }
        if (state.installed.isEmpty()) {
            item(key = "installed-empty") {
                Column(modifier = Modifier.padding(horizontal = 16.dp)) {
                    SectionCard {
                        EmptyHint(text = stringResource(R.string.store_no_installed))
                    }
                }
            }
        } else {
            items(state.installed, key = { "installed-${it.type.wire}-${it.id}" }) { extension ->
                InstalledRow(
                    extension = extension,
                    onEnabledChange = { enabled -> viewModel.setExtensionEnabled(extension, enabled) },
                    onRemove = { viewModel.requestUninstallInstalled(extension) },
                    modifier = Modifier.padding(horizontal = 16.dp),
                )
            }
        }
        item(key = "catalog-title") {
            Text(
                text = stringResource(R.string.store_catalog_section),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onBackground,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 2.dp),
            )
        }
        if (state.loading && state.items.isEmpty()) {
            item(key = "catalog-loading") {
                Column(modifier = Modifier.padding(horizontal = 16.dp)) {
                    LoadingBlock(text = stringResource(R.string.store_loading))
                }
            }
        } else if (visible.isEmpty()) {
            item(key = "catalog-empty") {
                Column(modifier = Modifier.padding(horizontal = 16.dp)) {
                    SectionCard {
                        EmptyHint(text = stringResource(R.string.store_empty))
                    }
                }
            }
        } else {
            items(visible, key = { "item-${it.type}-${it.id}" }) { item ->
                StoreItemCard(
                    item = item,
                    installed = state.installedState.contains(item),
                    installing = item.id in state.installingIds,
                    showFallbackNote = !viewModelHasLocalization(state, item),
                    onInstall = { viewModel.installItem(item) },
                    onUninstall = { viewModel.requestUninstall(item) },
                    modifier = Modifier.padding(horizontal = 16.dp),
                )
            }
        }
    }

    val uninstall = state.confirmUninstall
    if (uninstall != null) {
        AlertDialog(
            onDismissRequest = { viewModel.dismissUninstallConfirm() },
            shape = MaterialTheme.shapes.large,
            title = {
                Text(
                    text = stringResource(
                        R.string.store_confirm_uninstall_title,
                        uninstall.name.ifBlank { uninstall.id },
                    ),
                )
            },
            text = { Text(text = stringResource(R.string.store_confirm_uninstall_desc)) },
            confirmButton = {
                TextButton(onClick = { viewModel.confirmUninstall() }) {
                    Text(
                        text = stringResource(R.string.store_uninstall),
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { viewModel.dismissUninstallConfirm() }) {
                    Text(text = stringResource(R.string.common_cancel))
                }
            },
        )
    }

    if (state.showCatalogDialog) {
        AlertDialog(
            onDismissRequest = { viewModel.closeCatalogDialog() },
            shape = MaterialTheme.shapes.large,
            title = { Text(text = stringResource(R.string.store_index_url_title)) },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = stringResource(R.string.store_index_url_desc),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedTextField(
                        value = state.catalogUrlInput,
                        onValueChange = { viewModel.onCatalogUrlInputChange(it) },
                        modifier = Modifier.fillMaxWidth(),
                        placeholder = { Text(text = stringResource(R.string.store_index_url_hint)) },
                        singleLine = true,
                        shape = RoundedCornerShape(16.dp),
                    )
                    Text(
                        text = stringResource(R.string.store_builtin_catalog),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { viewModel.saveCatalogUrl() }) {
                    Text(text = stringResource(R.string.common_save))
                }
            },
            dismissButton = {
                TextButton(onClick = { viewModel.closeCatalogDialog() }) {
                    Text(text = stringResource(R.string.common_cancel))
                }
            },
        )
    }
}

private fun viewModelHasLocalization(state: StoreUiState, item: StoreItem): Boolean {
    if (item.i18n.isEmpty()) return true
    val code = state.languageTag.substringBefore('-').lowercase()
    return code == "en" || item.i18n.containsKey(code) || item.i18n.containsKey(state.languageTag)
}

@Composable
private fun storeTypeLabel(type: String): String = stringResource(
    when (type) {
        StoreItem.TYPE_PLUGIN -> R.string.store_type_plugin
        StoreItem.TYPE_MCP -> R.string.store_type_mcp
        else -> R.string.store_type_skill
    }
)

@Composable
private fun InstalledRow(
    extension: InstalledExtension,
    onEnabledChange: (Boolean) -> Unit,
    onRemove: () -> Unit,
    modifier: Modifier = Modifier,
) {
    SectionCard(modifier = modifier) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = extension.title.ifBlank { extension.id },
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = stringResource(
                        R.string.common_pair_separator,
                        storeTypeLabel(StoreViewModel.typeWire(extension.type)),
                        extension.id,
                    ),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Switch(
                checked = extension.enabled,
                onCheckedChange = onEnabledChange,
            )
            IconButton(onClick = onRemove) {
                Icon(
                    imageVector = Icons.Rounded.Delete,
                    contentDescription = stringResource(R.string.common_uninstall),
                    tint = MaterialTheme.colorScheme.error,
                )
            }
        }
    }
}

@Composable
private fun StoreItemCard(
    item: StoreItem,
    installed: Boolean,
    installing: Boolean,
    showFallbackNote: Boolean,
    onInstall: () -> Unit,
    onUninstall: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    SectionCard(modifier = modifier) {
        Row(verticalAlignment = Alignment.Top) {
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = item.name.ifBlank { item.id },
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (installed) {
                        Spacer(Modifier.width(8.dp))
                        Surface(
                            shape = RoundedCornerShape(50),
                            color = MaterialTheme.colorScheme.primaryContainer,
                            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Check,
                                    contentDescription = null,
                                    modifier = Modifier.size(12.dp),
                                )
                                Spacer(Modifier.width(4.dp))
                                Text(
                                    text = stringResource(R.string.store_installed_badge),
                                    style = MaterialTheme.typography.labelSmall,
                                )
                            }
                        }
                    }
                }
                Spacer(Modifier.size(2.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Surface(
                        shape = RoundedCornerShape(50),
                        color = MaterialTheme.colorScheme.secondaryContainer,
                        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                    ) {
                        Text(
                            text = storeTypeLabel(item.type),
                            style = MaterialTheme.typography.labelSmall,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                        )
                    }
                    if (item.author.isNotBlank()) {
                        Text(
                            text = stringResource(R.string.common_author, item.author),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Text(
                        text = stringResource(R.string.common_version, item.version),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        if (item.description.isNotBlank()) {
            Text(
                text = item.description,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
        if (showFallbackNote) {
            Text(
                text = stringResource(R.string.store_i18n_missing),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.tertiary,
            )
        }
        if (item.repoUrl.isNotBlank()) {
            TextButton(onClick = { openUrl(context, item.repoUrl) }) {
                Icon(
                    imageVector = Icons.Rounded.OpenInNew,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(Modifier.width(6.dp))
                Text(text = stringResource(R.string.store_repo_link))
            }
        }
        if (installed) {
            OutlinedButton(
                onClick = onUninstall,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(20.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Delete,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(8.dp))
                Text(text = stringResource(R.string.store_uninstall))
            }
        } else {
            BigActionButton(
                text = if (installing) {
                    stringResource(R.string.store_installing)
                } else {
                    stringResource(R.string.store_install)
                },
                onClick = onInstall,
                icon = Icons.Rounded.Storefront,
                loading = installing,
                enabled = !installing,
            )
        }
    }
}

@Composable
private fun StoreEditorScreen(
    editor: StoreEditorState,
    previewContent: () -> String,
    skillPreview: Boolean,
    onBack: () -> Unit,
    onKindChange: (String) -> Unit,
    onId: (String) -> Unit,
    onName: (String) -> Unit,
    onDescription: (String) -> Unit,
    onBody: (String) -> Unit,
    onAllowedTools: (String) -> Unit,
    onManifest: (String) -> Unit,
    onPluginSource: (String) -> Unit,
    onGenerateManifest: () -> Unit,
    onTogglePreview: () -> Unit,
    onSave: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        ScreenHeader(
            title = stringResource(R.string.editor_title),
            trailing = {
                IconButton(onClick = onBack, enabled = !editor.saving) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = stringResource(R.string.common_close),
                    )
                }
            },
        )
        Column(
            modifier = Modifier.padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PillButton(
                    text = stringResource(R.string.editor_kind_skill),
                    selected = editor.kind == StoreItem.TYPE_SKILL,
                    onClick = { onKindChange(StoreItem.TYPE_SKILL) },
                    enabled = !editor.saving,
                )
                PillButton(
                    text = stringResource(R.string.editor_kind_plugin),
                    selected = editor.kind == StoreItem.TYPE_PLUGIN,
                    onClick = { onKindChange(StoreItem.TYPE_PLUGIN) },
                    enabled = !editor.saving,
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PillButton(
                    text = stringResource(R.string.editor_edit),
                    selected = !editor.preview,
                    onClick = { if (editor.preview) onTogglePreview() },
                    enabled = !editor.saving,
                )
                PillButton(
                    text = stringResource(R.string.editor_preview),
                    selected = editor.preview,
                    onClick = { if (!editor.preview) onTogglePreview() },
                    enabled = !editor.saving,
                )
            }

            if (editor.preview) {
                SectionCard(title = stringResource(R.string.editor_preview), icon = Icons.Rounded.Description) {
                    if (skillPreview) {
                        dev.vibedroid.app.ui.components.MarkdownText(text = previewContent())
                    } else {
                        dev.vibedroid.app.ui.components.CodeBlock(
                            code = previewContent(),
                            language = "json",
                            colors = dev.vibedroid.app.ui.theme.codeColors(),
                        )
                    }
                }
            } else {
                androidx.compose.material3.OutlinedTextField(
                    value = editor.id,
                    onValueChange = onId,
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(text = stringResource(R.string.editor_id)) },
                    placeholder = { Text(text = stringResource(R.string.editor_id_hint)) },
                    singleLine = true,
                    enabled = !editor.saving,
                    shape = RoundedCornerShape(18.dp),
                )
                androidx.compose.material3.OutlinedTextField(
                    value = editor.name,
                    onValueChange = onName,
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(text = stringResource(R.string.editor_name)) },
                    placeholder = { Text(text = stringResource(R.string.editor_name_hint)) },
                    singleLine = true,
                    enabled = !editor.saving,
                    shape = RoundedCornerShape(18.dp),
                )
                androidx.compose.material3.OutlinedTextField(
                    value = editor.description,
                    onValueChange = onDescription,
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(text = stringResource(R.string.editor_description)) },
                    placeholder = { Text(text = stringResource(R.string.editor_description_hint)) },
                    minLines = 2,
                    maxLines = 4,
                    enabled = !editor.saving,
                    shape = RoundedCornerShape(18.dp),
                )

                if (editor.kind == StoreItem.TYPE_SKILL) {
                    androidx.compose.material3.OutlinedTextField(
                        value = editor.allowedTools,
                        onValueChange = onAllowedTools,
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text(text = stringResource(R.string.editor_allowed_tools)) },
                        placeholder = { Text(text = stringResource(R.string.editor_allowed_tools_hint)) },
                        singleLine = true,
                        enabled = !editor.saving,
                        shape = RoundedCornerShape(18.dp),
                    )
                    androidx.compose.material3.OutlinedTextField(
                        value = editor.body,
                        onValueChange = onBody,
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text(text = stringResource(R.string.editor_body)) },
                        placeholder = { Text(text = stringResource(R.string.editor_body_hint)) },
                        minLines = 8,
                        maxLines = 20,
                        enabled = !editor.saving,
                        shape = RoundedCornerShape(18.dp),
                    )
                    Text(
                        text = stringResource(R.string.editor_skill_enabled_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = stringResource(R.string.editor_manifest),
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = onGenerateManifest, enabled = !editor.saving) {
                            Text(text = stringResource(R.string.common_create))
                        }
                    }
                    androidx.compose.material3.OutlinedTextField(
                        value = editor.manifest,
                        onValueChange = onManifest,
                        modifier = Modifier.fillMaxWidth(),
                        placeholder = { Text(text = stringResource(R.string.editor_manifest_hint)) },
                        minLines = 3,
                        maxLines = 10,
                        enabled = !editor.saving,
                        textStyle = MaterialTheme.typography.bodySmall.copy(
                            fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                        ),
                        shape = RoundedCornerShape(18.dp),
                    )
                    androidx.compose.material3.OutlinedTextField(
                        value = editor.pluginSource,
                        onValueChange = onPluginSource,
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text(text = stringResource(R.string.editor_plugin_source)) },
                        placeholder = { Text(text = stringResource(R.string.editor_plugin_source_hint)) },
                        minLines = 8,
                        maxLines = 20,
                        enabled = !editor.saving,
                        textStyle = MaterialTheme.typography.bodySmall.copy(
                            fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                        ),
                        shape = RoundedCornerShape(18.dp),
                    )
                    Text(
                        text = stringResource(R.string.editor_plugin_enabled_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            if (editor.message != null) {
                ToneSurface(
                    modifier = Modifier.fillMaxWidth(),
                    color = if (editor.messageIsError) {
                        MaterialTheme.colorScheme.errorContainer
                    } else {
                        MaterialTheme.colorScheme.secondaryContainer
                    },
                    contentColor = if (editor.messageIsError) {
                        MaterialTheme.colorScheme.onErrorContainer
                    } else {
                        MaterialTheme.colorScheme.onSecondaryContainer
                    },
                ) {
                    Text(text = editor.message.text(), style = MaterialTheme.typography.bodySmall)
                }
            }

            BigActionButton(
                text = stringResource(
                    if (editor.kind == StoreItem.TYPE_SKILL) R.string.editor_save_skill else R.string.editor_save_plugin,
                ),
                onClick = onSave,
                icon = Icons.Rounded.Check,
                loading = editor.saving,
                enabled = !editor.saving,
            )
        }
    }
}

private fun openUrl(context: Context, url: String) {
    if (url.isBlank()) return
    val uri = runCatching { Uri.parse(url) }.getOrNull() ?: return
    runCatching {
        context.startActivity(Intent(Intent.ACTION_VIEW, uri))
    }
}
