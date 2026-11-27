package com.ai.stargglechat.network.agent

import com.ai.stargglechat.network.service.ContentFilteredException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * 执行层契约必须与迁移前沿用的四处 try/catch 完全一致：
 * 取消必抛、内容拦截按 spec 决定抛或降级、其余异常一律空结果。
 */
class AgentRunnerTest {

    private fun spec(rethrowContentFilter: Boolean = true) = AgentSpec(
        name = "test_agent",
        purpose = "async5",
        maxTokens = 2400,
        temperature = 0.5,
        rethrowContentFilter = rethrowContentFilter,
        empty = { "EMPTY" },
        parse = { it.optString("value", "") }
    )

    @Test
    fun `builds non-streaming request and parses result`() = runTest {
        val messages = JSONArray().put(JSONObject().put("role", "user").put("content", "hi"))
        var captured: JSONObject? = null

        val result = AgentRunner.run(spec(), messages) { body ->
            captured = body
            JSONObject().put("value", "OK")
        }

        assertEquals("OK", result)
        assertNotNull(captured)
        assertEquals(
            "hi",
            captured!!.getJSONArray("messages").getJSONObject(0).getString("content")
        )
        assertFalse(captured!!.getBoolean("stream"))
        assertEquals(2400, captured!!.getInt("max_tokens"))
    }

    @Test
    fun `cancellation propagates`() = runTest {
        try {
            AgentRunner.run(spec(), JSONArray()) { throw CancellationException("stop") }
            fail("expected CancellationException")
        } catch (e: CancellationException) {
            assertEquals("stop", e.message)
        }
    }

    @Test
    fun `content filter rethrows for A and B semantics`() = runTest {
        try {
            AgentRunner.run(spec(rethrowContentFilter = true), JSONArray()) {
                throw ContentFilteredException("blocked")
            }
            fail("expected ContentFilteredException")
        } catch (e: ContentFilteredException) {
            assertTrue(e.message!!.contains("blocked"))
        }
    }

    @Test
    fun `content filter degrades to empty for C and D semantics`() = runTest {
        val result = AgentRunner.run(spec(rethrowContentFilter = false), JSONArray()) {
            throw ContentFilteredException("blocked")
        }
        assertEquals("EMPTY", result)
    }

    @Test
    fun `generic failure degrades to empty`() = runTest {
        val result = AgentRunner.run(spec(), JSONArray()) {
            throw IllegalStateException("network down")
        }
        assertEquals("EMPTY", result)
    }

    @Test
    fun `parse failure degrades to empty`() = runTest {
        val failing = AgentSpec(
            name = "failing",
            purpose = "async6",
            maxTokens = 100,
            temperature = 0.5,
            empty = { "EMPTY" },
            parse = { throw IllegalStateException("bad json") }
        )

        val result = AgentRunner.run(failing, JSONArray()) { JSONObject() }

        assertEquals("EMPTY", result)
    }
}
