package com.ai.stargglechat.network.llm

import com.ai.stargglechat.config.ServerConfig
import com.ai.stargglechat.config.SwitchConfig
import com.ai.stargglechat.network.service.CallModelStreamService
import okhttp3.Headers
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * StarggleGateway 两态契约：
 * - 关（单机默认）：头 no-op、占位符客户端展开、json 约束在 body —— 与历史行为字节级一致。
 * - 开（联网）：网关 endpoint、X-Starggle-* 头组、占位符原样上送、json 约束走响应头。
 */
class StarggleGatewayTest {

    /** `<user_active_propmt>` 展开为空串（PropmtExpandTest 已锁定的稳定探针）。 */
    private val probePlaceholder = "<user_active_propmt>"

    @Before
    fun setUp() {
        SwitchConfig.resetForTest()
    }

    @After
    fun tearDown() {
        SwitchConfig.resetForTest()
    }

    private fun gatewayEndpoint(userId: String = "u1", isThink: Boolean = false): LlmEndpoint =
        StarggleGateway.endpoint(userId, isThink = isThink)

    private fun baseHeaders(): Headers.Builder = Headers.Builder().add("Content-Type", "application/json")

    // ==================== endpoint 形状 ====================

    @Test
    fun `endpoint is a gateway-shaped openai-compatible endpoint`() {
        val endpoint = gatewayEndpoint(userId = "u42", isThink = true)
        assertEquals("u42", endpoint.userId)
        assertEquals("", endpoint.modelName)
        assertEquals("", endpoint.apiKey)
        assertEquals(ServerConfig.DEFAULT_LLM_URL, endpoint.baseUrl)
        assertEquals(CallModelStreamService.Provider.OPENAI_COMPAT, endpoint.provider)
        assertTrue(endpoint.isThink)
        assertTrue(endpoint.isStream)
    }

    // ==================== 头构建 ====================

    @Test
    fun `applyGatewayHeaders is a no-op when offline`() {
        SwitchConfig.setOnlineMode(false)
        val builder = baseHeaders()
        val before = builder.build()

        StarggleGateway.applyGatewayHeaders(builder, gatewayEndpoint(), purpose = "async13", forceJsonFormat = true)

        assertEquals(before, builder.build())
    }

    @Test
    fun `online main route omits purpose header but sends user id and thinking`() {
        SwitchConfig.setOnlineMode(true)
        val builder = baseHeaders()

        StarggleGateway.applyGatewayHeaders(
            builder, gatewayEndpoint(userId = "u9", isThink = false),
            purpose = ServerConfig.PURPOSE_MAIN, forceJsonFormat = false
        )
        val headers = builder.build()

        assertNull(headers["X-Starggle-Purpose"])
        assertEquals("u9", headers["X-Starggle-User-Id"])
        assertEquals("0", headers["X-Starggle-Thinking"])
        assertEquals("", headers["Authorization"])
        assertNull(headers["X-Starggle-Response-Format"])
    }

    @Test
    fun `online async purpose carries purpose and response-format headers`() {
        SwitchConfig.setOnlineMode(true)
        val builder = baseHeaders()

        StarggleGateway.applyGatewayHeaders(
            builder, gatewayEndpoint(isThink = true),
            purpose = ServerConfig.AsyncPurpose.GENERIC_CHAT, forceJsonFormat = true
        )
        val headers = builder.build()

        assertEquals(ServerConfig.AsyncPurpose.GENERIC_CHAT, headers["X-Starggle-Purpose"])
        assertEquals("json_object", headers["X-Starggle-Response-Format"])
        assertEquals("1", headers["X-Starggle-Thinking"])
    }

    @Test
    fun `null purpose is treated as main route`() {
        SwitchConfig.setOnlineMode(true)
        val builder = baseHeaders()

        StarggleGateway.applyGatewayHeaders(builder, gatewayEndpoint(), purpose = null, forceJsonFormat = false)

        assertNull(builder.build()["X-Starggle-Purpose"])
    }

    // ==================== 报文口径 ====================

    @Test
    fun `offline outboundMessages expands placeholders in place`() {
        SwitchConfig.setOnlineMode(false)
        val messages = JSONArray().put(JSONObject().put("content", "a${probePlaceholder}b"))

        val outbound = StarggleGateway.outboundMessages(messages)

        assertEquals("ab", outbound.getJSONObject(0).optString("content"))
    }

    @Test
    fun `online outboundMessages keeps raw placeholders for server-side expansion`() {
        SwitchConfig.setOnlineMode(true)
        val messages = JSONArray().put(JSONObject().put("content", "a${probePlaceholder}b"))

        val outbound = StarggleGateway.outboundMessages(messages)

        assertEquals("a${probePlaceholder}b", outbound.getJSONObject(0).optString("content"))
    }

    @Test
    fun `offline expandOutboundRequestBody expands body placeholders and online keeps them`() {
        SwitchConfig.setOnlineMode(false)
        val body = JSONObject().put("messages", JSONArray().put(JSONObject().put("content", probePlaceholder)))
        StarggleGateway.expandOutboundRequestBody(body)
        assertEquals("", body.getJSONArray("messages").getJSONObject(0).optString("content"))

        SwitchConfig.setOnlineMode(true)
        val untouched = JSONObject().put("messages", JSONArray().put(JSONObject().put("content", probePlaceholder)))
        StarggleGateway.expandOutboundRequestBody(untouched)
        assertEquals(probePlaceholder, untouched.getJSONArray("messages").getJSONObject(0).optString("content"))
    }

    @Test
    fun `embedJsonFormatInBody only when offline and requested`() {
        SwitchConfig.setOnlineMode(false)
        assertTrue(StarggleGateway.embedJsonFormatInBody(true))
        assertFalse(StarggleGateway.embedJsonFormatInBody(false))

        SwitchConfig.setOnlineMode(true)
        assertFalse(StarggleGateway.embedJsonFormatInBody(true))
        assertFalse(StarggleGateway.embedJsonFormatInBody(false))
    }

    // ==================== 主链路判定 ====================

    @Test
    fun `isMainPurpose covers null blank and main`() {
        assertTrue(StarggleGateway.isMainPurpose(null))
        assertTrue(StarggleGateway.isMainPurpose(""))
        assertTrue(StarggleGateway.isMainPurpose(ServerConfig.PURPOSE_MAIN))
        assertFalse(StarggleGateway.isMainPurpose(ServerConfig.AsyncPurpose.GENERIC_CHAT))
    }

    @Test
    fun `gateway url is the legacy cloud router`() {
        assertEquals(ServerConfig.DEFAULT_LLM_URL, StarggleGateway.url())
        assertTrue(StarggleGateway.url().endsWith("/chat/completions"))
    }
}
