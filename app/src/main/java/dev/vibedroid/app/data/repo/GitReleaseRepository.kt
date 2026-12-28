package dev.vibedroid.app.data.repo

import android.content.Context
import android.net.Uri
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.vibedroid.app.data.model.GitChange
import dev.vibedroid.app.data.model.GitCommit
import dev.vibedroid.app.data.model.GitProvider
import dev.vibedroid.app.data.model.GitStatus
import dev.vibedroid.app.data.model.ReleaseAttachment
import dev.vibedroid.app.data.model.ReleaseRequest
import dev.vibedroid.app.data.model.ReleaseResult
import dev.vibedroid.app.engine.BunEngineManager
import dev.vibedroid.app.engine.LinuxSandboxManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

data class CommandResult(val exitCode: Int, val output: String) {
    val ok: Boolean get() = exitCode == 0
}

/**
 * Git operations run inside the Alpine PRoot sandbox (git is installed there with
 * `apk add git`). GitHub/GitLab releases are created through their REST APIs using
 * the OAuth token stored by DeviceAuthManager.
 */
@Singleton
class GitReleaseRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val sandbox: LinuxSandboxManager,
    private val bun: BunEngineManager,
) {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val http = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .writeTimeout(120, TimeUnit.SECONDS)
        .callTimeout(0, TimeUnit.MILLISECONDS)
        .build()

    // -----------------------------------------------------------------------
    // Low-level sandbox execution
    // -----------------------------------------------------------------------

    private suspend fun runGit(
        cmd: String,
        hostWorkDir: String,
        token: String? = null,
        username: String = "x-access-token",
    ): CommandResult = withContext(Dispatchers.IO) {
        bun.prepareEnvironment()
        val env = LinkedHashMap<String, String>()
        if (!token.isNullOrBlank()) {
            env["GIT_ASKPASS"] = "/app-data/bin/git-askpass.sh"
            env["GIT_TERMINAL_PROMPT"] = "0"
            env["VIBE_GIT_USER"] = username
            env["VIBE_GIT_TOKEN"] = token
        }
        val prefix = if (env.isEmpty()) {
            ""
        } else {
            env.entries.joinToString(" ") { (key, value) -> "$key=${quote(value)}" } + " "
        }
        val full = prefix + cmd
        val workDir = sandbox.sandboxWorkDir(hostWorkDir)
        val process = sandbox.execInSandbox(full, workDir)
        val output = process.inputStream.bufferedReader().use { it.readText() }
        val exit = process.waitFor()
        CommandResult(exit, output)
    }

    private fun gitBase(): String = "git -c safe.directory=* -c core.quotepath=false"

    // -----------------------------------------------------------------------
    // Clone / status / commit / push
    // -----------------------------------------------------------------------

    fun normalizeCloneUrl(input: String, provider: GitProvider, gitlabBaseUrl: String): String {
        val trimmed = input.trim()
        if (trimmed.contains("://") || trimmed.startsWith("git@")) return trimmed
        val slug = trimmed.trim('/').removeSuffix(".git")
        val base = when (provider) {
            GitProvider.GITHUB -> "https://github.com"
            GitProvider.GITLAB -> gitlabBaseUrl.trim().trimEnd('/').ifBlank { "https://gitlab.com" }
        }
        return "$base/$slug.git"
    }

    suspend fun cloneRepository(
        url: String,
        targetHostDir: String,
        token: String?,
        username: String = "x-access-token",
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val target = File(targetHostDir)
            if (target.exists() && (target.list()?.isNotEmpty() == true)) {
                error("Target folder is not empty: ${target.name}")
            }
            target.parentFile?.mkdirs()
            val parent = target.parentFile ?: error("No parent directory")
            val targetName = target.name
            val sandboxParent = sandbox.sandboxWorkDir(parent.absolutePath)
            val work = "/bin/sh -c " + quote("cd ${quote(sandboxParent)} && ${gitBase()} clone ${quote(url)} ${quote(targetName)}")
            val result = runGit(work, "/root", token, username)
            if (!result.ok) error(result.output.trim().ifBlank { "git clone failed (${result.exitCode})" })
        }
    }

    suspend fun isGitRepo(hostWorkDir: String): Boolean {
        val result = runGit("git -c safe.directory=* rev-parse --is-inside-work-tree", hostWorkDir)
        return result.ok && result.output.trim().lines().lastOrNull()?.trim() == "true"
    }

    suspend fun status(hostWorkDir: String): Result<GitStatus> {
        val result = runGit("${gitBase()} status --porcelain=v1 --branch", hostWorkDir)
        if (!result.ok) return Result.failure(IllegalStateException(result.output.trim()))
        return Result.success(parseStatus(result.output))
    }

    fun parseStatus(output: String): GitStatus {
        var branch = ""
        var ahead = 0
        var behind = 0
        val changes = ArrayList<GitChange>()
        for (rawLine in output.replace("\r\n", "\n").split('\n')) {
            if (rawLine.isEmpty()) continue
            if (rawLine.startsWith("## ")) {
                var header = rawLine.removePrefix("## ").trim()
                if (header.startsWith("No commits yet on ")) {
                    header = header.removePrefix("No commits yet on ").trim()
                }
                // Extract "ahead N" / "behind N" first.
                val aheadMatch = Regex("ahead (\\d+)").find(header)
                val behindMatch = Regex("behind (\\d+)").find(header)
                ahead = aheadMatch?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0
                behind = behindMatch?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0
                header = header.substringBefore(" [").trim()
                branch = when {
                    header.startsWith("Initial commit on ") -> header.removePrefix("Initial commit on ")
                    header.contains("...") -> header.substringBefore("...")
                    header.startsWith("HEAD (no branch)") -> ""
                    else -> header
                }.trim()
                continue
            }
            if (rawLine.length >= 3) {
                val statusCode = rawLine.substring(0, 2).trim().ifEmpty { "?" }
                val path = rawLine.substring(3).trim()
                if (path.isNotEmpty()) changes.add(GitChange(statusCode, path))
            }
        }
        return GitStatus(branch = branch, ahead = ahead, behind = behind, changes = changes)
    }

    suspend fun recentCommits(hostWorkDir: String, limit: Int = 15): Result<List<GitCommit>> {
        val result = runGit(
            "${gitBase()} log -n $limit --pretty=format:%h%x1f%an%x1f%aI%x1f%s",
            hostWorkDir,
        )
        if (!result.ok) return Result.success(emptyList())
        val commits = result.output.replace("\r\n", "\n").split('\n').mapNotNull { line ->
            val parts = line.split('\u001f')
            if (parts.size < 4) null
            else GitCommit(hash = parts[0].trim(), author = parts[1].trim(), date = parts[2].trim(), subject = parts[3].trim())
        }
        return Result.success(commits)
    }

    suspend fun commitAll(hostWorkDir: String, message: String): Result<Unit> {
        if (message.isBlank()) return Result.failure(IllegalArgumentException("Commit message is empty"))
        val cmd = "${gitBase()} add -A && ${gitBase()} commit -m ${quote(message)}"
        val result = runGit(cmd, hostWorkDir)
        return if (result.ok) Result.success(Unit)
        else Result.failure(IllegalStateException(result.output.trim().ifBlank { "git commit failed" }))
    }

    suspend fun push(
        hostWorkDir: String,
        token: String?,
        username: String = "x-access-token",
    ): Result<Unit> {
        val result = runGit("${gitBase()} push -u origin HEAD", hostWorkDir, token, username)
        return if (result.ok) Result.success(Unit)
        else Result.failure(IllegalStateException(result.output.trim().ifBlank { "git push failed" }))
    }

    suspend fun remoteUrl(hostWorkDir: String): String? {
        val result = runGit("${gitBase()} remote get-url origin", hostWorkDir)
        if (!result.ok) return null
        return result.output.trim().lines().lastOrNull()?.trim()?.takeIf { it.isNotEmpty() }
    }

    suspend fun initRepository(hostWorkDir: String): Result<Unit> {
        val result = runGit("${gitBase()} init", hostWorkDir)
        return if (result.ok) Result.success(Unit)
        else Result.failure(IllegalStateException(result.output.trim().ifBlank { "git init failed" }))
    }

    // -----------------------------------------------------------------------
    // Releases
    // -----------------------------------------------------------------------

    suspend fun publishRelease(
        request: ReleaseRequest,
        token: String,
        gitlabBaseUrl: String,
        onUploading: (String) -> Unit = {},
        onUploaded: (String) -> Unit = {},
    ): Result<ReleaseResult> = withContext(Dispatchers.IO) {
        runCatching {
            when (request.provider) {
                GitProvider.GITHUB -> publishGitHubRelease(request, token, onUploading, onUploaded)
                GitProvider.GITLAB -> publishGitLabRelease(
                    request,
                    token,
                    gitlabBaseUrl.trim().trimEnd('/').ifBlank { "https://gitlab.com" },
                    onUploading,
                    onUploaded,
                )
            }
        }
    }

    private fun publishGitHubRelease(
        request: ReleaseRequest,
        token: String,
        onUploading: (String) -> Unit,
        onUploaded: (String) -> Unit,
    ): ReleaseResult {
        val slug = request.repoSlug.trim().trim('/').removeSuffix(".git")
        require(slug.isNotBlank()) { "Repository slug is required" }
        val body = buildJsonObject {
            put("tag_name", request.tag.trim())
            put("name", request.title.trim())
            put("body", request.notes)
            put("draft", request.draft)
            put("prerelease", request.prerelease)
            if (request.ref.isNotBlank()) put("target_commitish", request.ref.trim())
        }
        val createRequest = Request.Builder()
            .url("https://api.github.com/repos/$slug/releases")
            .header("Authorization", "Bearer $token")
            .header("Accept", "application/vnd.github+json")
            .header("X-GitHub-Api-Version", "2022-11-28")
            .post(body.toString().toRequestBody(JSON_MEDIA))
            .build()
        var releaseUrl = ""
        var uploadUrl = ""
        http.newCall(createRequest).execute().use { response ->
            val text = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw IllegalStateException("GitHub release failed: HTTP ${response.code} ${extractApiError(text)}")
            }
            val obj = parseObject(text)
            releaseUrl = obj.str("html_url") ?: ""
            uploadUrl = obj.str("upload_url") ?: ""
        }
        val uploaded = ArrayList<String>()
        val baseUpload = uploadUrl.substringBefore("{")
        for (attachment in request.attachments) {
            val bytes = readAttachmentBytes(attachment)
            onUploading(attachment.name)
            val url = "$baseUpload?name=" + URLEncoder.encode(attachment.name, "UTF-8")
            val uploadRequest = Request.Builder()
                .url(url)
                .header("Authorization", "Bearer $token")
                .header("Accept", "application/vnd.github+json")
                .header("X-GitHub-Api-Version", "2022-11-28")
                .post(bytes.toRequestBody(OCTET_MEDIA))
                .build()
            http.newCall(uploadRequest).execute().use { response ->
                val text = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    throw IllegalStateException("Upload ${attachment.name} failed: HTTP ${response.code} ${extractApiError(text)}")
                }
            }
            uploaded.add(attachment.name)
            onUploaded(attachment.name)
        }
        return ReleaseResult(url = releaseUrl, uploaded = uploaded)
    }

    private fun publishGitLabRelease(
        request: ReleaseRequest,
        token: String,
        baseUrl: String,
        onUploading: (String) -> Unit,
        onUploaded: (String) -> Unit,
    ): ReleaseResult {
        val slug = request.repoSlug.trim().trim('/').removeSuffix(".git")
        require(slug.isNotBlank()) { "Project path is required" }
        val encoded = URLEncoder.encode(slug, "UTF-8")
        val uploaded = ArrayList<String>()
        val attachmentLinks = ArrayList<String>()
        for (attachment in request.attachments) {
            val bytes = readAttachmentBytes(attachment)
            onUploading(attachment.name)
            val multipart = MultipartBody.Builder()
                .setType(MultipartBody.FORM)
                .addFormDataPart(
                    "file",
                    attachment.name,
                    bytes.toRequestBody(OCTET_MEDIA),
                )
                .build()
            val uploadRequest = Request.Builder()
                .url("$baseUrl/api/v4/projects/$encoded/uploads")
                .header("Authorization", "Bearer $token")
                .post(multipart)
                .build()
            http.newCall(uploadRequest).execute().use { response ->
                val text = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    throw IllegalStateException("GitLab upload ${attachment.name} failed: HTTP ${response.code} ${extractApiError(text)}")
                }
                val obj = parseObject(text)
                val markdown = obj.str("markdown") ?: obj.str("url")?.let { "[${attachment.name}]($it)" } ?: ""
                if (markdown.isNotBlank()) attachmentLinks.add(markdown)
            }
            uploaded.add(attachment.name)
            onUploaded(attachment.name)
        }
        val notes = if (attachmentLinks.isEmpty()) {
            request.notes
        } else {
            val suffix = "\n\n" + attachmentLinks.joinToString("\n")
            request.notes + suffix
        }
        val body = buildJsonObject {
            put("tag_name", request.tag.trim())
            put("name", request.title.trim())
            put("description", notes)
            put("ref", request.ref.trim().ifBlank { request.tag.trim() })
        }
        val createRequest = Request.Builder()
            .url("$baseUrl/api/v4/projects/$encoded/releases")
            .header("Authorization", "Bearer $token")
            .header("Content-Type", "application/json")
            .post(body.toString().toRequestBody(JSON_MEDIA))
            .build()
        http.newCall(createRequest).execute().use { response ->
            val text = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw IllegalStateException("GitLab release failed: HTTP ${response.code} ${extractApiError(text)}")
            }
            val obj = parseObject(text)
            val links = obj["_links"] as? JsonObject
            val url = links?.str("self") ?: obj.str("web_url") ?: obj.str("url") ?: ""
            return ReleaseResult(url = url, uploaded = uploaded)
        }
    }

    private fun readAttachmentBytes(attachment: ReleaseAttachment): ByteArray {
        val uri = Uri.parse(attachment.uri)
        val input = context.contentResolver.openInputStream(uri)
            ?: throw IllegalStateException("Cannot open attachment ${attachment.name}")
        return input.use { it.readBytes() }
    }

    private fun extractApiError(text: String): String {
        val obj = runCatching { parseObject(text) }.getOrNull() ?: return text.take(200)
        val message = obj.str("message") ?: ""
        val errors = obj["errors"]
        return (message + " " + (errors?.toString() ?: "")).trim().take(300)
    }

    private fun parseObject(text: String): JsonObject {
        return json.parseToJsonElement(text) as? JsonObject ?: throw IllegalStateException("Invalid JSON response")
    }

    private fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull

    private fun quote(value: String): String = "'" + value.replace("'", "'\"'\"'") + "'"

    companion object {
        private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
        private val OCTET_MEDIA = "application/octet-stream".toMediaType()
    }
}
