package dev.vibedroid.app.data.model

import dev.vibedroid.app.R

/**
 * Built-in provider catalog with OpenAI-compatible base URLs and free-tier friendly
 * model defaults. Users can override the base URL and model list per key.
 */
object ProviderCatalog {
    const val OPENCODE_PROVIDER_ID = "opencode"
    const val OPENCODE_PUBLIC_KEY = "public"

    /**
     * Active free models bundled with OpenCode 1.19.x (OpenCode Zen gateway).
     * OpenCode enables models from its built-in provider whose input cost is zero
     * and authenticates anonymous free-tier requests with the "public" key.
     */
    val openCodeFreeModels: List<String> = listOf(
        "big-pickle",
        "mimo-v2.6-flash-free",
        "deepseek-v4.1-flash-free",
        "iceman-free",
        "nemotron-3.5-super-vl-free",
        "nemotron-3.5-lightning-free",
        "hy4-flash-free",
        "muse-ember-1.1-free",
        "flint-v1.1-free",
    )

    private val openCodeFreeModelNames: Map<String, String> = mapOf(
        "big-pickle" to "Big Pickle",
        "mimo-v2.6-flash-free" to "MiMo V2.6 Flash Free",
        "deepseek-v4.1-flash-free" to "DeepSeek V4.1 Flash 1214 Free",
        "iceman-free" to "Iceman Free",
        "nemotron-3.5-super-vl-free" to "Nemotron 3.5 Super VL Free",
        "nemotron-3.5-lightning-free" to "Nemotron 3.5 Lightning Free",
        "hy4-flash-free" to "Hy4.1 Flash Free",
        "muse-ember-1.1-free" to "Muse Ember 1.1 Free",
        "flint-v1.1-free" to "Flint 1.1 Free",
    )

    val providers: List<ProviderDef> = listOf(
        ProviderDef(
            id = OPENCODE_PROVIDER_ID,
            displayName = "OpenCode",
            descriptionRes = R.string.provider_opencode_desc,
            baseUrl = "https://opencode.ai/inference/openai/v1",
            docsUrl = "https://opencode.ai/",
            requiresKey = false,
            defaultModels = openCodeFreeModels,
            defaultModelNames = openCodeFreeModelNames,
        ),
        ProviderDef(
            id = "openrouter",
            displayName = "OpenRouter",
            descriptionRes = R.string.provider_openrouter_desc,
            baseUrl = "https://openrouter.ai/api/v1",
            docsUrl = "https://openrouter.ai/settings/keys",
            requiresKey = true,
            defaultModels = listOf(
                "deepseek/deepseek-r1:free",
                "deepseek/deepseek-chat-v3-0324:free",
                "meta-llama/llama-3.3-70b-instruct:free",
                "qwen/qwen3-coder:free",
                "google/gemma-3-27b-it:free",
            ),
        ),
        ProviderDef(
            id = "gemini",
            displayName = "Google AI Studio (Gemini)",
            descriptionRes = R.string.provider_gemini_desc,
            baseUrl = "https://generativelanguage.googleapis.com/v1beta/openai",
            docsUrl = "https://aistudio.google.com/apikey",
            requiresKey = true,
            defaultModels = listOf(
                "gemini-2.0-flash",
                "gemini-2.5-flash",
                "gemini-2.5-pro",
            ),
        ),
        ProviderDef(
            id = "nvidia",
            displayName = "NVIDIA NIM",
            descriptionRes = R.string.provider_nvidia_desc,
            baseUrl = "https://integrate.api.nvidia.com/v1",
            docsUrl = "https://build.nvidia.com/",
            requiresKey = true,
            defaultModels = listOf(
                "deepseek-ai/deepseek-r1",
                "meta/llama-3.3-70b-instruct",
                "qwen/qwen2.5-coder-32b-instruct",
            ),
        ),
        ProviderDef(
            id = "groq",
            displayName = "Groq",
            descriptionRes = R.string.provider_groq_desc,
            baseUrl = "https://api.groq.com/openai/v1",
            docsUrl = "https://console.groq.com/keys",
            requiresKey = true,
            defaultModels = listOf(
                "llama-3.3-70b-versatile",
                "llama-3.1-8b-instant",
                "qwen/qwen3-32b",
                "deepseek-r1-distill-llama-70b",
            ),
        ),
        ProviderDef(
            id = "cerebras",
            displayName = "Cerebras",
            descriptionRes = R.string.provider_cerebras_desc,
            baseUrl = "https://api.cerebras.ai/v1",
            docsUrl = "https://cloud.cerebras.ai/",
            requiresKey = true,
            defaultModels = listOf(
                "llama-3.3-70b",
                "llama3.1-8b",
                "qwen-3-32b",
            ),
        ),
        ProviderDef(
            id = "mistral",
            displayName = "Mistral AI",
            descriptionRes = R.string.provider_mistral_desc,
            baseUrl = "https://api.mistral.ai/v1",
            docsUrl = "https://console.mistral.ai/api-keys/",
            requiresKey = true,
            defaultModels = listOf(
                "mistral-small-latest",
                "open-mistral-nemo",
                "codestral-latest",
            ),
        ),
        ProviderDef(
            id = "ollama",
            displayName = "Ollama (local)",
            descriptionRes = R.string.provider_ollama_desc,
            baseUrl = "http://127.0.0.1:11434/v1",
            docsUrl = "https://ollama.com/",
            requiresKey = false,
            defaultModels = listOf(
                "qwen2.5-coder:7b",
                "llama3.2:3b",
                "qwen3:4b",
            ),
            local = true,
        ),
        ProviderDef(
            id = "custom",
            displayName = "Custom OpenAI-compatible",
            descriptionRes = R.string.provider_custom_desc,
            baseUrl = "",
            docsUrl = "",
            requiresKey = true,
            defaultModels = emptyList(),
        ),
    )

    fun byId(id: String): ProviderDef = providers.firstOrNull { it.id == id } ?: providers.last()

    fun effectiveBaseUrl(key: ProviderKey): String {
        val override = key.baseUrlOverride.trim().trimEnd('/')
        return if (override.isNotEmpty()) override else byId(key.providerId).baseUrl.trimEnd('/')
    }

    fun effectiveModels(key: ProviderKey): List<String> {
        if (key.models.isNotEmpty()) return key.models
        return byId(key.providerId).defaultModels
    }

    /** Returns the model list exposed by the router for a key, in "provider/model" form. */
    fun routedModels(key: ProviderKey): List<String> {
        val providerId = key.providerId
        return effectiveModels(key).map { model ->
            if (providerId == "custom") model else "$providerId/$model"
        }
    }
}
