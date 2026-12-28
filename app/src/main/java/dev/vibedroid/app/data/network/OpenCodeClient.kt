package dev.vibedroid.app.data.network

import dev.vibedroid.app.data.model.DiffLine
import dev.vibedroid.app.data.model.OpenSession
import dev.vibedroid.app.data.model.PartKind
import dev.vibedroid.app.data.model.PendingPermission
import dev.vibedroid.app.data.model.UiPart
import dev.vibedroid.app.data.prefs.AppPreferences
import dev.vibedroid.app.util.DiffUtil
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.HttpTimeoutConfig
import io.ktor.client.plugins.timeout
import io.ktor.client.request.get
import io.ktor.client.request.parameter
import io.ktor.client.request.prepareGet
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.request.url
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsChannel
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import io.ktor.utils.io.readUTF8Line
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/** Events emitted by the OpenCode server SSE stream (/event), normalized for the UI. */
sealed interface OpenCodeEvent {
    data class MessageUpserted(val id: String, val sessionId: String, val role: String) : OpenCodeEvent
    data class PartUpserted(val messageId: String, val sessionId: String, val part: UiPart) : OpenCodeEvent
    data class MessageRemoved(val messageId: String) : OpenCodeEvent
    data class SessionIdle(val sessionId: String) : OpenCodeEvent
    data class SessionError(val sessionId: String, val message: String) : OpenCodeEvent
    data class PermissionAsked(val permission: PendingPermission) : OpenCodeEvent
    data class PermissionReplied(val requestId: String) : OpenCodeEvent
    data class SessionUpdated(val sessionId: String, val title: String) : OpenCodeEvent
}

@Singleton
class OpenCodeClient @Inject constructor() {

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }
    private val prettyJson = Json {
        ignoreUnknownKeys = true
        isLenient = true
        prettyPrint = true
    }

    private val client = HttpClient(OkHttp) {
        engine {
            config {
                connectTimeout(10, TimeUnit.SECONDS)
                writeTimeout(30, TimeUnit.SECONDS)
                retryOnConnectionFailure(true)
            }
        }
        install(HttpTimeout) {
            requestTimeoutMillis = 60_000
            connectTimeoutMillis = 10_000
            socketTimeoutMillis = 60_000
        }
    }

    private val baseUrl: String get() = "http://127.0.0.1:${AppPreferences.OPENCODE_PORT}"
    private val routerBaseUrl: String get() = "http://127.0.0.1:${AppPreferences.ROUTER_PORT}"

    // -----------------------------------------------------------------------
    // Health and sessions
    // -----------------------------------------------------------------------

    fun isReachable(port: Int = AppPreferences.OPENCODE_PORT): Boolean {
        return runCatching {
            val request = okhttp3.Request.Builder().url("http://127.0.0.1:$port/").get().build()
            quickClient.newCall(request).execute().use { true }
        }.getOrDefault(false)
    }

    private val quickClient = okhttp3.OkHttpClient.Builder()
        .connectTimeout(1, TimeUnit.SECONDS)
        .readTimeout(1, TimeUnit.SECONDS)
        .callTimeout(2, TimeUnit.SECONDS)
        .build()

    suspend fun listSessions(directory: String): Result<List<OpenSession>> = runCatching {
        val response = client.get("$baseUrl/session") { parameter("directory", directory) }
        if (!response.status.isSuccess()) error("HTTP ${response.status.value}")
        val array = json.parseToJsonElement(response.bodyAsText()) as? JsonArray ?: JsonArray(emptyList())
        array.mapNotNull { element ->
            val obj = element as? JsonObject ?: return@mapNotNull null
            val id = obj.str("id") ?: return@mapNotNull null
            val title = obj.str("title") ?: obj.str("slug") ?: ""
            OpenSession(id = id, title = title)
        }
    }

    suspend fun createSession(directory: String, title: String? = null): Result<String> = runCatching {
        val body = buildJsonObject {
            if (!title.isNullOrBlank()) put("title", title)
        }
        val response = client.post("$baseUrl/session") {
            parameter("directory", directory)
            contentType(ContentType.Application.Json)
            setBody(body.toString())
        }
        if (!response.status.isSuccess()) error("HTTP ${response.status.value}")
        val obj = json.parseToJsonElement(response.bodyAsText()).jsonObject
        obj.str("id") ?: error("No session id in response")
    }

    suspend fun abortSession(sessionId: String, directory: String): Result<Unit> = runCatching {
        val response = client.post("$baseUrl/session/$sessionId/abort") {
            parameter("directory", directory)
        }
        if (!response.status.isSuccess() && response.status != HttpStatusCode.NotFound) {
            error("HTTP ${response.status.value}")
        }
    }

    /**
     * Sends a prompt. [model] is the UI model id ("vibedroid/auto" or
     * "vibedroid/<provider>/<model>"); it is split into providerID/modelID here.
     */
    suspend fun sendPrompt(
        sessionId: String,
        directory: String,
        model: String,
        text: String,
    ): Result<Unit> = runCatching {
        val modelId = model.removePrefix("vibedroid/").ifBlank { "auto" }
        val body = buildJsonObject {
            putJsonObject("model") {
                put("providerID", "vibedroid")
                put("modelID", modelId)
            }
            putJsonArray("parts") {
                add(
                    buildJsonObject {
                        put("type", "text")
                        put("text", text)
                    }
                )
            }
        }
        val async = client.post("$baseUrl/session/$sessionId/prompt_async") {
            parameter("directory", directory)
            contentType(ContentType.Application.Json)
            setBody(body.toString())
        }
        if (async.status.isSuccess()) return@runCatching
        if (async.status != HttpStatusCode.NotFound && async.status != HttpStatusCode.MethodNotAllowed) {
            error("HTTP ${async.status.value}")
        }
        // Older server versions expose only the blocking message endpoint.
        val fallback = client.post("$baseUrl/session/$sessionId/message") {
            parameter("directory", directory)
            contentType(ContentType.Application.Json)
            setBody(body.toString())
            timeout {
                requestTimeoutMillis = 300_000
                socketTimeoutMillis = 300_000
            }
        }
        if (!fallback.status.isSuccess()) error("HTTP ${fallback.status.value}")
    }

    /**
     * Replies to a tool permission request. OpenCode changed the endpoint between
     * releases, so both the global /permission/{id}/reply and the session-scoped
     * legacy route are attempted.
     */
    suspend fun replyPermission(
        sessionId: String,
        permissionId: String,
        reply: String,
        directory: String,
    ): Result<Unit> = runCatching {
        val modern = client.post("$baseUrl/permission/$permissionId/reply") {
            parameter("directory", directory)
            contentType(ContentType.Application.Json)
            setBody(buildJsonObject { put("reply", reply) }.toString())
        }
        if (modern.status.isSuccess()) return@runCatching
        if (modern.status != HttpStatusCode.NotFound) error("HTTP ${modern.status.value}")
        val legacy = client.post("$baseUrl/session/$sessionId/permissions/$permissionId") {
            parameter("directory", directory)
            contentType(ContentType.Application.Json)
            setBody(buildJsonObject { put("response", reply) }.toString())
        }
        if (!legacy.status.isSuccess()) error("HTTP ${legacy.status.value}")
    }

    // -----------------------------------------------------------------------
    // SSE stream
    // -----------------------------------------------------------------------

    /**
     * Connects to /event and emits parsed events. The flow reconnects with backoff
     * when the server closes the stream (or restarts). Cancelling the collector closes
     * the HTTP call.
     */
    fun events(directory: String): Flow<OpenCodeEvent> = flow {
        var backoffMs = 1_000L
        while (true) {
            try {
                client.prepareGet("$baseUrl/event") {
                    parameter("directory", directory)
                    timeout {
                        requestTimeoutMillis = HttpTimeoutConfig.INFINITE_TIMEOUT_MS
                        socketTimeoutMillis = HttpTimeoutConfig.INFINITE_TIMEOUT_MS
                    }
                }.execute { response: HttpResponse ->
                    if (!response.status.isSuccess()) error("SSE HTTP ${response.status.value}")
                    backoffMs = 1_000L
                    val channel = response.bodyAsChannel()
                    val dataBuffer = StringBuilder()
                    while (!channel.isClosedForRead) {
                        val line = channel.readUTF8Line() ?: break
                        when {
                            line.isEmpty() -> {
                                if (dataBuffer.isNotEmpty()) {
                                    parseSseData(dataBuffer.toString())?.let { emit(it) }
                                    dataBuffer.clear()
                                }
                            }
                            line.startsWith("data:") -> {
                                val chunk = line.removePrefix("data:").removePrefix(" ")
                                if (dataBuffer.isNotEmpty()) dataBuffer.append('\n')
                                dataBuffer.append(chunk)
                            }
                            line.startsWith(":") || line.startsWith("event:") || line.startsWith("id:") ||
                                line.startsWith("retry:") -> Unit
                            else -> Unit
                        }
                    }
                }
            } catch (cancel: kotlinx.coroutines.CancellationException) {
                throw cancel
            } catch (_: Throwable) {
                // Server offline or restarting: wait and retry.
            }
            kotlinx.coroutines.delay(backoffMs)
            backoffMs = (backoffMs * 2).coerceAtMost(5_000L)
        }
    }

    /** Parses one SSE data payload. Public for unit testing the event mapping. */
    fun parseSseData(data: String): OpenCodeEvent? {
        val root = runCatching { json.parseToJsonElement(data) as? JsonObject }.getOrNull() ?: return null
        val type = root.str("type") ?: return null
        val props = root["properties"] as? JsonObject ?: JsonObject(emptyMap())
        return when (type) {
            "message.updated" -> {
                val info = props["info"] as? JsonObject ?: props
                val id = info.str("id") ?: return null
                val sessionId = info.str("sessionID") ?: props.str("sessionID") ?: ""
                val role = info.str("role") ?: "assistant"
                OpenCodeEvent.MessageUpserted(id, sessionId, role)
            }
            "message.part.updated" -> {
                val part = props["part"] as? JsonObject ?: return null
                val parsed = parsePart(part) ?: return null
                val messageId = part.str("messageID") ?: return null
                val sessionId = part.str("sessionID") ?: ""
                OpenCodeEvent.PartUpserted(messageId, sessionId, parsed)
            }
            "message.removed" -> {
                val id = props.str("messageID") ?: return null
                OpenCodeEvent.MessageRemoved(id)
            }
            "session.idle" -> {
                val sessionId = props.str("sessionID") ?: return null
                OpenCodeEvent.SessionIdle(sessionId)
            }
            "session.error" -> {
                val sessionId = props.str("sessionID") ?: ""
                val err = props["error"]
                val message = when (err) {
                    is JsonObject -> err.str("message") ?: err.str("name") ?: err.toString()
                    is JsonPrimitive -> err.contentOrNull ?: err.toString()
                    else -> err?.toString() ?: ""
                }
                OpenCodeEvent.SessionError(sessionId, message)
            }
            "permission.updated", "permission.asked" -> {
                val perm = (props["permission"] as? JsonObject) ?: props
                val id = perm.str("id") ?: return null
                val sessionId = perm.str("sessionID") ?: props.str("sessionID") ?: ""
                val title = perm.str("title") ?: perm.str("type") ?: ""
                val permType = perm.str("type") ?: ""
                val metadata = perm["metadata"]?.let { el ->
                    if (el is JsonObject) el.toString() else el.toString()
                } ?: ""
                OpenCodeEvent.PermissionAsked(
                    PendingPermission(
                        id = id,
                        sessionId = sessionId,
                        title = title,
                        type = permType,
                        metadata = metadata,
                    )
                )
            }
            "permission.replied" -> {
                val id = props.str("requestID") ?: props.str("permissionID") ?: props.str("id") ?: return null
                OpenCodeEvent.PermissionReplied(id)
            }
            "session.updated" -> {
                val info = props["info"] as? JsonObject ?: props
                val id = info.str("id") ?: return null
                OpenCodeEvent.SessionUpdated(id, info.str("title") ?: "")
            }
            else -> null
        }
    }

    /** Maps an OpenCode part JSON object into the UI model. */
    fun parsePart(part: JsonObject): UiPart? {
        val id = part.str("id") ?: return null
        return when (val type = part.str("type")) {
            "text" -> UiPart(id = id, kind = PartKind.TEXT, text = part.str("text").orEmpty())
            "reasoning" -> UiPart(id = id, kind = PartKind.REASONING, text = part.str("text").orEmpty())
            "tool" -> parseToolPart(id, part)
            "patch" -> parsePatchPart(id, part)
            "file" -> {
                val filename = part.str("filename") ?: part.str("url") ?: ""
                UiPart(id = id, kind = PartKind.TEXT, text = filename, title = filename)
            }
            else -> if (type == null) null else null
        }
    }

    private fun parseToolPart(id: String, part: JsonObject): UiPart {
        val tool = part.str("tool") ?: part.str("name") ?: "tool"
        val callId = part.str("callID") ?: part.str("callId") ?: ""
        val state = part["state"] as? JsonObject
        val status = state?.str("status") ?: "pending"
        val title = state?.str("title") ?: tool
        val inputEl = state?.get("input")
        val inputText = when (inputEl) {
            null -> ""
            is JsonObject -> prettyJson.encodeToString(JsonElement.serializer(), inputEl)
            else -> inputEl.toString()
        }
        val outputText = extractText(state?.get("output"))
        val errorText = extractText(state?.get("error"))
        val metadata = state?.get("metadata") as? JsonObject
        val diffText = metadata?.str("diff") ?: state?.str("diff")
        var diff: List<DiffLine> = if (!diffText.isNullOrBlank()) {
            DiffUtil.parseUnifiedDiff(diffText)
        } else {
            emptyList()
        }
        if (diff.isEmpty() && inputEl is JsonObject) {
            val old = inputEl.str("oldString") ?: inputEl.str("old_string") ?: inputEl.str("oldStr")
            val new = inputEl.str("newString") ?: inputEl.str("new_string") ?: inputEl.str("newStr")
            if (old != null && new != null) {
                diff = DiffUtil.computeLineDiff(old, new)
            }
        }
        return UiPart(
            id = id,
            kind = PartKind.TOOL,
            tool = tool,
            title = title,
            status = status,
            input = inputText,
            output = outputText,
            error = errorText,
            diff = diff,
            permissionId = if (status == "pending") callId.ifBlank { null } else null,
        )
    }

    private fun parsePatchPart(id: String, part: JsonObject): UiPart {
        val files = part["files"] as? JsonArray
        val diff = StringBuilder()
        files?.forEach { fileEl ->
            val file = fileEl as? JsonObject ?: return@forEach
            val path = file.str("filePath") ?: file.str("path") ?: ""
            val before = file.str("before") ?: ""
            val after = file.str("after") ?: ""
            diff.append("diff --git a/").append(path).append(" b/").append(path).append('\n')
            for (line in DiffUtil.computeLineDiff(before, after)) {
                when (line.type) {
                    dev.vibedroid.app.data.model.DiffLineType.ADDED -> diff.append('+').append(line.text).append('\n')
                    dev.vibedroid.app.data.model.DiffLineType.REMOVED -> diff.append('-').append(line.text).append('\n')
                    else -> diff.append(' ').append(line.text).append('\n')
                }
            }
        }
        val parsed = DiffUtil.parseUnifiedDiff(diff.toString())
        return UiPart(
            id = id,
            kind = PartKind.PATCH,
            title = "",
            diff = parsed,
            text = part.str("hash") ?: "",
        )
    }

    private fun extractText(element: JsonElement?): String = when (element) {
        null -> ""
        is JsonPrimitive -> element.contentOrNull ?: element.toString()
        is JsonObject -> element.str("message") ?: element.str("text") ?: prettyJson.encodeToString(JsonElement.serializer(), element)
        else -> prettyJson.encodeToString(JsonElement.serializer(), element)
    }

    // -----------------------------------------------------------------------
    // Direct router access (release notes generation, key ping)
    // -----------------------------------------------------------------------

    /** Non-streaming chat completion through the local fallback router. */
    suspend fun completeWithRouter(prompt: String, model: String = "auto", timeoutMs: Long = 120_000): Result<String> = runCatching {
        val body = buildJsonObject {
            put("model", model.removePrefix("vibedroid/").ifBlank { "auto" })
            put("stream", false)
            putJsonArray("messages") {
                add(
                    buildJsonObject {
                        put("role", "user")
                        put("content", prompt)
                    }
                )
            }
        }
        val response = client.post("$routerBaseUrl/v1/chat/completions") {
            contentType(ContentType.Application.Json)
            setBody(body.toString())
            timeout {
                requestTimeoutMillis = timeoutMs
                socketTimeoutMillis = timeoutMs
            }
        }
        val text = response.bodyAsText()
        if (!response.status.isSuccess()) {
            error("HTTP ${response.status.value}: ${text.take(200)}")
        }
        val root = json.parseToJsonElement(text).jsonObject
        val content = root["choices"] as? JsonArray
        val first = content?.firstOrNull() as? JsonObject
        val message = first?.get("message") as? JsonObject
        message?.str("content")?.takeIf { it.isNotBlank() } ?: error("Empty completion")
    }

    /** Checks an upstream provider key by requesting its models list. */
    suspend fun pingProvider(baseUrl: String, apiKey: String): Result<Long> = runCatching {
        val started = System.currentTimeMillis()
        val url = baseUrl.trimEnd('/') + "/models"
        val builder = okhttp3.Request.Builder().url(url).get()
        if (apiKey.isNotBlank()) builder.header("Authorization", "Bearer $apiKey")
        quickClientPing.newCall(builder.build()).execute().use { response ->
            if (!response.isSuccessful) error("HTTP ${response.code}")
        }
        System.currentTimeMillis() - started
    }

    private val quickClientPing = okhttp3.OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .callTimeout(20, TimeUnit.SECONDS)
        .build()

    companion object {
        fun JsonObject.str(key: String): String? {
            val value = this[key]
            return if (value is JsonPrimitive && value !is kotlinx.serialization.json.JsonNull) {
                value.contentOrNull ?: value.toString()
            } else {
                null
            }
        }

        fun JsonObject.int(key: String): Int? = (this[key] as? JsonPrimitive)?.intOrNull
        fun JsonObject.bool(key: String): Boolean? = (this[key] as? JsonPrimitive)?.booleanOrNull
    }
}

/** Small extension for building JSON arrays inside buildJsonObject. */
fun kotlinx.serialization.json.JsonObjectBuilder.putStrings(key: String, values: List<String>) {
    putJsonArray(key) {
        values.forEach { add(JsonPrimitive(it)) }
    }
}
