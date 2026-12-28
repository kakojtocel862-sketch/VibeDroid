package dev.vibedroid.app.data.auth

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.vibedroid.app.data.model.GitProvider
import dev.vibedroid.app.data.model.PollResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

data class DeviceCode(
    val deviceCode: String,
    val userCode: String,
    val verificationUri: String,
    val verificationUriComplete: String,
    val expiresIn: Int,
    val interval: Int,
)

data class AuthAccount(
    val provider: GitProvider,
    val login: String,
    val name: String = "",
    val avatarUrl: String = "",
)

/**
 * OAuth 2.0 Device Flow for GitHub and GitLab plus encrypted token storage.
 * Tokens live in EncryptedSharedPreferences (AES-256-GCM values, AES-256-SIV keys).
 */
@Singleton
class DeviceAuthManager @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .callTimeout(30, TimeUnit.SECONDS)
        .build()

    private val prefs: SharedPreferences by lazy { createPrefs() }

    private fun createPrefs(): SharedPreferences {
        return runCatching {
            val masterKey = MasterKey.Builder(context)
                .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                .build()
            EncryptedSharedPreferences.create(
                context,
                PREFS_NAME,
                masterKey,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
            ).also { encryptedPrefs ->
                // One-time migration if an older build stored tokens unencrypted.
                val legacy = context.getSharedPreferences(LEGACY_PREFS_NAME, Context.MODE_PRIVATE)
                if (legacy.all.isNotEmpty()) {
                    val editor = encryptedPrefs.edit()
                    for ((key, value) in legacy.all) {
                        if (value is String && encryptedPrefs.getString(key, null) == null) {
                            editor.putString(key, value)
                        }
                    }
                    editor.apply()
                    legacy.edit().clear().apply()
                }
            }
        }.getOrElse {
            // Very old/broken Keystore providers: keep the app usable with private prefs.
            context.getSharedPreferences(FALLBACK_PREFS_NAME, Context.MODE_PRIVATE)
        }
    }

    fun token(provider: GitProvider): String? = prefs.getString(tokenKey(provider), null)?.takeIf { it.isNotBlank() }

    fun saveToken(provider: GitProvider, token: String) {
        prefs.edit().putString(tokenKey(provider), token).apply()
    }

    fun clearToken(provider: GitProvider) {
        prefs.edit()
            .remove(tokenKey(provider))
            .remove(loginKey(provider))
            .remove(nameKey(provider))
            .remove(avatarKey(provider))
            .apply()
    }

    fun cachedAccount(provider: GitProvider): AuthAccount? {
        val login = prefs.getString(loginKey(provider), null) ?: return null
        return AuthAccount(
            provider = provider,
            login = login,
            name = prefs.getString(nameKey(provider), "") ?: "",
            avatarUrl = prefs.getString(avatarKey(provider), "") ?: "",
        )
    }

    private fun saveAccount(account: AuthAccount) {
        prefs.edit()
            .putString(loginKey(account.provider), account.login)
            .putString(nameKey(account.provider), account.name)
            .putString(avatarKey(account.provider), account.avatarUrl)
            .apply()
    }

    // -----------------------------------------------------------------------
    // Device flow
    // -----------------------------------------------------------------------

    suspend fun requestDeviceCode(
        provider: GitProvider,
        clientId: String,
        gitlabBaseUrl: String = DEFAULT_GITLAB_URL,
    ): Result<DeviceCode> = withContext(Dispatchers.IO) {
        runCatching {
            require(clientId.isNotBlank()) { "client_id_required" }
            val (url, scope) = when (provider) {
                GitProvider.GITHUB -> GITHUB_DEVICE_CODE_URL to "repo read:user user:email"
                GitProvider.GITLAB -> "${gitlabBaseUrl.trimEnd('/')}/oauth/authorize_device" to "api read_user read_repository write_repository"
            }
            val form = FormBody.Builder()
                .add("client_id", clientId)
                .add("scope", scope)
                .build()
            val request = Request.Builder()
                .url(url)
                .header("Accept", "application/json")
                .post(form)
                .build()
            http.newCall(request).execute().use { response ->
                val text = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    throw IllegalStateException("HTTP ${response.code}: ${text.take(180)}")
                }
                val obj = parseObject(text)
                val error = obj.str("error")
                if (!error.isNullOrBlank()) {
                    throw IllegalStateException(obj.str("error_description") ?: error)
                }
                val deviceCode = obj.str("device_code") ?: throw IllegalStateException("Missing device_code")
                val userCode = obj.str("user_code") ?: throw IllegalStateException("Missing user_code")
                val verificationUri = obj.str("verification_uri")
                    ?: obj.str("verification_url")
                    ?: when (provider) {
                        GitProvider.GITHUB -> "https://github.com/login/device"
                        GitProvider.GITLAB -> "${gitlabBaseUrl.trimEnd('/')}/-/user_settings/applications"
                    }
                DeviceCode(
                    deviceCode = deviceCode,
                    userCode = userCode,
                    verificationUri = verificationUri,
                    verificationUriComplete = obj.str("verification_uri_complete") ?: "",
                    expiresIn = obj.int("expires_in") ?: 900,
                    interval = (obj.int("interval") ?: 5).coerceAtLeast(1),
                )
            }
        }
    }

    suspend fun pollDeviceToken(
        provider: GitProvider,
        clientId: String,
        deviceCode: String,
        gitlabBaseUrl: String = DEFAULT_GITLAB_URL,
    ): PollResult = withContext(Dispatchers.IO) {
        try {
            val url = when (provider) {
                GitProvider.GITHUB -> GITHUB_TOKEN_URL
                GitProvider.GITLAB -> "${gitlabBaseUrl.trimEnd('/')}/oauth/token"
            }
            val form = FormBody.Builder()
                .add("client_id", clientId)
                .add("device_code", deviceCode)
                .add("grant_type", "urn:ietf:params:oauth:grant-type:device_code")
                .build()
            val request = Request.Builder()
                .url(url)
                .header("Accept", "application/json")
                .post(form)
                .build()
            http.newCall(request).execute().use { response ->
                val text = response.body?.string().orEmpty()
                val obj = runCatching { parseObject(text) }.getOrElse {
                    return@use PollResult.Failed("Invalid response from OAuth server")
                }
                val token = obj.str("access_token")
                if (!token.isNullOrBlank()) {
                    return@use PollResult.Authorized(token)
                }
                when (val error = obj.str("error")) {
                    "authorization_pending" -> PollResult.Pending
                    "slow_down" -> PollResult.SlowDown
                    "expired_token" -> PollResult.Expired
                    "access_denied" -> PollResult.Denied(obj.str("error_description") ?: "access_denied")
                    else -> {
                        if (!response.isSuccessful) {
                            PollResult.Failed("HTTP ${response.code}: ${text.take(180)}")
                        } else {
                            PollResult.Failed(obj.str("error_description") ?: error ?: "unknown_error")
                        }
                    }
                }
            }
        } catch (t: Throwable) {
            PollResult.Failed(t.message ?: t.javaClass.simpleName)
        }
    }

    /** Fetches the signed-in account after a successful device flow and caches it. */
    suspend fun fetchAccount(
        provider: GitProvider,
        token: String,
        gitlabBaseUrl: String = DEFAULT_GITLAB_URL,
    ): Result<AuthAccount> = withContext(Dispatchers.IO) {
        runCatching {
            val (url, headers) = when (provider) {
                GitProvider.GITHUB -> "https://api.github.com/user" to mapOf(
                    "Authorization" to "Bearer $token",
                    "Accept" to "application/vnd.github+json",
                    "X-GitHub-Api-Version" to "2022-11-28",
                )
                GitProvider.GITLAB -> "${gitlabBaseUrl.trimEnd('/')}/api/v4/user" to mapOf(
                    "Authorization" to "Bearer $token",
                    "Accept" to "application/json",
                )
            }
            val builder = Request.Builder().url(url).get()
            headers.forEach { (k, v) -> builder.header(k, v) }
            http.newCall(builder.build()).execute().use { response ->
                val text = response.body?.string().orEmpty()
                if (!response.isSuccessful) throw IllegalStateException("HTTP ${response.code}")
                val obj = parseObject(text)
                val login = obj.str("login") ?: obj.str("username") ?: throw IllegalStateException("No login in response")
                val account = AuthAccount(
                    provider = provider,
                    login = login,
                    name = obj.str("name").orEmpty(),
                    avatarUrl = obj.str("avatar_url").orEmpty(),
                )
                saveAccount(account)
                account
            }
        }
    }

    private fun parseObject(text: String): JsonObject {
        return json.parseToJsonElement(text) as? JsonObject ?: throw IllegalStateException("Invalid JSON")
    }

    private fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull
    private fun JsonObject.int(key: String): Int? = (this[key] as? JsonPrimitive)?.contentOrNull?.toIntOrNull()

    private fun tokenKey(provider: GitProvider) = "token_${provider.id}"
    private fun loginKey(provider: GitProvider) = "login_${provider.id}"
    private fun nameKey(provider: GitProvider) = "name_${provider.id}"
    private fun avatarKey(provider: GitProvider) = "avatar_${provider.id}"

    companion object {
        private const val PREFS_NAME = "vibedroid_secure_auth"
        private const val LEGACY_PREFS_NAME = "vibedroid_auth"
        private const val FALLBACK_PREFS_NAME = "vibedroid_secure_fallback"
        private const val GITHUB_DEVICE_CODE_URL = "https://github.com/login/device/code"
        private const val GITHUB_TOKEN_URL = "https://github.com/login/oauth/access_token"
        const val DEFAULT_GITLAB_URL = "https://gitlab.com"
    }
}
