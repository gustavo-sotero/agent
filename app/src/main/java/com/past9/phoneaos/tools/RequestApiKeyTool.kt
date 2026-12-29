package com.past9.phoneaos.tools

import com.past9.phoneaos.agent.AskField
import com.past9.phoneaos.agent.AskFieldType
import com.past9.phoneaos.agent.Tool
import com.past9.phoneaos.agent.ToolContext
import com.past9.phoneaos.agent.ToolSpec
import com.past9.phoneaos.agent.schema
import com.past9.phoneaos.agent.str
import com.past9.phoneaos.data.SettingsStore
import org.json.JSONObject

/**
 * Ask the user for a provider API key on a secure, masked card and store it in encrypted preferences.
 * The key never enters the chat, the transcript, logs or the tool result: the model only learns "stored" or "not stored".
 * Feature-flagged off by default; AgentRuntime registers it only while SettingsStore.askFormsEnabled() is on.
 */
class RequestApiKeyTool(private val settingsStore: SettingsStore) : Tool {
    override val spec = ToolSpec("request_api_key",
        "Ask the user to type an API key for a provider on a masked secure card. The key is stored encrypted on this phone for provider routing and is never shown in chat or returned to you. Returns only stored or not stored.",
        schema(listOf("provider"),
            "provider" to str("Provider name: anthropic, openai, gemini, deepseek, opencode_go, opencode_zen, openrouter, custom or web_search (Brave Search API key)"),
            "reason" to str("Optional short line shown on the card: why the key is needed"),
            "label" to str("Optional card label; defaults to the provider name"),
        ),
    )

    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val provider = input.optString("provider").trim()
        if (provider.isEmpty()) return "not stored"
        val label = input.optString("label").trim().ifBlank { input.optString("reason").trim() }.ifBlank { provider }
        val fields = listOf(AskField("api_key", "API key for $label", AskFieldType.SECRET, required = true))
        val answer = ctx.askFields("Enter the API key for $provider. It is stored encrypted on this phone and is never shown in chat.", fields)
            ?: return "not stored"
        val key = answer["api_key"]?.trim().orEmpty()
        if (key.isEmpty()) return "not stored"
        return if (settingsStore.setRequestedApiKey(provider, key)) "stored" else "not stored"
    }
}
