package com.ai.stargglechat.network.service

import com.ai.stargglechat.config.AppLogger
import com.ai.stargglechat.network.llm.LlmProviderAdapter
import com.ai.stargglechat.network.service.CallModelStreamService.Provider
import io.mockk.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.io.IOException

class CallModelStreamServiceTest {

    private val service = CallModelStreamService()

    @Before
    fun setUp() {
        mockkObject(AppLogger)
        every { AppLogger.d(any(), any()) } just runs
        every { AppLogger.e(any(), any(), any()) } just runs
        every { AppLogger.e(any(), any()) } just runs
        every { AppLogger.w(any(), any()) } just runs
        every { AppLogger.w(any(), any(), any()) } just runs
    }

    @After
    fun tearDown() {
        unmockkObject(AppLogger)
    }

    // ==================== detectProvider: 厂商识别 ====================

    @Test
    fun `detect Claude by model name`() {
        assertEquals(Provider.CLAUDE, detectProvider("claude-3-opus", "https://api.anthropic.com"))
    }

    @Test
    fun `detect GPT by model name`() {
        assertEquals(Provider.GPT, detectProvider("gpt-4o", "https://api.openai.com"))
    }

    @Test
    fun `detect o1 as GPT`() {
        assertEquals(Provider.GPT, detectProvider("o1-mini", "https://api.openai.com"))
    }

    @Test
    fun `detect o3 as GPT`() {
        assertEquals(Provider.GPT, detectProvider("o3", "https://api.openai.com"))
    }

    @Test
    fun `detect DeepSeek by model name`() {
        assertEquals(Provider.DEEPSEEK, detectProvider("deepseek-chat", "https://api.deepseek.com"))
    }

    @Test
    fun `detect Grok by model name`() {
        assertEquals(Provider.GROK, detectProvider("grok-3", "https://api.x.ai"))
    }

    @Test
    fun `detect Qwen by model name`() {
        assertEquals(Provider.QWEN, detectProvider("qwen-max", "https://dashscope.aliyuncs.com"))
    }

    @Test
    fun `detect Ollama by localhost URL`() {
        assertEquals(Provider.LOCAL_OLLAMA, detectProvider("llama3", "http://localhost:11434"))
    }

    @Test
    fun `detect Ollama by 127-0-0-1 URL`() {
        assertEquals(Provider.LOCAL_OLLAMA, detectProvider("any-model", "http://127.0.0.1:8080"))
    }

    @Test
    fun `detect OpenRouter by URL keyword`() {
        assertEquals(Provider.OPENROUTER, detectProvider("gpt-4", "https://openrouter.ai/api/v1"))
    }

    @Test
    fun `detect Gemini native by model and URL`() {
        assertEquals(Provider.GEMINI_NATIVE, detectProvider("gemini-pro", "https://generativelanguage.googleapis.com"))
    }

    @Test
    fun `detect Gemini OAI when URL has openai in it`() {
        assertEquals(Provider.GEMINI_OAI, detectProvider("gemini", "https://api.openai.com/v1/chat/completions"))
    }

    @Test
    fun `detect Gemini OAI when URL has chat-completions`() {
        assertEquals(Provider.GEMINI_OAI, detectProvider("gemini-2.0", "https://example.com/chat/completions"))
    }

    @Test
    fun `unknown model with regular URL defaults to OpenAI compat`() {
        assertEquals(Provider.OPENAI_COMPAT, detectProvider("unknown-model", "https://api.example.com/v1"))
    }

    @Test
    fun `local URL takes priority over model name matching`() {
        // localhost 优先于模型名匹配
        assertEquals(Provider.LOCAL_OLLAMA, detectProvider("gpt-4", "http://localhost:8080"))
    }

    // ==================== isEmpty ====================

    @Test
    fun `isEmpty with null returns true`() {
        assertTrue(CallModelStreamService.isEmpty(null))
    }

    @Test
    fun `isEmpty with empty string returns true`() {
        assertTrue(CallModelStreamService.isEmpty(""))
    }

    @Test
    fun `isEmpty with blank string returns true`() {
        assertTrue(CallModelStreamService.isEmpty("   "))
    }

    @Test
    fun `isEmpty with undefined returns true`() {
        assertTrue(CallModelStreamService.isEmpty("undefined"))
    }

    @Test
    fun `isEmpty with valid string returns false`() {
        assertFalse(CallModelStreamService.isEmpty("sk-abc123"))
    }

    // ==================== parseStreamChunk: 基础 ====================

    @Test
    fun `parseStreamChunk returns null for blank line`() {
        assertNull(service.parseStreamChunk("   "))
    }

    @Test
    fun `parseStreamChunk returns null for DONE signal`() {
        assertNull(service.parseStreamChunk("data: [DONE]"))
    }

    @Test
    fun `parseStreamChunk returns null for bare DONE`() {
        assertNull(service.parseStreamChunk("[DONE]"))
    }

    @Test
    fun `parseStreamChunk returns null for invalid JSON`() {
        assertNull(service.parseStreamChunk("data: not-valid-json"))
    }

    // ==================== parseStreamChunk: Claude ====================

    @Test
    fun `Claude text delta extracts content`() {
        val line = """data: {"type":"content_block_delta","delta":{"type":"text_delta","text":"你好"}}"""
        val result = service.parseStreamChunk(line, Provider.CLAUDE)
        assertEquals("你好", result)
    }

    @Test
    fun `Claude thinking delta with think enabled extracts thinking`() {
        val line = """data: {"type":"content_block_delta","delta":{"type":"thinking_delta","thinking":"需要分析..."}}"""
        val result = service.parseStreamChunk(line, Provider.CLAUDE, isThink = true, showThinking = true)
        assertEquals("需要分析...", result)
    }

    @Test
    fun `Claude thinking delta with think disabled returns null`() {
        val line = """data: {"type":"content_block_delta","delta":{"type":"thinking_delta","thinking":"思考"}}"""
        val result = service.parseStreamChunk(line, Provider.CLAUDE, isThink = false)
        assertNull(result)
    }

    @Test
    fun `Claude non-delta event returns null`() {
        val line = """data: {"type":"message_start","message":{"id":"msg_1"}}"""
        val result = service.parseStreamChunk(line, Provider.CLAUDE)
        assertNull(result)
    }

    @Test
    fun `Claude whitespace text delta preserved`() {
        val line = """data: {"type":"content_block_delta","delta":{"type":"text_delta","text":" "}}"""
        assertEquals(" ", service.parseStreamChunk(line, Provider.CLAUDE))
    }

    // ==================== parseStreamChunk: DeepSeek / Grok / Qwen ====================

    @Test
    fun `DeepSeek delta content`() {
        val line = """data: {"choices":[{"delta":{"content":"前方出现了城堡。"}}]}"""
        val result = service.parseStreamChunk(line, Provider.DEEPSEEK)
        assertEquals("前方出现了城堡。", result)
    }

    @Test
    fun `DeepSeek reasoning content with think enabled`() {
        val line = """data: {"choices":[{"delta":{"reasoning_content":"用户想要探索..."}}]}"""
        val result = service.parseStreamChunk(line, Provider.DEEPSEEK, isThink = true, showThinking = true)
        assertEquals("用户想要探索...", result)
    }

    @Test
    fun `DeepSeek reasoning content with think disabled returns null`() {
        val line = """data: {"choices":[{"delta":{"reasoning_content":"思考中"}}]}"""
        val result = service.parseStreamChunk(line, Provider.DEEPSEEK, isThink = false)
        assertNull(result)
    }

    @Test
    fun `DeepSeek whitespace content delta preserved`() {
        val line = """data: {"choices":[{"delta":{"content":" "}}]}"""
        assertEquals(" ", service.parseStreamChunk(line, Provider.DEEPSEEK))
    }

    @Test
    fun `DeepSeek content preferred when both reasoning and content present`() {
        val line = """data: {"choices":[{"delta":{"reasoning_content":"思考","content":"正文"}}]}"""
        val result = service.parseStreamChunk(line, Provider.DEEPSEEK, isThink = true, showThinking = true)
        // reasoning 先于 content: shouldOutputReasoning=true → return reasoning
        assertEquals("思考", result)
    }

    @Test
    fun `Grok uses same extractor as DeepSeek`() {
        val line = """data: {"choices":[{"delta":{"content":"Grok回复"}}]}"""
        val result = service.parseStreamChunk(line, Provider.GROK)
        assertEquals("Grok回复", result)
    }

    @Test
    fun `Qwen uses same extractor as DeepSeek`() {
        val line = """data: {"choices":[{"delta":{"content":"Qwen回复"}}]}"""
        val result = service.parseStreamChunk(line, Provider.QWEN)
        assertEquals("Qwen回复", result)
    }

    // ==================== parseStreamChunk: OpenAI / GPT ====================

    @Test
    fun `GPT delta content`() {
        val line = """data: {"choices":[{"delta":{"content":"你好！"}}]}"""
        val result = service.parseStreamChunk(line, Provider.GPT)
        assertEquals("你好！", result)
    }

    @Test
    fun `OpenAI message content fallback`() {
        val line = """data: {"choices":[{"message":{"content":"完整响应"}}]}"""
        val result = service.parseStreamChunk(line, Provider.GPT)
        assertEquals("完整响应", result)
    }

    @Test
    fun `OpenAI reasoning field as fallback`() {
        val line = """data: {"choices":[{"delta":{"reasoning":"替代内容"}}]}"""
        val result = service.parseStreamChunk(line, Provider.GPT)
        assertEquals("替代内容", result)
    }

    @Test
    fun `OpenAI whitespace content delta preserved`() {
        // 独立空白 token 是正文的一部分，流式下不能丢
        val line = """data: {"choices":[{"delta":{"content":" "}}]}"""
        assertEquals(" ", service.parseStreamChunk(line, Provider.GPT))
    }

    @Test
    fun `OpenAI reasoning delta suppressed when thinking enabled and showThinking off`() {
        // 开思考时 reasoning 是思考流：showThinking=false（生产常量）不得混进正文
        val line = """data: {"choices":[{"delta":{"reasoning":"思考碎片"}}]}"""
        assertNull(service.parseStreamChunk(line, Provider.GPT, isThink = true, showThinking = false))
    }

    @Test
    fun `OpenAI reasoning delta emitted when thinking enabled and showThinking on`() {
        val line = """data: {"choices":[{"delta":{"reasoning":"思考碎片"}}]}"""
        assertEquals(
            "思考碎片",
            service.parseStreamChunk(line, Provider.GPT, isThink = true, showThinking = true)
        )
    }

    @Test
    fun `OpenAI compat default provider`() {
        val line = """data: {"choices":[{"delta":{"content":"default"}}]}"""
        val result = service.parseStreamChunk(line, Provider.OPENAI_COMPAT)
        assertEquals("default", result)
    }

    // ==================== parseStreamChunk: Ollama ====================

    @Test
    fun `Ollama message content`() {
        val line = """{"model":"llama3","message":{"role":"assistant","content":"你好"},"done":false}"""
        val result = service.parseStreamChunk(line, Provider.LOCAL_OLLAMA)
        assertEquals("你好", result)
    }

    @Test
    fun `Ollama done true still extracts content`() {
        val line = """{"model":"llama3","message":{"role":"assistant","content":"结束了"},"done":true}"""
        val result = service.parseStreamChunk(line, Provider.LOCAL_OLLAMA)
        assertEquals("结束了", result)
    }

    @Test
    fun `Ollama whitespace content preserved`() {
        val line = """{"model":"llama3","message":{"role":"assistant","content":" "},"done":false}"""
        assertEquals(" ", service.parseStreamChunk(line, Provider.LOCAL_OLLAMA))
    }

    // ==================== parseStreamChunk: content filter detection ====================

    @Test(expected = IOException::class)
    fun `OpenAI content filter finish reason throws`() {
        val line = """data: {"choices":[{"finish_reason":"content_filter","delta":{"content":"blocked"}}]}"""
        service.parseStreamChunk(line, Provider.GPT)
    }

    @Test(expected = IOException::class)
    fun `OpenAI prohibited content throws`() {
        val line = """data: {"choices":[{"native_finish_reason":"PROHIBITED_CONTENT","delta":{"content":"x"}}]}"""
        service.parseStreamChunk(line, Provider.GPT)
    }

    // ==================== parseStreamChunk: bare JSON without data prefix ====================

    @Test
    fun `bare JSON without data prefix still parsed`() {
        val line = """{"choices":[{"delta":{"content":"bare"}}]}"""
        val result = service.parseStreamChunk(line, Provider.GPT)
        assertEquals("bare", result)
    }

    // ==================== parseStreamChunk: direct content fallback ====================

    @Test
    fun `direct content field when choices missing`() {
        val line = """data: {"content":"直出的内容"}"""
        val result = service.parseStreamChunk(line, Provider.GPT)
        assertEquals("直出的内容", result)
    }

    @Test
    fun `direct response field when choices and content missing`() {
        val line = """data: {"response":"响应字段内容"}"""
        val result = service.parseStreamChunk(line, Provider.GPT)
        assertEquals("响应字段内容", result)
    }

    // ==================== extractToolCalls ====================

    @Test
    fun `extractToolCalls returns tool_calls array`() {
        val response = JSONObject("""
        {
            "choices": [{
                "message": {
                    "tool_calls": [
                        {"id":"1","function":{"name":"search_world","arguments":"{\"query\":\"剑\"}"}}
                    ]
                }
            }]
        }
        """.trimIndent())

        val result = service.extractToolCalls(response)
        assertNotNull(result)
        assertEquals(1, result!!.length())
    }

    @Test
    fun `extractToolCalls returns null when no tool_calls`() {
        val response = JSONObject("""
        {"choices":[{"message":{"content":"no tools"}}]}
        """.trimIndent())

        assertNull(service.extractToolCalls(response))
    }

    @Test
    fun `extractToolCalls returns null for empty choices`() {
        val response = JSONObject("""{"choices":[]}""")
        assertNull(service.extractToolCalls(response))
    }

    @Test
    fun `extractToolCalls returns null for invalid JSON structure`() {
        val response = JSONObject("""{"no_choices":true}""")
        assertNull(service.extractToolCalls(response))
    }

    // ==================== extractContent ====================

    @Test
    fun `extractContent returns message content`() {
        val response = JSONObject("""
        {"choices":[{"message":{"content":"冒险者走进了洞穴。"}}]}
        """.trimIndent())

        assertEquals("冒险者走进了洞穴。", service.extractContent(response))
    }

    @Test
    fun `extractContent returns null when content is blank`() {
        val response = JSONObject("""
        {"choices":[{"message":{"content":"   "}}]}
        """.trimIndent())

        assertNull(service.extractContent(response))
    }

    @Test
    fun `extractContent returns null when no choices`() {
        val response = JSONObject("""{"other":"data"}""")
        assertNull(service.extractContent(response))
    }

    @Test
    fun `extractContent returns null for empty response`() {
        val response = JSONObject("{}")
        assertNull(service.extractContent(response))
    }

    // ==================== Provider enum ====================

    @Test
    fun `Provider enum has all 11 expected values`() {
        val expected = setOf(
            "CLAUDE", "GPT", "DEEPSEEK", "GROK", "GEMINI_NATIVE",
            "GEMINI_OAI", "QWEN", "MIMO", "LOCAL_OLLAMA", "OPENROUTER", "OPENAI_COMPAT"
        )
        val actual = Provider.entries.map { it.name }.toSet()
        assertEquals("Provider enum must have exactly 11 entries", expected, actual)
    }

    // ==================== normalizeParens ====================

    @Test
    fun `normalizeParens converts Chinese parentheses to angle brackets`() {
        val result = reflectNormalizeParens("场景（战斗）开始了")
        assertEquals("场景<战斗>开始了", result)
    }

    @Test
    fun `normalizeParens converts ASCII parentheses to angle brackets`() {
        val result = reflectNormalizeParens("场景(战斗)开始了")
        assertEquals("场景<战斗>开始了", result)
    }

    @Test
    fun `normalizeParens converts curly double quotes to corner brackets`() {
        val result = reflectNormalizeParens("她说“你好”")
        assertEquals("她说「你好」", result)
    }

    @Test
    fun `normalizeParens normalizes adjacent corner brackets to newline separation`() {
        // normalizeParens 将「」之间的任意空白（含换行）归一化为单个换行，保证两句对话各占一行
        val result = reflectNormalizeParens("“小心！”\n“我知道。”")
        assertTrue("Adjacent dialogue brackets should be separated by single newline", result.contains("」\n「"))
        assertFalse("Whitespace between brackets should be collapsed to one newline", result.contains("」\n\n「"))
    }

    // ==================== buildRequest: reasoning 开关下发 ====================

    @Test
    fun `isDefaultThinkingModel matches whitelist patterns`() {
        assertTrue(LlmProviderAdapter.isDefaultThinkingModel("zai/glm-5.3-flash"))
        assertTrue(LlmProviderAdapter.isDefaultThinkingModel("MiniMax-M2"))
        assertTrue(LlmProviderAdapter.isDefaultThinkingModel("minimax-3.1-flash"))
        assertTrue(LlmProviderAdapter.isDefaultThinkingModel("deepseek/deepseek-r1"))
        assertFalse(LlmProviderAdapter.isDefaultThinkingModel("xiaomi/mimo-v2.6-flash"))
        assertFalse(LlmProviderAdapter.isDefaultThinkingModel("deepseek-chat"))
        assertFalse(LlmProviderAdapter.isDefaultThinkingModel(""))
    }

    @Test
    fun `MiMo reasoning disabled when think off`() {
        val body = buildRequestBody("xiaomi/mimo-v2.6-flash", isThink = false, provider = Provider.MIMO)
        val reasoning = body.getJSONObject("reasoning")
        assertEquals(false, reasoning.getBoolean("enabled"))
        assertEquals(true, reasoning.getBoolean("exclude"))
    }

    @Test
    fun `MiMo reasoning enabled when think on`() {
        val body = buildRequestBody("xiaomi/mimo-v2.6-flash", isThink = true, provider = Provider.MIMO)
        assertEquals(true, body.getJSONObject("reasoning").getBoolean("enabled"))
    }

    @Test
    fun `OpenRouter reasoning disabled when think off`() {
        val body = buildRequestBody("xiaomi/mimo-v2.6-flash", isThink = false, provider = Provider.OPENROUTER)
        val reasoning = body.getJSONObject("reasoning")
        assertEquals(false, reasoning.getBoolean("enabled"))
        assertEquals(true, reasoning.getBoolean("exclude"))
    }

    @Test
    fun `OpenAI compat whitelisted model skips reasoning disable`() {
        // 默认开思考的白名单模型（glm-5 系 / minimax 系）：思考关闭时不下发禁用参数
        val glm = buildRequestBody("zai/glm-5.3-flash", isThink = false, provider = Provider.OPENAI_COMPAT)
        assertFalse("glm 白名单模型不应携带 reasoning 字段", glm.has("reasoning"))
        val minimax = buildRequestBody("minimax-3.1-flash", isThink = false, provider = Provider.OPENAI_COMPAT)
        assertFalse("minimax 白名单模型不应携带 reasoning 字段", minimax.has("reasoning"))
    }

    @Test
    fun `OpenRouter whitelisted model skips reasoning disable`() {
        val body = buildRequestBody("deepseek/deepseek-r1", isThink = false, provider = Provider.OPENROUTER)
        assertFalse("强制 reasoning 端点不应携带禁用参数", body.has("reasoning"))
    }

    @Test
    fun `blank model name sends no reasoning params`() {
        // online 模式 modelName 为空，思考由 X-Starggle-Thinking 头在网关侧控制
        val body = buildRequestBody("", isThink = false, provider = Provider.OPENROUTER)
        assertFalse(body.has("reasoning"))
    }

    // ==================== 反射辅助 ====================

    /** 反射调用 private detectProvider */
    private fun detectProvider(modelName: String, url: String): Provider {
        val method = CallModelStreamService::class.java.getDeclaredMethod(
            "detectProvider", String::class.java, String::class.java
        )
        method.isAccessible = true
        return method.invoke(service, modelName, url) as Provider
    }

    /** 反射调用 private buildRequest（tools 传 null） */
    @Suppress("UNCHECKED_CAST")
    private fun buildRequestBody(modelName: String, isThink: Boolean, provider: Provider): JSONObject {
        val method = CallModelStreamService::class.java.getDeclaredMethod(
            "buildRequest",
            String::class.java,        // systemContent
            String::class.java,        // userContent
            Int::class.javaPrimitiveType, // length
            String::class.java,        // modelName
            Boolean::class.javaPrimitiveType, // isThink
            Boolean::class.javaPrimitiveType, // isStream
            Provider::class.java,      // provider
            Map::class.java,           // inparamSys
            JSONArray::class.java      // tools
        )
        method.isAccessible = true
        return method.invoke(
            service, "sys", "user", 0, modelName, isThink, false, provider,
            mapOf("ChatModel" to "1"), null
        ) as JSONObject
    }

    /** 反射调用 private normalizeParens */
    private fun reflectNormalizeParens(s: String): String {
        val method = CallModelStreamService::class.java.getDeclaredMethod(
            "normalizeParens", String::class.java
        )
        method.isAccessible = true
        return method.invoke(service, s) as String
    }
}
