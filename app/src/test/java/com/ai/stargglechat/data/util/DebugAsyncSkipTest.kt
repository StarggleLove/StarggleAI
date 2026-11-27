package com.ai.stargglechat.data.util

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 固化 [isDebugSkipAsyncMessage] 判定口径：
 * - 消息包含「调试模式」或「debug」（忽略大小写）即命中 → 本轮跳过后台异步 LLM
 * - 包含即命中，不做整词边界限制（调试是人工主动行为，宽松匹配优先保证触发可靠）
 * - 普通剧情输入不命中
 */
class DebugAsyncSkipTest {

    @Test
    fun `chinese keyword is recognized`() {
        assertTrue(isDebugSkipAsyncMessage("调试模式"))
        assertTrue(isDebugSkipAsyncMessage("开启调试模式"))
        assertTrue(isDebugSkipAsyncMessage("我要调试模式看看主LLM表现"))
    }

    @Test
    fun `english keyword is recognized regardless of case`() {
        assertTrue(isDebugSkipAsyncMessage("debug"))
        assertTrue(isDebugSkipAsyncMessage("Debug"))
        assertTrue(isDebugSkipAsyncMessage("DEBUG"))
        assertTrue(isDebugSkipAsyncMessage("开debug看看"))
        assertTrue(isDebugSkipAsyncMessage("DebugMode"))
    }

    @Test
    fun `keyword embedded in normal text is recognized`() {
        assertTrue(isDebugSkipAsyncMessage("调试模式开启，我要去城门"))
        assertTrue(isDebugSkipAsyncMessage("这是debug轮次"))
    }

    @Test
    fun `normal story input is not recognized`() {
        assertFalse(isDebugSkipAsyncMessage("我去城门"))
        assertFalse(isDebugSkipAsyncMessage("继续下一章"))
        assertFalse(isDebugSkipAsyncMessage("调试一下武器"))  // 「调试」单独出现不命中
        assertFalse(isDebugSkipAsyncMessage("de bugs everywhere"))  // 非连续子串不命中
    }

    @Test
    fun `blank and null are not recognized`() {
        assertFalse(isDebugSkipAsyncMessage(null))
        assertFalse(isDebugSkipAsyncMessage(""))
        assertFalse(isDebugSkipAsyncMessage("  "))
    }
}
