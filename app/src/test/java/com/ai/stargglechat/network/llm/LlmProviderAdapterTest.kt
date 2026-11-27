package com.ai.stargglechat.network.llm

import com.ai.stargglechat.network.service.CallModelStreamService
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LlmProviderAdapterTest {

    private fun endpoint(
        modelName: String,
        baseUrl: String,
        apiKey: String = "sk-test"
    ) = LlmEndpoint(
        userId = "u1",
        modelId = "m1",
        comId = "c1",
        comName = "test",
        modelName = modelName,
        baseUrl = baseUrl,
        apiKey = apiKey,
        isThink = false,
        isStream = true,
        provider = LlmProviderAdapter.detect(modelName, baseUrl)
    )

    @Test
    fun `completions url appends path to v1 base`() {
        val e = endpoint("gpt-4o", "https://api.openai.com/v1")
        assertEquals("https://api.openai.com/v1/chat/completions", LlmProviderAdapter.completionsUrl(e))
    }

    @Test
    fun `completions url keeps full path unchanged`() {
        val e = endpoint("gpt-4o", "https://api.openai.com/v1/chat/completions")
        assertEquals("https://api.openai.com/v1/chat/completions", LlmProviderAdapter.completionsUrl(e))
    }

    @Test
    fun `ollama base uses openai compatible path`() {
        val e = endpoint("llama3", "http://127.0.0.1:11434")
        assertEquals("http://127.0.0.1:11434/v1/chat/completions", LlmProviderAdapter.completionsUrl(e))
    }

    @Test
    fun `gemini native base routes to openai compatible layer`() {
        val e = endpoint("gemini-pro", "https://generativelanguage.googleapis.com/v1")
        assertEquals(
            "https://generativelanguage.googleapis.com/v1beta/openai/chat/completions",
            LlmProviderAdapter.completionsUrl(e)
        )
    }

    @Test
    fun `gemini native url uses configured model and key`() {
        val e = endpoint("gemini-pro", "https://generativelanguage.googleapis.com/v1", apiKey = "k1")
        assertEquals(
            "https://generativelanguage.googleapis.com/v1beta/models/gemini-pro:streamGenerateContent?alt=sse&key=k1",
            LlmProviderAdapter.geminiNativeUrl(e, isStream = true)
        )
        assertEquals(
            "https://generativelanguage.googleapis.com/v1beta/models/gemini-pro:generateContent?key=k1",
            LlmProviderAdapter.geminiNativeUrl(e, isStream = false)
        )
    }

    @Test
    fun `blank api key produces no bearer token`() {
        assertNull(LlmProviderAdapter.bearerToken(endpoint("gpt-4o", "https://api.openai.com/v1", apiKey = "")))
        assertEquals(
            "sk-test",
            LlmProviderAdapter.bearerToken(endpoint("gpt-4o", "https://api.openai.com/v1"))
        )
    }

    @Test
    fun `json format only applied to openai compatible providers`() {
        val openAi = JSONObject()
        LlmProviderAdapter.applyJsonFormat(openAi, CallModelStreamService.Provider.OPENAI_COMPAT)
        assertEquals("json_object", openAi.getJSONObject("response_format").getString("type"))

        val claude = JSONObject()
        LlmProviderAdapter.applyJsonFormat(claude, CallModelStreamService.Provider.CLAUDE)
        assertEquals(false, claude.has("response_format"))
    }

    @Test
    fun `provider detection keeps historical semantics`() {
        assertEquals(
            CallModelStreamService.Provider.DEEPSEEK,
            LlmProviderAdapter.detect("deepseek-chat", "https://api.deepseek.com/v1")
        )
        assertEquals(
            CallModelStreamService.Provider.LOCAL_OLLAMA,
            LlmProviderAdapter.detect("gpt-4", "http://127.0.0.1:8080")
        )
        assertEquals(
            CallModelStreamService.Provider.OPENROUTER,
            LlmProviderAdapter.detect("gpt-4", "https://openrouter.ai/api/v1")
        )
    }
}
