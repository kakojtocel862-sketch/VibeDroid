package dev.vibedroid.app.data.prefs

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.vibedroid.app.BuildConfig
import dev.vibedroid.app.data.model.ProviderKey
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.File
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

private val Context.dataStore by preferencesDataStore(name = "vibedroid_prefs")

@Singleton
class AppPreferences @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }
    private val providersSerializer = ListSerializer(ProviderKey.serializer())

    private object Keys {
        val ONBOARDING_DONE = booleanPreferencesKey("onboarding_done")
        val WORKING_DIR = stringPreferencesKey("working_dir")
        val SELECTED_MODEL = stringPreferencesKey("selected_model")
        val PROVIDERS = stringPreferencesKey("providers_json")
        val STORE_INDEX_URL = stringPreferencesKey("store_index_url")
        val GITHUB_CLIENT_ID = stringPreferencesKey("github_client_id")
        val GITLAB_CLIENT_ID = stringPreferencesKey("gitlab_client_id")
        val GITLAB_BASE_URL = stringPreferencesKey("gitlab_base_url")
        val AUTO_START = booleanPreferencesKey("engine_autostart")
        val RELEASE_PROVIDER = stringPreferencesKey("release_provider")
    }

    val onboardingDone: Flow<Boolean> = context.dataStore.data.map { it[Keys.ONBOARDING_DONE] ?: false }

    val workingDir: Flow<String> = context.dataStore.data.map { prefs ->
        prefs[Keys.WORKING_DIR]?.takeIf { it.isNotBlank() } ?: defaultWorkingDir()
    }

    val selectedModel: Flow<String> = context.dataStore.data.map { it[Keys.SELECTED_MODEL] ?: AUTO_MODEL }

    val providers: Flow<List<ProviderKey>> = context.dataStore.data.map { prefs ->
        decodeProviders(prefs[Keys.PROVIDERS])
    }

    val storeIndexUrl: Flow<String> = context.dataStore.data.map { it[Keys.STORE_INDEX_URL] ?: "" }

    val githubClientId: Flow<String> = context.dataStore.data.map { prefs ->
        prefs[Keys.GITHUB_CLIENT_ID]?.takeIf { it.isNotBlank() } ?: BuildConfig.GITHUB_CLIENT_ID
    }

    val gitlabClientId: Flow<String> = context.dataStore.data.map { prefs ->
        prefs[Keys.GITLAB_CLIENT_ID]?.takeIf { it.isNotBlank() } ?: BuildConfig.GITLAB_CLIENT_ID
    }

    val gitlabBaseUrl: Flow<String> = context.dataStore.data.map { prefs ->
        prefs[Keys.GITLAB_BASE_URL]?.takeIf { it.isNotBlank() } ?: DEFAULT_GITLAB_URL
    }

    val autoStart: Flow<Boolean> = context.dataStore.data.map { it[Keys.AUTO_START] ?: true }

    fun defaultWorkingDir(): String {
        val dir = File(context.filesDir, "workspaces/default")
        if (!dir.exists()) dir.mkdirs()
        return dir.absolutePath
    }

    suspend fun onboardingDoneNow(): Boolean = onboardingDone.first()

    suspend fun setOnboardingDone(value: Boolean) {
        context.dataStore.edit { it[Keys.ONBOARDING_DONE] = value }
    }

    suspend fun setWorkingDir(path: String) {
        context.dataStore.edit { it[Keys.WORKING_DIR] = path }
    }

    suspend fun setSelectedModel(model: String) {
        context.dataStore.edit { it[Keys.SELECTED_MODEL] = model }
    }

    suspend fun saveProviders(list: List<ProviderKey>) {
        context.dataStore.edit { it[Keys.PROVIDERS] = json.encodeToString(providersSerializer, list) }
    }

    suspend fun addOrUpdateProvider(key: ProviderKey) {
        val current = providers.first().toMutableList()
        val normalized = if (key.id.isBlank()) key.copy(id = UUID.randomUUID().toString()) else key
        val index = current.indexOfFirst { it.id == normalized.id }
        if (index >= 0) current[index] = normalized else current.add(normalized)
        saveProviders(current.sortedBy { it.priority })
    }

    suspend fun removeProvider(id: String) {
        saveProviders(providers.first().filterNot { it.id == id })
    }

    suspend fun updateProviderStatus(
        id: String,
        status: String,
        latencyMs: Long,
        checkedAt: Long,
        error: String = "",
    ) {
        val updated = providers.first().map { key ->
            if (key.id == id) {
                key.copy(
                    lastStatus = status,
                    latencyMs = latencyMs,
                    lastCheckedAt = checkedAt,
                    lastError = error,
                )
            } else {
                key
            }
        }
        saveProviders(updated)
    }

    suspend fun setStoreIndexUrl(url: String) {
        context.dataStore.edit { it[Keys.STORE_INDEX_URL] = url.trim() }
    }

    suspend fun setGithubClientId(value: String) {
        context.dataStore.edit { it[Keys.GITHUB_CLIENT_ID] = value.trim() }
    }

    suspend fun setGitlabClientId(value: String) {
        context.dataStore.edit { it[Keys.GITLAB_CLIENT_ID] = value.trim() }
    }

    suspend fun setGitlabBaseUrl(value: String) {
        context.dataStore.edit {
            it[Keys.GITLAB_BASE_URL] = value.trim().trimEnd('/').ifBlank { DEFAULT_GITLAB_URL }
        }
    }

    suspend fun setAutoStart(value: Boolean) {
        context.dataStore.edit { it[Keys.AUTO_START] = value }
    }

    private fun decodeProviders(raw: String?): List<ProviderKey> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching { json.decodeFromString(providersSerializer, raw) }.getOrDefault(emptyList())
    }

    companion object {
        const val AUTO_MODEL = "vibedroid/auto"
        const val DEFAULT_GITLAB_URL = "https://gitlab.com"
        const val ROUTER_PORT = 4097
        const val OPENCODE_PORT = 4096
    }
}
