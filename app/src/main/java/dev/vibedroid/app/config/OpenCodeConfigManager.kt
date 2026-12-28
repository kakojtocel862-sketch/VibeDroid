package dev.vibedroid.app.config

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.vibedroid.app.data.model.ProviderCatalog
import dev.vibedroid.app.data.model.ProviderKey
import dev.vibedroid.app.data.model.SkillSummary
import dev.vibedroid.app.data.prefs.AppPreferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

data class RouterModel(
    val id: String,
    val routeModelId: String,
    val displayName: String,
    val providerId: String,
    val providerName: String,
)

/**
 * Owns every file OpenCode and the fallback router read:
 * ~/.config/opencode/opencode.json, router.json, AGENTS.md, skills/, plugins/.
 * All writes go through a single Mutex so concurrent screens never corrupt files.
 */
@Singleton
class OpenCodeConfigManager @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    private val json = Json {
        prettyPrint = true
        ignoreUnknownKeys = true
        isLenient = true
    }
    private val compactJson = Json { ignoreUnknownKeys = true; isLenient = true }
    private val mutex = Mutex()

    val configDir: File
        get() = File(context.filesDir, "home/.config/opencode").also { it.mkdirs() }
    val opencodeJsonFile: File get() = File(configDir, "opencode.json")
    val routerConfigFile: File get() = File(configDir, "router.json")
    val agentsMdFile: File get() = File(configDir, "AGENTS.md")
    val skillsDir: File get() = File(configDir, "skills")
    val skillsDisabledDir: File get() = File(configDir, "skills-disabled")
    val pluginsDir: File get() = File(configDir, "plugins")

    fun ensureDirectories() {
        configDir.mkdirs()
        skillsDir.mkdirs()
        skillsDisabledDir.mkdirs()
        pluginsDir.mkdirs()
    }

    // -----------------------------------------------------------------------
    // Model exposure
    // -----------------------------------------------------------------------

    /**
     * Enabled user keys plus the built-in OpenCode free-tier pool entry when the
     * user has not configured an OpenCode key of their own.
     */
    private fun effectivePool(providers: List<ProviderKey>): List<ProviderKey> {
        val enabled = providers.filter { it.enabled }.sortedBy { it.priority }
        if (enabled.any { it.providerId == ProviderCatalog.OPENCODE_PROVIDER_ID }) return enabled
        val builtIn = ProviderKey(
            id = BUILTIN_OPENCODE_ID,
            providerId = ProviderCatalog.OPENCODE_PROVIDER_ID,
            apiKey = ProviderCatalog.OPENCODE_PUBLIC_KEY,
            priority = 1000,
            enabled = true,
        )
        return enabled + builtIn
    }

    /** Models the router exposes to OpenCode and the UI. "auto" is always first. */
    fun exposedModels(providers: List<ProviderKey>): List<RouterModel> {
        val result = ArrayList<RouterModel>()
        result.add(
            RouterModel(
                id = AppPreferences.AUTO_MODEL,
                routeModelId = "auto",
                displayName = "VibeDroid Auto",
                providerId = "vibedroid",
                providerName = "VibeDroid Router",
            )
        )
        for (key in effectivePool(providers)) {
            val def = ProviderCatalog.byId(key.providerId)
            val label = key.label.ifBlank { def.displayName }
            for (routed in ProviderCatalog.routedModels(key)) {
                val id = "vibedroid/$routed"
                if (result.any { it.id == id }) continue
                val modelPart = routed.removePrefix("${key.providerId}/")
                val modelName = def.defaultModelNames[modelPart] ?: modelPart
                result.add(
                    RouterModel(
                        id = id,
                        routeModelId = routed,
                        displayName = "$label · $modelName",
                        providerId = key.providerId,
                        providerName = def.displayName,
                    )
                )
            }
        }
        return result
    }

    // -----------------------------------------------------------------------
    // Router config
    // -----------------------------------------------------------------------

    fun buildRouterConfig(providers: List<ProviderKey>): JsonObject {
        val enabled = effectivePool(providers)
        return buildJsonObject {
            put("version", 1)
            put("port", AppPreferences.ROUTER_PORT)
            put("retryStatuses", buildJsonArray { add(JsonPrimitive(429)); add(JsonPrimitive(402)); add(JsonPrimitive(503)) })
            putJsonArray("providers") {
                enabled.forEachIndexed { index, key ->
                    val def = ProviderCatalog.byId(key.providerId)
                    add(
                        buildJsonObject {
                            put("id", key.id)
                            put("providerId", key.providerId)
                            put("name", key.label.ifBlank { def.displayName })
                            put("baseUrl", ProviderCatalog.effectiveBaseUrl(key))
                            put(
                                "apiKey",
                                if (key.providerId == ProviderCatalog.OPENCODE_PROVIDER_ID && key.apiKey.isBlank()) {
                                    ProviderCatalog.OPENCODE_PUBLIC_KEY
                                } else {
                                    key.apiKey
                                },
                            )
                            put("priority", index + 1)
                            put("local", def.local)
                            put("models", buildJsonArray {
                                ProviderCatalog.routedModels(key).forEach { add(JsonPrimitive(it)) }
                            })
                        }
                    )
                }
            }
        }
    }

    // -----------------------------------------------------------------------
    // opencode.json
    // -----------------------------------------------------------------------

    private fun readRoot(file: File = opencodeJsonFile): JsonObject {
        if (!file.exists()) return JsonObject(emptyMap())
        val text = runCatching { file.readText(Charsets.UTF_8) }.getOrNull().orEmpty()
        return runCatching { compactJson.parseToJsonElement(text) as? JsonObject }.getOrNull()
            ?: JsonObject(emptyMap())
    }

    private fun mergeOpencodeConfig(
        existing: JsonObject,
        providers: List<ProviderKey>,
        selectedModel: String,
    ): JsonObject {
        val providerMap = ((existing["provider"] as? JsonObject)?.toMutableMap()) ?: mutableMapOf()
        val modelsJson = buildJsonObject {
            put("auto", buildJsonObject { put("name", "VibeDroid Auto"); put("attachment", JsonPrimitive(true)) })
            exposedModels(providers).filter { it.routeModelId != "auto" }.forEach { model ->
                put(model.routeModelId, buildJsonObject { put("name", model.displayName) })
            }
        }
        providerMap["vibedroid"] = buildJsonObject {
            put("npm", "@ai-sdk/openai-compatible")
            put("name", "VibeDroid Router")
            put(
                "options",
                buildJsonObject {
                    put("baseURL", "http://127.0.0.1:${AppPreferences.ROUTER_PORT}/v1")
                    put("apiKey", "vibedroid-local")
                }
            )
            put("models", modelsJson)
        }
        val result = existing.toMutableMap()
        result["\$schema"] = JsonPrimitive("https://opencode.ai/config.json")
        result["provider"] = JsonObject(providerMap)
        result["model"] = JsonPrimitive(selectedModel.ifBlank { AppPreferences.AUTO_MODEL })
        if ("small_model" !in result) result["small_model"] = JsonPrimitive(AppPreferences.AUTO_MODEL)
        if ("autoupdate" !in result) result["autoupdate"] = JsonPrimitive(false)
        if (result["mcp"] !is JsonObject) result["mcp"] = JsonObject(emptyMap())
        if (result["plugin"] !is JsonArray) result["plugin"] = JsonArray(emptyList())
        return JsonObject(result)
    }

    /**
     * Regenerates router.json and merges the managed provider block into opencode.json.
     * User-defined providers, MCP servers, plugins and other options are preserved.
     */
    suspend fun syncAll(
        providers: List<ProviderKey>,
        selectedModel: String = AppPreferences.AUTO_MODEL,
    ) {
        mutex.withLock {
            withContext(Dispatchers.IO) {
                ensureDirectories()
                writeText(routerConfigFile, json.encodeToString(JsonElement.serializer(), buildRouterConfig(providers)))
                val existing = readRoot()
                val merged = mergeOpencodeConfig(existing, providers, selectedModel)
                writeText(opencodeJsonFile, json.encodeToString(JsonElement.serializer(), merged))
                if (!agentsMdFile.exists()) {
                    writeText(agentsMdFile, DEFAULT_AGENTS_MD)
                }
            }
        }
    }

    suspend fun readOpencodeJson(): String = withContext(Dispatchers.IO) {
        if (opencodeJsonFile.exists()) {
            opencodeJsonFile.readText(Charsets.UTF_8)
        } else {
            json.encodeToString(
                JsonElement.serializer(),
                mergeOpencodeConfig(JsonObject(emptyMap()), emptyList(), AppPreferences.AUTO_MODEL),
            )
        }
    }

    suspend fun writeOpencodeJson(text: String): Result<Unit> = withContext(Dispatchers.IO) {
        val parsed = runCatching { compactJson.parseToJsonElement(text) }.getOrNull()
        if (parsed !is JsonObject) {
            return@withContext Result.failure(IllegalArgumentException("invalid_json"))
        }
        mutex.withLock { writeText(opencodeJsonFile, text) }
        Result.success(Unit)
    }

    suspend fun readRouterJson(): String = withContext(Dispatchers.IO) {
        if (routerConfigFile.exists()) routerConfigFile.readText(Charsets.UTF_8) else "{}"
    }

    suspend fun readAgentsMd(): String = withContext(Dispatchers.IO) {
        if (agentsMdFile.exists()) agentsMdFile.readText(Charsets.UTF_8) else DEFAULT_AGENTS_MD
    }

    suspend fun writeAgentsMd(text: String) = mutex.withLock {
        withContext(Dispatchers.IO) { writeText(agentsMdFile, text) }
    }

    suspend fun ensureFiles() = syncAllFromPrefs()

    private suspend fun syncAllFromPrefs() {
        mutex.withLock {
            withContext(Dispatchers.IO) { ensureDirectories() }
        }
    }

    // -----------------------------------------------------------------------
    // MCP servers
    // -----------------------------------------------------------------------

    suspend fun upsertMcp(id: String, config: JsonObject, enabled: Boolean = true) = mutex.withLock {
        withContext(Dispatchers.IO) {
            val root = readRoot().toMutableMap()
            val mcp = ((root["mcp"] as? JsonObject)?.toMutableMap()) ?: mutableMapOf()
            val entry = config.toMutableMap()
            if ("type" !in entry) {
                entry["type"] = JsonPrimitive(if ("url" in entry) "remote" else "local")
            }
            entry["enabled"] = JsonPrimitive(enabled)
            mcp[id] = JsonObject(entry)
            root["mcp"] = JsonObject(mcp)
            writeText(opencodeJsonFile, json.encodeToString(JsonElement.serializer(), JsonObject(root)))
        }
    }

    suspend fun setMcpEnabled(id: String, enabled: Boolean) = mutex.withLock {
        withContext(Dispatchers.IO) {
            val root = readRoot().toMutableMap()
            val mcp = ((root["mcp"] as? JsonObject)?.toMutableMap()) ?: return@withContext
            val entry = (mcp[id] as? JsonObject)?.toMutableMap() ?: return@withContext
            entry["enabled"] = JsonPrimitive(enabled)
            mcp[id] = JsonObject(entry)
            root["mcp"] = JsonObject(mcp)
            writeText(opencodeJsonFile, json.encodeToString(JsonElement.serializer(), JsonObject(root)))
        }
    }

    suspend fun removeMcp(id: String) = mutex.withLock {
        withContext(Dispatchers.IO) {
            val root = readRoot().toMutableMap()
            val mcp = ((root["mcp"] as? JsonObject)?.toMutableMap()) ?: return@withContext
            if (mcp.remove(id) != null) {
                root["mcp"] = JsonObject(mcp)
                writeText(opencodeJsonFile, json.encodeToString(JsonElement.serializer(), JsonObject(root)))
            }
        }
    }

    suspend fun listMcp(): Map<String, JsonObject> = withContext(Dispatchers.IO) {
        val mcp = readRoot()["mcp"] as? JsonObject ?: return@withContext emptyMap()
        mcp.mapNotNull { (id, element) ->
            (element as? JsonObject)?.let { id to it }
        }.toMap()
    }

    // -----------------------------------------------------------------------
    // Plugins registration (opencode.json "plugin": [absolute path, ...])
    // -----------------------------------------------------------------------

    suspend fun registerPlugin(entryPath: String) = mutex.withLock {
        withContext(Dispatchers.IO) {
            val root = readRoot().toMutableMap()
            val current = ((root["plugin"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.content }) ?: emptyList()
            if (entryPath !in current) {
                root["plugin"] = buildJsonArray {
                    current.forEach { add(JsonPrimitive(it)) }
                    add(JsonPrimitive(entryPath))
                }
                writeText(opencodeJsonFile, json.encodeToString(JsonElement.serializer(), JsonObject(root)))
            }
        }
    }

    suspend fun unregisterPlugin(entryPath: String) = mutex.withLock {
        withContext(Dispatchers.IO) {
            val root = readRoot().toMutableMap()
            val current = ((root["plugin"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.content }) ?: return@withContext
            val filtered = current.filterNot { it == entryPath || it.startsWith(entryPath.substringBeforeLast('/', entryPath) + "/") }
            if (filtered.size != current.size) {
                root["plugin"] = buildJsonArray { filtered.forEach { add(JsonPrimitive(it)) } }
                writeText(opencodeJsonFile, json.encodeToString(JsonElement.serializer(), JsonObject(root)))
            }
        }
    }

    suspend fun registeredPlugins(): List<String> = withContext(Dispatchers.IO) {
        (readRoot()["plugin"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.content } ?: emptyList()
    }

    // -----------------------------------------------------------------------
    // Skills
    // -----------------------------------------------------------------------

    fun listSkills(): List<SkillSummary> = scanSkills(skillsDir, true) + scanSkills(skillsDisabledDir, false)

    fun enabledSkills(): List<SkillSummary> = scanSkills(skillsDir, true)

    private fun scanSkills(dir: File, enabled: Boolean): List<SkillSummary> {
        if (!dir.exists()) return emptyList()
        val folders = dir.listFiles()?.filter { it.isDirectory } ?: return emptyList()
        return folders.sortedBy { it.name }.map { folder ->
            val md = File(folder, "SKILL.md")
            val content = if (md.exists()) runCatching { md.readText(Charsets.UTF_8) }.getOrDefault("") else ""
            val meta = parseFrontMatter(content)
            SkillSummary(
                id = folder.name,
                name = meta["name"]?.takeIf { it.isNotBlank() } ?: folder.name,
                description = meta["description"].orEmpty(),
                enabled = enabled,
            )
        }
    }

    suspend fun setSkillEnabled(id: String, enabled: Boolean) = mutex.withLock {
        withContext(Dispatchers.IO) {
            val safe = safeId(id)
            val from = File(if (enabled) skillsDisabledDir else skillsDir, safe)
            val to = File(if (enabled) skillsDir else skillsDisabledDir, safe)
            if (!from.exists()) return@withContext
            ensureDirectories()
            if (to.exists()) to.deleteRecursively()
            if (!from.copyRecursively(to, overwrite = true)) {
                throw IllegalStateException("Cannot move skill $id")
            }
            from.deleteRecursively()
        }
    }

    suspend fun saveSkillContent(id: String, content: String) = mutex.withLock {
        withContext(Dispatchers.IO) {
            val safe = safeId(id)
            ensureDirectories()
            val folder = File(skillsDir, safe)
            folder.mkdirs()
            writeText(File(folder, "SKILL.md"), content)
            File(skillsDisabledDir, safe).deleteRecursively()
        }
    }

    suspend fun deleteSkill(id: String) = mutex.withLock {
        withContext(Dispatchers.IO) {
            val safe = safeId(id)
            File(skillsDir, safe).deleteRecursively()
            File(skillsDisabledDir, safe).deleteRecursively()
        }
    }

    // -----------------------------------------------------------------------
    // Plugins files
    // -----------------------------------------------------------------------

    fun pluginDir(id: String): File = File(pluginsDir, safeId(id))

    suspend fun savePluginFiles(id: String, files: Map<String, String>): File = mutex.withLock {
        withContext(Dispatchers.IO) {
            val safe = safeId(id)
            ensureDirectories()
            val dir = File(pluginsDir, safe)
            dir.mkdirs()
            for ((relative, content) in files) {
                val target = safeChild(dir, relative)
                target.parentFile?.mkdirs()
                writeText(target, content)
            }
            dir
        }
    }

    suspend fun deletePluginFiles(id: String): File = mutex.withLock {
        withContext(Dispatchers.IO) {
            val dir = File(pluginsDir, safeId(id))
            val entry = resolvePluginEntry(dir)
            dir.deleteRecursively()
            entry
        }
    }

    /** Finds the JS/TS entry point inside a plugin directory. */
    fun resolvePluginEntry(dir: File): File {
        val candidates = listOf("index.js", "index.ts", "plugin.js", "plugin.ts", "dist/index.js", "src/index.ts", "src/index.js")
        for (name in candidates) {
            val file = File(dir, name)
            if (file.exists()) return file
        }
        return File(dir, "index.js")
    }

    fun parseFrontMatter(content: String): Map<String, String> {
        val lines = content.replace("\r\n", "\n").split("\n")
        if (lines.firstOrNull()?.trim() != "---") return emptyMap()
        val end = lines.drop(1).indexOfFirst { it.trim() == "---" }
        if (end < 0) return emptyMap()
        val map = LinkedHashMap<String, String>()
        for (line in lines.subList(1, end + 1)) {
            val idx = line.indexOf(':')
            if (idx <= 0) continue
            val key = line.substring(0, idx).trim()
            var value = line.substring(idx + 1).trim()
            if (value.length >= 2 && ((value.startsWith("\"") && value.endsWith("\"")) ||
                    (value.startsWith("'") && value.endsWith("'")))
            ) {
                value = value.substring(1, value.length - 1)
            }
            map[key] = value
        }
        return map
    }

    // -----------------------------------------------------------------------
    // Helpers
    // -----------------------------------------------------------------------

    private fun safeId(id: String): String {
        val trimmed = id.trim()
        require(trimmed.isNotEmpty() && trimmed.matches(Regex("[A-Za-z0-9._-]+"))) { "Invalid id: $id" }
        return trimmed
    }

    private fun safeChild(parent: File, relative: String): File {
        val cleaned = relative.replace('\\', '/').trimStart('/')
        require(cleaned.isNotEmpty() && !cleaned.split('/').contains("..")) { "Invalid file path: $relative" }
        return File(parent, cleaned)
    }

    private fun writeText(file: File, text: String) {
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeText(text, Charsets.UTF_8)
        if (!tmp.renameTo(file)) {
            file.writeText(text, Charsets.UTF_8)
            tmp.delete()
        }
    }

    companion object {
        const val BUILTIN_OPENCODE_ID = "builtin-opencode-free"
        const val DEFAULT_AGENTS_MD = "# VibeDroid global rules\n\nBe concise, verify changes and keep the project portable.\n"
    }
}
