package dev.vibedroid.app.data.repo

import android.content.Context
import android.content.res.AssetManager
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.vibedroid.app.config.OpenCodeConfigManager
import dev.vibedroid.app.data.model.ExtensionType
import dev.vibedroid.app.data.model.InstalledExtension
import dev.vibedroid.app.data.model.StoreIndex
import dev.vibedroid.app.data.model.StoreItem
import dev.vibedroid.app.data.model.StoreLocalization
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

data class InstalledState(
    val skills: Set<String> = emptySet(),
    val plugins: Set<String> = emptySet(),
    val mcp: Set<String> = emptySet(),
) {
    fun contains(item: StoreItem): Boolean = when (ExtensionType.fromWire(item.type)) {
        ExtensionType.SKILL -> item.id in skills
        ExtensionType.PLUGIN -> item.id in plugins
        ExtensionType.MCP -> item.id in mcp
    }
}

/**
 * Loads the extension catalog (built-in assets/store/index.json or a custom remote
 * index.json), localizes names/descriptions through the `i18n` map with English
 * fallback, and installs plugins, skills and MCP servers into OpenCode's config.
 */
@Singleton
class VibeStoreRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val config: OpenCodeConfigManager,
) {
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        prettyPrint = true
    }
    private val parseJson = Json { ignoreUnknownKeys = true; isLenient = true }
    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .callTimeout(45, TimeUnit.SECONDS)
        .build()

    private val cacheFile: File get() = File(context.filesDir, "store-cache.json")

    // -----------------------------------------------------------------------
    // Catalog
    // -----------------------------------------------------------------------

    suspend fun loadCatalog(customUrl: String, forceRemote: Boolean = false): Result<Pair<StoreIndex, String>> =
        withContext(Dispatchers.IO) {
            val url = customUrl.trim()
            if (url.isEmpty()) {
                return@withContext runCatching {
                    val text = context.assets.open("store/index.json").bufferedReader(Charsets.UTF_8).use { it.readText() }
                    val index = parseJson.decodeFromString(StoreIndex.serializer(), text)
                    index to "assets/store/index.json"
                }
            }
            val remote = runCatching {
                val request = Request.Builder().url(url).get().build()
                http.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) error("HTTP ${response.code}")
                    response.body?.string() ?: error("Empty response")
                }
            }
            if (remote.isSuccess) {
                val text = remote.getOrThrow()
                val index = parseJson.decodeFromString(StoreIndex.serializer(), text)
                runCatching { cacheFile.writeText(text, Charsets.UTF_8) }
                return@withContext Result.success(index to url)
            }
            if (!forceRemote && cacheFile.exists()) {
                val cached = runCatching {
                    parseJson.decodeFromString(StoreIndex.serializer(), cacheFile.readText(Charsets.UTF_8))
                }.getOrNull()
                if (cached != null) return@withContext Result.success(cached to url)
            }
            Result.failure(remote.exceptionOrNull() ?: IllegalStateException("Catalog load failed"))
        }

    /** Applies the i18n map for [languageCode] with a fallback to the default (English) fields. */
    fun localize(item: StoreItem, languageCode: String): StoreItem {
        if (item.i18n.isEmpty()) return item
        val code = languageCode.substringBefore('-').lowercase()
        val loc = item.i18n[code]
            ?: item.i18n[languageCode]
            ?: item.i18n["en"]
            ?: return item
        return item.copy(
            name = loc.name.ifBlank { item.name },
            description = loc.description.ifBlank { item.description },
        )
    }

    fun hasLocalization(item: StoreItem, languageCode: String): Boolean {
        if (item.i18n.isEmpty()) return true
        val code = languageCode.substringBefore('-').lowercase()
        return code == "en" || item.i18n.containsKey(code) || item.i18n.containsKey(languageCode)
    }

    // -----------------------------------------------------------------------
    // Install / uninstall
    // -----------------------------------------------------------------------

    suspend fun install(item: StoreItem, languageCode: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val localized = localize(item, languageCode)
            config.ensureDirectories()
            when (ExtensionType.fromWire(item.type)) {
                ExtensionType.SKILL -> installSkill(item, localized)
                ExtensionType.PLUGIN -> installPlugin(item, localized)
                ExtensionType.MCP -> installMcp(item)
            }
        }
    }

    private suspend fun installSkill(item: StoreItem, localized: StoreItem) {
        var content = item.content
        if (content.isBlank() && item.downloadUrl.isNotBlank()) content = fetchText(item.downloadUrl)
        if (content.isBlank()) {
            content = buildString {
                append("---\n")
                append("name: ").append(yamlSafe(localized.name.ifBlank { item.id })).append('\n')
                append("description: ").append(yamlSafe(localized.description)).append('\n')
                append("---\n\n")
                append("# ").append(localized.name.ifBlank { item.id }).append("\n\n")
                append(localized.description).append("\n")
            }
        }
        if (!content.trimStart().startsWith("---")) {
            val front = "---\nname: ${yamlSafe(localized.name.ifBlank { item.id })}\n" +
                "description: ${yamlSafe(localized.description)}\n---\n\n"
            content = front + content
        }
        config.saveSkillContent(item.id, content)
    }

    private suspend fun installPlugin(item: StoreItem, localized: StoreItem) {
        var source = item.content
        if (source.isBlank() && item.downloadUrl.isNotBlank()) source = fetchText(item.downloadUrl)
        if (source.isBlank()) source = defaultPluginSource(localized.name.ifBlank { item.id })
        val manifest: String = when (val template = item.configTemplate) {
            is JsonElement -> json.encodeToString(JsonElement.serializer(), template)
            else -> json.encodeToString(
                JsonElement.serializer(),
                buildJsonObject {
                    put("name", item.id)
                    put("version", item.version.ifBlank { "1.0.0" })
                    put("description", localized.description)
                    put("entry", item.entry.ifBlank { "index.js" })
                },
            )
        }
        val entryName = item.entry.ifBlank { "index.js" }
        val files = linkedMapOf(
            "plugin.json" to manifest,
            entryName to source,
        )
        if (entryName != "index.js") files["index.js"] = source
        val dir = config.savePluginFiles(item.id, files)
        val entry = config.resolvePluginEntry(dir)
        config.registerPlugin(entry.absolutePath)
    }

    private suspend fun installMcp(item: StoreItem) {
        val template = item.configTemplate as? JsonObject
        val configObject = template ?: buildJsonObject {
            put("type", "local")
            put("command", kotlinx.serialization.json.JsonArray(emptyList()))
        }
        config.upsertMcp(item.id, configObject, enabled = true)
    }

    suspend fun uninstall(item: StoreItem): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            when (ExtensionType.fromWire(item.type)) {
                ExtensionType.SKILL -> config.deleteSkill(item.id)
                ExtensionType.PLUGIN -> {
                    val dir = config.pluginDir(item.id)
                    val entry = config.resolvePluginEntry(dir).absolutePath
                    config.unregisterPlugin(entry)
                    config.deletePluginFiles(item.id)
                }
                ExtensionType.MCP -> config.removeMcp(item.id)
            }
            Unit
        }
    }

    suspend fun setEnabled(item: StoreItem, enabled: Boolean): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            when (ExtensionType.fromWire(item.type)) {
                ExtensionType.SKILL -> config.setSkillEnabled(item.id, enabled)
                ExtensionType.PLUGIN -> {
                    val entry = config.resolvePluginEntry(config.pluginDir(item.id)).absolutePath
                    if (enabled) config.registerPlugin(entry) else config.unregisterPlugin(entry)
                }
                ExtensionType.MCP -> config.setMcpEnabled(item.id, enabled)
            }
            Unit
        }
    }

    suspend fun installedState(): InstalledState = withContext(Dispatchers.IO) {
        config.ensureDirectories()
        val skills = config.listSkills().map { it.id }.toSet()
        val plugins = config.registeredPlugins().map { path -> pluginIdFromPath(path) }.toSet()
        val mcp = config.listMcp().keys
        InstalledState(skills = skills, plugins = plugins, mcp = mcp)
    }

    suspend fun listInstalled(): List<InstalledExtension> = withContext(Dispatchers.IO) {
        config.ensureDirectories()
        val result = ArrayList<InstalledExtension>()
        config.listSkills().forEach { skill ->
            result.add(
                InstalledExtension(
                    id = skill.id,
                    title = skill.name,
                    type = ExtensionType.SKILL,
                    enabled = skill.enabled,
                    entryPath = File(File(config.skillsDir, skill.id), "SKILL.md").absolutePath,
                )
            )
        }
        config.registeredPlugins().forEach { path ->
            val id = pluginIdFromPath(path)
            val enabled = !path.contains("/plugins/") || File(path).exists()
            result.add(
                InstalledExtension(
                    id = id,
                    title = id,
                    type = ExtensionType.PLUGIN,
                    enabled = enabled,
                    entryPath = path,
                )
            )
        }
        config.listMcp().forEach { (id, obj) ->
            val enabled = (obj["enabled"] as? JsonPrimitive)?.content?.toBooleanStrictOrNull() ?: true
            result.add(
                InstalledExtension(
                    id = id,
                    title = id,
                    type = ExtensionType.MCP,
                    enabled = enabled,
                )
            )
        }
        result
    }

    private fun pluginIdFromPath(path: String): String {
        val normalized = path.replace('\\', '/')
        val marker = "/plugins/"
        val index = normalized.lastIndexOf(marker)
        if (index >= 0) {
            val rest = normalized.substring(index + marker.length)
            return rest.substringBefore('/')
        }
        val file = File(path)
        return if (file.parentFile?.name == "plugins") file.nameWithoutExtension else (file.parentFile?.name ?: file.name)
    }

    fun readSkill(id: String): String? {
        val file = File(File(config.skillsDir, id), "SKILL.md")
        val disabled = File(File(config.skillsDisabledDir, id), "SKILL.md")
        val target = if (file.exists()) file else if (disabled.exists()) disabled else return null
        return runCatching { target.readText(Charsets.UTF_8) }.getOrNull()
    }

    private fun fetchText(url: String): String {
        val request = Request.Builder().url(url).get().build()
        http.newCall(request).execute().use { response ->
            if (!response.isSuccessful) error("HTTP ${response.code} while downloading $url")
            return response.body?.string() ?: error("Empty response from $url")
        }
    }

    private fun yamlSafe(value: String): String {
        val clean = value.replace("\n", " ").replace("\r", " ").trim()
        return if (clean.contains(':') || clean.startsWith("-") || clean.startsWith("\"") || clean.contains('#')) {
            "\"" + clean.replace("\"", "\\\"") + "\""
        } else clean
    }

    private fun defaultPluginSource(name: String): String = """
        |// VibeDroid plugin: $name
        |// OpenCode calls the exported hooks for session and tool events.
        |export default async function plugin(ctx) {
        |  return {
        |    "session.created": async ({ session }) => {
        |      ctx?.log?.info?.("VibeDroid plugin active for session " + (session?.id ?? ""));
        |    },
        |  };
        |}
        |""".trimMargin()

    @Suppress("unused")
    private fun assets(): AssetManager = context.assets

    @Suppress("unused")
    private fun localization(name: String, description: String) = StoreLocalization(name, description)
}
