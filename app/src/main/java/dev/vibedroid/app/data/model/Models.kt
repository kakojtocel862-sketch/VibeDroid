package dev.vibedroid.app.data.model

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement

// ---------------------------------------------------------------------------
// Provider pool
// ---------------------------------------------------------------------------

@Serializable
data class ProviderKey(
    val id: String = "",
    val providerId: String = "openrouter",
    val label: String = "",
    val apiKey: String = "",
    val priority: Int = 10,
    val enabled: Boolean = true,
    val baseUrlOverride: String = "",
    val models: List<String> = emptyList(),
    val lastStatus: String = STATUS_UNKNOWN,
    val lastCheckedAt: Long = 0L,
    val latencyMs: Long = 0L,
    val lastError: String = "",
) {
    companion object {
        const val STATUS_UNKNOWN = "unknown"
        const val STATUS_OK = "ok"
        const val STATUS_FAIL = "fail"
    }
}

data class ProviderDef(
    val id: String,
    val displayName: String,
    val descriptionRes: Int,
    val baseUrl: String,
    val docsUrl: String,
    val requiresKey: Boolean,
    val defaultModels: List<String>,
    val defaultModelNames: Map<String, String> = emptyMap(),
    val local: Boolean = false,
)

// ---------------------------------------------------------------------------
// Store
// ---------------------------------------------------------------------------

@Serializable
data class StoreLocalization(
    val name: String = "",
    val description: String = "",
)

@Serializable
data class StoreItem(
    val id: String = "",
    val name: String = "",
    val description: String = "",
    val author: String = "",
    val type: String = TYPE_SKILL,
    val version: String = "1.0.0",
    val repoUrl: String = "",
    val downloadUrl: String = "",
    val configTemplate: JsonElement? = null,
    val i18n: Map<String, StoreLocalization> = emptyMap(),
    val entry: String = "",
    val content: String = "",
) {
    companion object {
        const val TYPE_PLUGIN = "plugin"
        const val TYPE_SKILL = "skill"
        const val TYPE_MCP = "mcp"
    }
}

@Serializable
data class StoreIndex(
    val version: Int = 1,
    val name: String = "VibeDroid Store",
    val items: List<StoreItem> = emptyList(),
)

enum class ExtensionType(val wire: String) {
    PLUGIN("plugin"),
    SKILL("skill"),
    MCP("mcp");

    companion object {
        fun fromWire(value: String): ExtensionType = when (value.lowercase()) {
            "plugin" -> PLUGIN
            "mcp" -> MCP
            else -> SKILL
        }
    }
}

data class InstalledExtension(
    val id: String,
    val title: String,
    val type: ExtensionType,
    val enabled: Boolean,
    val entryPath: String = "",
)

data class SkillSummary(
    val id: String,
    val name: String,
    val description: String,
    val enabled: Boolean,
)

// ---------------------------------------------------------------------------
// Git and releases
// ---------------------------------------------------------------------------

enum class GitProvider(val id: String) {
    GITHUB("github"),
    GITLAB("gitlab");

    companion object {
        fun fromId(id: String): GitProvider = if (id == GITLAB.id) GITLAB else GITHUB
    }
}

data class GitChange(
    val status: String,
    val path: String,
)

data class GitStatus(
    val branch: String = "",
    val ahead: Int = 0,
    val behind: Int = 0,
    val changes: List<GitChange> = emptyList(),
)

data class GitCommit(
    val hash: String,
    val author: String,
    val date: String,
    val subject: String,
)

data class ReleaseAttachment(
    val uri: String,
    val name: String,
    val size: Long = 0L,
)

data class ReleaseRequest(
    val provider: GitProvider,
    val repoSlug: String,
    val tag: String,
    val title: String,
    val notes: String,
    val draft: Boolean = false,
    val prerelease: Boolean = false,
    val attachments: List<ReleaseAttachment> = emptyList(),
    val ref: String = "",
)

data class ReleaseResult(
    val url: String,
    val uploaded: List<String> = emptyList(),
)

sealed interface PollResult {
    data class Authorized(val token: String) : PollResult
    data object Pending : PollResult
    data object SlowDown : PollResult
    data class Denied(val reason: String) : PollResult
    data object Expired : PollResult
    data class Failed(val reason: String) : PollResult
}

// ---------------------------------------------------------------------------
// Engine
// ---------------------------------------------------------------------------

enum class EnginePhase {
    STOPPED,
    PREPARING,
    STARTING_ROUTER,
    STARTING_OPENCODE,
    RUNNING,
    ERROR,
    STOPPING,
}

enum class EngineError {
    ROOTFS_MISSING,
    NATIVE_LIBS_MISSING,
    OPENCODE_ENTRY_MISSING,
    ROUTER_FAILED,
    OPENCODE_FAILED,
    START_TIMEOUT,
    UNKNOWN,
}

data class EngineStatus(
    val phase: EnginePhase = EnginePhase.STOPPED,
    val routerRunning: Boolean = false,
    val opencodeRunning: Boolean = false,
    val error: EngineError? = null,
    val errorDetail: String = "",
    val routerPid: Long = 0L,
    val opencodePid: Long = 0L,
    val rootfsInstalled: Boolean = false,
    val basePackagesInstalled: Boolean = false,
    val nativeReady: Boolean = false,
)

enum class InstallStep {
    IDLE,
    DOWNLOADING,
    VERIFYING,
    EXTRACTING,
    PACKAGES,
    DONE,
}

data class InstallState(
    val running: Boolean = false,
    val step: InstallStep = InstallStep.IDLE,
    val progress: Int? = null,
    val detail: String = "",
    val logs: List<String> = emptyList(),
    val error: String? = null,
    val rootfsReady: Boolean = false,
    val packagesReady: Boolean = false,
)

// ---------------------------------------------------------------------------
// Chat / OpenCode UI model
// ---------------------------------------------------------------------------

enum class PartKind {
    TEXT,
    REASONING,
    TOOL,
    PATCH,
    ERROR,
}

data class UiPart(
    val id: String,
    val kind: PartKind,
    val text: String = "",
    val tool: String = "",
    val title: String = "",
    val status: String = "",
    val input: String = "",
    val output: String = "",
    val error: String = "",
    val diff: List<DiffLine> = emptyList(),
    val permissionId: String? = null,
)

data class ChatMessage(
    val id: String,
    val role: String,
    val parts: List<UiPart> = emptyList(),
)

data class PendingPermission(
    val id: String,
    val sessionId: String,
    val title: String,
    val type: String = "",
    val metadata: String = "",
)

enum class DiffLineType {
    CONTEXT,
    ADDED,
    REMOVED,
    HEADER,
}

data class DiffLine(
    val type: DiffLineType,
    val text: String,
    val oldLine: Int? = null,
    val newLine: Int? = null,
)

data class OpenSession(
    val id: String,
    val title: String = "",
)
