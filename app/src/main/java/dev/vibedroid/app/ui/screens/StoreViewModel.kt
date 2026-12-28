package dev.vibedroid.app.ui.screens

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.vibedroid.app.R
import dev.vibedroid.app.config.OpenCodeConfigManager
import dev.vibedroid.app.data.model.ExtensionType
import dev.vibedroid.app.data.model.InstalledExtension
import dev.vibedroid.app.data.model.StoreItem
import dev.vibedroid.app.data.prefs.AppPreferences
import dev.vibedroid.app.data.repo.InstalledState
import dev.vibedroid.app.data.repo.VibeStoreRepository
import dev.vibedroid.app.ui.UiMessage
import dev.vibedroid.app.util.LanguageManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import javax.inject.Inject

data class StoreEditorState(
    val kind: String = StoreItem.TYPE_SKILL,
    val id: String = "",
    val name: String = "",
    val description: String = "",
    val body: String = "",
    val allowedTools: String = "",
    val manifest: String = "",
    val pluginSource: String = "",
    val preview: Boolean = false,
    val saving: Boolean = false,
    val message: UiMessage? = null,
    val messageIsError: Boolean = false,
)

data class StoreUiState(
    val languageTag: String = "en",
    val catalogUrl: String = "",
    val sourceLabel: String = "",
    val items: List<StoreItem> = emptyList(),
    val loading: Boolean = true,
    val error: UiMessage? = null,
    val query: String = "",
    val filterType: String = FILTER_ALL,
    val installed: List<InstalledExtension> = emptyList(),
    val installedState: InstalledState = InstalledState(),
    val installingIds: Set<String> = emptySet(),
    val banner: UiMessage? = null,
    val confirmUninstall: StoreItem? = null,
    val confirmUninstallInstalled: InstalledExtension? = null,
    val showCatalogDialog: Boolean = false,
    val catalogUrlInput: String = "",
    val editor: StoreEditorState? = null,
) {
    fun visibleItems(): List<StoreItem> {
        val q = query.trim().lowercase()
        return items.filter { item ->
            val typeOk = filterType == FILTER_ALL || item.type == filterType
            val queryOk = q.isEmpty() ||
                item.name.lowercase().contains(q) ||
                item.description.lowercase().contains(q) ||
                item.id.lowercase().contains(q) ||
                item.author.lowercase().contains(q)
            typeOk && queryOk
        }
    }

    companion object {
        const val FILTER_ALL = "all"
    }
}

@HiltViewModel
class StoreViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val prefs: AppPreferences,
    private val repo: VibeStoreRepository,
    private val config: OpenCodeConfigManager,
) : ViewModel() {

    private val json = Json {
        prettyPrint = true
        ignoreUnknownKeys = true
        isLenient = true
    }
    private val compactJson = Json { ignoreUnknownKeys = true; isLenient = true }

    private val _ui = MutableStateFlow(StoreUiState(languageTag = LanguageManager.currentTag()))
    val ui: StateFlow<StoreUiState> = _ui.asStateFlow()

    private var rawItems: List<StoreItem> = emptyList()
    private var loadedOnce = false

    init {
        viewModelScope.launch {
            prefs.storeIndexUrl.collect { url ->
                _ui.update { it.copy(catalogUrl = url) }
            }
        }
        viewModelScope.launch {
            refreshInstalled()
        }
        refreshCatalog()
    }

    fun setLanguage(tag: String) {
        if (_ui.value.languageTag == tag) return
        _ui.update { state ->
            val code = tag.substringBefore('-').lowercase()
            state.copy(
                languageTag = tag,
                items = rawItems.map { repo.localize(it, code) },
            )
        }
    }

    private fun languageCode(): String = _ui.value.languageTag.substringBefore('-').lowercase()

    fun refreshCatalog(forceRemote: Boolean = false) {
        if (_ui.value.loading && loadedOnce && !forceRemote) return
        loadedOnce = true
        _ui.update { it.copy(loading = true, error = null) }
        viewModelScope.launch {
            val url = _ui.value.catalogUrl
            val result = repo.loadCatalog(url, forceRemote)
            result.onSuccess { (index, source) ->
                rawItems = index.items
                val code = languageCode()
                _ui.update { state ->
                    state.copy(
                        loading = false,
                        error = null,
                        sourceLabel = source,
                        items = index.items.map { repo.localize(it, code) },
                    )
                }
                viewModelScope.launch { refreshInstalled() }
            }.onFailure { throwable ->
                val reason = throwable.message?.takeIf { it.isNotBlank() } ?: context.getString(R.string.error_store_load)
                _ui.update {
                    it.copy(
                        loading = false,
                        error = UiMessage(R.string.error_with_reason, listOf(reason)),
                    )
                }
            }
        }
    }

    private suspend fun refreshInstalled() {
        val state = runCatching { repo.installedState() }.getOrDefault(InstalledState())
        val installed = runCatching { repo.listInstalled() }.getOrDefault(emptyList())
        _ui.update { it.copy(installedState = state, installed = installed) }
    }

    fun onQueryChange(value: String) = _ui.update { it.copy(query = value) }
    fun setFilter(type: String) = _ui.update { it.copy(filterType = type) }
    fun dismissBanner() = _ui.update { it.copy(banner = null) }

    // -----------------------------------------------------------------------
    // Install / uninstall / enable
    // -----------------------------------------------------------------------

    fun installItem(item: StoreItem) {
        if (item.id in _ui.value.installingIds) return
        _ui.update { it.copy(installingIds = it.installingIds + item.id, banner = null) }
        val code = languageCode()
        viewModelScope.launch {
            val result = repo.install(item, code)
            result.onSuccess {
                _ui.update { state ->
                    state.copy(
                        installingIds = state.installingIds - item.id,
                        banner = UiMessage(R.string.store_install_done, listOf(item.name.ifBlank { item.id })),
                    )
                }
                refreshInstalled()
            }.onFailure { throwable ->
                val reason = throwable.message?.takeIf { it.isNotBlank() } ?: context.getString(R.string.error_install_failed)
                _ui.update { state ->
                    state.copy(
                        installingIds = state.installingIds - item.id,
                        banner = UiMessage(
                            R.string.error_with_reason,
                            listOf(
                                context.getString(
                                    R.string.common_colon_pair,
                                    context.getString(R.string.store_install_failed, item.name.ifBlank { item.id }),
                                    reason,
                                ),
                            ),
                        ),
                    )
                }
            }
        }
    }

    fun requestUninstall(item: StoreItem) {
        _ui.update {
            it.copy(confirmUninstall = item, confirmUninstallInstalled = null)
        }
    }

    fun requestUninstallInstalled(extension: InstalledExtension) {
        val item = _ui.value.items.firstOrNull { it.id == extension.id && it.type == extension.type.wire }
            ?: StoreItem(
                id = extension.id,
                name = extension.title,
                type = extension.type.wire,
            )
        _ui.update { it.copy(confirmUninstall = item, confirmUninstallInstalled = extension) }
    }

    fun dismissUninstallConfirm() {
        _ui.update { it.copy(confirmUninstall = null, confirmUninstallInstalled = null) }
    }

    fun confirmUninstall() {
        val state = _ui.value
        val item = state.confirmUninstall ?: return
        _ui.update { it.copy(confirmUninstall = null, confirmUninstallInstalled = null, banner = null) }
        viewModelScope.launch {
            val result = repo.uninstall(item)
            result.onSuccess {
                _ui.update { current ->
                    current.copy(banner = UiMessage(R.string.store_uninstall_done, listOf(item.name.ifBlank { item.id })))
                }
                refreshInstalled()
            }.onFailure { throwable ->
                val reason = throwable.message?.takeIf { it.isNotBlank() } ?: context.getString(R.string.error_install_failed)
                _ui.update { current ->
                    current.copy(
                        banner = UiMessage(
                            R.string.error_with_reason,
                            listOf(
                                context.getString(
                                    R.string.common_colon_pair,
                                    context.getString(R.string.store_uninstall_failed, item.name.ifBlank { item.id }),
                                    reason,
                                ),
                            ),
                        ),
                    )
                }
            }
        }
    }

    fun setExtensionEnabled(extension: InstalledExtension, enabled: Boolean) {
        val item = _ui.value.items.firstOrNull { it.id == extension.id && it.type == extension.type.wire }
            ?: StoreItem(id = extension.id, name = extension.title, type = extension.type.wire)
        viewModelScope.launch {
            val result = repo.setEnabled(item, enabled)
            result.onSuccess { refreshInstalled() }.onFailure { throwable ->
                val reason = throwable.message?.takeIf { it.isNotBlank() } ?: context.getString(R.string.error_generic)
                _ui.update { it.copy(banner = UiMessage(R.string.error_with_reason, listOf(reason))) }
            }
        }
    }

    // -----------------------------------------------------------------------
    // Catalog URL dialog
    // -----------------------------------------------------------------------

    fun openCatalogDialog() {
        _ui.update { it.copy(showCatalogDialog = true, catalogUrlInput = it.catalogUrl) }
    }

    fun closeCatalogDialog() {
        _ui.update { it.copy(showCatalogDialog = false) }
    }

    fun onCatalogUrlInputChange(value: String) {
        _ui.update { it.copy(catalogUrlInput = value) }
    }

    fun saveCatalogUrl() {
        val url = _ui.value.catalogUrlInput.trim()
        viewModelScope.launch {
            prefs.setStoreIndexUrl(url)
            _ui.update { it.copy(showCatalogDialog = false, catalogUrl = url) }
            refreshCatalog(forceRemote = true)
        }
    }

    // -----------------------------------------------------------------------
    // Editor
    // -----------------------------------------------------------------------

    fun openEditor(kind: String) {
        _ui.update { state ->
            state.copy(
                editor = StoreEditorState(
                    kind = kind,
                    manifest = if (kind == StoreItem.TYPE_PLUGIN) {
                        json.encodeToString(
                            JsonElement.serializer(),
                            buildJsonObject {
                                put("name", "")
                                put("version", "1.0.0")
                                put("description", "")
                                put("entry", "index.js")
                            },
                        )
                    } else {
                        ""
                    },
                ),
                banner = null,
            )
        }
    }

    fun closeEditor() {
        _ui.update { it.copy(editor = null) }
    }

    private fun updateEditor(transform: (StoreEditorState) -> StoreEditorState) {
        _ui.update { state -> state.editor?.let { state.copy(editor = transform(it)) } ?: state }
    }

    fun onEditorKindChange(kind: String) {
        updateEditor { current ->
            val manifest = if (kind == StoreItem.TYPE_PLUGIN && current.manifest.isBlank()) {
                json.encodeToString(
                    JsonElement.serializer(),
                    buildJsonObject {
                        put("name", current.name)
                        put("version", "1.0.0")
                        put("description", current.description)
                        put("entry", "index.js")
                    },
                )
            } else {
                current.manifest
            }
            current.copy(kind = kind, manifest = manifest, preview = false, message = null, messageIsError = false)
        }
    }

    fun onEditorId(value: String) = updateEditor { it.copy(id = value, message = null) }
    fun onEditorName(value: String) = updateEditor { it.copy(name = value, message = null) }
    fun onEditorDescription(value: String) = updateEditor { it.copy(description = value, message = null) }
    fun onEditorBody(value: String) = updateEditor { it.copy(body = value, message = null) }
    fun onEditorAllowedTools(value: String) = updateEditor { it.copy(allowedTools = value) }
    fun onEditorManifest(value: String) = updateEditor { it.copy(manifest = value, message = null) }
    fun onEditorPluginSource(value: String) = updateEditor { it.copy(pluginSource = value, message = null) }
    fun toggleEditorPreview() = updateEditor { it.copy(preview = !it.preview) }

    fun generateManifest() {
        updateEditor { current ->
            val obj = buildJsonObject {
                put("name", current.id.trim().ifBlank { current.name.trim() })
                put("version", "1.0.0")
                put("description", current.description.trim())
                put("entry", "index.js")
            }
            val text = json.encodeToString(JsonElement.serializer(), obj)
            current.copy(manifest = text, message = null, messageIsError = false)
        }
    }

    fun skillPreviewContent(editor: StoreEditorState): String {
        val id = editor.id.trim()
        return buildString {
            append("---\n")
            append("name: ").append(editor.name.trim().ifBlank { id }).append('\n')
            append("description: ").append(editor.description.trim().replace("\n", " ")).append('\n')
            val tools = editor.allowedTools.trim()
            if (tools.isNotEmpty()) append("allowed-tools: ").append(tools).append('\n')
            append("---\n\n")
            append(editor.body)
        }
    }

    fun saveEditor() {
        val editor = _ui.value.editor ?: return
        if (editor.saving) return
        val id = editor.id.trim()
        if (!ID_REGEX.matches(id)) {
            updateEditor { it.copy(message = UiMessage(R.string.editor_invalid_id), messageIsError = true) }
            return
        }
        when (editor.kind) {
            StoreItem.TYPE_SKILL -> saveSkill(editor, id)
            else -> savePlugin(editor, id)
        }
    }

    private fun saveSkill(editor: StoreEditorState, id: String) {
        if (editor.name.isBlank() || editor.body.isBlank()) {
            updateEditor { it.copy(message = UiMessage(R.string.editor_required_fields), messageIsError = true) }
            return
        }
        updateEditor { it.copy(saving = true, message = null, messageIsError = false) }
        val content = skillPreviewContent(editor)
        viewModelScope.launch {
            val result = runCatching { config.saveSkillContent(id, content) }
            result.onSuccess {
                _ui.update { state ->
                    state.copy(
                        editor = null,
                        banner = UiMessage(R.string.editor_saved_skill, listOf(id)),
                    )
                }
                refreshInstalled()
            }.onFailure { throwable ->
                val reason = throwable.message?.takeIf { it.isNotBlank() } ?: context.getString(R.string.error_generic)
                updateEditor {
                    it.copy(
                        saving = false,
                        message = UiMessage(R.string.error_with_reason, listOf(reason)),
                        messageIsError = true,
                    )
                }
            }
        }
    }

    private fun savePlugin(editor: StoreEditorState, id: String) {
        if (editor.name.isBlank() || editor.pluginSource.isBlank()) {
            updateEditor { it.copy(message = UiMessage(R.string.editor_plugin_required), messageIsError = true) }
            return
        }
        val manifestText = editor.manifest.trim().ifBlank {
            json.encodeToString(
                JsonElement.serializer(),
                buildJsonObject {
                    put("name", editor.name.trim())
                    put("version", "1.0.0")
                    put("description", editor.description.trim())
                    put("entry", "index.js")
                },
            )
        }
        val parsed = runCatching { compactJson.parseToJsonElement(manifestText) }.getOrNull()
        if (parsed !is JsonObject) {
            updateEditor { it.copy(message = UiMessage(R.string.editor_invalid_manifest), messageIsError = true) }
            return
        }
        val normalizedManifest = json.encodeToString(JsonElement.serializer(), parsed)
        updateEditor { it.copy(saving = true, message = null, messageIsError = false) }
        viewModelScope.launch {
            val result = runCatching {
                val files = linkedMapOf(
                    "plugin.json" to normalizedManifest,
                    "index.js" to editor.pluginSource,
                )
                val dir = config.savePluginFiles(id, files)
                val entry = config.resolvePluginEntry(dir)
                config.registerPlugin(entry.absolutePath)
            }
            result.onSuccess {
                _ui.update { state ->
                    state.copy(
                        editor = null,
                        banner = UiMessage(R.string.editor_saved_plugin, listOf(id)),
                    )
                }
                refreshInstalled()
            }.onFailure { throwable ->
                val reason = throwable.message?.takeIf { it.isNotBlank() } ?: context.getString(R.string.error_generic)
                updateEditor {
                    it.copy(
                        saving = false,
                        message = UiMessage(R.string.error_with_reason, listOf(reason)),
                        messageIsError = true,
                    )
                }
            }
        }
    }

    companion object {
        private val ID_REGEX = Regex("^[a-z0-9-]+$")
        fun typeWire(type: ExtensionType): String = when (type) {
            ExtensionType.SKILL -> StoreItem.TYPE_SKILL
            ExtensionType.PLUGIN -> StoreItem.TYPE_PLUGIN
            ExtensionType.MCP -> StoreItem.TYPE_MCP
        }
    }
}
